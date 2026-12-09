package com.periut.retrodragon.mixin;

import java.util.Arrays;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.periut.retrodragon.terrain.Mesher;
import com.periut.retrodragon.terrain.RoutingTessellator;

import net.minecraft.client.render.Tessellator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Makes {@code Tessellator.INSTANCE} a {@link RoutingTessellator}, which is what lets sections be
 * meshed away from the render thread, and gives the mesher the two things it needs from inside one.
 */
@Mixin(Tessellator.class)
public abstract class TessellatorMixin implements Mesher.MeshSource {
	@Shadow private int[] buffer;
	@Shadow private int bufferPosition;
	@Shadow private boolean drawing;

	@Shadow
	private void reset() {
	}

	@Override
	public int[] retrodragon$take() {
		int[] vertices = Arrays.copyOf(buffer, bufferPosition);
		drawing = false;
		reset();
		return vertices;
	}

	@Override
	public int retrodragon$position() {
		return bufferPosition;
	}

	@Override
	public boolean retrodragon$drawing() {
		return drawing;
	}

	@WrapOperation(method = "<clinit>", at = @At(value = "NEW", target = "(I)Lnet/minecraft/client/render/Tessellator;"))
	private static Tessellator retrodragon$routingInstance(int bufferSize, Operation<Tessellator> original) {
		return new RoutingTessellator(bufferSize);
	}
}
