package com.periut.retrodragon.api;

import com.periut.retrodragon.Settings;

/**
 * RetroDragon's graphics options, for other mods' settings screens (RetroTweaks' Graphics page).
 *
 * <p>Meant to be called by reflection: a stable class name, public static methods, and only JDK
 * types in the signatures. Every setter takes effect on the next frame and is saved to
 * {@code config/retrodragon.properties}. All of it but greedy meshing is off by default, and render scale defaults to
 * the window's own resolution. With {@code backend=legacy} the game draws with its own renderer and
 * none of these do anything.
 */
public final class RetroSettings {
	private RetroSettings() {
	}

	/** Rotated grid supersampling of terrain textures: smooths the edges of pixels and of cutouts. */
	public static boolean isRgss() {
		return Settings.rgss();
	}

	public static void setRgss(boolean enabled) {
		Settings.setRgss(enabled);
	}

	/**
	 * Greedy meshing: the faces of a flat wall of one block, lit alike, are drawn as one quad. On by
	 * default; what is drawn is the same either way, with fewer vertices. Changing it re-meshes the world.
	 */
	public static boolean isGreedyMeshing() {
		return Settings.greedy();
	}

	public static void setGreedyMeshing(boolean enabled) {
		Settings.setGreedy(enabled);
	}

	/**
	 * Fast text: strings are drawn in one batch instead of one display list per character. On by
	 * default; turn it off when a font mod draws text its own way.
	 */
	public static boolean isFastText() {
		return Settings.fastText();
	}

	public static void setFastText(boolean enabled) {
		Settings.setFastText(enabled);
	}

	/** Mipmaps on the block atlas, built so that cutouts such as leaves keep their shape. */
	public static boolean isMipmap() {
		return Settings.mipmaps();
	}

	public static void setMipmap(boolean enabled) {
		Settings.setMipmaps(enabled);
	}

	/** FXAA on the world (not the HUD or menus). */
	public static boolean isFxaa() {
		return Settings.fxaa();
	}

	public static void setFxaa(boolean enabled) {
		Settings.setFxaa(enabled);
	}

	/**
	 * The world's render resolution as a multiple of the window's size in points, so a retina
	 * window at its own resolution is 2.0. Only the world is scaled; the HUD and screens are not.
	 */
	public static float getRenderScale() {
		return Settings.renderScale();
	}

	/** Clamped to {@code [0.1, 4.0]}. Returns the scale actually adopted. */
	public static float setRenderScale(float scale) {
		return Settings.setRenderScale(scale);
	}

	/** {@code nearest}, {@code bilinear} or {@code bicubic}. */
	public static String getScaleFilter() {
		return Settings.scaleFilter();
	}

	/** An unknown name keeps the current filter. Returns the filter in force. */
	public static String setScaleFilter(String name) {
		return Settings.setScaleFilter(name);
	}

	/**
	 * The filters that apply when the world is drawn smaller than the window ({@code upscale}) or
	 * larger. Nearest is only offered for upscaling; downscaled, it would just drop pixels.
	 */
	public static String[] getAvailableScaleFilters(boolean upscale) {
		return Settings.scaleFilters(upscale);
	}

	/** Whether the world is currently drawn at a size other than the window's. */
	public static boolean isRenderScaleActive() {
		return Math.abs(Settings.renderScale() - com.periut.retrodragon.window.Window.pixelsPerPoint()) > 0.001F;
	}
}
