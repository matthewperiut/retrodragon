package com.periut.retrodragon.window;

import net.minecraft.client.CrashReportPanel;
import net.minecraft.client.Minecraft;
import net.minecraft.client.util.ScreenScaler;
import net.minecraft.util.crash.CrashReport;
import org.lwjgl.LWJGLException;
import org.lwjgl.opengl.Display;
import org.lwjgl.opengl.DisplayMode;

import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;

public class BrnoMinecraft extends Minecraft {

    /**
     * Built on demand in {@link #handleCrash}, never in the constructor.
     *
     * Constructing a Frame initializes AWT, and on macOS a non-headless AWT insists on owning the
     * main-thread run loop -- the same thread SDL3 needs for its Cocoa video backend. Keeping this
     * lazy means a normal session never touches AWT at all, so the two only ever contend in the
     * crash path, where the game is already over.
     */
    private Frame frame;

    public BrnoMinecraft(int width, int height, boolean fullscreen) {
        super(null, null, null, width, height, fullscreen);
    }

    @Override
    public void handleCrash(CrashReport throwable) { // displayUnexpectedThrowable(UnexpectedThrowable)
        // AWT is forced headless on the macOS SDL3 path (MacBootstrap), because a non-headless AWT
        // wants the main run loop SDL3 is holding. Constructing a Frame there throws
        // HeadlessException -- from inside the crash handler, which means the HeadlessException is
        // what gets reported and the crash that caused it is the one nobody sees. Print instead.
        if (GraphicsEnvironment.isHeadless()) {
            printCrash(throwable);
            Display.destroy();
            return;
        }
        if (this.frame == null) {
            this.frame = new Frame("Minecraft");
        }
        this.frame.removeAll();
        this.frame.add(new CrashReportPanel(throwable), "Center");
        this.frame.validate();
        this.frame.setSize(this.displayWidth, this.displayHeight);
        this.frame.setLocationRelativeTo(null);
        this.frame.setAutoRequestFocus(true);
        this.frame.addWindowListener(new WindowAdapter() {
                                         public void windowClosing(WindowEvent we) {
                                             frame.dispose();
                                             System.exit(1);
                                         }
                                     }
        );
        this.frame.setVisible(true);
        Display.destroy();
    }

    /**
     * The AWT crash window's content, as text, for the runs that cannot open one.
     *
     * <p>stderr rather than the logger: this is the last thing the process does, and it has to work
     * when the failure is in whatever the logger depends on.
     */
    private static void printCrash(CrashReport report) {
        System.err.println("---- Minecraft has crashed ----");
        if (report.description != null) {
            System.err.println(report.description);
        }
        if (report.exception != null) {
            report.exception.printStackTrace();
        }
        System.err.println("---- end of crash report ----");
    }

    @Override
    public void init() throws LWJGLException {
        super.init();
    }

    @Override
    public void tick() {
        if (Display.getWidth() != this.displayWidth || Display.getHeight() != this.displayHeight) {
            this.resize(Display.getWidth(), Display.getHeight());
        }

        super.tick();
    }

    @Override
    public void toggleFullscreen() {
        this.fullscreen = !this.fullscreen;
        Display.setFullscreen(this.fullscreen);
        this.resize(Display.getWidth(), Display.getHeight());
    }

    private void resize(int width, int height) {
        if (width <= 0) {
            width = 1;
        }

        if (height <= 0) {
            height = 1;
        }

        this.displayWidth = width;
        this.displayHeight = height;
        if (this.currentScreen != null) {
            ScreenScaler scaler = new ScreenScaler(this.options, width, height);
            int scaledWidth = scaler.getScaledWidth();
            int scaledHeight = scaler.getScaledHeight();
            this.currentScreen.init(this, scaledWidth, scaledHeight);
        }
    }
}
