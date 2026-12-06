package org.lwjgl.input;

import java.util.HashMap;
import java.util.Map;

import com.periut.retrodragon.window.Window;

/** LWJGL 2's keyboard, read from the SDL3 window's event queue. Key codes are LWJGL 2's. */
public class Keyboard {
    public static final int KEYBOARD_SIZE = 512;

    private Keyboard() {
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

    public static boolean isKeyDown(int key) {
        return Window.isKeyDown(key);
    }

    public static boolean next() {
        return Window.nextKey();
    }

    public static int getEventKey() {
        return Window.eventKey();
    }

    public static boolean getEventKeyState() {
        return Window.eventKeyState();
    }

    public static char getEventCharacter() {
        return Window.eventCharacter();
    }

    public static long getEventNanoseconds() {
        return System.nanoTime();
    }

    public static boolean isRepeatEvent() {
        return false;
    }

    public static void enableRepeatEvents(boolean enable) {
        Window.repeatEvents = enable;
    }

    public static boolean areRepeatEventsEnabled() {
        return Window.repeatEvents;
    }

    public static int getNumKeyboardEvents() {
        return 0;
    }

    public static synchronized String getKeyName(int key) {
        return key >= 0 && key < KEYBOARD_SIZE ? keyNames[key] : null;
    }

    public static synchronized int getKeyIndex(String keyName) {
        return keyMap.getOrDefault(keyName, KEY_NONE);
    }

    public static int getKeyCount() {
        return keyMap.size();
    }

    private static int register(String name, int lwjglCode) {
        keyNames[lwjglCode] = name;
        keyMap.put(name, lwjglCode);
        return lwjglCode;
    }

    private static final String[] keyNames = new String[KEYBOARD_SIZE];
    private static final Map<String, Integer> keyMap = new HashMap<>(253);

    public static final int CHAR_NONE = '\0';
    public static final int KEY_NONE = register("NONE", 0x00);
    public static final int KEY_SPACE = register("SPACE", 57);
    public static final int KEY_APOSTROPHE = register("APOSTROPHE", 40);
    public static final int KEY_COMMA = register("COMMA", 51);
    public static final int KEY_MINUS = register("MINUS", 12);
    public static final int KEY_PERIOD = register("PERIOD", 52);
    public static final int KEY_SLASH = register("SLASH", 53);
    public static final int KEY_0 = register("0", 11);
    public static final int KEY_1 = register("1", 2);
    public static final int KEY_2 = register("2", 3);
    public static final int KEY_3 = register("3", 4);
    public static final int KEY_4 = register("4", 5);
    public static final int KEY_5 = register("5", 6);
    public static final int KEY_6 = register("6", 7);
    public static final int KEY_7 = register("7", 8);
    public static final int KEY_8 = register("8", 9);
    public static final int KEY_9 = register("9", 10);
    public static final int KEY_SEMICOLON = register("SEMICOLON", 39);
    public static final int KEY_EQUALS = register("EQUALS", 13);
    public static final int KEY_A = register("A", 30);
    public static final int KEY_B = register("B", 48);
    public static final int KEY_C = register("C", 46);
    public static final int KEY_D = register("D", 32);
    public static final int KEY_E = register("E", 18);
    public static final int KEY_F = register("F", 33);
    public static final int KEY_G = register("G", 34);
    public static final int KEY_H = register("H", 35);
    public static final int KEY_I = register("I", 23);
    public static final int KEY_J = register("J", 36);
    public static final int KEY_K = register("K", 37);
    public static final int KEY_L = register("L", 38);
    public static final int KEY_M = register("M", 50);
    public static final int KEY_N = register("N", 49);
    public static final int KEY_O = register("O", 24);
    public static final int KEY_P = register("P", 25);
    public static final int KEY_Q = register("Q", 16);
    public static final int KEY_R = register("R", 19);
    public static final int KEY_S = register("S", 31);
    public static final int KEY_T = register("T", 20);
    public static final int KEY_U = register("U", 22);
    public static final int KEY_V = register("V", 47);
    public static final int KEY_W = register("W", 17);
    public static final int KEY_X = register("X", 45);
    public static final int KEY_Y = register("Y", 21);
    public static final int KEY_Z = register("Z", 44);
    public static final int KEY_LBRACKET = register("LBRACKET", 26);
    public static final int KEY_BACKSLASH = register("BACKSLASH", 43);
    public static final int KEY_RBRACKET = register("RBRACKET", 27);
    public static final int KEY_GRAVE = register("GRAVE", 41);
    public static final int KEY_WORLD_1 = register("WORLD_1", 161);
    public static final int KEY_WORLD_2 = register("WORLD_2", 162);
    public static final int KEY_ESCAPE = register("ESCAPE", 1);
    public static final int KEY_RETURN = register("RETURN", 28);
    public static final int KEY_TAB = register("TAB", 15);
    public static final int KEY_BACK = register("BACK", 14);
    public static final int KEY_INSERT = register("INSERT", 210);
    public static final int KEY_DELETE = register("DELETE", 211);
    public static final int KEY_RIGHT = register("RIGHT", 205);
    public static final int KEY_LEFT = register("LEFT", 203);
    public static final int KEY_DOWN = register("DOWN", 208);
    public static final int KEY_UP = register("UP", 200);
    public static final int KEY_PRIOR = register("PRIOR", 201);
    public static final int KEY_NEXT = register("NEXT", 209);
    public static final int KEY_HOME = register("HOME", 199);
    public static final int KEY_END = register("END", 207);
    public static final int KEY_CAPITAL = register("CAPITAL", 58);
    public static final int KEY_SCROLL = register("SCROLL", 70);
    public static final int KEY_NUMLOCK = register("NUMLOCK", 69);
    public static final int KEY_PRINT_SCREEN = register("PRINT_SCREEN", 28);
    public static final int KEY_PAUSE = register("PAUSE", 197);
    public static final int KEY_F1 = register("F1", 59);
    public static final int KEY_F2 = register("F2", 60);
    public static final int KEY_F3 = register("F3", 61);
    public static final int KEY_F4 = register("F4", 62);
    public static final int KEY_F5 = register("F5", 63);
    public static final int KEY_F6 = register("F6", 64);
    public static final int KEY_F7 = register("F7", 65);
    public static final int KEY_F8 = register("F8", 66);
    public static final int KEY_F9 = register("F9", 67);
    public static final int KEY_F10 = register("F10", 68);
    public static final int KEY_F11 = register("F11", 87);
    public static final int KEY_F12 = register("F12", 88);
    public static final int KEY_F13 = register("F13", 100);
    public static final int KEY_F14 = register("F14", 101);
    public static final int KEY_F15 = register("F15", 102);
    public static final int KEY_F16 = register("F16", 103);
    public static final int KEY_F17 = register("F17", 104);
    public static final int KEY_F18 = register("F18", 105);
    public static final int KEY_F19 = register("F19", 113);
    public static final int KEY_F20 = register("F20", 309);
    public static final int KEY_F21 = register("F21", 310);
    public static final int KEY_F22 = register("F22", 311);
    public static final int KEY_F23 = register("F23", 312);
    public static final int KEY_F24 = register("F24", 313);
    public static final int KEY_F25 = register("F25", 314);
    public static final int KEY_NUMPAD0 = register("NUMPAD0", 82);
    public static final int KEY_NUMPAD1 = register("NUMPAD1", 79);
    public static final int KEY_NUMPAD2 = register("NUMPAD2", 80);
    public static final int KEY_NUMPAD3 = register("NUMPAD3", 81);
    public static final int KEY_NUMPAD4 = register("NUMPAD4", 75);
    public static final int KEY_NUMPAD5 = register("NUMPAD5", 76);
    public static final int KEY_NUMPAD6 = register("NUMPAD6", 77);
    public static final int KEY_NUMPAD7 = register("NUMPAD7", 71);
    public static final int KEY_NUMPAD8 = register("NUMPAD8", 72);
    public static final int KEY_NUMPAD9 = register("NUMPAD9", 73);
    public static final int KEY_DECIMAL = register("DECIMAL", 83);
    public static final int KEY_DIVIDE = register("DIVIDE", 181);
    public static final int KEY_MULTIPLY = register("MULTIPLY", 55);
    public static final int KEY_SUBTRACT = register("SUBTRACT", 74);
    public static final int KEY_ADD = register("ADD", 78);
    public static final int KEY_NUMPADENTER = register("NUMPADENTER", 156);
    public static final int KEY_NUMPADEQUALS = register("NUMPADEQUALS", 141);
    public static final int KEY_LSHIFT = register("LSHIFT", 42);
    public static final int KEY_LCONTROL = register("LCONTROL", 29);
    public static final int KEY_LMENU = register("LMENU", 56);
    public static final int KEY_LMETA = register("LMETA", 219);
    public static final int KEY_RSHIFT = register("RSHIFT", 54);
    public static final int KEY_RCONTROL = register("RCONTROL", 157);
    public static final int KEY_RMENU = register("RMENU", 184);
    public static final int KEY_RMETA = register("RMETA", 220);
    public static final int KEY_MENU = register("MENU", 348);

    // LWJGL 2 constants the hand-written shim omitted, found by tools/lwjgl2audit. Keybind screens
    // and non-US layouts reference these by name, and a missing one is a link error in the mod that
    // uses it, not a graceful degradation. Values are taken from the real lwjgl-2.9.3 jar.
    //
    // LWIN/RWIN are LWJGL 2 aliases for LMETA/RMETA (same scancodes), so they are plain constants:
    // registering them again would overwrite the existing entries in the code -> name table and
    // change what getKeyName reports.
    public static final int KEY_LWIN = KEY_LMETA;
    public static final int KEY_RWIN = KEY_RMETA;
    public static final int KEY_KANA = register("KANA", 112);
    public static final int KEY_CONVERT = register("CONVERT", 121);
    public static final int KEY_NOCONVERT = register("NOCONVERT", 123);
    public static final int KEY_YEN = register("YEN", 125);
    public static final int KEY_CIRCUMFLEX = register("CIRCUMFLEX", 144);
    public static final int KEY_AT = register("AT", 145);
    public static final int KEY_COLON = register("COLON", 146);
    public static final int KEY_UNDERLINE = register("UNDERLINE", 147);
    public static final int KEY_KANJI = register("KANJI", 148);
    public static final int KEY_STOP = register("STOP", 149);
    public static final int KEY_AX = register("AX", 150);
    public static final int KEY_UNLABELED = register("UNLABELED", 151);
    public static final int KEY_SECTION = register("SECTION", 167);
    public static final int KEY_NUMPADCOMMA = register("NUMPADCOMMA", 179);
    public static final int KEY_SYSRQ = register("SYSRQ", 183);
    public static final int KEY_FUNCTION = register("FUNCTION", 196);
    public static final int KEY_CLEAR = register("CLEAR", 218);
    public static final int KEY_APPS = register("APPS", 221);
    public static final int KEY_POWER = register("POWER", 222);
    public static final int KEY_SLEEP = register("SLEEP", 223);

}
