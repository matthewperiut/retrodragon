package com.periut.retrodragon.terrain;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import com.periut.retrodragon.gpu.Gpu;

/**
 * Packs what beta's block renderer tessellated into terrain vertices, and on the way merges the
 * faces of a flat wall into as few quads as it can: greedy meshing.
 *
 * <h2>What is merged</h2>
 *
 * The block renderer still draws every block, so light, smooth lighting, biome tint and texture are
 * exactly what the game computed; merging only looks at the quads that came out. A quad is a
 * candidate when the block that drew it is on the standard cube renderer (opaque, or a cutout or
 * translucent cube such as leaves, glass and ice) or is a liquid, and the quad itself is a whole block
 * face: a unit square on the block grid, textured with one axis-aligned
 * rectangle of the atlas corner to corner, all four corners one colour (so no smooth-lighting gradient
 * and the same night light). Two candidates merge when they lie in the same plane facing the same way
 * and agree on rectangle, orientation and colour. Everything else passes through untouched. A face
 * need not lie on a whole block plane: the flat top of still water, a slab's or a snow layer's, keeps
 * the height it has, and only faces at exactly that height share its plane. Colours are compared
 * exactly, so faces of a different biome tint or light never merge. A layer is merged on its own.
 *
 * <h2>How</h2>
 *
 * Each of the 6 x 17 face planes of a section is a 16 x 16 grid, a bit mask a row saying which cells
 * hold a candidate. A plane is swept row by row, lowest set bit first: the face found is grown along
 * its row while the next cell matches, then row by row while the whole run matches, and the cells it
 * covers are cleared. This is the greedy mesh of Lysenko ("Meshing in a Minecraft Game", 0fps.net,
 * 2012), within a constant factor of the fewest quads possible, with the per-slice bit masks of the
 * binary greedy meshers (cgerikj/binary-greedy-meshing) to find the next face without scanning.
 *
 * <h2>No T-junctions</h2>
 *
 * A merged quad's long edge can pass a point where smaller quads beside it have corners. The long
 * edge and the short ones are then rounded to the pixel grid separately, and now and then a pixel on
 * the seam is covered by neither: a spark of whatever is behind the wall. (Lysenko found none in
 * his demo and was later persuaded they are real; here they measured at ten to thirty pixels a
 * frame.) So after merging, every grid point where anything drawn has a corner is noted, and a merged
 * quad with such points along its edges is drawn as a fan of triangles through them, so that it has
 * a corner wherever a neighbour does. Points on the section's own faces always count, since the next
 * section's corners are not known here and it reasons the same way. A quad too narrow to gain from
 * that (as many fan triangles as the faces it replaced) is taken apart again.
 *
 * <h2>Texturing a merged quad</h2>
 *
 * A terrain vertex does not carry atlas coordinates. The quad has a rectangle of the atlas (kept
 * once a quad, in a buffer beside the vertices), and the vertex says where in that rectangle it is:
 * 0 to 1 for an ordinary quad, 0 to N across a merged quad of N blocks. The fragment shader takes
 * the fraction, so the rectangle repeats once a block (Lysenko, "Texture atlases, wrapping and mip
 * mapping", 2013), and asks for the texel with the gradient of the unwrapped coordinate
 * ({@code textureGrad}; Quilez does the same for the seam of a tunnel), so the jump at each repeat
 * does not send the pixels along it to the smallest mip level. See the terrain branch of the
 * fragment shader in {@code GlGpu}.
 */
final class Greedy {
	/** Where a corner is in its quad's rectangle, in 1/UNIT of the rectangle: 16 blocks fit an unsigned short. */
	static final int UNIT = 2048;
	/**
	 * A vertex while it is being worked on: a terrain vertex with its quad's rectangle after it, so that
	 * any vertex says everything about its quad. {@link #emit} writes it out in the GPU's form.
	 */
	private static final int VERTEX = Gpu.TERRAIN_VERTEX + Gpu.TERRAIN_RECT;
	private static final int QUAD = 4 * VERTEX;
	/** The 6 x 17 planes on whole blocks, then room for planes at other heights (see {@link #planeAt}). */
	private static final int GRID_PLANES = 6 * 17, EXTRA_PLANES = 64, PLANES = GRID_PLANES + EXTRA_PLANES;
	/** Per extra plane: its facing (axis * 2 + side) and its depth in 1/1024 block, as facing << 16 | depth. */
	private final int[] extraKey = new int[EXTRA_PLANES];
	private int extraCount;
	/** Per extra plane, its 17 x 17 grid points that something drawn has a corner on; see {@link #occupiedOn}. */
	private final boolean[] extraCorners = new boolean[EXTRA_PLANES * 17 * 17];
	/** Every layer's Tessellator vertices, from {@link #begin}: the others' corners count for this one's. */
	private int[][] layers;
	private int[] currentLayer;

	/** Every quad of the layer, unmerged; what is not merged is copied out of here. */
	private ByteBuffer scratch = ByteBuffer.allocate(1024 * QUAD).order(ByteOrder.nativeOrder());
	/** Per quad: 0 when it is not a candidate, else 1 + its texture orientation (3 bits). */
	private byte[] kind = new byte[1024];
	/** Per plane and cell, the candidate there (quad + 1), valid where the row's mask has the bit. */
	private final int[] cells = new int[PLANES * 256];
	private final short[] rows = new short[PLANES * 16];
	private final int[] touched = new int[PLANES];
	private final boolean[] used = new boolean[PLANES];
	private final short[] corner = new short[12];
	private final int[] tu = new int[4], tv = new int[4];

	/**
	 * Tessellator vertices (eight ints each, every quad split into two triangles as v0 v1 v2 v0 v2 v3)
	 * to terrain vertices, four per quad. {@code marks} is null when nothing is to be merged.
	 */
	ByteBuffer pack(int[] day, int[] night, int[] marks, int markCount, int layer) {
		int quads = day.length / 48;
		if (quads == 0) {
			return null;
		}
		currentLayer = day;
		boolean candidates = false;
		for (int i = 0; marks != null && i < markCount && !candidates; i++) {
			candidates = (marks[i] & 1) != 0;
		}
		if (!candidates) {
			marks = null;   // nothing here may merge: skip the corner bookkeeping too
		} else {
			startLayer(layer);
		}
		if (scratch.capacity() < quads * QUAD) {
			scratch = ByteBuffer.allocate(Integer.highestOneBit(quads) * 2 * QUAD).order(ByteOrder.nativeOrder());
			kind = new byte[scratch.capacity() / QUAD];
		}
		ByteBuffer out = scratch;
		int at = 0, mark = 0, planes = 0, merged = 0;
		for (int quad = 0; quad < quads; quad++) {
			float minU = Float.POSITIVE_INFINITY, maxU = Float.NEGATIVE_INFINITY;
			float minV = Float.POSITIVE_INFINITY, maxV = Float.NEGATIVE_INFINITY;
			for (int c = 0; c < 4; c++) {
				int from = (quad * 6 + (c == 3 ? 5 : c)) * 8;
				float u = Float.intBitsToFloat(day[from + 3]), v = Float.intBitsToFloat(day[from + 4]);
				minU = Math.min(minU, u);
				maxU = Math.max(maxU, u);
				minV = Math.min(minV, v);
				maxV = Math.max(maxV, v);
			}
			// The rectangle is rounded toward its own inside. On a 2048+ texel atlas one step of a
			// unorm16 is wider than the 0.01 texel inset vanilla leaves at sprite edges, so rounding to
			// nearest can put an edge on the neighbouring sprite's first texel.
			long rect = unit(minU, minU < maxU ? 1 : 0) | unit(minV, minV < maxV ? 1 : 0) << 16
				| unit(maxU, minU < maxU ? -1 : 0) << 32 | unit(maxV, minV < maxV ? -1 : 0) << 48;
			boolean flat = true, whole = true;
			int first = 0;
			for (int c = 0; c < 4; c++) {
				int from = (quad * 6 + (c == 3 ? 5 : c)) * 8;
				short x = fixed(day[from]), y = fixed(day[from + 1]), z = fixed(day[from + 2]);
				corner[c * 3] = x;
				corner[c * 3 + 1] = y;
				corner[c * 3 + 2] = z;
				float u = Float.intBitsToFloat(day[from + 3]), v = Float.intBitsToFloat(day[from + 4]);
				tu[c] = u == minU ? 0 : u == maxU ? UNIT : Math.round((u - minU) / (maxU - minU) * UNIT);
				tv[c] = v == minV ? 0 : v == maxV ? UNIT : Math.round((v - minV) / (maxV - minV) * UNIT);
				whole &= tu[c] % UNIT == 0 && tv[c] % UNIT == 0;
				int color = day[from + 5];
				int ratio = 255;
				if (night != null) {
					int bright = (color & 0xFF) + (color >> 8 & 0xFF) + (color >> 16 & 0xFF);
					int dark = (night[from + 5] & 0xFF) + (night[from + 5] >> 8 & 0xFF) + (night[from + 5] >> 16 & 0xFF);
					ratio = bright == 0 ? 255 : Math.min(255, (dark * 255 + bright / 2) / bright);
				}
				color = color & 0xFFFFFF | ratio << 24;
				if (c == 0) {
					first = color;
				}
				flat &= color == first;
				out.putShort(at, x).putShort(at + 2, y).putShort(at + 4, z);
				out.putShort(at + 8, (short) tu[c]).putShort(at + 10, (short) tv[c]);
				out.putInt(at + 12, color).putLong(at + 16, rect);
				at += VERTEX;
			}
			kind[quad] = 0;
			if (marks == null) {
				continue;
			}
			while (mark < markCount && marks[mark] >>> 1 <= quad * 48) {
				mark++;
			}
			if (mark < markCount && (marks[mark] & 1) != 0 && flat && whole && minU < maxU && minV < maxV) {
				int plane = place(quad);
				if (plane >= 0) {
					merged++;
					if (!used[plane]) {
						used[plane] = true;
						touched[planes++] = plane;
					}
				}
			}
		}
		if (merged == 0) {
			ByteBuffer plain = ByteBuffer.allocate(quads * Gpu.TERRAIN_QUAD).order(ByteOrder.nativeOrder());
			for (int quad = 0; quad < quads; quad++) {
				emit(plain, quads, quad, out, quad * QUAD);
			}
			return plain;
		}
		return merge(quads, planes);
	}

	/**
	 * Enters the quad just packed in its plane's grid if it is a whole block face, and returns the
	 * plane; -1 if it is not one. Two faces in one cell (a block that draws an overlay) are both left
	 * out, so they stay in the order they were drawn.
	 */
	private int place(int quad) {
		int axis = -1;
		for (int d = 0; d < 3; d++) {
			if (corner[d] == corner[3 + d] && corner[d] == corner[6 + d] && corner[d] == corner[9 + d]) {
				if (axis >= 0) {
					return -1;
				}
				axis = d;
			}
		}
		if (axis < 0) {
			return -1;
		}
		int a = (axis + 1) % 3, b = (axis + 2) % 3;
		int a0 = Math.min(Math.min(corner[a], corner[3 + a]), Math.min(corner[6 + a], corner[9 + a]));
		int b0 = Math.min(Math.min(corner[b], corner[3 + b]), Math.min(corner[6 + b], corner[9 + b]));
		int depth = corner[axis];
		if ((a0 & 1023) != 0 || (b0 & 1023) != 0 || a0 < 0 || b0 < 0 || depth < 0
				|| a0 >= 16 * 1024 || b0 >= 16 * 1024 || depth > 16 * 1024) {
			return -1;
		}
		// Each corner as two bits: which end of the square it is on along a and along b.
		int where = 0, seenCorners = 0, uOnA = 0, uOnB = 0, vOnA = 0, vOnB = 0;
		for (int c = 0; c < 4; c++) {
			int da = corner[c * 3 + a] - a0, db = corner[c * 3 + b] - b0;
			if (da != 0 && da != 1024 || db != 0 && db != 1024) {
				return -1;
			}
			int bits = (da >> 10) | (db >> 9);
			where |= bits << c * 2;
			seenCorners |= 1 << bits;
			int u = tu[c] / UNIT, v = tv[c] / UNIT;
			// How the texture runs: u with a or against it or with b or against it, and v likewise.
			uOnA |= 1 << (u ^ bits & 1);
			uOnB |= 1 << (u ^ bits >> 1);
			vOnA |= 1 << (v ^ bits & 1);
			vOnB |= 1 << (v ^ bits >> 1);
		}
		if (seenCorners != 15) {
			return -1;
		}
		int orientation;
		if (uOnA != 3 && vOnB != 3) {
			orientation = (uOnA >> 1) << 1 | (vOnB >> 1) << 2;
		} else if (uOnB != 3 && vOnA != 3) {
			orientation = 1 | (uOnB >> 1) << 1 | (vOnA >> 1) << 2;
		} else {
			return -1;
		}
		// Which way it faces, from the winding: the corners go round a, b one way or the other.
		int c0 = where & 3, c1 = where >> 2 & 3, c2 = where >> 4 & 3;
		if (Integer.bitCount(c0 ^ c1) != 1 || Integer.bitCount(c1 ^ c2) != 1) {   // not in order round the square
			return -1;
		}
		int turn = ((c1 & 1) - (c0 & 1)) * ((c2 >> 1) - (c0 >> 1)) - ((c1 >> 1) - (c0 >> 1)) * ((c2 & 1) - (c0 & 1));
		if (turn == 0) {
			return -1;
		}
		int plane = planeAt(axis * 2 + (turn > 0 ? 1 : 0), depth);
		if (plane < 0) {
			return -1;
		}
		int row = plane * 16 + (b0 >> 10), cell = plane * 256 + (b0 >> 10) * 16 + (a0 >> 10), bit = 1 << (a0 >> 10);
		if ((rows[row] & bit) != 0) {
			int other = cells[cell];
			if (other > 0) {
				kind[other - 1] = 0;
				cells[cell] = 0;   // the bit stays, so a third face here is left out too
			}
			return -1;
		}
		rows[row] |= bit;
		cells[cell] = quad + 1;
		kind[quad] = (byte) (1 + orientation);
		return plane;
	}

	/**
	 * The plane of a facing (axis * 2 + side) at a depth in 1/1024 block: one of the grid's on a whole
	 * block, else an extra one for exactly that depth, made on first use; -1 when all extra ones are taken.
	 */
	private int planeAt(int facing, int depth) {
		if ((depth & 1023) == 0) {
			return facing * 17 + (depth >> 10);
		}
		int key = facing << 16 | depth;
		for (int i = 0; i < extraCount; i++) {
			if (extraKey[i] == key) {
				return GRID_PLANES + i;
			}
		}
		if (extraCount == EXTRA_PLANES) {
			return -1;
		}
		extraKey[extraCount] = key;
		return GRID_PLANES + extraCount++;
	}

	/** Which axis a plane is across: 0 x, 1 y, 2 z. */
	private int axisOf(int plane) {
		return (plane < GRID_PLANES ? plane / 17 : extraKey[plane - GRID_PLANES] >>> 16) / 2;
	}

	private boolean same(int quad, int other) {
		if (other <= 0) {
			return false;
		}
		other--;
		return kind[other] == kind[quad] && scratch.getInt(other * QUAD + 12) == scratch.getInt(quad * QUAD + 12)
			&& scratch.getLong(other * QUAD + 16) == scratch.getLong(quad * QUAD + 16);
	}

	private ByteBuffer merge(int quads, int planes) {
		// The faces a merged quad swallows are marked dead (-1), the face it grew from is kept as its
		// template (-2 until it is known what becomes of it), and the rectangle goes on a list.
		int count = quads;
		double before = CHECK ? area(scratch, quads, VERTEX) : 0.0;
		mergedCount = 0;
		for (int p = 0; p < planes; p++) {
			int plane = touched[p];
			used[plane] = false;
			for (int b = 0; b < 16; b++) {
				int mask = rows[plane * 16 + b] & 0xFFFF;
				while (mask != 0) {
					int a = Integer.numberOfTrailingZeros(mask);
					int quad = cells[plane * 256 + b * 16 + a] - 1;
					if (quad < 0 || kind[quad] <= 0) {   // two faces in this cell: neither is merged
						mask &= mask - 1;
						continue;
					}
					int width = 1;
					while (a + width < 16 && (mask >> a + width & 1) != 0 && same(quad, cells[plane * 256 + b * 16 + a + width])) {
						width++;
					}
					int run = (1 << width) - 1 << a, height = 1;
					grow:
					while (b + height < 16 && (rows[plane * 16 + b + height] & run) == run) {
						for (int i = 0; i < width; i++) {
							if (!same(quad, cells[plane * 256 + (b + height) * 16 + a + i])) {
								break grow;
							}
						}
						height++;
					}
					mask &= ~run;
					if (width == 1 && height == 1) {
						continue;
					}
					for (int j = 0; j < height; j++) {
						rows[plane * 16 + b + j] &= (short) ~run;
						for (int i = j == 0 ? 1 : 0; i < width; i++) {
							kind[cells[plane * 256 + (b + j) * 16 + a + i] - 1] = -1;
							count--;
						}
					}
					if (mergedCount * 6 == merged.length) {
						merged = java.util.Arrays.copyOf(merged, merged.length * 2);
					}
					int m = mergedCount++ * 6;
					merged[m] = quad;
					merged[m + 1] = plane;
					merged[m + 2] = a;
					merged[m + 3] = b;
					merged[m + 4] = width;
					merged[m + 5] = height | kind[quad] - 1 << 8;
					kind[quad] = -2;
				}
				rows[plane * 16 + b] = 0;
			}
		}
		// Where anything that will be drawn has a corner. A merged quad whose edge passes such a point
		// without a corner of its own there makes a T-junction: the edge and the two edges that meet it
		// are rounded to the pixel grid separately, and now and then a pixel between them is covered
		// by neither, showing whatever is behind the wall.
		for (int quad = 0; quad < quads; quad++) {
			if (kind[quad] >= 0) {
				for (int c = 0; c < 4; c++) {
					int at = quad * QUAD + c * VERTEX;
					corner(scratch.getShort(at), scratch.getShort(at + 2), scratch.getShort(at + 4));
				}
			}
		}
		for (int m = 0; m < mergedCount * 6; m += 6) {
			int plane = merged[m + 1], width = merged[m + 4], height = merged[m + 5] & 0xFF;
			if (plane >= GRID_PLANES) {
				continue;   // on no whole block plane: see fillExtraCorners
			}
			for (int c = 0; c < 4; c++) {
				point[plane / 34] = plane % 17;
				point[(plane / 34 + 1) % 3] = merged[m + 2] + (c & 1) * width;
				point[(plane / 34 + 2) % 3] = merged[m + 3] + (c >> 1) * height;
				corners[point[0] + 17 * (point[1] + 17 * point[2])] = true;
			}
		}
		fillExtraCorners(quads);
		int fans = 0;
		for (int m = 0; m < mergedCount * 6; m += 6) {
			int quad = merged[m], plane = merged[m + 1], a = merged[m + 2], b = merged[m + 3];
			int width = merged[m + 4], height = merged[m + 5] & 0xFF, orientation = merged[m + 5] >> 8;
			int axis = axisOf(plane);
			// The corners others have along its four edges, which it must have too.
			int extra = 0;
			for (int side = 0; side < 4; side++) {
				for (int i = 1, n = side < 2 ? width : height; i < n; i++) {
					extra += occupiedOn(plane, a + (side < 2 ? i : (side - 2) * width), b + (side < 2 ? side * height : i)) ? 1 : 0;
				}
			}
			boolean narrow = extra == 2 * (width + height) - 4 && width * height <= width + height;
			if (DEBUG && !narrow) {   // every merged quad its own colour
				int hash = (quad + 1) * 0x9E3779B1;
				for (int c = 0; c < 4; c++) {
					int at = quad * QUAD + c * VERTEX + 12;
					scratch.putInt(at, scratch.getInt(at) & 0xFF000000 | 0x606060 + (hash >>> 8 & 0x9F9F9F));
				}
			}
			FACES_MERGED.add(narrow ? 0 : width * height);
			if (extra == 0) {
				// The common case inside a wall: one quad.
				QUADS_PLAIN.increment();
				kind[quad] = 1;
				for (int c = 0; c < 4; c++) {
					int at = quad * QUAD + c * VERTEX;
					int i = scratch.getShort(at + (axis + 1) % 3 * 2) != a * 1024 ? 2 * width : 0;
					int j = scratch.getShort(at + (axis + 2) % 3 * 2) != b * 1024 ? 2 * height : 0;
					vertex(scratch, at, quad, axis, a, b, width, height, orientation, i, j);
				}
			} else if (narrow) {
				// Every block along every edge has a neighbour's corner, and the quad is so narrow that
				// meeting them all takes as many quads as it replaced: the faces are put back as they were.
				kind[quad] = 1;
				for (int j = 0; j < height; j++) {
					for (int i = j == 0 ? 1 : 0; i < width; i++) {
						kind[cells[plane * 256 + (b + j) * 16 + a + i] - 1] = 1;
						count++;
					}
				}
			} else {
				// A fan through its corners and the others' on its edges, two triangles to a terrain quad.
				// The template's own slot is given up.
				kind[quad] = -1;
				count--;
				int had = fans;
				fans = fan(fans, quad, axis, plane, a, b, width, height, orientation);
				QUADS_FANNED.add(fans - had);
			}
		}
		ByteBuffer out = ByteBuffer.allocate((count + fans) * Gpu.TERRAIN_QUAD).order(ByteOrder.nativeOrder());
		int at = 0;
		for (int quad = 0; quad < quads; quad++) {
			if (kind[quad] >= 0) {
				emit(out, count + fans, at++, scratch, quad * QUAD);
			}
		}
		for (int fan = 0; fan < fans; fan++) {
			emit(out, count + fans, at++, fanned, fan * QUAD);
		}
		if (CHECK) {
			double after = area(out, count + fans, Gpu.TERRAIN_VERTEX);
			if (Math.abs(before - after) > 1.0e-3) {
				com.periut.retrodragon.RetroDragon.LOGGER.error("greedy: area {} became {} ({} quads to {}, {} merged, {} fan quads)",
					before, after, quads, count + fans, mergedCount, fans);
			}
		}
		return out;
	}

	/** {@code -Dretrodragon.greedyDebug=true}: merged quads are drawn each in a colour of its own. */
	private static final boolean DEBUG = "true".equals(com.periut.retrodragon.RetroDragon.setting("greedyDebug"));
	/** Faces that went into merged quads, and the quads that came out: plain ones, and the pieces of fans. */
	static final java.util.concurrent.atomic.LongAdder FACES_MERGED = new java.util.concurrent.atomic.LongAdder(),
		QUADS_PLAIN = new java.util.concurrent.atomic.LongAdder(), QUADS_FANNED = new java.util.concurrent.atomic.LongAdder();

	/** {@code -Dretrodragon.greedyCheck=true}: merging must leave the area drawn what it was. */
	private static final boolean CHECK = "true".equals(com.periut.retrodragon.RetroDragon.setting("greedyCheck"));

	/** Quad {@code index} of {@code total} in the form the GPU takes: vertices first, rectangles after them all. */
	private static void emit(ByteBuffer out, int total, int index, ByteBuffer from, int at) {
		for (int c = 0; c < 4; c++) {
			out.put((index * 4 + c) * Gpu.TERRAIN_VERTEX, from, at + c * VERTEX, Gpu.TERRAIN_VERTEX);
		}
		out.putLong(total * 4 * Gpu.TERRAIN_VERTEX + index * Gpu.TERRAIN_RECT, from.getLong(at + Gpu.TERRAIN_VERTEX));
	}

	private static double area(ByteBuffer vertices, int quads, int stride) {
		double total = 0.0;
		double[] p = new double[12];
		for (int quad = 0; quad < quads; quad++) {
			for (int c = 0; c < 4; c++) {
				for (int d = 0; d < 3; d++) {
					p[c * 3 + d] = vertices.getShort((quad * 4 + c) * stride + d * 2) / 1024.0;
				}
			}
			for (int t = 1; t < 3; t++) {
				double ux = p[t * 3] - p[0], uy = p[t * 3 + 1] - p[1], uz = p[t * 3 + 2] - p[2];
				double vx = p[t * 3 + 3] - p[0], vy = p[t * 3 + 4] - p[1], vz = p[t * 3 + 5] - p[2];
				double x = uy * vz - uz * vy, y = uz * vx - ux * vz, z = ux * vy - uy * vx;
				total += Math.sqrt(x * x + y * y + z * z) / 2.0;
			}
		}
		return total;
	}

	private int[] merged = new int[6 * 256];
	private int mergedCount;
	/** A flag for each of the section's 17 x 17 x 17 grid points; see {@link #merge}. */
	private final boolean[] corners = new boolean[17 * 17 * 17];
	private final int[] point = new int[3], ring = new int[2 * 64 + 2], sideStart = new int[5];
	private ByteBuffer fanned = ByteBuffer.allocate(256 * QUAD).order(ByteOrder.nativeOrder());

	/** Notes a vertex that will be drawn, if it is on the block grid. */
	private void corner(int x, int y, int z) {
		if (((x | y | z) & 1023) == 0 && x >= 0 && y >= 0 && z >= 0 && x <= 16384 && y <= 16384 && z <= 16384) {
			corners[(x >> 10) + 17 * ((y >> 10) + 17 * (z >> 10))] = true;
		}
	}

	/**
	 * Whether something has a corner at a grid point. On the section's own faces the answer is always
	 * yes: what the next section draws there is not known here, and it will say the same of this one.
	 */
	private boolean occupied(int x, int y, int z) {
		return x == 0 || y == 0 || z == 0 || x == 16 || y == 16 || z == 16 || corners[x + 17 * (y + 17 * z)];
	}

	/** A section's Tessellator vertices, every render layer's, before any layer is packed. */
	void begin(int[][] layers) {
		this.layers = layers;
	}

	/**
	 * Before a layer is merged: the corners of the other layers' quads count too, as they are drawn
	 * unmerged (a crack beside water shows as well as any); this layer's are added in {@link #merge}.
	 */
	private void startLayer(int layer) {
		java.util.Arrays.fill(corners, false);
		extraCount = 0;
		for (int other = 0; layers != null && other < layers.length; other++) {
			int[] vertices = layers[other];
			if (other == layer || vertices == null) {
				continue;
			}
			for (int from = 0; from + 2 < vertices.length; from += 8) {
				corner(fixed(vertices[from]), fixed(vertices[from + 1]), fixed(vertices[from + 2]));
			}
		}
	}

	/** {@link #occupied(int, int, int)} for a point of a plane, {@code a} and {@code b} whole blocks along it. */
	private boolean occupiedOn(int plane, int a, int b) {
		if (a == 0 || b == 0 || a == 16 || b == 16) {
			return true;
		}
		if (plane >= GRID_PLANES) {
			return extraCorners[(plane - GRID_PLANES) * 289 + a * 17 + b];
		}
		int axis = plane / 34;
		point[axis] = plane % 17;
		point[(axis + 1) % 3] = a;
		point[(axis + 2) % 3] = b;
		return occupied(point[0], point[1], point[2]);
	}

	/**
	 * The grid points of the extra planes that something drawn has a corner on: this layer's faces as
	 * they will be drawn, merged quads' corners and the other layers' vertices, at exactly the plane's depth.
	 */
	private void fillExtraCorners(int quads) {
		if (extraCount == 0) {
			return;
		}
		java.util.Arrays.fill(extraCorners, 0, extraCount * 289, false);
		for (int quad = 0; quad < quads; quad++) {
			if (kind[quad] >= 0) {
				for (int c = 0; c < 4; c++) {
					int at = quad * QUAD + c * VERTEX;
					extraCorner(scratch.getShort(at), scratch.getShort(at + 2), scratch.getShort(at + 4));
				}
			}
		}
		for (int m = 0; m < mergedCount * 6; m += 6) {
			int plane = merged[m + 1];
			if (plane >= GRID_PLANES) {
				for (int c = 0; c < 4; c++) {
					extraCorners[(plane - GRID_PLANES) * 289 + (merged[m + 2] + (c & 1) * merged[m + 4]) * 17
						+ merged[m + 3] + (c >> 1) * (merged[m + 5] & 0xFF)] = true;
				}
			}
		}
		for (int other = 0; layers != null && other < layers.length; other++) {
			int[] vertices = layers[other];
			if (vertices == null || vertices == currentLayer) {
				continue;
			}
			for (int from = 0; from + 2 < vertices.length; from += 8) {
				extraCorner(fixed(vertices[from]), fixed(vertices[from + 1]), fixed(vertices[from + 2]));
			}
		}
	}

	/** Notes a vertex on every extra plane it lies on, at a whole block point of it. */
	private void extraCorner(int x, int y, int z) {
		for (int i = 0; i < extraCount; i++) {
			int axis = (extraKey[i] >>> 16) / 2, depth = extraKey[i] & 0xFFFF;
			int d = axis == 0 ? x : axis == 1 ? y : z, a = axis == 0 ? y : axis == 1 ? z : x, b = axis == 0 ? z : axis == 1 ? x : y;
			if (d == depth && ((a | b) & 1023) == 0 && a >= 0 && b >= 0 && a <= 16384 && b <= 16384) {
				extraCorners[i * 289 + (a >> 10) * 17 + (b >> 10)] = true;
			}
		}
	}

	/**
	 * One vertex of a merged quad, {@code i2} and {@code j2} half blocks from its low corner along a
	 * and b, written over the template's vertex so colour, rectangle and the rest come along.
	 */
	private void vertex(ByteBuffer to, int at, int template, int axis, int a, int b, int width, int height, int orientation,
			int i2, int j2) {
		if (to != scratch || at / QUAD != template) {
			to.put(at, scratch, template * QUAD, VERTEX);
		}
		to.putShort(at + (axis + 1) % 3 * 2, (short) (a * 1024 + i2 * 512));
		to.putShort(at + (axis + 2) % 3 * 2, (short) (b * 1024 + j2 * 512));
		// The texture runs a block to a block, along a or b and either way, as it did on the template.
		int alongA = (orientation & (((orientation & 1) != 0) ? 4 : 2)) != 0 ? 2 * width - i2 : i2;
		int alongB = (orientation & (((orientation & 1) != 0) ? 2 : 4)) != 0 ? 2 * height - j2 : j2;
		to.putShort(at + 8, (short) (((orientation & 1) != 0 ? alongB : alongA) * (UNIT / 2)));
		to.putShort(at + 10, (short) (((orientation & 1) != 0 ? alongA : alongB) * (UNIT / 2)));
	}

	private int fan(int fans, int quad, int axis, int plane, int a, int b, int width, int height, int orientation) {
		// Round the template's corners in its own order, so the fan faces the way the quad did.
		int n = 0, apex = -1;
		for (int c = 0; c < 4; c++) {
			int at = quad * QUAD + c * VERTEX, next = quad * QUAD + (c + 1) % 4 * VERTEX;
			int i = scratch.getShort(at + (axis + 1) % 3 * 2) != a * 1024 ? width : 0;
			int j = scratch.getShort(at + (axis + 2) % 3 * 2) != b * 1024 ? height : 0;
			int toI = scratch.getShort(next + (axis + 1) % 3 * 2) != a * 1024 ? width : 0;
			int toJ = scratch.getShort(next + (axis + 2) % 3 * 2) != b * 1024 ? height : 0;
			int stepI = Integer.signum(toI - i), stepJ = Integer.signum(toJ - j);
			sideStart[c] = n;
			ring[n++] = i << 8 | j;
			for (i += stepI, j += stepJ; i != toI || j != toJ; i += stepI, j += stepJ) {
				if (occupiedOn(plane, a + i, b + j)) {
					ring[n++] = i << 8 | j;
				}
			}
		}
		sideStart[4] = n;
		// The fan's apex must not be in line with two points it is joined to, or the triangle between
		// them is flat and its long edge is the T-junction again. A corner whose two sides gained no
		// point will do, or a side's only gained point; failing both, the middle of the quad, which
		// costs two triangles more.
		for (int c = 0; c < 4 && apex < 0; c++) {
			int here = sideStart[c + 1] - sideStart[c] - 1, before = sideStart[(c + 3) % 4 + 1] - sideStart[(c + 3) % 4] - 1;
			apex = here == 0 && before == 0 ? sideStart[c] : here == 1 ? sideStart[c] + 1 : -1;
		}
		int segments = apex < 0 ? n : n - 2;
		if (fanned.capacity() < (fans + segments / 2 + 1) * QUAD) {
			fanned = ByteBuffer.allocate(Math.max(fanned.capacity() * 2, (fans + segments / 2 + 1) * QUAD)).order(ByteOrder.nativeOrder())
				.put(0, fanned, 0, fans * QUAD);
		}
		for (int k = 0; k < segments; k += 2) {
			int at = fans++ * QUAD;
			if (apex < 0) {
				vertex(fanned, at, quad, axis, a, b, width, height, orientation, width, height);
			} else {
				vertex(fanned, at, quad, axis, a, b, width, height, orientation, (ring[apex] >> 8) * 2, (ring[apex] & 0xFF) * 2);
			}
			for (int c = 0; c < 3; c++) {
				// Segment k runs from point k to point k + 1 of the chain: the whole ring from the first
				// point back to it, or from the apex's next neighbour round to its last. An odd segment
				// out ends on a triangle, its last point twice.
				int v = ring[(apex + 1 + Math.min(k + c, segments)) % n];
				vertex(fanned, at + (c + 1) * VERTEX, quad, axis, a, b, width, height, orientation, (v >> 8) * 2, (v & 0xFF) * 2);
			}
		}
		return fans;
	}

	/** A section-relative coordinate in 1/1024 blocks: exact for every 1/16 and good to +-32 blocks. */
	private static short fixed(int floatBits) {
		return (short) Math.clamp(Math.round(Float.intBitsToFloat(floatBits) * 1024.0F), -32768, 32767);
	}

	/** A texture coordinate as unorm16, rounded up, down or to nearest. */
	private static long unit(float uv, int direction) {
		double scaled = uv * 65535.0;
		return Math.clamp(direction > 0 ? (long) Math.ceil(scaled) : direction < 0 ? (long) Math.floor(scaled) : Math.round(scaled), 0, 65535);
	}
}
