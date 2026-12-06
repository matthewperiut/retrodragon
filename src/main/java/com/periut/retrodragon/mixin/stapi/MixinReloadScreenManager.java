package com.periut.retrodragon.mixin.stapi;

import com.periut.retrodragon.window.StapiEarlyRenderLoopState;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.util.ScreenScaler;
import net.modificationstation.stationapi.api.client.resource.ReloadScreenManager;
import net.modificationstation.stationapi.api.resource.CompositeResourceReload;
import net.modificationstation.stationapi.api.resource.ResourceReload;
import net.modificationstation.stationapi.impl.client.resource.ReloadScreenApplicationExecutor;
import net.modificationstation.stationapi.impl.client.resource.ReloadScreenManagerImpl;
import net.modificationstation.stationapi.impl.client.resource.ReloadScreenTessellatorHolder;
import net.modificationstation.stationapi.mixin.resourceloader.client.MinecraftAccessor;
import net.modificationstation.stationapi.mixin.resourceloader.client.TessellatorAccessor;
import org.lwjgl.LWJGLException;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.lwjgl.opengl.GL11.*;

// priority 500: other mods (e.g. no_startup_screen) @Inject into openEarly();
// Mixin only allows injecting into a merged method when the injector's
// priority is HIGHER than the merging mixin's, so ours must sit below 1000.
@Mixin(value = ReloadScreenManager.class, remap = false, priority = 500)
public class MixinReloadScreenManager {

    @Shadow
    private static Optional<Thread> thread;

    @Shadow
    private static Optional<ResourceReload> currentReload;

    @Shadow
    private static Executor applicationExecutor;

    /**
     * @author RetroDragon
     * @reason StationAPI drives its loading screen from a second GL context; here it runs on the one render loop instead
     */
    @Overwrite
    public static void openEarly() throws LWJGLException {
        ReloadScreenManagerImpl.isMinecraftDone = false;
        applicationExecutor = ReloadScreenApplicationExecutor.INSTANCE;
        // no_startup_screen injects AFTER this field write and cancels --
        // keep it as a plain static assignment, matching vanilla stapi.
        currentReload = Optional.of(new CompositeResourceReload());
        //noinspection deprecation
        final Minecraft minecraft = (Minecraft) FabricLoader.getInstance().getGameInstance();

        retrodragon_onStartupWithEarlyRenderLoop(minecraft);
    }

    /**
     * Sets up state for single-threaded early render loop.
     * Returns immediately - actual render loop runs from the Minecraft mixin.
     */
    @Unique
    private static void retrodragon_onStartupWithEarlyRenderLoop(final Minecraft minecraft) {
        StapiEarlyRenderLoopState.setUsingEarlyRenderLoop(true);
        StapiEarlyRenderLoopState.setEarlyRenderLoopDone(new AtomicBoolean(false));

        // Create the ReloadScreen using reflection to access the package-private class
        try {
            Class<?> reloadScreenClass = Class.forName("net.modificationstation.stationapi.api.client.resource.ReloadScreen");
            Object tessellator = TessellatorAccessor.stationapi_create(48);
            ReloadScreenTessellatorHolder.reloadScreenTessellator = (net.minecraft.client.render.Tessellator) tessellator;

            // Create done callback that sets our flag
            Runnable doneCallback = () -> StapiEarlyRenderLoopState.getEarlyRenderLoopDone().set(true);

            // Constructor: ReloadScreen(Screen parent, Runnable done, Tessellator tessellator)
            var constructor = reloadScreenClass.getDeclaredConstructor(
                    net.minecraft.client.gui.screen.Screen.class,
                    Runnable.class,
                    net.minecraft.client.render.Tessellator.class
            );
            constructor.setAccessible(true);
            Object screen = constructor.newInstance(
                    minecraft.currentScreen,
                    doneCallback,
                    tessellator
            );
            StapiEarlyRenderLoopState.setEarlyRenderLoopScreen((net.minecraft.client.gui.screen.Screen) screen);

            var screenScaler = new ScreenScaler(minecraft.options, minecraft.displayWidth, minecraft.displayHeight);
            ((net.minecraft.client.gui.screen.Screen) screen).init(minecraft, screenScaler.getScaledWidth(), screenScaler.getScaledHeight());

            // Call setTextRenderer via reflection
            var setTextRenderer = reloadScreenClass.getDeclaredMethod("setTextRenderer", TextRenderer.class);
            setTextRenderer.setAccessible(true);
            setTextRenderer.invoke(screen,
                    new TextRenderer(minecraft.options, "/font/default.png", minecraft.textureManager));

        } catch (Exception e) {
            throw new RuntimeException("Failed to create ReloadScreen for EarlyRenderLoop", e);
        }
    }
}
