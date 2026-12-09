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
		if (TextBench.ENABLED && client.player != null && step == 2) {
			TextBench.frame(client);
			return;
		}
		if (SCENE && client.player != null && step == 2) {
			scene(client, now);
			return;
		}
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
				RetroDragon.LOGGER.info("self-test: {}; {}", com.periut.retrodragon.terrain.Mesher.stats(),
					com.periut.retrodragon.terrain.Terrain.stats());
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

	/**
	 * {@code retrodragon.test.scene=true}: instead of looking around, build a closed, glowstone-lit room
	 * of flat walls (plain stone, stripes of other blocks, ores set into stone, a floor with the blocks
	 * that are never merged standing on it) and photograph it from fixed places, then its roof from
	 * above by day and by night. Nothing in view moves, so two runs that differ in one setting -- greedy
	 * meshing above all -- can be compared pixel for pixel. {@code retrodragon.test.ao=false} turns
	 * smooth lighting off for the run.
	 */
	private static final boolean SCENE = "true".equals(RetroDragon.setting("test.scene"));
	private static final float[][] VIEWS = {
		// x, y, z from the room's corner; yaw, pitch; 1 for night
		{ 17.5F, 6.0F, 20.5F, 180.0F, 0.0F, 0 },     // the plain stone wall, square on
		{ 17.5F, 6.0F, 14.5F, 0.0F, 0.0F, 0 },       // ores in stone
		{ 20.5F, 6.0F, 17.5F, 90.0F, 0.0F, 0 },      // stripes
		{ 14.5F, 6.0F, 17.5F, 270.0F, 0.0F, 0 },     // stripes with ores
		{ 30.5F, 6.0F, 1.2F, 90.0F, 3.0F, 0 },       // along the stone wall, grazing
		{ 3.5F, 3.2F, 3.5F, 315.0F, 8.0F, 0 },       // across the floor from a corner
		{ 17.5F, 9.5F, 17.5F, 40.0F, 60.0F, 0 },     // down at the floor
		{ 17.5F, 3.0F, 17.5F, 130.0F, -55.0F, 0 },   // up at the ceiling
		{ 17.5F, 25.0F, 17.5F, 0.0F, 90.0F, 0 },     // the roof from above, in daylight
		{ 17.5F, 25.0F, 17.5F, 0.0F, 90.0F, 1 },     // and at night
		{ 17.5F, 19.0F, -4.5F, 0.0F, 48.0F, 0 },     // across the roof: sky-lit faces at a shallower angle
	};
	private static int sceneX, sceneY, sceneZ, sceneView = -1;
	private static long sceneSince;
	private static int sceneLight;
	private static final java.util.ArrayList<int[]> sceneLights = new java.util.ArrayList<>();

	private static void scene(Minecraft client, long now) {
		if (sceneSince == 0L) {
			sceneSince = now;
		}
		if (sceneView < 0 && (now - sceneSince) / 1.0e9 < 6.0) {
			// Stand there first: a chunk is populated (trees, ores) when its neighbours load, which would
			// otherwise happen some time after the room is built and plant a tree in it.
			client.player.setPosition(5 + 17.5, 120.0, 5 + 17.5);
			client.player.velocityX = client.player.velocityY = client.player.velocityZ = 0.0;
			return;
		}
		if (sceneView < 0) {
			client.options.hideHud = true;
			client.options.bobView = false;
			client.options.difficulty = 0;
			client.options.viewDistance = 2;   // the room is all there is to see, and all that need be meshed
			client.options.ao = !"false".equals(RetroDragon.setting("test.ao"));
			sceneX = 5;   // a fixed place: the spawn point, and so the biome, is not the same every run
			sceneY = 80;   // under the clouds, which drift
			sceneZ = 5;
			buildScene(client);
			sceneView = 0;
			sceneSince = now;
		}
		if (sceneView >= VIEWS.length) {
			return;
		}
		// The lights go in one a frame, once the shell's own light has settled: all at once, in with the
		// shell, the game drops most of the light updates and the room stays dark.
		if (sceneLight < sceneLights.size() && (now - sceneSince) / 1.0e9 > 4.0) {
			int[] at = sceneLights.get(sceneLight++);
			client.world.setBlock(at[0], at[1], at[2], Block.GLOWSTONE.id);
			if (sceneLight == sceneLights.size()) {
				sceneSince = now;
			}
		}
		float[] view = VIEWS[sceneView];
		client.world.setTime(view[5] > 0.5F ? 18000L : 6000L);
		client.world.getProperties().setRaining(false);
		for (Object entity : client.world.entities) {   // a sheep on the lit grass is not the same sheep twice
			if (entity != client.player) {
				((net.minecraft.entity.Entity) entity).markDead();
			}
		}
		client.player.setPosition(sceneX + view[0], sceneY + view[1], sceneZ + view[2]);
		client.player.velocityX = client.player.velocityY = client.player.velocityZ = 0.0;
		client.player.yaw = client.player.prevYaw = view[3];
		client.player.pitch = client.player.prevPitch = view[4];
		// Light settles a tick at a time and the mesher follows it; the first view waits for all of that.
		double waited = (now - sceneSince) / 1.0e9;
		if (sceneLight == sceneLights.size() && waited > (sceneView == 0 ? 8.0 : 3.0) && com.periut.retrodragon.terrain.Mesher.idle() && ++framesInStep > 10) {
			framesInStep = 0;
			capture(client, "scene" + sceneView);
			RetroDragon.LOGGER.info("self-test: {}; {}", com.periut.retrodragon.terrain.Mesher.stats(),
				com.periut.retrodragon.terrain.Terrain.stats());
			sceneSince = now;
			if (++sceneView == VIEWS.length) {
				client.scheduleStop();
			}
		}
	}

	/** A 35 x 12 x 35 room, its shell two blocks thick so no face of an inner wall block sees the sky. */
	private static void buildScene(Minecraft client) {
		int[] ores = { Block.COAL_ORE.id, Block.IRON_ORE.id, Block.GOLD_ORE.id, Block.DIAMOND_ORE.id, Block.LAPIS_ORE.id };
		int[] stripes = { Block.PLANKS.id, Block.COBBLESTONE.id, Block.BRICKS.id, Block.SANDSTONE.id, Block.OBSIDIAN.id, Block.WOOL.id };
		int random = 12345;
		for (int x = -2; x <= 36; x++) {
			for (int z = -2; z <= 36; z++) {
				for (int y = -2; y <= 13; y++) {
					boolean inside = x >= 0 && x <= 34 && z >= 0 && z <= 34 && y >= 0 && y <= 11;
					boolean inner = x >= -1 && x <= 35 && z >= -1 && z <= 35 && y >= -1 && y <= 12;
					int id = 0;
					random = random * 1103515245 + 12345;
					int roll = random >>> 16 & 0xFF;
					if (!inner) {
						// The outside: stone, but for the roof, which is patches and a scatter of other blocks.
						id = y != 13 ? Block.STONE.id : roll < 12 ? ores[roll % 5] : (x + 2) / 6 % 2 == (z + 2) / 9 % 2 ? Block.STONE.id
							: x < 17 ? Block.SANDSTONE.id : Block.PLANKS.id;
					} else if (!inside) {
						if (y == 12) {   // ceiling: stone with lights
							id = x % 6 == 3 && z % 6 == 3 ? Block.GLOWSTONE.id : Block.STONE.id;
						} else if (y == -1) {   // floor: grass with sand paths and a few lights
							id = x % 8 == 4 && z % 8 == 4 ? Block.GLOWSTONE.id : x == 17 || z == 9 ? Block.SAND.id : Block.GRASS_BLOCK.id;
						} else if (z == -1) {   // the plain stone wall
							id = Block.STONE.id;
						} else if (z == 35) {   // ores set into stone
							id = roll < 20 ? ores[roll % 5] : Block.STONE.id;
						} else if (x == -1) {   // stripes
							id = stripes[(y + 1) / 2 % stripes.length];
						} else {   // upright stripes with ores
							id = roll < 10 ? ores[roll % 5] : stripes[(z + 1) / 3 % stripes.length];
						}
					}
					if (id == Block.GLOWSTONE.id) {
						sceneLights.add(new int[] { sceneX + x, sceneY + y, sceneZ + z });
						id = Block.STONE.id;
					}
					client.world.setBlock(sceneX + x, sceneY + y, sceneZ + z, id);
				}
			}
		}
		// What is never merged, standing where merged faces run under and behind it.
		int[] things = { Block.SLAB.id, Block.GLASS.id, Block.LEAVES.id, Block.CHEST.id, Block.WOODEN_STAIRS.id, Block.FENCE.id,
			Block.ICE.id, Block.TNT.id, Block.BOOKSHELF.id, Block.CRAFTING_TABLE.id, Block.SNOW.id, Block.LOG.id };
		for (int i = 0; i < things.length; i++) {
			client.world.setBlock(sceneX + 6 + i * 2, sceneY, sceneZ + 6 + i % 3 * 2, things[i]);
			client.world.setBlock(sceneX + 6 + i * 2, sceneY + 13 + 1, sceneZ + 12 + i % 3 * 2, things[i]);
		}
		for (int y = 0; y < 5; y++) {   // a pillar and a step in the wall, for corners and smooth lighting
			client.world.setBlock(sceneX + 10, sceneY + y, sceneZ + 24, Block.STONE.id);
			client.world.setBlock(sceneX + 24, sceneY + y, sceneZ, Block.STONE.id);
			client.world.setBlock(sceneX + 25, sceneY + y, sceneZ, Block.STONE.id);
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
