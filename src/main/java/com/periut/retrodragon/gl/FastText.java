package com.periut.retrodragon.gl;

import java.util.HashMap;
import java.util.Map;

import com.periut.retrodragon.RetroDragon;

import net.minecraft.util.CharacterUtils;

/**
 * Beta's {@code TextRenderer.draw}, in one pass straight into {@link Batch}.
 *
 * <p>The game draws a string as one display list per character: a textured quad, then a
 * glTranslatef by the character's width, with colour codes as lists holding one glColor. Replaying
 * that here costs a list lookup, a matrix update and a whole {@link Batch#submit} per character,
 * which is most of what a screen of text costs. This reads the same lists once -- the quad, its
 * texture coordinates, the advance, the colours -- and then emits the quads of a string directly,
 * doing the very float arithmetic replay would, so the pixels are the same. The GL state the caller
 * set (matrices, blending, alpha test, colour, lighting, texture matrix) is used as is, and the
 * current colour and bound texture are left as the game's own code leaves them.
 *
 * <p>Anything it does not recognise goes the game's way: a list that is not a glyph or a colour (a
 * font mod drawing glyphs differently), a list open for recording, another mod's mixin in
 * TextRenderer, the legacy GL backend, or the {@code fastText} setting turned off.
 */
public final class FastText {
	public static boolean enabled = com.periut.retrodragon.Settings.fastText();

	private static final int LISTS = 288, GLYPH = 1, COLOR = 2;
	private static final int[] QUAD = { 0, 1, 2, 0, 2, 3 }, TRIANGLES = { 0, 1, 2, 3, 4, 5 };
	private static final Map<Integer, Font> FONTS = new HashMap<>();
	private static final float[] M = new float[16];
	private static int lastPage = Integer.MIN_VALUE;
	private static Font lastFont;
	private static String validCharacters;
	private static short[] charIndex;

	/** What a TextRenderer's 288 lists hold, and the lists themselves, to tell when they change. */
	private static final class Font {
		final Runnable[][] lists = new Runnable[LISTS][];
		final byte[] kind = new byte[LISTS];
		final float[] quads = new float[LISTS * 30], advance = new float[LISTS * 3];
		final int[] colors = new int[LISTS];
		int generation = -1;
		boolean usable, reported;
	}

	private FastText() {
	}

	/**
	 * {@code TextRenderer.draw(text, x, y, color, shadow)} for the renderer whose texture is
	 * {@code texture} and whose lists start at {@code page}. False if the game should draw it instead.
	 */
	public static boolean draw(String text, int x, int y, int color, boolean shadow, int texture, int page) {
		if (!enabled || text == null || RetroDragon.legacy || !RetroDragon.glRewritten || Lists.recording()
				|| !Gl.modelviewPushable()) {
			return false;
		}
		Font font = font(page);
		if (font == null || !plain(text)) {
			return false;
		}
		short[] index = charIndex();

		Gl.glBindTexture(3553, texture);
		if (shadow) {
			int alpha = color & 0xFF000000;
			color = (color & 16579836) >> 2;
			color += alpha;
		}
		float red = (color >> 16 & 0xFF) / 255.0F, green = (color >> 8 & 0xFF) / 255.0F, blue = (color & 0xFF) / 255.0F,
			alpha = (color >> 24 & 0xFF) / 255.0F;
		if (alpha == 0.0F) {
			alpha = 1.0F;
		}
		Gl.glColor4f(red, green, blue, alpha);

		// glPushMatrix, glTranslatef(x, y, 0): on a copy, as the pop at the end would throw it away.
		float[] m = M;
		System.arraycopy(Gl.modelview(), 0, m, 0, 16);
		translate(m, x, y, 0.0F);
		float[] t = Gl.textureMatrix();
		boolean lit = (Gl.caps & Gl.LIGHTING) != 0;
		if (lit) {
			Lighting.begin(m, (Gl.caps & Gl.NORMALIZE) != 0);
		}
		int current = shade(lit);

		int length = text.length();
		for (int j = 0; j < length; j++) {
			for (; length > j + 1 && text.charAt(j) == 167; j += 2) {
				int k = hex(text.charAt(j + 1));
				current = run(font, 256 + k + (shadow ? 16 : 0), m, t, current, lit);
			}
			if (j < length) {
				char c = text.charAt(j);
				int l = index[c];
				if (l >= 0) {
					current = run(font, l + 32, m, t, current, lit);
				}
			}
		}
		return true;
	}

	/** Replays list {@code page + at}; returns the colour vertices now take. */
	private static int run(Font font, int at, float[] m, float[] t, int current, boolean lit) {
		if (font.kind[at] == GLYPH) {
			Batch.glyph(m, t, font.quads, at * 30, current);
			translate(m, font.advance[at * 3], font.advance[at * 3 + 1], font.advance[at * 3 + 2]);
			return current;
		}
		Gl.color = font.colors[at];
		return shade(lit);
	}

	/** The colour Batch would give an unlit-array vertex now: the current colour, lit if lighting is on. */
	private static int shade(boolean lit) {
		return lit ? Lighting.apply(Gl.color, Gl.normalX, Gl.normalY, Gl.normalZ) : Gl.color;
	}

	/** {@link Gl#glTranslatef}'s arithmetic, on {@code m}. */
	private static void translate(float[] m, float x, float y, float z) {
		for (int row = 0; row < 4; row++) {
			m[12 + row] += m[row] * x + m[4 + row] * y + m[8 + row] * z;
		}
	}

	/** {@code "0123456789abcdef".indexOf(Character.toLowerCase(c))}, 15 when it is not there, as the game does it. */
	private static int hex(char c) {
		if (c >= '0' && c <= '9') {
			return c - '0';
		}
		if (c >= 'a' && c <= 'f') {
			return c - 'a' + 10;
		}
		if (c >= 'A' && c <= 'F') {
			return c - 'A' + 10;
		}
		return 15;
	}

	/**
	 * The game finds a colour code's letter in {@code text.toLowerCase()}, which for a few non-ASCII
	 * characters is not as long as the text, so the letter it reads is not the one after the
	 * section sign. Such text is left to the game.
	 */
	private static boolean plain(String text) {
		if (text.indexOf(167) < 0) {
			return true;
		}
		for (int i = 0, length = text.length(); i < length; i++) {
			if (text.charAt(i) > 127 && text.charAt(i) != 167) {
				return false;
			}
		}
		return true;
	}

	/** {@code CharacterUtils.VALID_CHARACTERS.indexOf(c)} for every char, as a table. */
	private static short[] charIndex() {
		String valid = CharacterUtils.VALID_CHARACTERS;
		if (valid != validCharacters) {
			short[] table = new short[65536];
			java.util.Arrays.fill(table, (short) -1);
			for (int i = Math.min(valid.length(), LISTS - 32) - 1; i >= 0; i--) {
				table[valid.charAt(i)] = (short) i;
			}
			charIndex = table;
			validCharacters = valid;
		}
		return charIndex;
	}

	/** The font whose lists start at {@code page}, read from the lists; null if they are not the game's kind. */
	private static Font font(int page) {
		Font font = page == lastPage ? lastFont : FONTS.get(page);
		lastPage = page;
		lastFont = font;
		if (font != null && font.generation == Lists.generation) {
			return font.usable ? font : null;
		}
		if (font == null) {
			font = lastFont = new Font();
			FONTS.put(page, font);
		} else {
			boolean same = true;
			for (int i = 0; i < LISTS && same; i++) {
				same = Lists.get(page + i) == font.lists[i];
			}
			font.generation = Lists.generation;
			if (same) {
				return font.usable ? font : null;
			}
		}
		font.generation = Lists.generation;
		font.usable = read(font, page);
		return font.usable ? font : null;
	}

	private static boolean read(Font font, int page) {
		if (CharacterUtils.VALID_CHARACTERS.length() + 32 > LISTS) {
			return false;
		}
		for (int i = 0; i < LISTS; i++) {
			Runnable[] calls = Lists.get(page + i);
			font.lists[i] = calls;
			if (calls == null) {
				return false;
			}
			if (calls.length == 2 && calls[0] instanceof Lists.Geometry quad && calls[1] instanceof Lists.Translate advance
					&& (quad.mode() == 7 && quad.count() == 4 || quad.mode() == 4 && quad.count() == 6)
					&& quad.hasUv() && !quad.hasColor() && !quad.hasNormal()) {
				// The six corners Batch makes of it: a quad's (0, 1, 2) and (0, 2, 3), or the Tessellator's
				// own two triangles when it splits quads itself.
				int[] order = quad.mode() == 7 ? QUAD : TRIANGLES;
				font.kind[i] = GLYPH;
				for (int v = 0; v < 6; v++) {
					for (int k = 0; k < 5; k++) {
						font.quads[i * 30 + v * 5 + k] = quad.floats().get(order[v] * 8 + k);
					}
				}
				font.advance[i * 3] = advance.x();
				font.advance[i * 3 + 1] = advance.y();
				font.advance[i * 3 + 2] = advance.z();
			} else if (calls.length == 1 && calls[0] instanceof Lists.Color colour) {
				font.kind[i] = COLOR;
				font.colors[i] = colour.color();
			} else {
				if (!font.reported) {
					font.reported = true;
					StringBuilder what = new StringBuilder();
					for (Runnable call : calls) {
						what.append(' ').append(call);
					}
					RetroDragon.LOGGER.info("Text with font lists at {} is drawn the game's way: list {} holds{}", page, i, what);
				}
				return false;
			}
		}
		return true;
	}
}
