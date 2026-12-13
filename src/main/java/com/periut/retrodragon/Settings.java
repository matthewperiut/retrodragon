package com.periut.retrodragon;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Properties;

import net.fabricmc.loader.api.FabricLoader;

/**
 * The graphics options a player can change while playing, kept in {@code config/retrodragon.properties}
 * next to {@code backend}. All of them are off by default, but for greedy meshing, which changes nothing
 * that is drawn; render scale defaults to the window's own resolution. A JVM property {@code retrodragon.<key>} (or {@code RETRODRAGON_<KEY>}) overrides the file
 * for that launch. {@link com.periut.retrodragon.api.RetroSettings} is the public face of this class.
 */
public final class Settings {
	public static final String NEAREST = "nearest", BILINEAR = "bilinear", BICUBIC = "bicubic";
	private static final String[] UPSCALE = { NEAREST, BILINEAR, BICUBIC }, DOWNSCALE = { BILINEAR, BICUBIC };

	/** World resolution as a multiple of the window's size in points; 0 means the window's own pixels. */
	private static volatile float renderScale;
	private static volatile String scaleFilter = NEAREST;
	private static volatile boolean fxaa, mipmaps, rgss, greedy = true, fastText = true;
	private static boolean loaded;

	private Settings() {
	}

	private static synchronized void load() {
		if (loaded) {
			return;
		}
		loaded = true;
		Properties file = read();
		renderScale = clampScale(number(value(file, "renderScale"), 0.0F));
		String filter = value(file, "scaleFilter");
		scaleFilter = filter != null && known(filter.trim().toLowerCase(Locale.ROOT)) ? filter.trim().toLowerCase(Locale.ROOT) : NEAREST;
		fxaa = "true".equals(value(file, "fxaa"));
		mipmaps = "true".equals(value(file, "mipmaps"));
		rgss = "true".equals(value(file, "rgss"));
		greedy = !"false".equals(value(file, "greedyMeshing"));
		fastText = !"false".equals(value(file, "fastText"));
	}

	private static String value(Properties file, String key) {
		String forced = RetroDragon.setting(key);
		return forced != null ? forced : file.getProperty(key);
	}

	private static float number(String text, float fallback) {
		try {
			return text == null ? fallback : Float.parseFloat(text.trim());
		} catch (NumberFormatException e) {
			return fallback;
		}
	}

	private static Path file() {
		return FabricLoader.getInstance().getConfigDir().resolve("retrodragon.properties");
	}

	private static Properties read() {
		Properties properties = new Properties();
		Path file = file();
		if (Files.isRegularFile(file)) {
			try (InputStream in = Files.newInputStream(file)) {
				properties.load(in);
			} catch (IOException e) {
				RetroDragon.LOGGER.warn("could not read {}: {}", file, e.toString());
			}
		}
		return properties;
	}

	/** Rewrites the file with the current values, keeping any other keys (backend) as they were. */
	private static synchronized void save() {
		Properties properties = read();
		properties.setProperty("renderScale", renderScale == 0.0F ? "native" : Float.toString(renderScale));
		properties.setProperty("scaleFilter", scaleFilter);
		properties.setProperty("fxaa", Boolean.toString(fxaa));
		properties.setProperty("mipmaps", Boolean.toString(mipmaps));
		properties.setProperty("rgss", Boolean.toString(rgss));
		properties.setProperty("greedyMeshing", Boolean.toString(greedy));
		properties.setProperty("fastText", Boolean.toString(fastText));
		Path file = file();
		try {
			Files.createDirectories(file.getParent());
			try (OutputStream out = Files.newOutputStream(file)) {
				properties.store(out, "RetroDragon");
			}
		} catch (IOException e) {
			RetroDragon.LOGGER.warn("could not write {}: {}", file, e.toString());
		}
	}

	private static float clampScale(float scale) {
		return scale <= 0.0F || Float.isNaN(scale) ? 0.0F : Math.clamp(scale, 0.1F, 4.0F);
	}

	private static boolean known(String filter) {
		return filter.equals(NEAREST) || filter.equals(BILINEAR) || filter.equals(BICUBIC);
	}

	// ---- render scale ----

	/** The scale in force, as a multiple of the window's points: the window's own pixels when unset. */
	public static float renderScale() {
		load();
		return renderScale == 0.0F ? com.periut.retrodragon.window.Window.pixelsPerPoint() : renderScale;
	}

	public static float setRenderScale(float scale) {
		load();
		float clamped = clampScale(scale);
		// The window's own resolution is stored as "native", so it keeps meaning that on another display.
		if (Math.abs(clamped - com.periut.retrodragon.window.Window.pixelsPerPoint()) < 0.001F) {
			clamped = 0.0F;
		}
		if (clamped != renderScale) {
			renderScale = clamped;
			save();
		}
		return renderScale();
	}

	public static String scaleFilter() {
		load();
		return scaleFilter;
	}

	public static String setScaleFilter(String name) {
		load();
		String wanted = name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
		if (known(wanted) && !wanted.equals(scaleFilter)) {
			scaleFilter = wanted;
			save();
		}
		return scaleFilter;
	}

	public static String[] scaleFilters(boolean upscale) {
		return (upscale ? UPSCALE : DOWNSCALE).clone();
	}

	/** The filter for a world target of the given size against the window's: 0 nearest, 1 bilinear, 2 bicubic. */
	public static int filterFor(boolean upscale) {
		String filter = scaleFilter();
		return filter.equals(BICUBIC) ? 2 : filter.equals(NEAREST) && upscale ? 0 : 1;
	}

	// ---- toggles ----

	public static boolean fxaa() {
		load();
		return fxaa;
	}

	public static void setFxaa(boolean on) {
		load();
		if (on != fxaa) {
			fxaa = on;
			save();
		}
	}

	public static boolean mipmaps() {
		load();
		return mipmaps;
	}

	public static void setMipmaps(boolean on) {
		load();
		if (on != mipmaps) {
			mipmaps = on;
			save();
		}
	}

	public static boolean rgss() {
		load();
		return rgss;
	}

	public static void setRgss(boolean on) {
		load();
		if (on != rgss) {
			rgss = on;
			save();
		}
	}

	/** Whether the faces of a flat wall are merged into single quads; see {@code terrain.Greedy}. */
	/** F4: terrain polygons drawn over the world as lines, to see what greedy meshing merged. Not saved. */
	public static volatile boolean wireframe;

	public static boolean greedy() {
		load();
		return greedy;
	}

	public static void setGreedy(boolean on) {
		load();
		if (on != greedy) {
			greedy = on;
			save();
			com.periut.retrodragon.terrain.Mesher.remeshAll();
		}
	}

	/** Whether text is drawn by {@code gl.FastText}; off when a font mod draws glyphs its own way. */
	public static boolean fastText() {
		load();
		return fastText;
	}

	public static void setFastText(boolean on) {
		load();
		if (on != fastText) {
			fastText = on;
			save();
		}
		com.periut.retrodragon.gl.FastText.enabled = on;
	}
}
