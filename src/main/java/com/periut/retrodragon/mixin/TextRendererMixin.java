package com.periut.retrodragon.mixin;

import java.lang.reflect.Method;

import com.periut.retrodragon.RetroDragon;
import com.periut.retrodragon.gl.FastText;

import net.minecraft.client.font.TextRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.transformer.meta.MixinMerged;

/** Strings go through {@link FastText} rather than a display list per character, when it can draw them. */
@Mixin(TextRenderer.class)
public abstract class TextRendererMixin {
	/**
	 * Mixins into TextRenderer that leave draw alone. StationAPI's swaps the Tessellator the
	 * constructor builds the glyph lists with, and FastText reads those lists whatever built them.
	 */
	@Unique
	private static final String[] retrodragon$HARMLESS = {
		"com.periut.retrodragon.", "net.modificationstation.stationapi.mixin.resourceloader.client.TextRendererMixin"
	};
	@Unique
	private static Boolean retrodragon$alone;

	@Shadow public int boundTexture;
	@Shadow private int boundPage;

	@Inject(method = "draw(Ljava/lang/String;IIIZ)V", at = @At("HEAD"), cancellable = true)
	private void retrodragon$fastDraw(String text, int x, int y, int color, boolean shadow, CallbackInfo ci) {
		if (FastText.enabled && retrodragon$alone() && FastText.draw(text, x, y, color, shadow, boundTexture, boundPage)) {
			ci.cancel();
		}
	}

	/** False if another mod has mixed into TextRenderer: what it changed may be something FastText would skip. */
	@Unique
	private static boolean retrodragon$alone() {
		if (retrodragon$alone == null) {
			retrodragon$alone = true;
			try {
				for (Method method : TextRenderer.class.getDeclaredMethods()) {
					MixinMerged merged = method.getAnnotation(MixinMerged.class);
					if (merged != null && !retrodragon$harmless(merged.mixin())) {
						RetroDragon.LOGGER.info("Text is drawn the game's way: {} changes TextRenderer", merged.mixin());
						retrodragon$alone = false;
						break;
					}
				}
			} catch (Throwable e) {
				RetroDragon.LOGGER.warn("Text is drawn the game's way: could not look for other mixins in TextRenderer", e);
				retrodragon$alone = false;
			}
		}
		return retrodragon$alone;
	}

	@Unique
	private static boolean retrodragon$harmless(String mixin) {
		for (String prefix : retrodragon$HARMLESS) {
			if (mixin.startsWith(prefix)) {
				return true;
			}
		}
		return false;
	}
}
