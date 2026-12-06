package org.lwjgl.input;

import com.periut.retrodragon.window.Window;

/** LWJGL 2's mouse: pixel coordinates with the origin at the bottom left. */
public class Mouse {
    private static int dWheel;

    private Mouse() {
    }

    public static void create() {
    }

    public static boolean isCreated() {
        return Window.isCreated();
    }

    public static void destroy() {
    }

    public static void poll() {
    }

    public static boolean next() {
        if (!Window.nextMouse()) {
            return false;
        }
        dWheel += Window.eventWheel();
        return true;
    }

    public static int getEventButton() {
        return Window.eventButton();
    }

    public static boolean getEventButtonState() {
        return Window.eventButtonState();
    }

    public static int getEventX() {
        return Window.eventX();
    }

    public static int getEventY() {
        return Window.eventY();
    }

    public static int getEventDX() {
        return 0;
    }

    public static int getEventDY() {
        return 0;
    }

    public static int getEventDWheel() {
        return Window.eventWheel();
    }

    public static long getEventNanoseconds() {
        return System.nanoTime();
    }

    public static int getX() {
        return Window.cursorX();
    }

    public static int getY() {
        return Window.cursorY();
    }

    public static int getDX() {
        return Window.takeDeltaX();
    }

    public static int getDY() {
        return Window.takeDeltaY();
    }

    public static int getDWheel() {
        int value = dWheel;
        dWheel = 0;
        return value;
    }

    public static boolean isButtonDown(int button) {
        return Window.isButtonDown(button);
    }

    public static String getButtonName(int button) {
        return button >= 0 && button < 16 ? "BUTTON" + button : null;
    }

    public static int getButtonIndex(String name) {
        try {
            return name.startsWith("BUTTON") ? Integer.parseInt(name.substring(6)) : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    public static int getButtonCount() {
        return 16;
    }

    public static boolean hasWheel() {
        return true;
    }

    public static boolean isGrabbed() {
        return Window.isGrabbed();
    }

    public static void setGrabbed(boolean grab) {
        Window.setGrabbed(grab);
    }

    public static void setCursorPosition(int x, int y) {
        Window.setCursorPosition(x, y);
    }

    public static boolean isInsideWindow() {
        return true;
    }

    public static void setClipMouseCoordinatesToWindow(boolean clip) {
    }

    public static Cursor setNativeCursor(Cursor cursor) {
        return null;
    }
}
