package com.periut.retrodragon.mixin;

import com.periut.retrodragon.SelfTest;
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

	@Inject(method = "onFrameUpdate(F)V", at = @At("HEAD"))
	private void retrodragon$vsync(float tickDelta, CallbackInfo ci) {
		Window.defaultVsync(client.options.fpsLimit != 0);
	}

	@Inject(method = "onFrameUpdate(F)V", at = @At("TAIL"))
	private void retrodragon$selfTest(float tickDelta, CallbackInfo ci) {
		if (SelfTest.ENABLED) {
			SelfTest.frame(client);
		}
	}
}
