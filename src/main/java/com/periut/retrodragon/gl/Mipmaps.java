package com.periut.retrodragon.gl;

import java.nio.ByteBuffer;

/**
 * Mip levels for the block atlas, built so that cutouts keep their shape.
 *
 * <p>A plain average fails beta's textures twice over. Transparent texels store black, so averaging
 * them in darkens every leaf and glass edge; and averaged alpha drifts, so foliage either thins away
 * or fills in solid with distance. Here each texel of level L is computed from its whole
 * 2^L x 2^L footprint in level 0: it is visible when at least half of the footprint passes the alpha
 * test (beta's reference is 0.1), with the alpha and colour of the texels that do. Translucent
 * textures such as water pass everywhere, so they keep their own alpha.
 *
 * <p>Footprints are aligned powers of two, and {@link #levels} stops at the tile size, so no level
 * mixes two tiles of the atlas.
 */
final class Mipmaps {
	private static final int VISIBLE = 26;   // 0.1 * 255

	private Mipmaps() {
	}

	/** How many levels, level 0 included, an atlas gets: down to one texel a tile, at most 5. */
	static int levels(int width, int height, int tile) {
		int levels = 1;
		while (levels < 5 && 1 << levels <= tile && width % (1 << levels) == 0 && height % (1 << levels) == 0) {
			levels++;
		}
		return levels;
	}

	/**
	 * Level {@code level} over the rectangle {@code x, y, w, h} given in level-0 texels, as RGBA rows
	 * top first. Returns the rectangle in that level's texels through {@code out} (x, y, w, h).
	 */
	static ByteBuffer build(byte[] base, int width, int level, int x, int y, int w, int h, int[] out) {
		int s = 1 << level;
		int lx = x >> level, ly = y >> level, lw = ((x + w - 1) >> level) - lx + 1, lh = ((y + h - 1) >> level) - ly + 1;
		out[0] = lx;
		out[1] = ly;
		out[2] = lw;
		out[3] = lh;
		ByteBuffer result = ByteBuffer.allocateDirect(lw * lh * 4);
		for (int ty = 0; ty < lh; ty++) {
			for (int tx = 0; tx < lw; tx++) {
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
					result.put(o, (byte) (r / a)).put(o + 1, (byte) (g / a)).put(o + 2, (byte) (b / a))
						.put(o + 3, (byte) (visible * 2 >= n ? a / visible : 0));
				} else {
					result.put(o, (byte) (allR / n)).put(o + 1, (byte) (allG / n)).put(o + 2, (byte) (allB / n)).put(o + 3, (byte) 0);
				}
			}
		}
		return result;
	}
}
