package com.periut.retrodragon;

import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.ByteBuffer;

import javax.imageio.ImageIO;

import com.periut.retrodragon.gl.FastText;

import net.minecraft.block.Block;
import net.minecraft.block.entity.SignBlockEntity;
import net.minecraft.client.Minecraft;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.screen.ChatScreen;
import net.minecraft.client.gui.screen.GameMenuScreen;
import net.minecraft.client.gui.screen.ingame.InventoryScreen;
import net.minecraft.client.util.ScreenScaler;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.util.math.MathHelper;
import org.lwjgl.BufferUtils;
import org.lwjgl.input.Mouse;
import org.lwjgl.opengl.GL11;

/**
 * {@code -Dretrodragon.test.text=true} (with {@code retrodragon.test=true}): a text-heavy scene in place of the
 * self-test's look-around. F3 is on, the chat is full of coloured lines, a sign stands in front of the player, and
 * every frame draws {@link #STRINGS} more strings over the top (shadowed, coloured, translucent, scaled). It times
 * the text drawing with the fast text path off and then on, then photographs the paused game, the chat screen and an
 * inventory tooltip twice -- one frame without the fast path, the next with it -- and counts the pixels that differ.
 */
public final class TextBench {
	public static final boolean ENABLED = "true".equals(RetroDragon.setting("test.text"));
	private static final int STRINGS = Integer.parseInt(RetroDragon.setting("test.text.strings") == null ? "200"
		: RetroDragon.setting("test.text.strings"));
	private static final double MEASURE = Double.parseDouble(RetroDragon.setting("test.text.seconds") == null ? "8"
		: RetroDragon.setting("test.text.seconds"));
	private static final String[] LINES = {
		"Minecraft Beta 1.7.3 (60 fps, 12 chunk updates)",
		"§eDiamond Pickaxe §7(#278) §9Tekkit",
		"§aEnergy: §f12345 / 40000 EU §c(overload)",
		"The quick brown fox jumps over the lazy dog 0123456789",
		"§0b§1l§2a§3c§4k §5p§6u§7r§8p§9l§ae §bc§cy§da§ee§fw",
		"x: -123.456789012 y: 64.62000000476837 z: 9876.54321",
		"<Tester> §dhello §rworld, §lnot bold in beta§r !\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~",
	};

	private static final java.lang.management.ThreadMXBean THREADS = java.lang.management.ManagementFactory.getThreadMXBean();
	private static long started, phaseStart, textNanos, textCpu, drawNanos, frameStart, frameCpuStart;
	private static int phase, frames, glyphs, shot;
	private static double offFrameMs, offTextMs, onFrameMs, onTextMs;
	private static int[] previous;

	private TextBench() {
	}

	/** Each frame once the world is up, after the game has drawn it. */
	public static void frame(Minecraft client) {
		long now = System.nanoTime();
		if (started == 0L) {
			started = now;
			setUp(client);
		}
		hold(client);
		overlay(client, phase < 3);
		frames++;
		double seconds = (now - phaseStart) / 1.0e9;
		switch (phase) {
			case 0 -> {   // let the world load and the JIT warm up, alternating paths
				FastText.enabled = (frames / 30 & 1) == 0;
				if ((now - started) / 1.0e9 > 15.0) {
					next(now, false);
				}
			}
			case 1 -> {   // without the fast path
				if (seconds > MEASURE) {
					offFrameMs = (now - frameStart) / 1.0e6 / frames;
					offTextMs = textNanos / 1.0e6 / frames;
					report("fast text OFF", offFrameMs, offTextMs);
					next(now, true);
				}
			}
			case 2 -> {   // with it
				if (seconds > MEASURE) {
					onFrameMs = (now - frameStart) / 1.0e6 / frames;
					onTextMs = textNanos / 1.0e6 / frames;
					report("fast text ON", onFrameMs, onTextMs);
					next(now, false);
					for (int i = 0; i < 10; i++) {
						client.inGameHud.addChatMessage(LINES[i % LINES.length]);
					}
					client.setScreen(new net.minecraft.client.gui.screen.Screen());   // draws nothing, but pauses the game
				}
			}
			default -> pictures(client, seconds, now);
		}
	}

	private static void next(long now, boolean fast) {
		phase++;
		phaseStart = frameStart = now;
		frameCpuStart = THREADS.getCurrentThreadCpuTime();
		frames = 0;
		textNanos = textCpu = drawNanos = 0L;
		FastText.enabled = fast;
	}

	private static void report(String what, double frameMs, double textMs) {
		double cpuMs = textCpu / 1.0e6 / frames;
		RetroDragon.LOGGER.info("text-bench: {}: the render thread used {} ms of CPU a frame", what,
			String.format("%.3f", (THREADS.getCurrentThreadCpuTime() - frameCpuStart) / 1.0e6 / frames));
		RetroDragon.LOGGER.info("text-bench: {}: {} frames, {} ms/frame; {} glyphs a frame submitted in {} ms wall, {} ms CPU ({} ns/glyph); drawn by the backend in {} ms",
			what, frames, String.format("%.3f", frameMs), glyphs, String.format("%.3f", textMs), String.format("%.3f", cpuMs),
			String.format("%.1f", cpuMs * 1.0e6 / Math.max(glyphs, 1)), String.format("%.3f", drawNanos / 1.0e6 / frames));
	}

	private static void setUp(Minecraft client) {
		phaseStart = frameStart = started;
		client.options.debugHud = true;
		client.options.bobView = false;
		client.options.guiScale = 2;   // with a 1280 x 720 window: room for the HUD, the screens and the text panel
		try {
			org.lwjgl.opengl.Display.setDisplayMode(new org.lwjgl.opengl.DisplayMode(1280, 720));
		} catch (Exception e) {
			RetroDragon.LOGGER.warn("text-bench: could not resize the window", e);
		}
		for (int i = 0; i < 10; i++) {
			client.inGameHud.addChatMessage(LINES[i % LINES.length]);
		}
		client.player.inventory.main[0] = new ItemStack(Item.DIAMOND_PICKAXE);
		client.player.inventory.main[1] = new ItemStack(Block.STONE, 64);
		playerY = client.player.y;
		int x = MathHelper.floor(client.player.x), y = MathHelper.floor(client.player.boundingBox.minY) + 1,
			z = MathHelper.floor(client.player.z);
		signX = x;
		signY = y;
		signZ = z + 2;
		for (int dx = -2; dx <= 2; dx++) {   // room to stand
			for (int dy = -1; dy <= 2; dy++) {
				for (int dz = -2; dz <= 0; dz++) {
					client.world.setBlock(x + dx, y + dy, signZ + dz, 0);
				}
			}
		}
		client.world.setBlock(signX, signY, signZ + 1, Block.STONE.id);
		client.world.setBlock(signX, signY + 1, signZ + 1, Block.STONE.id);
		client.world.setBlock(signX, signY, signZ, Block.WALL_SIGN.id, 2);
		if (client.world.getBlockEntity(signX, signY, signZ) instanceof SignBlockEntity sign) {
			sign.texts = new String[] { "§4Tekkit", "Sign text", "§1blue §2green", "-123.45" };
		}
	}

	private static int signX, signY, signZ;
	private static double playerY;

	/** The player stands still, facing the sign. */
	private static void hold(Minecraft client) {
		client.player.setPosition(signX + 0.5, playerY, signZ - 1.5);
		client.player.prevX = client.player.lastTickX = client.player.x;
		client.player.prevY = client.player.lastTickY = client.player.y;
		client.player.prevZ = client.player.lastTickZ = client.player.z;
		client.player.velocityX = client.player.velocityY = client.player.velocityZ = 0.0;
		client.player.yaw = client.player.prevYaw = 0.0F;
		client.player.pitch = client.player.prevPitch = 5.0F;
		client.world.setTime(6000L);
	}

	private static void overlay(Minecraft client, boolean full) {
		TextRenderer text = client.textRenderer;
		ScreenScaler scaler = new ScreenScaler(client.options, client.displayWidth, client.displayHeight);
		int width = scaler.getScaledWidth(), height = scaler.getScaledHeight();
		GL11.glMatrixMode(GL11.GL_PROJECTION);
		GL11.glPushMatrix();
		GL11.glLoadIdentity();
		GL11.glOrtho(0.0, width, height, 0.0, 1000.0, 3000.0);
		GL11.glMatrixMode(GL11.GL_MODELVIEW);
		GL11.glPushMatrix();
		GL11.glLoadIdentity();
		GL11.glTranslatef(0.0F, 0.0F, -2000.0F);
		GL11.glDisable(GL11.GL_LIGHTING);
		GL11.glDisable(GL11.GL_DEPTH_TEST);
		GL11.glEnable(GL11.GL_TEXTURE_2D);
		GL11.glEnable(GL11.GL_BLEND);
		GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
		GL11.glEnable(GL11.GL_ALPHA_TEST);
		int count = 0, strings = STRINGS, top = 100;
		int rows = Math.max(1, (height - top - 10) / 9);
		int left = 4;
		if (!full) {   // a black panel at the right, every line once in each style
			top = 100;
			rows = 14;
			strings = 14;
			left = width - 216;
			panel = new int[] { left - 4, top - 2, width, top + 9 * 14 + 2 };
			GL11.glDisable(GL11.GL_TEXTURE_2D);
			GL11.glColor4f(0.0F, 0.0F, 0.0F, 1.0F);
			GL11.glBegin(GL11.GL_QUADS);
			GL11.glVertex2f(panel[0], panel[1]);
			GL11.glVertex2f(panel[0], panel[3]);
			GL11.glVertex2f(panel[2], panel[3]);
			GL11.glVertex2f(panel[2], panel[1]);
			GL11.glEnd();
			GL11.glEnable(GL11.GL_TEXTURE_2D);
		}
		long before = System.nanoTime(), cpuBefore = THREADS.getCurrentThreadCpuTime();
		for (int i = 0; i < strings; i++) {
			String line = LINES[i % LINES.length];
			int x = left + (i / rows) % 3 * (width / 3), y = top + i % rows * 9;
			int colour = switch (i % 4) {
				case 0 -> 0xFFFFFF;
				case 1 -> 0xE0E0E0;
				case 2 -> 0x80FFA040;   // translucent
				default -> 0x404040;
			};
			if (i % 5 == 4) {
				GL11.glPushMatrix();
				GL11.glTranslatef(x, y, 0.0F);
				GL11.glScalef(0.75F, 0.75F, 1.0F);
				text.draw(line, 0, 0, colour);
				GL11.glPopMatrix();
				count += visible(line);
			} else {
				text.drawWithShadow(line, x, y, colour);
				count += 2 * visible(line);
			}
		}
		textNanos += System.nanoTime() - before;
		textCpu += THREADS.getCurrentThreadCpuTime() - cpuBefore;
		glyphs = count;
		GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
		before = System.nanoTime();
		GL11.glEnable(GL11.GL_DEPTH_TEST);   // ends the batch: the text goes to the GPU here
		drawNanos += System.nanoTime() - before;
		GL11.glMatrixMode(GL11.GL_PROJECTION);
		GL11.glPopMatrix();
		GL11.glMatrixMode(GL11.GL_MODELVIEW);
		GL11.glPopMatrix();
	}

	private static int visible(String line) {
		return line.length() - 2 * (int) line.chars().filter(c -> c == '\u00a7').count();
	}

	/** The picture overlay's black panel, in scaled pixels: x0, y0, x1, y1. */
	private static int[] panel;
	private static final String[] PICTURES = { "hud", "pause", "chat", "tooltip" };

	/** Each picture: a screen, two seconds to settle, then one frame without the fast path and one with it. */
	private static void pictures(Minecraft client, double seconds, long now) {
		int picture = phase - 3;
		if (picture >= PICTURES.length) {
			RetroDragon.LOGGER.info("text-bench: done; fast text {} -> {} ms of text a frame",
				String.format("%.3f", offTextMs), String.format("%.3f", onTextMs));
			client.scheduleStop();
			phase = 1000;
			return;
		}
		if (picture == 3 && client.currentScreen instanceof InventoryScreen) {   // over the pickaxe in the hotbar
			ScreenScaler scaler = new ScreenScaler(client.options, client.displayWidth, client.displayHeight);
			int scale = scaler.scaleFactor;
			int sx = (scaler.getScaledWidth() - 176) / 2 + 8 + 8, sy = (scaler.getScaledHeight() - 166) / 2 + 142 + 8;
			Mouse.setCursorPosition(sx * scale + scale / 2, client.displayHeight - sy * scale - scale / 2 - 1);
		}
		if (seconds < 4.0) {
			FastText.enabled = false;
			return;
		}
		if (shot == 0) {
			previous = capture(client, PICTURES[picture] + "-off");
			FastText.enabled = true;
			shot = 1;
		} else {
			int[] pixels = capture(client, PICTURES[picture] + "-on");
			int differ = 0, inPanel = 0;
			int scale = new ScreenScaler(client.options, client.displayWidth, client.displayHeight).scaleFactor;
			BufferedImage diff = new BufferedImage(client.displayWidth, client.displayHeight, BufferedImage.TYPE_INT_RGB);
			for (int i = 0; i < pixels.length && i < previous.length; i++) {
				if (pixels[i] != previous[i]) {
					differ++;
					int px = i % client.displayWidth / scale, py = i / client.displayWidth / scale;
					if (px >= panel[0] && px < panel[2] && py >= panel[1] && py < panel[3]) {
						inPanel++;
					}
					diff.setRGB(i % client.displayWidth, i / client.displayWidth, 0xFF0000);
				}
			}
			write(diff, PICTURES[picture] + "-diff");
			RetroDragon.LOGGER.info("text-bench: {}: {} of {} pixels differ between the vanilla and the fast text path, {} of them in the text panel",
				PICTURES[picture], differ, pixels.length, inPanel);
			shot = 0;
			FastText.enabled = false;
			phase++;
			phaseStart = now;
			client.setScreen(switch (phase - 3) {
				case 1 -> new GameMenuScreen();
				case 2 -> new ChatScreen();
				case 3 -> new InventoryScreen(client.player);
				default -> null;
			});
		}
	}

	private static int[] capture(Minecraft client, String name) {
		int width = client.displayWidth, height = client.displayHeight;
		ByteBuffer pixels = BufferUtils.createByteBuffer(width * height * 4);
		GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
		GL11.glReadPixels(0, 0, width, height, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
		BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
		int[] rgb = new int[width * height];
		for (int y = 0; y < height; y++) {
			for (int x = 0; x < width; x++) {
				int at = ((height - 1 - y) * width + x) * 4;
				rgb[y * width + x] = (pixels.get(at) & 0xFF) << 16 | (pixels.get(at + 1) & 0xFF) << 8 | pixels.get(at + 2) & 0xFF;
				image.setRGB(x, y, rgb[y * width + x]);
			}
		}
		write(image, name);
		return rgb;
	}

	private static void write(BufferedImage image, String name) {
		try {
			File file = new File(new File(Minecraft.getRunDirectory(), "retrodragon-test"), name + ".png");
			file.getParentFile().mkdirs();
			ImageIO.write(image, "png", file);
			RetroDragon.LOGGER.info("text-bench: wrote {}", file);
		} catch (Exception e) {
			RetroDragon.LOGGER.error("text-bench: could not write " + name, e);
		}
	}
}
