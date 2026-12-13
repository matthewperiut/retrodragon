package com.periut.retrodragon.gpu;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;

/**
 * Everything the renderer asks of a graphics API. Two implementations: {@link GlGpu} (OpenGL 3.3+
 * core, with 4.4+ extras when the driver has them) and {@link MetalGpu}.
 *
 * <p>All of beta's fixed-function behaviour lives above this line, in {@code gl/}; a backend only
 * uploads textures and buffers and draws triangles with a state word and a uniform block.
 */
public abstract class Gpu {
	/** The live backend. Null in legacy mode, where the game talks to the driver itself. */
	public static Gpu I;

	// ---- state word ----
	public static final long BLEND = 1L;
	public static final int SRC_SHIFT = 1, DST_SHIFT = 5;        // 4 bits each, see blendFactor()
	public static final long DEPTH_TEST = 1L << 9;
	public static final int DEPTH_FUNC_SHIFT = 10;               // 3 bits, GL func - 0x200
	public static final long DEPTH_WRITE = 1L << 13;
	public static final long CULL_BACK = 1L << 14, CULL_FRONT = 1L << 15;
	public static final int MASK_SHIFT = 16;                     // 4 bits: r g b a
	public static final long POLYGON_OFFSET = 1L << 20;
	public static final long SCISSOR = 1L << 21;
	/** Triangles as lines (GL polygon mode, Metal triangle fill mode). Only the terrain wireframe sets it. */
	public static final long WIREFRAME = 1L << 22;

	// ---- sampler word ----
	public static final int MAG_LINEAR = 1, MIN_LINEAR = 2, CLAMP = 4, MIPMAP = 8;

	// ---- uniform block, in floats; the shaders declare the same thing as vec4 u[12] ----
	public static final int U_PROJ = 0, U_VIEW = 16, U_FOG_COLOR = 32;
	/** start, end, density, mode (0 off, 1 linear, 2 exp, 3 exp2). */
	public static final int U_FOG = 36;
	/** alpha-test reference (negative = off), textured (0/1), terrain daylight, wireframe colour (0/1: solid green, nothing else read). */
	public static final int U_MISC = 40;
	/** polygon offset factor and units (not read by any shader); RGSS on terrain (0/1), atlas tile size in uv (above 0 only while terrain is drawn). */
	public static final int U_OFFSET = 44;
	public static final int U_SIZE = 48;

	/** Bytes per immediate vertex: position f32x3, uv f32x2, colour rgba8. */
	public static final int VERTEX = 24;
	/**
	 * Bytes per terrain vertex: position i16x3 (1/1024 block), slot u16, place in the quad's texture
	 * rectangle u16x2 (1/2048 of the rectangle, so past 2048 on a merged quad), rgb + night u8.
	 */
	public static final int TERRAIN_VERTEX = 16;
	/**
	 * Bytes per terrain quad beside its four vertices: its rectangle of the atlas, min u v then max
	 * u v, as unorm16x4. It lives in a buffer of its own, found by vertex number / 4, since all four
	 * corners would only repeat it. See {@code terrain.Greedy}.
	 */
	public static final int TERRAIN_RECT = 8;
	/** A meshed quad as the mesher hands it over: the vertices of all a layer's quads, then their rectangles. */
	public static final int TERRAIN_QUAD = 4 * TERRAIN_VERTEX + TERRAIN_RECT;

	/** GL blend factor to the 4-bit code the state word carries. */
	public static int blendFactor(int gl) {
		return gl <= 1 ? gl : gl >= 0x300 && gl <= 0x308 ? gl - 0x300 + 2 : 1;
	}

	public abstract String name();

	/** The drawable changed size, in pixels. */
	public abstract void resize(int width, int height);

	public abstract void vsync(boolean on);

	public abstract void present();

	public abstract void clear(boolean color, boolean depth, float r, float g, float b, float a);

	public abstract void viewport(int x, int y, int width, int height);

	public abstract void scissor(int x, int y, int width, int height);

	public final long texCreate(int width, int height) {
		return texCreate(width, height, 1);
	}

	/** RGBA8 with {@code levels} mip levels, level 0 included. */
	public abstract long texCreate(int width, int height, int levels);

	public final void texUpload(long tex, int x, int y, int width, int height, ByteBuffer rgba) {
		texUpload(tex, 0, x, y, width, height, rgba);
	}

	public abstract void texUpload(long tex, int level, int x, int y, int width, int height, ByteBuffer rgba);

	/** Level 0 back into {@code rgba}, top row first, as it was uploaded. */
	public abstract void texRead(long tex, int width, int height, ByteBuffer rgba);

	/**
	 * Sends drawing to an offscreen world target of {@code width} x {@code height} pixels until
	 * {@link #endWorld}. Viewports and scissors arrive already scaled to it.
	 */
	public abstract void beginWorld(int width, int height);

	/**
	 * Back to the window, which receives the world target resampled to its size: {@code filter} 0
	 * nearest, 1 bilinear (box-averaged when shrinking), 2 bicubic; with {@code fxaa}, FXAA instead.
	 * The window's depth is cleared, so what is drawn next is not hidden by stale depth.
	 */
	public abstract void endWorld(int filter, boolean fxaa);

	public abstract void texDelete(long tex);

	/** Non-indexed triangles of {@link #VERTEX}-byte vertices, already in eye space. */
	public abstract void draw(ByteBuffer vertices, int count, long state, long tex, int sampler, float[] uniforms);

	/** Rows bottom-up, RGBA8, as glReadPixels gives them. */
	public abstract void readPixels(int x, int y, int width, int height, ByteBuffer rgba);

	/** glCopyTexSubImage2D: framebuffer rectangle (GL coordinates) into a texture. */
	public abstract void copyToTexture(long tex, int dx, int dy, int x, int y, int width, int height);

	public abstract long bufCreate(long bytes);

	public abstract void bufUpload(long buf, long offset, ByteBuffer data);

	public abstract void bufCopy(long from, long to, long bytes);

	public abstract void bufDelete(long buf);

	/**
	 * Indexed quads out of the terrain arena: draw {@code i} covers {@code quads[i]} quads starting
	 * at vertex {@code bases[i]}, with quad {@code bases[i] / 4}'s rectangle in {@code rects}.
	 * {@code offsets} holds one xyz_ per section slot, camera-relative.
	 */
	public abstract void drawTerrain(long buf, long rects, int[] quads, int[] bases, int draws, FloatBuffer offsets,
		long state, long tex, int sampler, float[] uniforms);

	public abstract void destroy();


	/** 0 1 2, 0 2 3 for every quad. */
	static int[] quadIndexPattern(int quads) {
		int[] indices = new int[quads * 6];
		for (int q = 0; q < quads; q++) {
			int i = q * 6, v = q * 4;
			indices[i] = v;
			indices[i + 1] = v + 1;
			indices[i + 2] = v + 2;
			indices[i + 3] = v;
			indices[i + 4] = v + 2;
			indices[i + 5] = v + 3;
		}
		return indices;
	}
}
