package com.periut.retrodragon.gl;

import java.nio.ByteBuffer;

/**
 * Mip levels for the block atlas, built so that cutouts keep their shape.
 *
 * <p>A plain average fails beta's textures twice over. Transparent texels store black, so averaging
 * them in darkens every leaf and glass edge; and averaged alpha drifts, so foliage either thins away
 * or fills in solid with distance. Here each texel of level L is computed from its whole
 * 2^L x 2^L footprint in level 0, with the alpha and colour of the texels in it that pass the alpha
 * test (beta's reference is 0.1). Which texels of a level are visible is settled a tile at a time:
 * as many as keep the tile's visible share what it is at level 0, the fullest footprints first. A
 * fixed rule such as "half the footprint" does not hold the share: leaves are six tenths covered and
 * come out solid, and tall grass gains a texel of width at every level. Translucent textures such as
 * water pass everywhere, so they keep their own alpha.
 *
 * <p>The share only holds if the filtered alpha is then cut at one half, which {@code Gl.drawTerrain}
 * does for the cutout layer. At beta's 0.1 a pixel is drawn when any one of the samples blended into
 * it is visible, which fattens everything again.
 *
 * <p>Footprints are aligned powers of two, and {@link #levels} stops at the tile size, so no level
 * mixes two tiles of the atlas.
 *
 * <p>Texels that end up invisible still get sampled: the GPU blends two levels, and RGSS blends four
 * taps, and a visible texel blended with an invisible one takes half its colour from it. Beta leaves
 * black there and many packs leave white, which is the dark outline round leaves and the white
 * specks on glass. So every invisible texel, level 0 included, is given the colour of the nearest
 * visible texels of its own tile, with its alpha left alone.
 */
public final class Mipmaps {
	private static final int VISIBLE = 26;   // 0.1 * 255
	/**
	 * What {@link #build} returns for anything up to a few tiles, which is every animated texture, every
	 * tick: a direct buffer apiece was most of what that cost. Render thread only, like the atlas itself.
	 */
	private static ByteBuffer scratch = ByteBuffer.allocateDirect(64 * 64 * 4);

	private Mipmaps() {
	}

	/**
	 * How many levels, level 0 included, an atlas gets: down to two texels a tile, at most 5. One
	 * texel a tile cannot be part visible, so a cutout there is either a solid block or gone.
	 */
	static int levels(int width, int height, int tile) {
		int levels = 1;
		while (levels < 5 && 2 << levels <= tile && width % (1 << levels) == 0 && height % (1 << levels) == 0) {
			levels++;
		}
		return levels;
	}

	/**
	 * Level {@code level} over the rectangle {@code x, y, w, h} given in level-0 texels, as RGBA rows
	 * top first. Returns the rectangle in that level's texels through {@code out} (x, y, w, h). The
	 * buffer is only good until the next call.
	 */
	static ByteBuffer build(byte[] base, int width, int level, int tile, int x, int y, int w, int h, int[] out) {
		int s = 1 << level;
		int lx = x >> level, ly = y >> level, lw = ((x + w - 1) >> level) - lx + 1, lh = ((y + h - 1) >> level) - ly + 1;
		out[0] = lx;
		out[1] = ly;
		out[2] = lw;
		out[3] = lh;
		ByteBuffer result;
		if (lw * lh * 4 > scratch.capacity()) {
			result = ByteBuffer.allocateDirect(lw * lh * 4);
		} else {
			result = scratch.clear().limit(lw * lh * 4);
			for (int i = 0; i < lw * lh * 4; i += 4) {
				result.putInt(i, 0);
			}
		}
		boolean[] coloured = new boolean[lw * lh];
		int[] counts = new int[lw * lh];
		// A modded atlas is mostly unused: 4096 x 4096 with a few hundred tiles drawn on. A tile with no
		// alpha anywhere stays the zeroes the buffer starts as, and costs one look at its alpha.
		// Blankness is kept for the tiles the rectangle touches only: bx, by is the first, across how many a row.
		int tileL = Math.max(1, tile >> level), bx = lx / tileL, by = ly / tileL, across = (lx + lw - 1) / tileL - bx + 1;
		byte[] blank = new byte[across * ((ly + lh - 1) / tileL - by + 1)];   // 0 unknown, 1 blank, 2 not
		for (int ty = 0; ty < lh; ty++) {
			for (int tx = 0; tx < lw; tx++) {
				int at = ((ly + ty) / tileL - by) * across + (lx + tx) / tileL - bx;
				if ((blank[at] == 0 ? blank[at] = blank(base, width, tile, (lx + tx) / tileL, (ly + ty) / tileL) : blank[at]) == 1) {
					tx = ((lx + tx) / tileL + 1) * tileL - lx - 1;   // on to the next tile
					continue;
				}
				long r = 0, g = 0, b = 0, a = 0, allR = 0, allG = 0, allB = 0;
				int visible = 0;
				for (int sy = 0; sy < s; sy++) {
					int row = ((ly + ty) * s + sy) * width;
					for (int sx = 0; sx < s; sx++) {
						int i = (row + (lx + tx) * s + sx) * 4;
						int pr = base[i] & 255, pg = base[i + 1] & 255, pb = base[i + 2] & 255, pa = base[i + 3] & 255;
						allR += pr;
						allG += pg;
						allB += pb;
						if (pa >= VISIBLE) {
							visible++;
							r += (long) pr * pa;
							g += (long) pg * pa;
							b += (long) pb * pa;
							a += pa;
						}
					}
				}
				int o = (ty * lw + tx) * 4, n = s * s;
				if (visible > 0) {
					coloured[ty * lw + tx] = true;
					counts[ty * lw + tx] = visible;
					result.put(o, (byte) (r / a)).put(o + 1, (byte) (g / a)).put(o + 2, (byte) (b / a)).put(o + 3, (byte) (a / visible));
				} else {
					// Level 0 keeps the alpha it was given; an invisible footprint has none at coarser levels.
					result.put(o, (byte) (allR / n)).put(o + 1, (byte) (allG / n)).put(o + 2, (byte) (allB / n))
						.put(o + 3, level == 0 ? base[((ly + ty) * width + lx + tx) * 4 + 3] : (byte) 0);
				}
			}
		}
		if (level > 0) {
			keepShare(result, counts, lx, ly, lw, lh, tileL, s * s);
		}
		spread(result, coloured, blank, across, bx, by, lx, ly, lw, lh, tileL);
		return result;
	}

	/** 4 x 4 ordered dither: which of several equally full footprints stay, spread evenly and the same every time. */
	private static final int[] BAYER = {0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5};

	/**
	 * In each tile, leaves visible only as many texels as level 0 has visible texels under the tile,
	 * scaled to this level, taking the fullest footprints first; the rest get alpha 0.
	 */
	private static void keepShare(ByteBuffer rgba, int[] counts, int lx, int ly, int lw, int lh, int tile, int footprint) {
		long[] order = new long[tile * tile];
		for (int y0 = ly / tile * tile; y0 < ly + lh; y0 += tile) {
			for (int x0 = lx / tile * tile; x0 < lx + lw; x0 += tile) {
				int n = 0, total = 0;
				for (int y = Math.max(y0, ly); y < Math.min(y0 + tile, ly + lh); y++) {
					for (int x = Math.max(x0, lx); x < Math.min(x0 + tile, lx + lw); x++) {
						int i = (y - ly) * lw + x - lx;
						if (counts[i] > 0) {
							total += counts[i];
							// Sorts ascending: fullest footprint first, then dither rank, then position.
							order[n++] = (long) (footprint - counts[i]) << 40 | (long) BAYER[(y & 3) * 4 + (x & 3)] << 32 | i;
						}
					}
				}
				int keep = (total + footprint / 2) / footprint;
				if (keep >= n) {
					continue;
				}
				java.util.Arrays.sort(order, 0, n);
				for (int k = keep; k < n; k++) {
					rgba.put((int) order[k] * 4 + 3, (byte) 0);
				}
			}
		}
	}

	/** 1 when a tile of level 0 has no alpha at all, 2 otherwise, and for a part tile at the atlas's edge. */
	private static byte blank(byte[] base, int width, int tile, int tileX, int tileY) {
		if ((tileX + 1) * tile > width || (tileY + 1) * tile > base.length / 4 / width) {
			return 2;
		}
		for (int y = tileY * tile; y < (tileY + 1) * tile; y++) {
			for (int i = (y * width + tileX * tile) * 4 + 3, end = i + tile * 4; i < end; i += 4) {
				if (base[i] != 0) {
					return 2;
				}
			}
		}
		return 1;
	}

	/**
	 * Gives every texel without a colour of its own the average of its coloured neighbours, a ring at
	 * a time until its tile is full. Neighbours are the four beside it, in the same tile only: the
	 * next tile is another texture. A tile with nothing visible in it is left as it is.
	 */
	private static void spread(ByteBuffer rgba, boolean[] coloured, byte[] blank, int across, int bx, int by, int lx, int ly, int lw,
			int lh, int tile) {
		// The ring to fill next: empty texels beside a coloured one. Filling it makes the ring after.
		int[] ring = new int[64], next = new int[64], colours = new int[64];
		int count = 0;
		boolean[] queued = new boolean[coloured.length];
		for (int i = 0; i < coloured.length; i++) {
			if (blank[((ly + i / lw) / tile - by) * across + (lx + i % lw) / tile - bx] == 1) {
				i = Math.min(coloured.length, (i / lw) * lw + ((lx + i % lw) / tile + 1) * tile - lx) - 1;   // on to the next tile
				continue;
			}
			if (!coloured[i] && neighbours(rgba, coloured, i, lx, ly, lw, lh, tile) >= 0) {
				if (count == ring.length) {
					ring = java.util.Arrays.copyOf(ring, count * 2);
				}
				ring[count++] = i;
				queued[i] = true;
			}
		}
		while (count > 0) {
			if (colours.length < count) {
				colours = new int[ring.length];
			}
			for (int k = 0; k < count; k++) {
				colours[k] = neighbours(rgba, coloured, ring[k], lx, ly, lw, lh, tile);
			}
			for (int k = 0; k < count; k++) {   // after the pass, so a ring is not coloured from itself
				int i = ring[k];
				rgba.put(i * 4, (byte) (colours[k] >> 16)).put(i * 4 + 1, (byte) (colours[k] >> 8)).put(i * 4 + 2, (byte) colours[k]);
				coloured[i] = true;
			}
			int found = 0;
			for (int k = 0; k < count; k++) {
				int i = ring[k], tx = i % lw, ty = i / lw;
				for (int side = 0; side < 4; side++) {
					int nx = tx + (side == 0 ? -1 : side == 1 ? 1 : 0), ny = ty + (side == 2 ? -1 : side == 3 ? 1 : 0);
					if (nx < 0 || ny < 0 || nx >= lw || ny >= lh || (lx + nx) / tile != (lx + tx) / tile
							|| (ly + ny) / tile != (ly + ty) / tile || coloured[ny * lw + nx] || queued[ny * lw + nx]) {
						continue;
					}
					if (found == next.length) {
						next = java.util.Arrays.copyOf(next, found * 2);
					}
					next[found++] = ny * lw + nx;
					queued[ny * lw + nx] = true;
				}
			}
			int[] swap = ring;
			ring = next;
			next = swap;
			count = found;
		}
	}

	/** The mean colour of a texel's coloured neighbours in its own tile, as 0xRRGGBB, or -1 with none. */
	private static int neighbours(ByteBuffer rgba, boolean[] coloured, int i, int lx, int ly, int lw, int lh, int tile) {
		int tx = i % lw, ty = i / lw, r = 0, g = 0, b = 0, n = 0;
		for (int side = 0; side < 4; side++) {
			int nx = tx + (side == 0 ? -1 : side == 1 ? 1 : 0), ny = ty + (side == 2 ? -1 : side == 3 ? 1 : 0);
			if (nx < 0 || ny < 0 || nx >= lw || ny >= lh || !coloured[ny * lw + nx] || (lx + nx) / tile != (lx + tx) / tile
					|| (ly + ny) / tile != (ly + ty) / tile) {
				continue;
			}
			int j = (ny * lw + nx) * 4;
			r += rgba.get(j) & 255;
			g += rgba.get(j + 1) & 255;
			b += rgba.get(j + 2) & 255;
			n++;
		}
		return n == 0 ? -1 : r / n << 16 | g / n << 8 | b / n;
	}

	/** Offline check, run by {@code ./gradlew mipmapsCheck}: no transparent texel keeps its stored colour, and none takes the next tile's. */
	public static void main(String[] args) {
		// One 4x4 tile: a green texel in a field of transparent white, beside a tile of opaque red.
		int width = 8, tile = 4;
		byte[] base = new byte[width * 4 * 4];
		for (int y = 0; y < 4; y++) {
			for (int x = 0; x < width; x++) {
				int i = (y * width + x) * 4;
				boolean green = x == 1 && y == 1, red = x >= 4;
				base[i] = (byte) (green ? 0 : 255);
				base[i + 1] = (byte) (green ? 200 : red ? 0 : 255);
				base[i + 2] = (byte) (green || red ? 0 : 255);
				base[i + 3] = (byte) (green || red ? 255 : 0);
			}
		}
		int[] out = new int[4];
		for (int level = 0; level < levels(width, 4, tile); level++) {
			ByteBuffer pixels = build(base, width, level, tile, 0, 0, width, 4, out);
			for (int i = 0; i < out[2] * out[3]; i++) {
				boolean left = i % out[2] < out[2] / 2;
				int r = pixels.get(i * 4) & 255, g = pixels.get(i * 4 + 1) & 255, b = pixels.get(i * 4 + 2) & 255;
				if (left ? r != 0 || g != 200 || b != 0 : r != 255 || g != 0 || b != 0) {
					throw new AssertionError("level " + level + " texel " + i + ": " + r + "," + g + "," + b);
				}
			}
			if (level == 0 && (pixels.get(3) != 0 || pixels.get((width + 1) * 4 + 3) != -1)) {
				throw new AssertionError("level 0 alpha changed");
			}
		}
		// A 16-texel tile, 5 texels in 16 visible in thin diagonal lines: every level keeps that share.
		byte[] thin = new byte[16 * 16 * 4];
		for (int i = 0; i < 256; i++) {
			thin[i * 4 + 3] = (byte) ((i % 16 * 5 + i / 16 * 3) % 16 < 5 ? 255 : 0);
		}
		for (int level = 1; level < levels(16, 16, 16); level++) {
			ByteBuffer pixels = build(thin, 16, level, 16, 0, 0, 16, 16, out);
			int seen = 0, all = out[2] * out[3];
			for (int i = 0; i < all; i++) {
				seen += pixels.get(i * 4 + 3) != 0 ? 1 : 0;
			}
			if (Math.abs(seen * 16 - all * 5) > 8) {
				throw new AssertionError("level " + level + " shows " + seen + " of " + all + ", wanted 5 in 16");
			}
		}
		System.out.println("Mipmaps: PASS");
	}
}
