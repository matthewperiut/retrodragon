package com.periut.retrodragon;

import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.ByteBuffer;

import javax.imageio.ImageIO;

import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.client.SingleplayerInteractionManager;
import net.minecraft.client.gui.screen.ConnectScreen;
import net.minecraft.client.gui.screen.ingame.InventoryScreen;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.util.math.MathHelper;
import org.lwjgl.BufferUtils;
import org.lwjgl.input.Mouse;
import org.lwjgl.opengl.Display;
import org.lwjgl.opengl.GL11;
import org.lwjgl.sdl.SDLEvents;
import org.lwjgl.sdl.SDLScancode;
import org.lwjgl.sdl.SDL_Event;
import org.lwjgl.system.MemoryStack;

/**
 * {@code -Dretrodragon.test=true} (or {@code RETRODRAGON_TEST=true}): an unattended run. Opens a fixed-seed world from the title
 * screen, looks around, goes from day to night, builds a few blocks, opens the inventory and
 * toggles fullscreen, saving screenshots to {@code retrodragon-test/} and logging the frame rate
 * once a second; then it quits. This is how a backend is checked on a machine with nobody at it.
 * It does nothing unless the property is set; {@code retrodragon.test.seconds} stretches the time
 * spent looking around.
 */
public final class SelfTest {
	public static final boolean ENABLED = "true".equals(RetroDragon.setting("test"));
	private static final double WORLD = Double.parseDouble(
		RetroDragon.setting("test.seconds") == null ? "12" : RetroDragon.setting("test.seconds"));
	/** {@code retrodragon.test.server=host:port}: run the test on that server rather than in a new world. */
	private static final String SERVER = RetroDragon.setting("test.server");
	private static final boolean FLY = "true".equals(RetroDragon.setting("test.fly"));
	/**
	 * {@code retrodragon.test.water=true}: the "day" screenshot looks across a 128 x 128 sheet of
	 * still water at a shallow angle, the view where texture filtering (RGSS, mipmaps) shows its faults.
	 */
	private static final boolean WATER = "true".equals(RetroDragon.setting("test.water"));
	private static int waterX, waterZ;
	private static long started, lastReport;
	private static int frames, step, framesInStep;

	private SelfTest() {
	}

	/** Once per frame, after the game has drawn it and before it is presented. */
	public static void frame(Minecraft client) {
		long now = System.nanoTime();
		if (started == 0L) {
			started = lastReport = now;
		}
		lastFrame = now;
		frames++;
		if (now - lastReport >= 1_000_000_000L) {
			RetroDragon.LOGGER.info("self-test: {} fps{}", frames, client.world == null ? "" : ", " + client.debugText);
			frames = 0;
			lastReport = now;
		}
		double seconds = (now - started) / 1.0e9;
		if (FLY && client.player != null && step == 2) {
			fly(client, seconds, now);
		}
		if (WATER && client.player != null && step == 2) {
			water(client);
		} else if (client.player != null && step == 2) {
			client.player.yaw = (float) Math.floor(seconds) * 20.0F;   // a turn a second, so every direction gets drawn
			client.player.pitch = 10.0F;
		}
		switch (step) {
			case 0 -> at(seconds, 3.0, () -> capture(client, "title"));
			case 1 -> at(seconds, 3.5, () -> {
				if (SERVER != null) {   // join a server instead; the rest of the run then happens there
					String[] address = SERVER.split(":");
					client.setScreen(new ConnectScreen(client, address[0], Integer.parseInt(address[1])));
					return;
				}
				client.interactionManager = new SingleplayerInteractionManager(client);
				// StationAPI rewrites a save into a format vanilla cannot read back, so it gets its own.
				String world = net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("stationapi")
					? "RetroDragonTestStation" : "RetroDragonTest";
				if (FLY) {   // always over fresh terrain, so every run pays for the same generation
					world = "RetroDragonFlight" + System.currentTimeMillis();
				}
				client.startGame(world, world, 4242L);
				client.setScreen(null);
			});
			case 2 -> at(seconds, 4.0 + WORLD, () -> {
				reportFlight();
				capture(client, "day");
			});
			case 3 -> at(seconds, 4.5 + WORLD, () -> client.world.setTime(18000L));
			case 4 -> at(seconds, 8.0 + WORLD, () -> capture(client, "night"));
			case 5 -> at(seconds, 8.5 + WORLD, () -> {
				client.world.setTime(6000L);
				client.player.yaw = 0.0F;
				client.player.pitch = 20.0F;
			});
			case 6 -> at(seconds, 9.0 + WORLD, () -> {
				// Input, as the window system would deliver it: a mouse move while grabbed, then E.
				expect("mouse is grabbed in game", Mouse.isGrabbed());
				yawBefore = client.player.yaw;
				push(event -> event.motion().type(SDLEvents.SDL_EVENT_MOUSE_MOTION).xrel(120.0F).yrel(0.0F));
			});
			case 7 -> when(seconds, 9.3 + WORLD, "mouse motion turns the player", () -> client.player.yaw != yawBefore, () -> {
				client.player.yaw = 0.0F;
				push(event -> event.key().type(SDLEvents.SDL_EVENT_KEY_DOWN).scancode(SDLScancode.SDL_SCANCODE_E).down(true));
				push(event -> event.key().type(SDLEvents.SDL_EVENT_KEY_UP).scancode(SDLScancode.SDL_SCANCODE_E).down(false));
			});
			case 8 -> when(seconds, 9.6 + WORLD, "E opens the inventory and releases the mouse",
					() -> client.currentScreen instanceof InventoryScreen && !Mouse.isGrabbed(), () -> {
				push(event -> event.key().type(SDLEvents.SDL_EVENT_KEY_DOWN).scancode(SDLScancode.SDL_SCANCODE_ESCAPE).down(true));
				push(event -> event.key().type(SDLEvents.SDL_EVENT_KEY_UP).scancode(SDLScancode.SDL_SCANCODE_ESCAPE).down(false));
			});
			case 9 -> when(seconds, 9.9 + WORLD, "Escape closes it and grabs the mouse again",
					() -> client.currentScreen == null && Mouse.isGrabbed(), () -> {
				client.player.yaw = 0.0F;
				client.player.pitch = 20.0F;
			});
			case 10 -> at(seconds, 10.0 + WORLD, () -> build(client));
			// The very next frame: blocks placed beside the player must already be on screen.
			case 11 -> {
				step++;
				capture(client, "blocks");
			}
			case 12 -> at(seconds, 11.0 + WORLD, () -> client.setScreen(new InventoryScreen(client.player)));
			case 13 -> at(seconds, 12.0 + WORLD, () -> capture(client, "inventory"));
			case 14 -> at(seconds, 12.5 + WORLD, () -> {
				client.setScreen(null);
				// glCopyTexSubImage2D, as panorama mods use it: the frame so far, drawn back small.
				int texture = GL11.glGenTextures();
				GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture);
				GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, 256, 256, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, (ByteBuffer) null);
				GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
				GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
				GL11.glCopyTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, 100, 100, 256, 256);
				GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
				GL11.glBegin(GL11.GL_QUADS);
				float[] corners = { 0, 0, 0, 1, 0, 64, 0, 0, 64, 64, 1, 0, 64, 0, 1, 1 };
				for (int i = 0; i < 16; i += 4) {
					GL11.glTexCoord2f(corners[i + 2], corners[i + 3]);
					GL11.glVertex2f(corners[i], corners[i + 1]);
				}
				GL11.glEnd();
				GL11.glDeleteTextures(texture);
				capture(client, "copytex");
				Display.setDisplayMode(new org.lwjgl.opengl.DisplayMode(1280, 720));
			});
			case 15 -> at(seconds, 14.0 + WORLD, () -> {
				RetroDragon.LOGGER.info("self-test: resized to {}x{}", Display.getWidth(), Display.getHeight());
				capture(client, "resized");
				client.toggleFullscreen();
			});
			case 16 -> at(seconds, 15.5 + WORLD, () -> {
				RetroDragon.LOGGER.info("self-test: fullscreen is {}x{}", Display.getWidth(), Display.getHeight());
				capture(client, "fullscreen");
				client.toggleFullscreen();
			});
			case 17 -> at(seconds, 17.0 + WORLD, () -> {
				RetroDragon.LOGGER.info("self-test: windowed again at {}x{}", Display.getWidth(), Display.getHeight());
				if (SERVER != null) {
					expect("still connected to the server", client.world != null && client.world.isRemote);
				}
				client.scheduleStop();
			});
			default -> {
			}
		}
	}

	private static float yawBefore;
	private static long previousFrame;
	private static double flightStart;
	private static final java.util.ArrayList<Float> frameTimes = new java.util.ArrayList<>();

	/**
	 * {@code retrodragon.test.fly=true}: instead of standing still, cross the world at 20 blocks a
	 * second, well above the ground, so that new terrain is generated, lit and meshed the whole
	 * time. Frame times are collected and summarised: this is the measurement behind "does it
	 * stutter while the world loads".
	 */
	private static void fly(Minecraft client, double seconds, long now) {
		if (flightStart == 0.0) {
			flightStart = seconds;
		}
		double flown = seconds - flightStart;
		client.player.setPosition(client.world.getSpawnPos().x + flown * 20.0, 100.0, client.world.getSpawnPos().z);
		client.player.velocityX = client.player.velocityY = client.player.velocityZ = 0.0;
		if (flown > 3.0 && previousFrame != 0L) {
			frameTimes.add((now - previousFrame) / 1.0e6F);
		}
		previousFrame = now;
	}

	private static void reportFlight() {
		if (frameTimes.isEmpty()) {
			return;
		}
		java.util.Collections.sort(frameTimes);
		int n = frameTimes.size();
		long slow = frameTimes.stream().filter(ms -> ms > 50.0F).count();
		RetroDragon.LOGGER.info(String.format(
			"self-test: flight of %d frames -- median %.2f ms, 99%% %.2f ms, 99.9%% %.2f ms, worst %.1f ms, %d over 50 ms",
			n, frameTimes.get(n / 2), frameTimes.get(n * 99 / 100), frameTimes.get(Math.min(n - 1, n * 999 / 1000)),
			frameTimes.get(n - 1), slow));
	}
	private static volatile long lastFrame;

	/** Says where every thread is if the game stops producing frames, which a log otherwise cannot show. */
	public static void watch() {
		lastFrame = System.nanoTime();
		Thread watchdog = new Thread(() -> {
			while (true) {
				try {
					Thread.sleep(20000);
				} catch (InterruptedException e) {
					return;
				}
				if (System.nanoTime() - lastFrame > 60_000_000_000L) {
					StringBuilder dump = new StringBuilder("self-test: no frame for a minute\n");
					Thread.getAllStackTraces().forEach((thread, stack) -> {
						if (thread.getName().startsWith("Minecraft") || thread.getName().startsWith("RetroDragon mesher")
								|| thread.getName().equals("main")) {
							dump.append("  ").append(thread.getName()).append(" (").append(thread.getState()).append(")\n");
							for (StackTraceElement element : stack) {
								dump.append("    ").append(element).append('\n');
							}
						}
					});
					RetroDragon.LOGGER.error(dump.toString());
				}
			}
		}, "RetroDragon self-test watchdog");
		watchdog.setDaemon(true);
		watchdog.start();
	}

	/**
	 * A step that follows an injected event: passes as soon as {@code check} holds, fails if it
	 * still does not twenty frames and ten seconds on. How long input takes to act depends on the
	 * frame rate, and a software renderer may manage less than one a second.
	 */
	private static void when(double seconds, double from, String what, java.util.function.BooleanSupplier check,
			Runnable then) {
		if (seconds < from) {
			return;
		}
		boolean ok = check.getAsBoolean();
		if (ok || (++framesInStep > 20 && seconds > from + 10.0)) {
			expect(what, ok);
			if (!ok) {
				Minecraft client = (Minecraft) net.fabricmc.loader.api.FabricLoader.getInstance().getGameInstance();
				RetroDragon.LOGGER.info("self-test:   screen={} active={} grabbed={} E down={}", client.currentScreen,
					Display.isActive(), Mouse.isGrabbed(), org.lwjgl.input.Keyboard.isKeyDown(org.lwjgl.input.Keyboard.KEY_E));
			}
			step++;
			framesInStep = 0;
			then.run();
		}
	}

	private static void expect(String what, boolean ok) {
		RetroDragon.LOGGER.info("self-test: {} -- {}", ok ? "PASS" : "FAIL", what);
	}

	private static void push(java.util.function.Consumer<SDL_Event> fill) {
		try (MemoryStack stack = MemoryStack.stackPush()) {
			SDL_Event event = SDL_Event.calloc(stack);
			fill.accept(event);
			SDLEvents.SDL_PushEvent(event);
		}
	}

	/**
	 * Runs {@code action} once {@code when} has come, and never sooner than three frames after the
	 * step before it: an injected event needs a frame to be read and a tick to be acted on, and a
	 * software renderer may only manage one frame a second.
	 */
	private static void at(double seconds, double when, Runnable action) {
		if (seconds >= when && ++framesInStep > 3) {
			step++;
			framesInStep = 0;
			action.run();
		}
	}

	/** Builds the water sheet once, then holds the player at its edge looking across it. */
	private static void water(Minecraft client) {
		if (waterX == 0 && waterZ == 0) {
			waterX = MathHelper.floor(client.player.x) - 64;
			waterZ = MathHelper.floor(client.player.z) + 2;
			for (int x = -1; x <= 128; x++) {
				for (int z = -1; z <= 128; z++) {
					client.world.setBlock(waterX + x, 99, waterZ + z, Block.STONE.id);
					boolean wall = x < 0 || z < 0 || x == 128 || z == 128;
					client.world.setBlock(waterX + x, 100, waterZ + z, wall ? Block.STONE.id : Block.WATER.id);
				}
			}
		}
		client.player.setPosition(waterX + 64.5, 102.4, waterZ - 1.5);
		client.player.velocityX = client.player.velocityY = client.player.velocityZ = 0.0;
		client.player.yaw = 0.0F;
		client.player.pitch = 6.0F;
	}

	/** A few blocks three ahead of the player, and things to hold. */
	private static void build(Minecraft client) {
		int x = MathHelper.floor(client.player.x), y = MathHelper.floor(client.player.y) - 1, z = MathHelper.floor(client.player.z) + 3;
		int[] blocks = { Block.STONE.id, Block.GLASS.id, Block.TNT.id, Block.CHEST.id, Block.ICE.id };
		for (int i = 0; i < blocks.length; i++) {
			client.world.setBlock(x - 2 + i, y, z, blocks[i]);
			client.world.setBlock(x - 2 + i, y + 1, z, i % 2 == 0 ? blocks[i] : 0);
		}
		client.world.setBlock(x, y + 2, z, Block.TORCH.id);
		client.world.setBlock(x + 1, y + 1, z, Block.WATER.id);
		client.player.inventory.main[0] = new ItemStack(Item.DIAMOND_PICKAXE);
		client.player.inventory.main[1] = new ItemStack(Block.STONE, 64);
		client.player.inventory.main[2] = new ItemStack(Item.COMPASS);
		client.player.inventory.main[3] = new ItemStack(Block.TORCH, 7);
		client.player.inventory.main[9] = new ItemStack(Item.BOW);
	}

	private static void capture(Minecraft client, String name) {
		int width = client.displayWidth, height = client.displayHeight;
		ByteBuffer pixels = BufferUtils.createByteBuffer(width * height * 4);
		GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
		GL11.glReadPixels(0, 0, width, height, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
		BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
		for (int y = 0; y < height; y++) {
			for (int x = 0; x < width; x++) {
				int at = ((height - 1 - y) * width + x) * 4;
				image.setRGB(x, y, (pixels.get(at) & 0xFF) << 16 | (pixels.get(at + 1) & 0xFF) << 8 | pixels.get(at + 2) & 0xFF);
			}
		}
		try {
			File file = new File(new File(Minecraft.getRunDirectory(), "retrodragon-test"), name + ".png");
			file.getParentFile().mkdirs();
			ImageIO.write(image, "png", file);
			RetroDragon.LOGGER.info("self-test: wrote {}", file);
		} catch (Exception e) {
			RetroDragon.LOGGER.error("self-test: could not write " + name, e);
		}
	}
}
