package com.periut.retrodragon.mixin;

import com.periut.retrodragon.SelfTest;
import com.periut.retrodragon.gl.Gl;
import com.periut.retrodragon.window.Window;

import net.minecraft.client.Minecraft;
import net.minecraft.client.render.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Gives the Performance option a meaning that does not depend on the driver: Max FPS is uncapped,
 * Balanced and Power saver wait for the display (and Power saver keeps beta's own 40 fps sleep).
 * Only a default: a mod that sets vsync itself, such as an FPS limit slider, is left in charge.
 */
@Mixin(GameRenderer.class)
public class GameRendererMixin {
	@Shadow private Minecraft client;

	private static boolean retrodragon$f4Held;

	/** F4 toggles the terrain wireframe (Settings.wireframe), on the press, only in game with no screen open. */
	@Inject(method = "onFrameUpdate(F)V", at = @At("HEAD"))
	private void retrodragon$wireframeKey(float tickDelta, CallbackInfo ci) {
		boolean held = org.lwjgl.input.Keyboard.isKeyDown(org.lwjgl.input.Keyboard.KEY_F4);
		if (held && !retrodragon$f4Held && client.world != null && client.currentScreen == null) {
			com.periut.retrodragon.Settings.wireframe = !com.periut.retrodragon.Settings.wireframe;
		}
		retrodragon$f4Held = held;
	}

	@Inject(method = "onFrameUpdate(F)V", at = @At("HEAD"))
	private void retrodragon$vsync(float tickDelta, CallbackInfo ci) {
		Window.defaultVsync(client.options.fpsLimit != 0);
	}

	/** Render scale and FXAA apply to the world alone: it is drawn offscreen, the HUD after it is not. */
	@Inject(method = "onFrameUpdate(F)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/GameRenderer;renderFrame(FJ)V"))
	private void retrodragon$beginWorld(float tickDelta, CallbackInfo ci) {
		Gl.beginWorld();
	}

	@Inject(method = "onFrameUpdate(F)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/render/GameRenderer;renderFrame(FJ)V",
		shift = At.Shift.AFTER))
	private void retrodragon$endWorld(float tickDelta, CallbackInfo ci) {
		Gl.endWorld();
	}

	@Inject(method = "onFrameUpdate(F)V", at = @At("TAIL"))
	private void retrodragon$selfTest(float tickDelta, CallbackInfo ci) {
		if (SelfTest.ENABLED) {
			SelfTest.frame(client);
		}
	}
}
