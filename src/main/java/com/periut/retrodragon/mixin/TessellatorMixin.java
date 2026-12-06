package com.periut.retrodragon.mixin;

import java.util.Arrays;

import com.periut.retrodragon.terrain.Mesher;

import net.minecraft.client.render.Tessellator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Lets sections be meshed away from the render thread.
 *
 * <p>Block renderers, beta's and every mod's, write to the one static {@code Tessellator.INSTANCE}.
 * On the mesher's thread each of those calls is handed to the mesher's private Tessellator instead,
 * so the render thread's instance is never touched from outside. And while a Tessellator is being
 * meshed into, {@code draw()} draws nothing: the mesher collects the vertices itself.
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

	@Inject(method = "start(I)V", at = @At("HEAD"), cancellable = true)
	private void retrodragon$start(int mode, CallbackInfo ci) {
		Tessellator target = Mesher.redirect(this);
		if (target != null) {
			target.start(mode);
			ci.cancel();
		} else if (drawing && Mesher.meshing(this)) {
			ci.cancel();   // a renderer that draws and restarts mid-section just keeps appending
		}
	}

	@Inject(method = "draw()V", at = @At("HEAD"), cancellable = true)
	private void retrodragon$draw(CallbackInfo ci) {
		if (Mesher.redirect(this) != null || Mesher.meshing(this)) {
			ci.cancel();
		}
	}

	@Inject(method = "vertex(DDD)V", at = @At("HEAD"), cancellable = true)
	private void retrodragon$vertex(double x, double y, double z, CallbackInfo ci) {
		Tessellator target = Mesher.redirect(this);
		if (target != null) {
			target.vertex(x, y, z);
			ci.cancel();
		}
	}

	@Inject(method = "texture(DD)V", at = @At("HEAD"), cancellable = true)
	private void retrodragon$texture(double u, double v, CallbackInfo ci) {
		Tessellator target = Mesher.redirect(this);
		if (target != null) {
			target.texture(u, v);
			ci.cancel();
		}
	}

	@Inject(method = "color(IIII)V", at = @At("HEAD"), cancellable = true)
	private void retrodragon$color(int r, int g, int b, int a, CallbackInfo ci) {
		Tessellator target = Mesher.redirect(this);
		if (target != null) {
			target.color(r, g, b, a);
			ci.cancel();
		}
	}

	@Inject(method = "normal(FFF)V", at = @At("HEAD"), cancellable = true)
	private void retrodragon$normal(float x, float y, float z, CallbackInfo ci) {
		Tessellator target = Mesher.redirect(this);
		if (target != null) {
			target.normal(x, y, z);
			ci.cancel();
		}
	}

	@Inject(method = "disableColor()V", at = @At("HEAD"), cancellable = true)
	private void retrodragon$disableColor(CallbackInfo ci) {
		Tessellator target = Mesher.redirect(this);
		if (target != null) {
			target.disableColor();
			ci.cancel();
		}
	}

	@Inject(method = "setOffset(DDD)V", at = @At("HEAD"), cancellable = true)
	private void retrodragon$setOffset(double x, double y, double z, CallbackInfo ci) {
		Tessellator target = Mesher.redirect(this);
		if (target != null) {
			target.setOffset(x, y, z);
			ci.cancel();
		}
	}

	@Inject(method = "translate(FFF)V", at = @At("HEAD"), cancellable = true)
	private void retrodragon$translate(float x, float y, float z, CallbackInfo ci) {
		Tessellator target = Mesher.redirect(this);
		if (target != null) {
			target.translate(x, y, z);
			ci.cancel();
		}
	}
}
