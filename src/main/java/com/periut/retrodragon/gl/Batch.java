package com.periut.retrodragon.gl;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;

import com.periut.retrodragon.gpu.Gpu;


/**
 * Immediate-mode geometry on its way to the GPU.
 *
 * <p>Vertices are moved into eye space and lit here, on the CPU, as they arrive. That is what lets
 * draws batch: beta changes the modelview matrix between nearly every draw (each glyph, each model
 * part), but with the matrix already applied only a texture, projection or raster-state change has
 * to end a batch. Everything leaves as plain triangles.
 */
final class Batch {
	private static final int CAPACITY = 4 << 20;
	private static final ByteBuffer OUT = ByteBuffer.allocateDirect(CAPACITY).order(ByteOrder.nativeOrder());
	private static final IntBuffer OUT_INTS = OUT.asIntBuffer();
	/**
	 * Vertices are built here, six ints each (x, y, z, u, v as float bits, then colour), and copied
	 * into {@link #OUT} in one go when the batch is drawn. A heap array is far cheaper to fill than a
	 * direct buffer one putFloat at a time, and text, items and models send a few vertices per call.
	 */
	private static final int[] STAGE = new int[CAPACITY / 4];
	private static int bytes;

	// one submit's vertices after transform
	private static float[] ex = new float[4096], ey = new float[4096], ez = new float[4096],
		eu = new float[4096], ev = new float[4096];
	private static int[] ec = new int[4096];

	private Batch() {
	}

	static void flush() {
		if (bytes == 0) {
			return;
		}
		int count = bytes / Gpu.VERTEX;
		bytes = 0;
		OUT_INTS.put(0, STAGE, 0, count * (Gpu.VERTEX / 4));
		Gl.draw(OUT.limit(count * Gpu.VERTEX).position(0), count);
		OUT.clear();
	}

	/**
	 * One glDrawArrays' worth. Each array is a buffer, the index of its first element and its
	 * stride (in floats or bytes, as the buffer counts); a null buffer means the array is absent and
	 * the current colour, texture coordinate or normal applies.
	 *
	 * <p>Read with plain buffer gets on purpose: on current JDKs LWJGL's raw-address accessors go
	 * through a caller-sensitive call per element, which is hundreds of times slower.
	 */
	static void submit(int mode, int count, FloatBuffer position, int positionAt, int positionSize, int positionStride,
			FloatBuffer uv, int uvAt, int uvStride, ByteBuffer color, int colorAt, int colorStride,
			ByteBuffer normal, int normalAt, int normalStride) {
		if (count <= 0 || mode == 0) {
			return;
		}
		if (count > ex.length) {
			int size = Integer.highestOneBit(count) << 1;
			ex = new float[size];
			ey = new float[size];
			ez = new float[size];
			eu = new float[size];
			ev = new float[size];
			ec = new int[size];
		}
		float[] m = Gl.modelview(), t = Gl.textureMatrix();
		boolean lit = (Gl.caps & Gl.LIGHTING) != 0;
		int flat = Gl.color;
		if (lit) {
			Lighting.begin(m, (Gl.caps & Gl.NORMALIZE) != 0);
			if (normal == null) {
				flat = Lighting.apply(flat, Gl.normalX, Gl.normalY, Gl.normalZ);
			}
		}
		for (int i = 0; i < count; i++) {
			float x = position.get(positionAt), y = position.get(positionAt + 1),
				z = positionSize > 2 ? position.get(positionAt + 2) : 0.0F;
			positionAt += positionStride;
			ex[i] = m[0] * x + m[4] * y + m[8] * z + m[12];
			ey[i] = m[1] * x + m[5] * y + m[9] * z + m[13];
			ez[i] = m[2] * x + m[6] * y + m[10] * z + m[14];
			float u = Gl.texU, v = Gl.texV;
			if (uv != null) {
				u = uv.get(uvAt);
				v = uv.get(uvAt + 1);
				uvAt += uvStride;
			}
			if (t != null) {
				float tu = t[0] * u + t[4] * v + t[12];
				v = t[1] * u + t[5] * v + t[13];
				u = tu;
			}
			eu[i] = u;
			ev[i] = v;
			int c = flat;
			if (color != null) {
				c = color.get(colorAt) & 0xFF | (color.get(colorAt + 1) & 0xFF) << 8
					| (color.get(colorAt + 2) & 0xFF) << 16 | color.get(colorAt + 3) << 24;
				colorAt += colorStride;
			}
			if (normal != null) {
				if (lit) {
					c = Lighting.apply(c, normal.get(normalAt), normal.get(normalAt + 1), normal.get(normalAt + 2));
				}
				normalAt += normalStride;
			}
			ec[i] = c;
		}
		switch (mode) {
			case 4 -> {   // triangles
				for (int i = 0; i + 2 < count; i += 3) {
					triangle(i, i + 1, i + 2, i + 2);
				}
			}
			case 7 -> {   // quads
				for (int i = 0; i + 3 < count; i += 4) {
					triangle(i, i + 1, i + 2, i + 3);
					triangle(i, i + 2, i + 3, i + 3);
				}
			}
			case 5 -> {   // triangle strip
				for (int i = 0; i + 2 < count; i++) {
					triangle(i + (i & 1), i + 1 - (i & 1), i + 2, i + 2);
				}
			}
			case 8 -> {   // quad strip
				for (int i = 0; i + 3 < count; i += 2) {
					triangle(i, i + 1, i + 3, i + 3);
					triangle(i, i + 3, i + 2, i + 3);
				}
			}
			case 6 -> {   // fan
				for (int i = 1; i + 1 < count; i++) {
					triangle(0, i, i + 1, i + 1);
				}
			}
			case 9 -> {   // polygon
				for (int i = 1; i + 1 < count; i++) {
					triangle(0, i, i + 1, 0);
				}
			}
			case 1 -> {   // lines
				for (int i = 0; i + 1 < count; i += 2) {
					line(i, i + 1);
				}
			}
			case 2, 3 -> {   // loop, strip
				for (int i = 0; i + 1 < count; i++) {
					line(i, i + 1);
				}
				if (mode == 2 && count > 2) {
					line(count - 1, 0);
				}
			}
			default -> {
			}
		}
	}

	/**
	 * One glyph of {@link FastText}: two triangles, six (x, y, z, u, v) corners from {@code glyph[at]}
	 * on, all in {@code color}, under the modelview {@code m} and texture matrix {@code t} (null for
	 * identity). The arithmetic is {@link #submit}'s, term for term, so the same floats come out.
	 */
	static void glyph(float[] m, float[] t, float[] glyph, int at, int color) {
		if (bytes + 6 * Gpu.VERTEX > CAPACITY) {
			flush();
		}
		for (int i = 0; i < 6; i++, at += 5) {
			float x = glyph[at], y = glyph[at + 1], z = glyph[at + 2], u = glyph[at + 3], v = glyph[at + 4];
			if (t != null) {
				float tu = t[0] * u + t[4] * v + t[12];
				v = t[1] * u + t[5] * v + t[13];
				u = tu;
			}
			vertex(m[0] * x + m[4] * y + m[8] * z + m[12], m[1] * x + m[5] * y + m[9] * z + m[13],
				m[2] * x + m[6] * y + m[10] * z + m[14], u, v, color);
		}
	}

	/** {@code provoking} is the vertex whose colour the whole triangle takes under GL_FLAT. */
	private static void triangle(int a, int b, int c, int provoking) {
		if (bytes + 3 * Gpu.VERTEX > CAPACITY) {
			flush();
		}
		boolean flat = Gl.flat;
		vertex(ex[a], ey[a], ez[a], eu[a], ev[a], ec[flat ? provoking : a]);
		vertex(ex[b], ey[b], ez[b], eu[b], ev[b], ec[flat ? provoking : b]);
		vertex(ex[c], ey[c], ez[c], eu[c], ev[c], ec[flat ? provoking : c]);
	}

	private static void vertex(float x, float y, float z, float u, float v, int color) {
		int[] stage = STAGE;
		int at = bytes >> 2;
		stage[at] = Float.floatToRawIntBits(x);
		stage[at + 1] = Float.floatToRawIntBits(y);
		stage[at + 2] = Float.floatToRawIntBits(z);
		stage[at + 3] = Float.floatToRawIntBits(u);
		stage[at + 4] = Float.floatToRawIntBits(v);
		stage[at + 5] = color;
		bytes += Gpu.VERTEX;
	}

	/**
	 * A line segment as a screen-aligned quad, {@code glLineWidth} pixels wide. Core profiles and
	 * Metal draw lines one pixel wide at most, so the width is built in eye space instead: a pixel
	 * at clip depth w spans w / (projection scale * viewport / 2) eye units.
	 */
	private static void line(int a, int b) {
		float[] p = Gl.projection();
		float ax = ex[a], ay = ey[a], az = ez[a], bx = ex[b], by = ey[b], bz = ez[b];
		float aw = p[3] * ax + p[7] * ay + p[11] * az + p[15], bw = p[3] * bx + p[7] * by + p[11] * bz + p[15];
		final float near = 1.0e-3F;
		if (aw < near && bw < near) {
			return;
		}
		if (aw < near || bw < near) {   // pull the end that is behind the eye up to the near side
			float s = (near - aw) / (bw - aw);
			float cx = ax + (bx - ax) * s, cy = ay + (by - ay) * s, cz = az + (bz - az) * s;
			if (aw < near) {
				ax = cx;
				ay = cy;
				az = cz;
				aw = near;
			} else {
				bx = cx;
				by = cy;
				bz = cz;
				bw = near;
			}
		}
		float width = Gl.viewport[2], height = Gl.viewport[3];
		float sax = (p[0] * ax + p[8] * az + p[12]) / aw, say = (p[5] * ay + p[9] * az + p[13]) / aw;
		float sbx = (p[0] * bx + p[8] * bz + p[12]) / bw, sby = (p[5] * by + p[9] * bz + p[13]) / bw;
		float dx = (sbx - sax) * width, dy = (sby - say) * height;
		float length = (float) Math.sqrt(dx * dx + dy * dy);
		if (length < 1.0e-6F || p[0] == 0.0F || p[5] == 0.0F) {
			return;
		}
		// glLineWidth is in the pixels beta was written for, which on a retina drawable are points: two
		// pixels at 1x is four at 2x, or the block outline comes out half as thick as it should.
		float lineWidth = Gl.lineWidth * com.periut.retrodragon.window.Window.pixelsPerPoint();
		float ox = -dy / length * lineWidth / (width * p[0]), oy = dx / length * lineWidth / (height * p[5]);
		if (bytes + 12 * Gpu.VERTEX > CAPACITY) {
			flush();
		}
		// Both windings, so the quad survives whatever face culling is on.
		for (int side = -1; side <= 1; side += 2) {
			float sx = ox * side, sy = oy * side;
			vertex(ax + sx * aw, ay + sy * aw, az, eu[a], ev[a], ec[a]);
			vertex(ax - sx * aw, ay - sy * aw, az, eu[a], ev[a], ec[a]);
			vertex(bx - sx * bw, by - sy * bw, bz, eu[b], ev[b], ec[b]);
			vertex(ax + sx * aw, ay + sy * aw, az, eu[a], ev[a], ec[a]);
			vertex(bx - sx * bw, by - sy * bw, bz, eu[b], ev[b], ec[b]);
			vertex(bx + sx * bw, by + sy * bw, bz, eu[b], ev[b], ec[b]);
		}
	}
}
