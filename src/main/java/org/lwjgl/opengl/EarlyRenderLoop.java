package org.lwjgl.opengl;

import java.util.function.BooleanSupplier;

import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;

/**
 * A render loop for before the game has one: StationAPI's loading screen is drawn through this
 * while resources load (see mixin/stapi). Events are pumped and discarded so the window stays
 * responsive.
 */
public final class EarlyRenderLoop {
    private EarlyRenderLoop() {
    }

    public static void runLoop(BooleanSupplier shouldContinue, Runnable render, int targetFps) {
        if (!Display.isCreated()) {
            throw new IllegalStateException("Display not created yet");
        }
        while (shouldContinue.getAsBoolean() && !Display.isCloseRequested()) {
            Display.processMessages();
            while (Mouse.next()) {
            }
            while (Keyboard.next()) {
            }
            render.run();
            Display.swapBuffers();
            Display.sync(targetFps);
        }
    }

    public static void runLoop(BooleanSupplier shouldContinue, Runnable render) {
        runLoop(shouldContinue, render, 60);
    }
}
