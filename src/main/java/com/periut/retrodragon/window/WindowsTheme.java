package com.periut.retrodragon.window;

import org.lwjgl.sdl.SDLProperties;
import org.lwjgl.sdl.SDLVideo;
import org.lwjgl.system.APIUtil;
import org.lwjgl.system.JNI;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.SharedLibrary;

/**
 * Windows' title bar: dark when the system is dark, with the Mica backdrop on Windows 11.
 *
 * <p>Both are DWM attributes of the HWND, so they do not care that SDL made the window. They are
 * applied while the window is still hidden, or a dark desktop sees a white title bar for a frame or
 * two, and the light/dark choice follows {@code SDL_EVENT_SYSTEM_THEME_CHANGED} from then on.
 *
 * <p>Mica is switched off while fullscreen. The backdrop is drawn behind the whole client area, and
 * a borderless fullscreen window that has declared one is composited over it: whatever the frame
 * leaves below full alpha then blends toward a blurred wallpaper and the picture looks washed out.
 * Windowed, the frame covers the client area and Mica only shows through the chrome it is for.
 *
 * <p>{@code retrodragon.mica=false} turns Mica off altogether. Nothing here is ever fatal: an older
 * Windows ignores attributes it does not know, and a failed lookup just leaves the default chrome.
 */
final class WindowsTheme {
	private static final boolean WINDOWS = System.getProperty("os.name", "").toLowerCase().contains("win");
	private static final boolean MICA = !"false".equals(com.periut.retrodragon.RetroDragon.setting("mica"));

	private static final int DWMWA_USE_IMMERSIVE_DARK_MODE = 20;
	private static final int DWMWA_SYSTEMBACKDROP_TYPE = 38;
	private static final int DWMSBT_NONE = 1, DWMSBT_MAINWINDOW = 2;

	private static long hwnd, setAttribute;
	private static boolean dark, mica;

	private WindowsTheme() {
	}

	static boolean applies() {
		return WINDOWS;
	}

	/** Once, on the still-hidden window. */
	static void init(long window) {
		if (!WINDOWS) {
			return;
		}
		try {
			hwnd = SDLProperties.SDL_GetPointerProperty(SDLVideo.SDL_GetWindowProperties(window),
				SDLVideo.SDL_PROP_WINDOW_WIN32_HWND_POINTER, 0L);
			SharedLibrary dwmapi = APIUtil.apiCreateLibrary("dwmapi");
			setAttribute = hwnd == 0L ? 0L : dwmapi.getFunctionAddress("DwmSetWindowAttribute");
			if (setAttribute == 0L) {
				return;
			}
			dark = SDLVideo.SDL_GetSystemTheme() == SDLVideo.SDL_SYSTEM_THEME_DARK;
			set(DWMWA_USE_IMMERSIVE_DARK_MODE, dark ? 1 : 0);
			backdrop(true);
		} catch (Throwable t) {
			setAttribute = 0L;
		}
	}

	/** On {@code SDL_EVENT_SYSTEM_THEME_CHANGED}. */
	static void themeChanged() {
		if (setAttribute == 0L) {
			return;
		}
		boolean now = SDLVideo.SDL_GetSystemTheme() == SDLVideo.SDL_SYSTEM_THEME_DARK;
		if (now != dark) {
			dark = now;
			set(DWMWA_USE_IMMERSIVE_DARK_MODE, dark ? 1 : 0);
		}
	}

	/** On entering and leaving fullscreen. */
	static void fullscreen(boolean fullscreen) {
		backdrop(!fullscreen);
	}

	private static void backdrop(boolean on) {
		if (setAttribute == 0L || !MICA || on == mica) {
			return;
		}
		mica = on;
		set(DWMWA_SYSTEMBACKDROP_TYPE, on ? DWMSBT_MAINWINDOW : DWMSBT_NONE);
	}

	private static void set(int attribute, int value) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			JNI.invokePPI(hwnd, attribute, org.lwjgl.system.MemoryUtil.memAddress(stack.ints(value)), 4, setAttribute);
		}
	}
}
