package com.periut.retrodragon.window;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;

import com.periut.retrodragon.RetroDragon;
import com.periut.retrodragon.SelfTest;
import com.periut.retrodragon.gpu.GlGpu;
import com.periut.retrodragon.gpu.Gpu;
import com.periut.retrodragon.gpu.MetalGpu;

import org.lwjgl.opengl.GL;
import org.lwjgl.sdl.SDLClipboard;
import org.lwjgl.sdl.SDLError;
import org.lwjgl.sdl.SDLEvents;
import org.lwjgl.sdl.SDLInit;
import org.lwjgl.sdl.SDLKeyboard;
import org.lwjgl.sdl.SDLMessageBox;
import org.lwjgl.sdl.SDLMetal;
import org.lwjgl.sdl.SDLMouse;
import org.lwjgl.sdl.SDLPixels;
import org.lwjgl.sdl.SDLSurface;
import org.lwjgl.sdl.SDLVideo;
import org.lwjgl.sdl.SDL_Event;
import org.lwjgl.sdl.SDL_Surface;
import org.lwjgl.system.JNI;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

/**
 * The game's one window, on SDL3, and everything that arrives through it.
 *
 * <p>Sizes are always real pixels. Fullscreen is always the borderless desktop kind: no display mode
 * switch, so nothing about the monitor (resolution, refresh, gamma, HDR) changes when it toggles.
 *
 * <p>On macOS the window belongs to the process's first thread ({@link MainThread}), which pumps
 * Cocoa continuously; the game thread only ever takes finished events off SDL's queue.
 */
public final class Window {
	private static final boolean MACOS = System.getProperty("os.name", "").toLowerCase().contains("mac");

	private static long window, glContext, metalView;
	private static volatile int width, height;
	private static volatile float pixelsPerPoint = 1.0F;
	private static boolean closeRequested, focused = true, resized, vsync, grabWanted;

	// Input, queued for org.lwjgl.input to read. Key events: code, down, character.
	private static final int QUEUE = 256;
	private static final int[] keyCode = new int[QUEUE], mouseButton = new int[QUEUE], mouseX = new int[QUEUE],
		mouseY = new int[QUEUE], mouseWheel = new int[QUEUE];
	private static final boolean[] keyState = new boolean[QUEUE], mouseState = new boolean[QUEUE];
	private static final char[] keyChar = new char[QUEUE];
	private static int keyHead, keyTail, keyNow, mouseHead, mouseTail, mouseNow;
	private static final boolean[] keyDown = new boolean[256], buttonDown = new boolean[16];
	private static int cursorX, cursorY, deltaX, deltaY;
	public static boolean repeatEvents;

	private Window() {
	}

	// ================= lifecycle =================

	public static boolean isCreated() {
		return window != 0L;
	}

	/** Opens the window and brings up the renderer chosen by {@link RetroDragon#backend()}. */
	public static void create(int w, int h, String title) {
		String backend = RetroDragon.backend();
		boolean metal = MACOS && !backend.equals("opengl") && !backend.equals("legacy");
		boolean[] legacy = { backend.equals("legacy") };
		String error = MainThread.get(() -> open(w, h, title, metal, legacy));
		if (error != null) {
			fail(error);
		}
		if (metal) {
			Gpu.I = new MetalGpu(SDLMetal.SDL_Metal_GetLayer(metalView));
		} else {
			SDLVideo.SDL_GL_MakeCurrent(window, glContext);
			// Asking for 3.3 core is not the same as getting it: where the driver cannot create versioned
			// contexts at all, Windows hands back whatever old one it has and reports success. This has
			// to be settled before LWJGL is initialised, because that loads the GL classes and so
			// commits them to the renderer or to the driver for good.
			if (!legacy[0] && contextVersion() < 33) {
				if (RetroDragon.glRewritten) {
					fail(NEEDS_GL33);
				}
				legacy[0] = true;
			}
			RetroDragon.legacy = legacy[0];
			GL.createCapabilities();
			Gpu.I = legacy[0] ? null : new GlGpu(() -> SDLVideo.SDL_GL_SwapWindow(window), SDLVideo::SDL_GL_SetSwapInterval);
			SDLVideo.SDL_GL_SetSwapInterval(0);
		}
		RetroDragon.legacy = Gpu.I == null;
		if (Gpu.I != null) {
			Gpu.I.resize(width, height);
		}
		MainThread.setIdleTask(SDLEvents::SDL_PumpEvents);
		setTextInput(true);
		RetroDragon.LOGGER.info("graphics: {}, {}x{} px", Gpu.I != null ? Gpu.I.name()
			: "legacy OpenGL passthrough (" + org.lwjgl.opengl.GL11C.glGetString(org.lwjgl.opengl.GL11C.GL_VERSION) + ")",
			width, height);
	}

	private static final String NEEDS_GL33 = "RetroDragon could not get an OpenGL 3.3 context from this graphics"
		+ " driver. Updating the driver usually fixes this. Failing that, put backend=legacy in"
		+ " config/retrodragon.properties to run on the game's original renderer.";

	private static void fail(String error) {
		RetroDragon.LOGGER.error(error);
		if (!SelfTest.ENABLED) {   // nobody is there to dismiss it
			SDLMessageBox.SDL_ShowSimpleMessageBox(SDLMessageBox.SDL_MESSAGEBOX_ERROR, "RetroDragon", error, 0L);
		}
		// Not an exception: beta would catch it, find it has no window to show a crash screen in,
		// and leave the process running with nothing on screen.
		System.exit(1);
	}

	/** The current context's version as major * 10 + minor, asked of the driver directly. */
	private static int contextVersion() {
		long glGetString = SDLVideo.SDL_GL_GetProcAddress("glGetString");
		String version = glGetString == 0L ? null : MemoryUtil.memASCIISafe(JNI.invokeP(0x1F02, glGetString));
		if (version == null || version.length() < 3 || version.charAt(1) != '.') {
			return 0;
		}
		return (version.charAt(0) - '0') * 10 + (version.charAt(2) - '0');
	}

	/** On the window thread. Returns an error message, or null. */
	private static String open(int w, int h, String title, boolean metal, boolean[] legacy) {
		// Before SDL_Init: the video backend reads the app id when it comes up. It is the Wayland app id
		// and the X11 WM_CLASS, and what LinuxDesktop's desktop entry matches on.
		org.lwjgl.sdl.SDLHints.SDL_SetHint(org.lwjgl.sdl.SDLHints.SDL_HINT_APP_ID, LinuxDesktop.APP_ID);
		SDLInit.SDL_SetAppMetadata("Minecraft Beta 1.7.3", "b1.7.3", LinuxDesktop.APP_ID);
		if (!SDLInit.SDL_Init(SDLInit.SDL_INIT_VIDEO)) {
			return "SDL could not start: " + SDLError.SDL_GetError();
		}
		LinuxDesktop.install(title);
		if (MACOS) {
			MacOS.followSystemAppearance();
		}
		long flags = SDLVideo.SDL_WINDOW_RESIZABLE | SDLVideo.SDL_WINDOW_HIGH_PIXEL_DENSITY
			| (metal ? SDLVideo.SDL_WINDOW_METAL : SDLVideo.SDL_WINDOW_OPENGL)
			| (WindowsTheme.applies() ? SDLVideo.SDL_WINDOW_HIDDEN : 0L);   // themed before it is first composited
		if (metal) {
			window = SDLVideo.SDL_CreateWindow(title, w, h, flags);
			metalView = window == 0L ? 0L : SDLMetal.SDL_Metal_CreateView(window);
			if (metalView == 0L) {
				return "Could not create a Metal window: " + SDLError.SDL_GetError();
			}
		} else {
			// Core 3.3 first; the old compatibility profile only when asked for, or when that is all there is.
			for (int attempt = legacy[0] ? 1 : 0; attempt < 2 && glContext == 0L; attempt++) {
				legacy[0] = attempt == 1;
				if (legacy[0] && RetroDragon.glRewritten) {
					break;   // GL11 already points at the renderer; too late to hand the game a raw context
				}
				SDLVideo.SDL_GL_ResetAttributes();
				SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_DOUBLEBUFFER, 1);
				SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_DEPTH_SIZE, 24);
				SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_CONTEXT_MAJOR_VERSION, legacy[0] ? 2 : 3);
				SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_CONTEXT_MINOR_VERSION, legacy[0] ? 1 : 3);
				SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_CONTEXT_PROFILE_MASK, legacy[0]
					? SDLVideo.SDL_GL_CONTEXT_PROFILE_COMPATIBILITY : SDLVideo.SDL_GL_CONTEXT_PROFILE_CORE);
				SDLVideo.SDL_GL_SetAttribute(SDLVideo.SDL_GL_CONTEXT_FLAGS,
					legacy[0] ? 0 : SDLVideo.SDL_GL_CONTEXT_FORWARD_COMPATIBLE_FLAG);
				if (window != 0L) {
					SDLVideo.SDL_DestroyWindow(window);
				}
				window = SDLVideo.SDL_CreateWindow(title, w, h, flags);
				glContext = window == 0L ? 0L : SDLVideo.SDL_GL_CreateContext(window);
			}
			if (glContext == 0L) {
				return (legacy[0] ? "RetroDragon could not create an OpenGL context." : NEEDS_GL33)
					+ "\n\n" + SDLError.SDL_GetError();
			}
			SDLVideo.SDL_GL_MakeCurrent(window, 0L);   // the game thread takes it from here
		}
		if (WindowsTheme.applies()) {
			WindowsTheme.init(window);
			SDLVideo.SDL_ShowWindow(window);
		}
		refreshSize();
		return null;
	}

	public static void destroy() {
		if (window == 0L) {
			return;
		}
		MacOS.setGrabbed(false);
		if (Gpu.I != null) {
			Gpu.I.destroy();
			Gpu.I = null;
		}
		if (glContext != 0L) {
			SDLVideo.SDL_GL_DestroyContext(glContext);
			glContext = 0L;
		}
		MainThread.run(() -> {
			MainThread.clearIdleTask();
			if (metalView != 0L) {
				SDLMetal.SDL_Metal_DestroyView(metalView);
				metalView = 0L;
			}
			SDLVideo.SDL_DestroyWindow(window);
			window = 0L;
			SDLInit.SDL_Quit();
		});
	}

	// ================= size, title, modes =================

	private static void refreshSize() {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			IntBuffer pixelWidth = stack.mallocInt(1), pixelHeight = stack.mallocInt(1), pointWidth = stack.mallocInt(1);
			SDLVideo.SDL_GetWindowSizeInPixels(window, pixelWidth, pixelHeight);
			SDLVideo.SDL_GetWindowSize(window, pointWidth, null);
			if (pixelWidth.get(0) > 0 && pixelHeight.get(0) > 0) {
				resized |= pixelWidth.get(0) != width || pixelHeight.get(0) != height;
				width = pixelWidth.get(0);
				height = pixelHeight.get(0);
				if (pointWidth.get(0) > 0) {
					pixelsPerPoint = (float) width / pointWidth.get(0);
				}
			}
		}
	}

	/** Pixels per window point: 2 on a retina display with the high density drawable, else 1. */
	public static float pixelsPerPoint() {
		return pixelsPerPoint;
	}

	public static int width() {
		return width;
	}

	public static int height() {
		return height;
	}

	public static boolean consumeResized() {
		boolean was = resized;
		resized = false;
		return was;
	}

	public static void setTitle(String title) {
		if (window != 0L) {
			MainThread.run(() -> SDLVideo.SDL_SetWindowTitle(window, title));
		}
	}

	public static void setResizable(boolean resizable) {
		if (window != 0L) {
			MainThread.run(() -> SDLVideo.SDL_SetWindowResizable(window, resizable));
		}
	}

	/** In pixels, like every other size here. */
	public static void setSize(int w, int h) {
		if (window != 0L) {
			MainThread.run(() -> {
				SDLVideo.SDL_SetWindowSize(window, Math.round(w / pixelsPerPoint), Math.round(h / pixelsPerPoint));
				SDLVideo.SDL_SyncWindow(window);
				refreshSize();
			});
			applySize();
		}
	}

	/** Borderless, at the desktop's own mode. */
	public static void setFullscreen(boolean fullscreen) {
		if (window == 0L) {
			return;
		}
		MainThread.run(() -> {
			SDLVideo.SDL_SetWindowFullscreenMode(window, null);
			SDLVideo.SDL_SetWindowFullscreen(window, fullscreen);
		});   // not waited for: the new size arrives as a resize event when the transition is done
	}

	/** The desktop's size in pixels and its refresh rate. */
	public static int[] desktopMode() {
		return MainThread.get(() -> {
			var mode = SDLVideo.SDL_GetDesktopDisplayMode(SDLVideo.SDL_GetPrimaryDisplay());
			return mode == null ? new int[] { 1920, 1080, 60 } : new int[] {
				Math.round(mode.w() * mode.pixel_density()), Math.round(mode.h() * mode.pixel_density()),
				Math.round(mode.refresh_rate()) };
		});
	}

	/** Square ARGB images, any sizes; the window system picks. */
	public static void setIcon(ByteBuffer[] argb) {
		if (window == 0L || argb == null) {
			return;
		}
		MainThread.run(() -> {
			SDL_Surface first = null;
			for (ByteBuffer image : argb) {
				int side = image == null ? 0 : (int) Math.sqrt(image.remaining() / 4.0);
				SDL_Surface surface = side == 0 || side * side * 4 != image.remaining() ? null
					: SDLSurface.SDL_CreateSurface(side, side, SDLPixels.SDL_PIXELFORMAT_ARGB32);
				if (surface == null) {
					continue;
				}
				ByteBuffer pixels = surface.pixels();
				for (int row = 0; row < side; row++) {
					pixels.put(row * surface.pitch(), image, image.position() + row * side * 4, side * 4);
				}
				if (first == null) {
					first = surface;
				} else {
					SDLSurface.SDL_AddSurfaceAlternateImage(first, surface);
					SDLSurface.SDL_DestroySurface(surface);
				}
			}
			if (first != null) {
				SDLVideo.SDL_SetWindowIcon(window, first);
				SDLSurface.SDL_DestroySurface(first);
			}
		});
	}

	public static String clipboard() {
		String text = MainThread.get(SDLClipboard::SDL_GetClipboardText);
		return text == null ? "" : text;
	}

	public static void setClipboard(String text) {
		MainThread.run(() -> SDLClipboard.SDL_SetClipboardText(text == null ? "" : text));
	}

	// ================= frame =================

	/** True once a mod has called {@code Display.setVSyncEnabled}; from then on its choice stands. */
	private static volatile boolean vsyncChosen;

	/**
	 * A mod's explicit choice, through {@code Display.setVSyncEnabled}. It outranks the Performance
	 * option's default for the rest of the session: an FPS limit slider (RetroTweaks') sets vsync off
	 * once and paces with {@code Display.sync}, and re-imposing vsync every frame pinned it to the
	 * display's refresh rate whatever the slider said.
	 */
	public static void requestVsync(boolean on) {
		vsyncChosen = true;
		vsync(on);
	}

	/** The Performance option's default; ignored once a mod has chosen. */
	public static void defaultVsync(boolean on) {
		if (!vsyncChosen) {
			vsync(on);
		}
	}

	private static void vsync(boolean on) {
		if (on != vsync) {
			vsync = on;
			if (Gpu.I != null) {
				Gpu.I.vsync(on);
			} else if (window != 0L) {
				SDLVideo.SDL_GL_SetSwapInterval(on ? 1 : 0);
			}
		}
	}

	/** Legacy mode's buffer swap; with a backend, {@code Gl.present()} does this. */
	public static void swap() {
		if (window != 0L && glContext != 0L) {
			SDLVideo.SDL_GL_SwapWindow(window);
		}
	}

	private static void applySize() {
		if (Gpu.I != null) {
			Gpu.I.resize(width, height);
		}
	}

	/** Takes everything the window system has delivered since the last call. */
	public static void pump() {
		if (window == 0L) {
			return;
		}
		try (MemoryStack stack = MemoryStack.stackPush()) {
			SDL_Event.Buffer events = SDL_Event.malloc(1, stack);
			SDL_Event event = events.get(0);
			if (MainThread.available()) {
				// The first thread pumps; taking events off the queue is safe from here.
				while (SDLEvents.SDL_PeepEvents(events, SDLEvents.SDL_GETEVENT, SDLEvents.SDL_EVENT_FIRST,
						SDLEvents.SDL_EVENT_LAST) > 0) {
					handle(event);
				}
			} else {
				while (SDLEvents.SDL_PollEvent(event)) {
					handle(event);
				}
			}
		}
		applySize();
		// Re-assert rather than assume: a grab requested before the window existed has to be applied.
		// This only compares SDL's per-window flag, not what the OS is actually doing with the cursor.
		if (focused && SDLMouse.SDL_GetWindowRelativeMouseMode(window) != grabWanted) {
			MainThread.run(() -> SDLMouse.SDL_SetWindowRelativeMouseMode(window, grabWanted));
			deltaX = deltaY = 0;
		}
		// macOS: SDL can record relative mode as on while Cocoa never applied it; see MacOS.unstickRelativeMouse.
		if (MACOS && grabWanted && focused) {
			long now = System.nanoTime();
			if (now - lastGrabCheck > 250_000_000L) {
				lastGrabCheck = now;
				MainThread.run(() -> MacOS.unstickRelativeMouse(window));
			}
		}
	}

	private static long lastGrabCheck;

	private static void handle(SDL_Event event) {
		switch (event.type()) {
			case SDLEvents.SDL_EVENT_QUIT, SDLEvents.SDL_EVENT_WINDOW_CLOSE_REQUESTED -> closeRequested = true;
			case SDLEvents.SDL_EVENT_WINDOW_FOCUS_GAINED -> setFocused(true);
			case SDLEvents.SDL_EVENT_WINDOW_FOCUS_LOST -> setFocused(false);
			case SDLEvents.SDL_EVENT_WINDOW_RESIZED, SDLEvents.SDL_EVENT_WINDOW_PIXEL_SIZE_CHANGED,
				SDLEvents.SDL_EVENT_WINDOW_METAL_VIEW_RESIZED, SDLEvents.SDL_EVENT_WINDOW_DISPLAY_CHANGED,
				SDLEvents.SDL_EVENT_WINDOW_DISPLAY_SCALE_CHANGED -> refreshSize();
			case SDLEvents.SDL_EVENT_SYSTEM_THEME_CHANGED -> WindowsTheme.themeChanged();
			case SDLEvents.SDL_EVENT_WINDOW_ENTER_FULLSCREEN -> WindowsTheme.fullscreen(true);
			case SDLEvents.SDL_EVENT_WINDOW_LEAVE_FULLSCREEN -> WindowsTheme.fullscreen(false);
			case SDLEvents.SDL_EVENT_KEY_DOWN, SDLEvents.SDL_EVENT_KEY_UP -> {
				boolean down = event.type() == SDLEvents.SDL_EVENT_KEY_DOWN;
				int key = Keycodes.toLwjgl(event.key().scancode());
				if (key > 0 && key < keyDown.length) {
					keyDown[key] = down;
				}
				if (!event.key().repeat() || repeatEvents) {
					pushKey(key, down, down ? keyCharacter(event) : '\0');
				}
			}
			case SDLEvents.SDL_EVENT_TEXT_INPUT -> {
				String text = event.text().textString();
				for (int i = 0; text != null && i < text.length(); i++) {
					pushKey(0, true, text.charAt(i));
				}
			}
			case SDLEvents.SDL_EVENT_MOUSE_MOTION -> {
				cursorX = (int) event.motion().x();
				cursorY = (int) event.motion().y();
				deltaX += (int) event.motion().xrel();
				deltaY -= (int) event.motion().yrel();
				pushMouse(-1, false, cursorX, cursorY, 0);
			}
			case SDLEvents.SDL_EVENT_MOUSE_BUTTON_DOWN, SDLEvents.SDL_EVENT_MOUSE_BUTTON_UP -> {
				boolean down = event.type() == SDLEvents.SDL_EVENT_MOUSE_BUTTON_DOWN;
				int sdl = event.button().button(), button = sdl == 2 ? 2 : sdl == 3 ? 1 : sdl - 1;   // middle and right swap
				if (button >= 0 && button < buttonDown.length) {
					buttonDown[button] = down;
				}
				pushMouse(button, down, (int) event.button().x(), (int) event.button().y(), 0);
			}
			case SDLEvents.SDL_EVENT_MOUSE_WHEEL -> pushMouse(-1, false, cursorX, cursorY, (int) (event.wheel().y() * 120.0F));
			default -> {
			}
		}
	}

	/**
	 * The character LWJGL 2 would have attached to a key press, where SDL's text events cannot supply it.
	 *
	 * Enter, Tab and Backspace never produce SDL text, yet beta's screens test for them by character
	 * (create world submits on '\r'). And while the game holds the mouse SDL's text input is off, so no
	 * text arrives at all; the press then carries its layout-mapped character (Shift+7 is '/' on a German
	 * layout) for code that wants to know what the key types, such as '/' opening chat. With text input
	 * on, printable characters come only from SDL_EVENT_TEXT_INPUT, so nothing is ever typed twice.
	 */
	private static char keyCharacter(SDL_Event event) {
		switch (event.key().scancode()) {
			case org.lwjgl.sdl.SDLScancode.SDL_SCANCODE_RETURN, org.lwjgl.sdl.SDLScancode.SDL_SCANCODE_KP_ENTER -> {
				return '\r';
			}
			case org.lwjgl.sdl.SDLScancode.SDL_SCANCODE_TAB -> {
				return '\t';
			}
			case org.lwjgl.sdl.SDLScancode.SDL_SCANCODE_BACKSPACE -> {
				return '\b';
			}
			default -> {
			}
		}
		int code = event.key().key();
		boolean chord = (event.key().mod() & (org.lwjgl.sdl.SDLKeycode.SDL_KMOD_CTRL | org.lwjgl.sdl.SDLKeycode.SDL_KMOD_GUI)) != 0;
		return grabWanted && !chord && code >= 0x20 && code < 0x7F ? (char) code : '\0';
	}

	private static void setFocused(boolean now) {
		focused = now;
		if (SelfTest.ENABLED) {
			RetroDragon.LOGGER.info("self-test: window {} focus", now ? "gained" : "lost");
		}
		MacOS.setFocused(now);
		if (!now) {   // no key-up will arrive for anything held while focus was away
			java.util.Arrays.fill(keyDown, false);
			java.util.Arrays.fill(buttonDown, false);
		}
	}

	public static boolean closeRequested() {
		return closeRequested;
	}

	public static boolean focused() {
		return focused;
	}

	// ================= input =================

	private static void pushKey(int code, boolean down, char character) {
		int next = (keyTail + 1) % QUEUE;
		if (next != keyHead) {
			keyCode[keyTail] = code;
			keyState[keyTail] = down;
			keyChar[keyTail] = character;
			keyTail = next;
		}
	}

	private static void pushMouse(int button, boolean down, int x, int y, int wheel) {
		int next = (mouseTail + 1) % QUEUE;
		if (next != mouseHead) {
			mouseButton[mouseTail] = button;
			mouseState[mouseTail] = down;
			mouseX[mouseTail] = x;
			mouseY[mouseTail] = y;
			mouseWheel[mouseTail] = wheel;
			mouseTail = next;
		}
	}

	public static boolean nextKey() {
		if (keyHead == keyTail) {
			return false;
		}
		keyNow = keyHead;
		keyHead = (keyHead + 1) % QUEUE;
		return true;
	}

	public static int eventKey() {
		return keyCode[keyNow];
	}

	public static boolean eventKeyState() {
		return keyState[keyNow];
	}

	public static char eventCharacter() {
		return keyChar[keyNow];
	}

	public static boolean isKeyDown(int key) {
		return key >= 0 && key < keyDown.length && keyDown[key];
	}

	public static boolean nextMouse() {
		if (mouseHead == mouseTail) {
			return false;
		}
		mouseNow = mouseHead;
		mouseHead = (mouseHead + 1) % QUEUE;
		return true;
	}

	public static int eventButton() {
		return mouseButton[mouseNow];
	}

	public static boolean eventButtonState() {
		return mouseState[mouseNow];
	}

	public static int eventWheel() {
		return mouseWheel[mouseNow];
	}

	/** Window points, top-left origin, to LWJGL's pixels with a bottom-left origin. */
	private static int pixelX(int point) {
		return Math.round(point * pixelsPerPoint);
	}

	private static int pixelY(int point) {
		return height - 1 - Math.round(point * pixelsPerPoint);
	}

	public static int eventX() {
		return pixelX(mouseX[mouseNow]);
	}

	public static int eventY() {
		return pixelY(mouseY[mouseNow]);
	}

	public static int cursorX() {
		return pixelX(cursorX);
	}

	public static int cursorY() {
		return pixelY(cursorY);
	}

	public static boolean isButtonDown(int button) {
		return button >= 0 && button < buttonDown.length && buttonDown[button];
	}

	public static int takeDeltaX() {
		int value = deltaX;
		deltaX = 0;
		return value;
	}

	public static int takeDeltaY() {
		int value = deltaY;
		deltaY = 0;
		return value;
	}

	public static boolean isGrabbed() {
		return grabWanted;
	}

	public static void setGrabbed(boolean grab) {
		if (grab == grabWanted) {
			return;
		}
		grabWanted = grab;
		deltaX = deltaY = 0;
		if (window != 0L) {
			MainThread.run(() -> SDLMouse.SDL_SetWindowRelativeMouseMode(window, grab));
			setTextInput(!grab);   // while playing, keys are keys; text composition would only get in the way
		}
		MacOS.setGrabbed(grab);
	}

	private static void setTextInput(boolean on) {
		MainThread.run(() -> {
			if (on) {
				SDLKeyboard.SDL_StartTextInput(window);
				MacOS.romanTextInput(window);   // or a Japanese/Korean IME swallows every letter
			} else {
				SDLKeyboard.SDL_StopTextInput(window);
			}
		});
	}

	public static void setCursorPosition(int pixelX, int pixelY) {
		if (window == 0L) {
			return;
		}
		float x = pixelX / pixelsPerPoint, y = (height - 1 - pixelY) / pixelsPerPoint;
		MainThread.run(() -> SDLMouse.SDL_WarpMouseInWindow(window, x, y));
		cursorX = Math.round(x);
		cursorY = Math.round(y);
	}
}
