package com.periut.retrodragon.asm;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.periut.retrodragon.RetroDragon;
import com.periut.retrodragon.gl.Gl;

import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.impl.launch.FabricLauncherBase;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.util.Annotations;

/**
 * Does to LWJGL 3 what ordinary mixins cannot.
 *
 * <ul>
 *   <li><b>Before</b> a GL class's mixins apply, every static {@code gl*} method in it is given a
 *       new body: a call to the method of the same name and signature on {@link Gl} where there is
 *       one, nothing where the call is a known no-op, and a warn-once stub otherwise. Most of these
 *       methods are {@code native}, which is why this cannot be an {@code @Inject}. From then on
 *       {@code GL11} is RetroDragon's renderer, for the game and for every mod. Skipped entirely in
 *       legacy mode, where the game keeps the real driver.</li>
 *   <li><b>After</b>, methods marked {@link Public} are made public and {@link CreateStub} adds a
 *       second name for a method -- LWJGL 2 spelled {@code glGetFloatv} as {@code glGetFloat}, and
 *       beta was compiled against LWJGL 2.</li>
 * </ul>
 */
public class MixinPlugin implements IMixinConfigPlugin {
	private static final String GL = Type.getInternalName(Gl.class);
	private static final Set<String> REWRITTEN = new HashSet<>();
	private static Set<String> implemented;

	@Override
	public void onLoad(String mixinPackage) {
		// paulscode's OpenAL library sits on the system classpath, where it would find LWJGL 2. Putting
		// it on Knot's makes it resolve org.lwjgl.openal against the LWJGL 3 this mod ships.
		for (Path path : FabricLauncherBase.getLauncher().getClassPath()) {
			if (path.toString().contains("librarylwjglopenal")) {
				FabricLauncherBase.getLauncher().addToClassPath(path);
				break;
			}
		}
	}

	@Override
	public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
		if (mixinClassName.endsWith(".HeldItemGapMixin")) {
			// StationAPI's arsenic renderer replaces renderItem, and Mixin refuses to inject into a
			// method another mixin merged in, even with require = 0.
			return !FabricLoader.getInstance().isModLoaded("station-renderer-arsenic");
		}
		if (!mixinClassName.contains(".mixin.stapi.")) {
			return true;
		}
		return FabricLoader.getInstance().isModLoaded(
			mixinClassName.endsWith(".BakedModelRendererMixin") ? "station-renderer-arsenic" : "stationapi");
	}

	@Override
	public void preApply(String targetClassName, ClassNode target, String mixinClassName, IMixinInfo mixinInfo) {
		// On the first mixin to reach the class, while it is still exactly what LWJGL shipped.
		if (RetroDragon.legacy || !targetClassName.startsWith("org.lwjgl.opengl.") || !REWRITTEN.add(targetClassName)) {
			return;
		}
		RetroDragon.glRewritten = true;
		String owner = targetClassName.substring(targetClassName.lastIndexOf('.') + 1);
		for (MethodNode method : target.methods) {
			if (method.name.startsWith("gl") && (method.access & Opcodes.ACC_STATIC) != 0) {
				rewrite(owner, method);
			}
		}
	}

	private static void rewrite(String owner, MethodNode method) {
		InsnList body = new InsnList();
		Type result = Type.getReturnType(method.desc);
		int locals = 0;
		if (implemented().contains(method.name + method.desc)) {
			for (Type argument : Type.getArgumentTypes(method.desc)) {
				body.add(new VarInsnNode(argument.getOpcode(Opcodes.ILOAD), locals));
				locals += argument.getSize();
			}
			body.add(new MethodInsnNode(Opcodes.INVOKESTATIC, GL, method.name, method.desc, false));
		} else {
			locals = Type.getArgumentsAndReturnSizes(method.desc) >> 2;
			if (!Gl.NO_OPS.contains(method.name)) {
				body.add(new LdcInsnNode(owner + "." + method.name));
				body.add(new MethodInsnNode(Opcodes.INVOKESTATIC, GL, "unimplemented", "(Ljava/lang/String;)V", false));
			}
			switch (result.getSort()) {
				case Type.VOID -> {
				}
				case Type.LONG -> body.add(new InsnNode(Opcodes.LCONST_0));
				case Type.FLOAT -> body.add(new InsnNode(Opcodes.FCONST_0));
				case Type.DOUBLE -> body.add(new InsnNode(Opcodes.DCONST_0));
				case Type.OBJECT, Type.ARRAY -> body.add(new InsnNode(Opcodes.ACONST_NULL));
				default -> body.add(new InsnNode(Opcodes.ICONST_0));
			}
		}
		body.add(new InsnNode(result.getOpcode(Opcodes.IRETURN)));
		method.access &= ~Opcodes.ACC_NATIVE;
		method.instructions = body;
		method.tryCatchBlocks.clear();
		if (method.localVariables != null) {
			method.localVariables.clear();
		}
		method.maxLocals = Math.max(locals, 1);
		method.maxStack = Math.max(locals, 2);
	}

	private static Set<String> implemented() {
		if (implemented == null) {
			implemented = new HashSet<>();
			for (Method method : Gl.class.getDeclaredMethods()) {
				if (Modifier.isPublic(method.getModifiers()) && method.getName().startsWith("gl")) {
					implemented.add(method.getName() + Type.getMethodDescriptor(method));
				}
			}
		}
		return implemented;
	}

	@Override
	public void postApply(String targetClassName, ClassNode target, String mixinClassName, IMixinInfo mixinInfo) {
		for (MethodNode method : new ArrayList<>(target.methods)) {
			if (Annotations.getInvisible(method, Public.class) != null) {
				method.access = method.access & ~(Opcodes.ACC_PRIVATE | Opcodes.ACC_PROTECTED) | Opcodes.ACC_PUBLIC;
			}
			var stub = Annotations.getInvisible(method, CreateStub.class);
			if (stub != null) {
				target.methods.add(alias(target, method, Annotations.getValue(stub)));
			}
		}
	}

	/** A static method called {@code name} that passes its arguments straight to {@code method}. */
	private static MethodNode alias(ClassNode owner, MethodNode method, String name) {
		MethodNode alias = new MethodNode(method.access, name, method.desc, method.signature, null);
		int local = 0;
		for (Type argument : Type.getArgumentTypes(method.desc)) {
			alias.instructions.add(new VarInsnNode(argument.getOpcode(Opcodes.ILOAD), local));
			local += argument.getSize();
		}
		alias.instructions.add(new MethodInsnNode(Opcodes.INVOKESTATIC, owner.name, method.name, method.desc, false));
		alias.instructions.add(new InsnNode(Type.getReturnType(method.desc).getOpcode(Opcodes.IRETURN)));
		return alias;
	}

	@Override
	public String getRefMapperConfig() {
		return null;
	}

	@Override
	public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
	}

	@Override
	public List<String> getMixins() {
		return null;
	}
}
