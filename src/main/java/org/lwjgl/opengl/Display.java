package org.lwjgl.opengl;

import java.nio.ByteBuffer;

import com.periut.retrodragon.gl.Gl;
import com.periut.retrodragon.gpu.Gpu;
import com.periut.retrodragon.terrain.Terrain;
import com.periut.retrodragon.window.Window;

import org.lwjgl.LWJGLException;

/** LWJGL 2's Display, as a face on {@link Window}. */
public final class Display {
	private static String title = "Minecraft";
	private static DisplayMode displayMode = new DisplayMode(854, 480);
	private static long nextSync;

	private Display() {
	}

	public static void create() throws LWJGLException {
		if (!Window.isCreated()) {
			Window.create(displayMode.getWidth(), displayMode.getHeight(), title);
		}
	}

	public static void create(PixelFormat format) throws LWJGLException {
		create();
	}

	public static void destroy() {
		Window.destroy();
	}

	public static boolean isCreated() {
		return Window.isCreated();
	}

	/** Presents the frame the game has just drawn, then reads input and window changes. */
	public static void update() {
		swapBuffers();
		Window.pump();
	}

	public static void swapBuffers() {
		if (Gpu.I != null) {
			Gl.present();
			Terrain.endFrame();
		} else {
			Window.swap();
		}
	}

	public static void processMessages() {
		Window.pump();
	}

	/** Sleeps so that successive calls come no more often than {@code fps} times a second. */
	public static void sync(int fps) {
		if (fps <= 0) {
			return;
		}
		long now = System.nanoTime();
		nextSync = Math.max(nextSync + 1_000_000_000L / fps, now - 1_000_000_000L / fps);
		if (nextSync > now) {
			java.util.concurrent.locks.LockSupport.parkNanos(nextSync - now);
		}
	}

	public static void setVSyncEnabled(boolean enabled) {
		Window.requestVsync(enabled);
	}

	public static int getWidth() {
		return Window.width();
	}

	public static int getHeight() {
		return Window.height();
	}

	public static int getX() {
		return 0;
	}

	public static int getY() {
		return 0;
	}

	public static boolean wasResized() {
		return Window.consumeResized();
	}

	public static boolean isCloseRequested() {
		return Window.closeRequested();
	}

	public static boolean isActive() {
		return Window.focused();
	}

	public static boolean isVisible() {
		return true;
	}

	public static String getTitle() {
		return title;
	}

	public static void setTitle(String newTitle) {
		title = newTitle;
		Window.setTitle(newTitle);
	}

	public static void setResizable(boolean resizable) {
		Window.setResizable(resizable);
	}

	public static boolean isResizable() {
		return true;
	}

	public static void setParent(java.awt.Canvas parent) {
	}

	public static void setFullscreen(boolean fullscreen) {
		Window.setFullscreen(fullscreen);
	}

	public static boolean isFullscreen() {
		return false;
	}

	public static DisplayMode getDisplayMode() {
		return Window.isCreated() ? new DisplayMode(Window.width(), Window.height()) : displayMode;
	}

	public static void setDisplayMode(DisplayMode mode) {
		displayMode = mode;
		Window.setSize(mode.getWidth(), mode.getHeight());
	}

	public static DisplayMode getDesktopDisplayMode() {
		int[] mode = Window.desktopMode();
		return new DisplayMode(mode[0], mode[1], 32, mode[2]);
	}

	public static DisplayMode[] getAvailableDisplayModes() {
		return new DisplayMode[] { getDesktopDisplayMode() };
	}

	public static int setIcon(ByteBuffer[] icons) {
		Window.setIcon(icons);
		return 1;
	}

	public static String getClipboard() {
		return Window.clipboard();
	}

	public static void setClipboard(String text) {
		Window.setClipboard(text);
	}

	public static String getAdapter() {
		return Gpu.I != null ? Gpu.I.name() : "OpenGL";
	}

	public static String getVersion() {
		return "RetroDragon";
	}
}
