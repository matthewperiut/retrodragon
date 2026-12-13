package com.periut.retrodragon.gl;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.periut.retrodragon.RetroDragon;
import com.periut.retrodragon.gpu.Gpu;


/**
 * OpenGL 1.1 as beta and its mods call it, implemented on top of {@link Gpu}.
 *
 * <p>{@code GlPlugin} rewrites LWJGL's {@code GL11.glFoo(...)} to call the method of the same name
 * and signature here, so the public static {@code gl*} methods below <em>are</em> the game's GL.
 * State lives in this class; geometry goes to {@link Batch}; nothing reaches a driver except
 * through the backend.
 */
public final class Gl {
	// Capability bits. The low 22 are Gpu's state word, except 14 and 15: cull enabled / front face.
	static final long CULL = 1L << 14, CULL_FRONT = 1L << 15, TEXTURE = 1L << 24, LIGHTING = 1L << 25,
		FOG = 1L << 26, ALPHA_TEST = 1L << 27, NORMALIZE = 1L << 28, LIGHT0 = 1L << 32;
	/** Bits that change vertices as they are submitted rather than how a batch is drawn. */
	private static final long BAKED = LIGHTING | NORMALIZE | 0xFFL << 32;
	private static final long FACTORS = 0xFFL << Gpu.SRC_SHIFT, MASK = 15L << Gpu.MASK_SHIFT,
		DEPTH_FUNC = 7L << Gpu.DEPTH_FUNC_SHIFT;

	static long caps = Gpu.DEPTH_WRITE | MASK | 1L << Gpu.DEPTH_FUNC_SHIFT | 1L << Gpu.SRC_SHIFT;
	static int color = -1;
	static float normalX, normalY, normalZ = 1.0F, texU, texV, lineWidth = 1.0F;
	/** GL_FLAT: a primitive takes the colour of its last vertex. Beta's lit models depend on it. */
	static boolean flat;
	static final int[] viewport = new int[4];
	private static final int[] scissor = new int[4];
	private static final float[] clear = new float[4];
	private static float alphaRef, fogMode = 2.0F;
	private static final float[] U = new float[Gpu.U_SIZE];
	private static final float[] IDENTITY = { 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1 };

	// ---- matrices: modelview, projection, texture ----
	private static final float[][][] STACK = { new float[32][16], new float[4][16], new float[4][16] };
	private static final int[] TOP = new int[3];
	private static int matrixMode;
	private static boolean textureIdentity = true;
	private static final float[] scratch = new float[16], product = new float[16];

	// ---- textures ----
	private static long[] texHandle = new long[256];
	private static int[] texWidth = new int[256], texHeight = new int[256], texSampler = new int[256];
	private static int nextTexture = 1, bound, proxyWidth, proxyHeight;
	/** The block atlas (any texture terrain has been drawn with): a CPU copy of level 0, and its mip levels. */
	private static boolean[] texAtlas = new boolean[256];
	private static byte[][] texShadow = new byte[256][];
	private static int[] texLevels = new int[256];
	/** Per atlas: the tiles whose mip levels are behind level 0. They are rebuilt once, at the next terrain draw. */
	private static java.util.BitSet[] texDirty = new java.util.BitSet[256];

	// ---- the world target: world pixels per window pixel while the world is drawn offscreen ----
	private static boolean worldTarget;
	private static float worldScaleX = 1.0F, worldScaleY = 1.0F;
	private static int unpackAlignment = 4, packAlignment = 4;

	// ---- client arrays and glBegin ----
	private static FloatBuffer vertexArray, uvArray;
	private static ByteBuffer colorArray, normalArray;
	private static int vertexAt, vertexSize, vertexStride, uvAt, uvStride, colorAt, colorStride, normalAt, normalStride;
	private static boolean vertexOn, uvOn, colorOn, normalOn;
	private static ByteBuffer immediate = ByteBuffer.allocateDirect(32 * 1024).order(ByteOrder.nativeOrder());
	private static FloatBuffer immediateFloats = immediate.asFloatBuffer();
	private static int immediateMode, immediateCount;

	private record Saved(int mask, long caps, float[] uniforms, float alphaRef, float fogMode, int color,
		float[] normal, int bound, float lineWidth, int[] viewport, int[] scissor, int matrixMode, float[] clear) {
	}

	private static final ArrayDeque<Saved> ATTRIBS = new ArrayDeque<>();

	static {
		for (float[][] stack : STACK) {
			System.arraycopy(IDENTITY, 0, stack[0], 0, 16);
		}
		System.arraycopy(IDENTITY, 0, U, Gpu.U_VIEW, 16);
		U[Gpu.U_FOG + 1] = 1.0F;
		U[Gpu.U_FOG + 2] = 1.0F;
	}

	private Gl() {
	}

	// ================= what the rest of the mod calls =================

	static float[] modelview() {
		return STACK[0][TOP[0]];
	}

	static float[] projection() {
		return STACK[1][TOP[1]];
	}

	/** Whether a glPushMatrix now would push the modelview matrix, as text drawing expects. */
	static boolean modelviewPushable() {
		return matrixMode == 0 && TOP[0] + 1 < STACK[0].length;
	}

	static float[] textureMatrix() {
		return textureIdentity ? null : STACK[2][TOP[2]];
	}

	private static long state() {
		long state = caps & 0x3FFFFFL & ~(CULL | CULL_FRONT);
		return (caps & CULL) == 0 ? state : state | ((caps & CULL_FRONT) != 0 ? Gpu.CULL_FRONT : Gpu.CULL_BACK);
	}

	private static long texture() {
		return (caps & TEXTURE) != 0 ? texHandle[bound] : 0L;
	}

	private static void uniforms() {
		System.arraycopy(projection(), 0, U, Gpu.U_PROJ, 16);
		U[Gpu.U_FOG + 3] = (caps & FOG) != 0 ? fogMode : 0.0F;
		U[Gpu.U_MISC] = (caps & ALPHA_TEST) != 0 ? alphaRef : -1.0F;
		U[Gpu.U_MISC + 1] = texture() != 0L ? 1.0F : 0.0F;
	}

	static void draw(ByteBuffer vertices, int count) {
		uniforms();
		Gpu.I.draw(vertices, count, state(), texture(), sampler(), U);
	}

	/** The bound texture's sampler, sampling its mip levels when it has them and mipmaps are on. */
	private static int sampler() {
		return texLevels[bound] > 1 && com.periut.retrodragon.Settings.mipmaps() ? texSampler[bound] | Gpu.MIPMAP : texSampler[bound];
	}

	/** False while the game has colour writes masked off, as in the depth-only pass for water. */
	public static boolean writesColor() {
		return (caps & MASK) != 0;
	}

	/** The colour write mask as {@link #glColorMask} bits: 1 red, 2 green, 4 blue, 8 alpha. */
	public static int colorMask() {
		return (int) ((caps & MASK) >>> Gpu.MASK_SHIFT);
	}

	/** Terrain, under whatever state, texture and fog the game has set up for the layer. */
	public static void drawTerrain(long buffer, long rects, int[] quads, int[] bases, int draws, FloatBuffer offsets, float daylight) {
		Batch.flush();
		uniforms();
		System.arraycopy(modelview(), 0, U, Gpu.U_VIEW, 16);
		U[Gpu.U_MISC + 2] = daylight;
		if (bound != 0 && texHandle[bound] != 0L) {
			atlas(bound);
		}
		boolean filtered = com.periut.retrodragon.Settings.rgss() || (sampler() & Gpu.MIPMAP) != 0;
		// The cutout layer, filtered: cut at one half. A filtered alpha is a share of samples that are
		// visible, and beta's 0.1 draws the pixel when any one of them is, which fattens leaves and grass.
		// A hair under one half, so exactly half is kept: where two cutouts meet edge to edge, as a
		// cactus's sides do at its corners, a pixel on the seam has two of RGSS's four samples on each
		// face, and cutting both opens a see-through slit down the seam.
		if (filtered && (caps & Gpu.BLEND) == 0 && U[Gpu.U_MISC] >= 0.0F) {
			U[Gpu.U_MISC] = Math.max(U[Gpu.U_MISC], 0.49F);
		}
		U[Gpu.U_OFFSET + 2] = com.periut.retrodragon.Settings.rgss() ? 1.0F : 0.0F;
		U[Gpu.U_OFFSET + 3] = texWidth[bound] > 0 ? (float) tileSize(bound) / texWidth[bound] : 1.0F / 16.0F;
		Gpu.I.drawTerrain(buffer, rects, quads, bases, draws, offsets, state(), texture(), sampler(), U);
		U[Gpu.U_OFFSET + 2] = U[Gpu.U_OFFSET + 3] = 0.0F;
		System.arraycopy(IDENTITY, 0, U, Gpu.U_VIEW, 16);
	}

	/**
	 * The same terrain again as solid green lines (F4, see Settings.wireframe): every triangle, so merged
	 * quads show as big pairs and fans. Depth tested (less or equal) and pulled a little toward the eye so
	 * the lines sit on their faces without fighting them; no depth or blending, nothing else changed.
	 */
	public static void drawTerrainWire(long buffer, long rects, int[] quads, int[] bases, int draws, FloatBuffer offsets) {
		if (draws == 0) {
			return;
		}
		Batch.flush();
		uniforms();
		System.arraycopy(modelview(), 0, U, Gpu.U_VIEW, 16);
		float alphaRef = U[Gpu.U_MISC], factor = U[Gpu.U_OFFSET], units = U[Gpu.U_OFFSET + 1];
		U[Gpu.U_MISC] = -1.0F;
		U[Gpu.U_MISC + 3] = 1.0F;
		U[Gpu.U_OFFSET] = -1.0F;
		U[Gpu.U_OFFSET + 1] = -2.0F;
		long state = state() & ~(Gpu.BLEND | Gpu.DEPTH_WRITE | DEPTH_FUNC | Gpu.CULL_BACK | Gpu.CULL_FRONT)
			| Gpu.DEPTH_TEST | 3L << Gpu.DEPTH_FUNC_SHIFT | Gpu.POLYGON_OFFSET | Gpu.WIREFRAME;   // 3: GL_LEQUAL - 0x200
		Gpu.I.drawTerrain(buffer, rects, quads, bases, draws, offsets, state, texture(), sampler(), U);
		U[Gpu.U_MISC] = alphaRef;
		U[Gpu.U_MISC + 3] = 0.0F;
		U[Gpu.U_OFFSET] = factor;
		U[Gpu.U_OFFSET + 1] = units;
		System.arraycopy(IDENTITY, 0, U, Gpu.U_VIEW, 16);
	}

	/**
	 * Marks a texture as the block atlas the first time terrain is drawn with it, keeping a CPU copy
	 * of it from then on, and gives it mip levels whenever mipmaps are on and it has none yet.
	 */
	private static void atlas(int name) {
		if (!texAtlas[name]) {
			texAtlas[name] = true;
			ByteBuffer pixels = ByteBuffer.allocateDirect(texWidth[name] * texHeight[name] * 4);
			Gpu.I.texRead(texHandle[name], texWidth[name], texHeight[name], pixels);
			texShadow[name] = new byte[pixels.capacity()];
			pixels.get(0, texShadow[name]);
		}
		if (texLevels[name] <= 1 && com.periut.retrodragon.Settings.mipmaps()) {
			int levels = Mipmaps.levels(texWidth[name], texHeight[name], tileSize(name));
			if (levels > 1) {
				Gpu.I.texDelete(texHandle[name]);
				texHandle[name] = Gpu.I.texCreate(texWidth[name], texHeight[name], levels);
				texLevels[name] = levels;
				Gpu.I.texUpload(texHandle[name], 0, 0, texWidth[name], texHeight[name],
					ByteBuffer.allocateDirect(texShadow[name].length).put(0, texShadow[name]));
				long start = System.nanoTime();
				uploadLevels(name, 0, 0, texWidth[name], texHeight[name]);
				texDirty[name] = null;
				com.periut.retrodragon.RetroDragon.LOGGER.info("block atlas {}x{}: {} mip levels in {} ms",
					texWidth[name], texHeight[name], levels, (System.nanoTime() - start) / 1000000L);
			}
		}
		// With mipmaps off nothing reads the levels, so they wait, however long, for mipmaps to come back.
		java.util.BitSet dirty = texDirty[name];
		if (dirty != null && !dirty.isEmpty() && texLevels[name] > 1 && com.periut.retrodragon.Settings.mipmaps()) {
			long start = STATS ? System.nanoTime() : 0L;
			int tile = tileSize(name), across = (texWidth[name] + tile - 1) / tile, down = (texHeight[name] + tile - 1) / tile;
			if (dirty.cardinality() == across * down) {
				uploadLevels(name, 0, 0, texWidth[name], texHeight[name]);
			} else {
				for (int at = dirty.nextSetBit(0); at >= 0; at = dirty.nextSetBit(at)) {   // a row's run of tiles at a time
					int end = Math.min(dirty.nextClearBit(at), (at / across + 1) * across);
					uploadLevels(name, at % across * tile, at / across * tile, (end - at) * tile, tile);
					statTiles += end - at;
					at = end;
				}
			}
			dirty.clear();
			statNanos += STATS ? System.nanoTime() - start : 0L;
		}
		if (STATS && System.nanoTime() - statSince > 5_000_000_000L) {
			com.periut.retrodragon.RetroDragon.LOGGER.info("atlas {}x{} tile {}: {} uploads, {} texels, {} tiles' mips rebuilt in {} ms, over {} s",
				texWidth[name], texHeight[name], tileSize(name), statUploads, statTexels, statTiles, statNanos / 1000000L,
				(System.nanoTime() - statSince) / 1000000000L);
			statUploads = statTiles = 0;
			statTexels = statNanos = 0L;
			statSince = System.nanoTime();
		}
	}

	/** {@code -Dretrodragon.atlasStats=true}: every five seconds, what was uploaded to the block atlas and what its mips cost. */
	private static final boolean STATS = "true".equals(com.periut.retrodragon.RetroDragon.setting("atlasStats"));
	private static int statUploads, statTiles;
	private static long statTexels, statNanos, statSince = System.nanoTime();
	private static Boolean arsenic;

	private static java.lang.reflect.Field retroApiAtlasSize, retroApiSpriteSize;
	private static boolean retroApiLooked;

	/**
	 * The side of one atlas tile, in texels. Vanilla's atlas, and a texture pack's, is 16 tiles
	 * across. RetroAPI grows the atlas when mods add blocks but keeps the tile size, so a 512 atlas
	 * there can hold 16 texel tiles; it says which through AtlasExpander.
	 */
	static int tileSize(int name) {
		if (!retroApiLooked) {
			retroApiLooked = true;
			try {
				Class<?> expander = Class.forName("com.periut.retroapi.client.texture.AtlasExpander");
				retroApiAtlasSize = expander.getField("terrainAtlasSize");
				retroApiSpriteSize = expander.getField("terrainSpriteSize");
			} catch (ReflectiveOperationException | LinkageError e) {
				retroApiAtlasSize = retroApiSpriteSize = null;
			}
		}
		if (retroApiAtlasSize != null) {
			try {
				int sprite = retroApiSpriteSize.getInt(null);
				if (retroApiAtlasSize.getInt(null) == texWidth[name] && sprite > 0) {
					return sprite;
				}
			} catch (ReflectiveOperationException e) {
				retroApiAtlasSize = null;
			}
		}
		// StationAPI stitches its own atlas, as big as the sprites need, out of 16 texel cells: a 2048
		// atlas there is not 16 tiles of 128. Read as such, every animated sprite's upload rebuilt 64
		// sprites' worth of mip levels, and RGSS sampled across the sprites of one "tile".
		if (arsenic == null) {
			arsenic = net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("station-renderer-arsenic");
		}
		return arsenic ? Math.min(16, Math.max(1, texWidth[name] / 16)) : Math.max(1, texWidth[name] / 16);
	}

	/**
	 * Rebuilds every mip level of an atlas over a rectangle of level 0 that changed. Level 0 itself is
	 * uploaded again too, with colour under its transparent texels; see {@link Mipmaps}.
	 */
	private static void uploadLevels(int name, int x, int y, int width, int height) {
		int[] area = new int[4];
		int tile = tileSize(name);
		// Whole tiles, so a texel at the edge of the rectangle still sees its tile's other texels.
		int x0 = x / tile * tile, y0 = y / tile * tile;
		width = Math.min(texWidth[name], (x + width + tile - 1) / tile * tile) - x0;
		height = Math.min(texHeight[name], (y + height + tile - 1) / tile * tile) - y0;
		x = x0;
		y = y0;
		for (int level = 0; level < texLevels[name]; level++) {
			ByteBuffer pixels = Mipmaps.build(texShadow[name], texWidth[name], level, tile, x, y, width, height, area);
			Gpu.I.texUpload(texHandle[name], level, area[0], area[1], area[2], area[3], pixels);
		}
	}

	/** Keeps an atlas's CPU copy, and its mip levels, in step with an upload to level 0. */
	private static void atlasUpload(int name, int x, int y, int width, int height, ByteBuffer rgba) {
		if (!texAtlas[name]) {
			return;
		}
		byte[] shadow = texShadow[name];
		for (int row = 0; row < height; row++) {
			rgba.get(rgba.position() + row * width * 4, shadow, ((y + row) * texWidth[name] + x) * 4, width * 4);
		}
		if (STATS) {
			statUploads++;
			statTexels += (long) width * height;
		}
		if (texLevels[name] > 1 && width > 0 && height > 0) {
			// Not rebuilt here: animated textures upload a tile each, every tick, and several ticks can
			// pass in a frame. The levels are only looked at when terrain is drawn; see atlas().
			int tile = tileSize(name), across = (texWidth[name] + tile - 1) / tile;
			if (texDirty[name] == null) {
				texDirty[name] = new java.util.BitSet();
			}
			for (int row = y / tile; row <= (y + height - 1) / tile; row++) {
				texDirty[name].set(row * across + x / tile, row * across + (x + width - 1) / tile + 1);
			}
		}
	}

	/**
	 * Before the game draws the world: when render scale or FXAA asks for it, drawing moves to an
	 * offscreen target of the scaled size. Only the world goes there; the HUD and screens do not.
	 */
	public static void beginWorld() {
		int windowWidth = com.periut.retrodragon.window.Window.width(), windowHeight = com.periut.retrodragon.window.Window.height();
		float perPoint = com.periut.retrodragon.window.Window.pixelsPerPoint();
		float scale = com.periut.retrodragon.Settings.renderScale() / perPoint;   // world pixels per window pixel
		int width = Math.clamp(Math.round(windowWidth * scale), 1, 16384), height = Math.clamp(Math.round(windowHeight * scale), 1, 16384);
		if (Gpu.I == null || worldTarget || windowWidth <= 0 || windowHeight <= 0
				|| width == windowWidth && height == windowHeight && !com.periut.retrodragon.Settings.fxaa()) {
			return;
		}
		Batch.flush();
		worldTarget = true;
		worldScaleX = (float) width / windowWidth;
		worldScaleY = (float) height / windowHeight;
		Gpu.I.beginWorld(width, height);
		applyViewport();
		Gpu.I.scissor(Math.round(scissor[0] * worldScaleX), Math.round(scissor[1] * worldScaleY),
			Math.round(scissor[2] * worldScaleX), Math.round(scissor[3] * worldScaleY));
	}

	/** After the world: the target is resampled into the window, and drawing goes back there. */
	public static void endWorld() {
		if (!worldTarget) {
			return;
		}
		Batch.flush();
		boolean upscale = worldScaleX < 1.0F;
		worldTarget = false;
		worldScaleX = worldScaleY = 1.0F;
		Gpu.I.endWorld(com.periut.retrodragon.Settings.filterFor(upscale), com.periut.retrodragon.Settings.fxaa());
		applyViewport();
		Gpu.I.scissor(scissor[0], scissor[1], scissor[2], scissor[3]);
	}

	private static void applyViewport() {
		Gpu.I.viewport(Math.round(viewport[0] * worldScaleX), Math.round(viewport[1] * worldScaleY),
			Math.round(viewport[2] * worldScaleX), Math.round(viewport[3] * worldScaleY));
	}

	/** End of the game's frame: everything batched goes out and the backend presents. */
	public static void present() {
		Batch.flush();
		Gpu.I.present();
		com.periut.retrodragon.terrain.Terrain.endFrame();
	}

	private static void set(long mask, long value) {
		long next = caps & ~mask | value & mask;
		if (next != caps) {
			if (((next ^ caps) & ~BAKED) != 0) {
				Batch.flush();
			}
			caps = next;
		}
	}

	private static void uniform(int index, float value) {
		if (U[index] != value) {
			Batch.flush();
			U[index] = value;
		}
	}

	private static final Set<String> WARNED = ConcurrentHashMap.newKeySet();

	/** Fixed-function calls that have no effect on what this renderer draws. */
	public static final Set<String> NO_OPS = Set.of("glHint", "glColorMaterial", "glTexEnvi",
		"glTexEnvf", "glTexEnvfv", "glFlush", "glFinish", "glClearDepth", "glDepthRange", "glGetError", "glFrontFace",
		"glPolygonMode", "glPointSize", "glLightModeli", "glMaterialfv", "glMaterialf", "glLightf", "glLighti",
		"glActiveTexture", "glClientActiveTexture", "glMultiTexCoord2f", "glClearStencil", "glStencilMask",
		"glPushClientAttrib", "glPopClientAttrib", "glEdgeFlag", "glReadBuffer", "glDrawBuffer", "glGenerateMipmap");

	/** A GL entry point this renderer has no equivalent for; said once, then ignored. */
	public static void unimplemented(String signature) {
		if (WARNED.add(signature)) {
			RetroDragon.LOGGER.warn("{} is not supported by RetroDragon's renderer and was ignored", signature);
		}
	}

	// ================= matrices =================

	private static float[] matrix() {
		if (matrixMode == 1) {
			Batch.flush();
		} else if (matrixMode == 2) {
			textureIdentity = false;
		}
		return STACK[matrixMode][TOP[matrixMode]];
	}

	private static void multiply(float[] r) {
		float[] m = matrix();
		for (int column = 0; column < 4; column++) {
			for (int row = 0; row < 4; row++) {
				product[column * 4 + row] = m[row] * r[column * 4] + m[4 + row] * r[column * 4 + 1]
					+ m[8 + row] * r[column * 4 + 2] + m[12 + row] * r[column * 4 + 3];
			}
		}
		System.arraycopy(product, 0, m, 0, 16);
	}

	public static void glMatrixMode(int mode) {
		matrixMode = mode == 0x1701 ? 1 : mode == 0x1702 ? 2 : 0;
	}

	public static void glPushMatrix() {
		if (Lists.record(Gl::glPushMatrix)) {
			return;
		}
		float[][] stack = STACK[matrixMode];
		if (TOP[matrixMode] + 1 < stack.length) {
			System.arraycopy(stack[TOP[matrixMode]], 0, stack[++TOP[matrixMode]], 0, 16);
		}
	}

	public static void glPopMatrix() {
		if (Lists.record(Gl::glPopMatrix)) {
			return;
		}
		if (TOP[matrixMode] > 0) {
			matrix();
			TOP[matrixMode]--;
			if (matrixMode == 2) {
				textureIdentity = Arrays.equals(STACK[2][TOP[2]], IDENTITY);
			}
		}
	}

	public static void glLoadIdentity() {
		System.arraycopy(IDENTITY, 0, matrix(), 0, 16);
		if (matrixMode == 2) {
			textureIdentity = true;
		}
	}

	public static void glLoadMatrixf(FloatBuffer m) {
		m.get(m.position(), matrix(), 0, 16);
	}

	public static void glMultMatrixf(FloatBuffer m) {
		m.get(m.position(), scratch, 0, 16);
		multiply(scratch);
	}

	public static void glTranslatef(float x, float y, float z) {
		if (Lists.recording()) {
			Lists.record(new Lists.Translate(x, y, z));
			return;
		}
		float[] m = matrix();
		for (int row = 0; row < 4; row++) {
			m[12 + row] += m[row] * x + m[4 + row] * y + m[8 + row] * z;
		}
	}

	public static void glTranslated(double x, double y, double z) {
		glTranslatef((float) x, (float) y, (float) z);
	}

	public static void glScalef(float x, float y, float z) {
		if (Lists.recording() && Lists.record(() -> glScalef(x, y, z))) {
			return;
		}
		float[] m = matrix();
		for (int row = 0; row < 4; row++) {
			m[row] *= x;
			m[4 + row] *= y;
			m[8 + row] *= z;
		}
	}

	public static void glScaled(double x, double y, double z) {
		glScalef((float) x, (float) y, (float) z);
	}

	public static void glRotatef(float angle, float x, float y, float z) {
		if (Lists.recording() && Lists.record(() -> glRotatef(angle, x, y, z))) {
			return;
		}
		float length = (float) Math.sqrt(x * x + y * y + z * z);
		if (length == 0.0F) {
			return;
		}
		float ax = x / length, ay = y / length, az = z / length;
		double radians = Math.toRadians(angle);
		float c = (float) Math.cos(radians), s = (float) Math.sin(radians), t = 1.0F - c;
		float[] r = scratch;
		r[0] = ax * ax * t + c;
		r[1] = ay * ax * t + az * s;
		r[2] = az * ax * t - ay * s;
		r[4] = ax * ay * t - az * s;
		r[5] = ay * ay * t + c;
		r[6] = az * ay * t + ax * s;
		r[8] = ax * az * t + ay * s;
		r[9] = ay * az * t - ax * s;
		r[10] = az * az * t + c;
		r[3] = r[7] = r[11] = r[12] = r[13] = r[14] = 0.0F;
		r[15] = 1.0F;
		multiply(r);
	}

	public static void glRotated(double angle, double x, double y, double z) {
		glRotatef((float) angle, (float) x, (float) y, (float) z);
	}

	public static void glOrtho(double left, double right, double bottom, double top, double near, double far) {
		float[] r = scratch;
		Arrays.fill(r, 0.0F);
		r[0] = (float) (2.0 / (right - left));
		r[5] = (float) (2.0 / (top - bottom));
		r[10] = (float) (-2.0 / (far - near));
		r[12] = (float) (-(right + left) / (right - left));
		r[13] = (float) (-(top + bottom) / (top - bottom));
		r[14] = (float) (-(far + near) / (far - near));
		r[15] = 1.0F;
		multiply(r);
	}

	public static void glFrustum(double left, double right, double bottom, double top, double near, double far) {
		float[] r = scratch;
		Arrays.fill(r, 0.0F);
		r[0] = (float) (2.0 * near / (right - left));
		r[5] = (float) (2.0 * near / (top - bottom));
		r[8] = (float) ((right + left) / (right - left));
		r[9] = (float) ((top + bottom) / (top - bottom));
		r[10] = (float) (-(far + near) / (far - near));
		r[11] = -1.0F;
		r[14] = (float) (-2.0 * far * near / (far - near));
		multiply(r);
	}

	// ================= state =================

	private static long capability(int cap) {
		return switch (cap) {
			case 0x0BE2 -> Gpu.BLEND;
			case 0x0B71 -> Gpu.DEPTH_TEST;
			case 0x0B44 -> CULL;
			case 0x0DE1 -> TEXTURE;
			case 0x0B50 -> LIGHTING;
			case 0x8037 -> Gpu.POLYGON_OFFSET;
			case 0x0B60 -> FOG;
			case 0x0BC0 -> ALPHA_TEST;
			case 0x0C11 -> Gpu.SCISSOR;
			case 0x0BA1, 0x803A -> NORMALIZE;   // GL_NORMALIZE, and GL_RESCALE_NORMAL, which is the same for uniform scales
			default -> cap >= 0x4000 && cap < 0x4008 ? LIGHT0 << cap - 0x4000 : 0L;
		};
	}

	public static void glEnable(int cap) {
		if (!(Lists.recording() && Lists.record(() -> glEnable(cap)))) {
			set(capability(cap), -1L);
		}
	}

	public static void glDisable(int cap) {
		if (!(Lists.recording() && Lists.record(() -> glDisable(cap)))) {
			set(capability(cap), 0L);
		}
	}

	public static boolean glIsEnabled(int cap) {
		return (caps & capability(cap)) != 0;
	}

	public static void glBlendFunc(int source, int destination) {
		if (!(Lists.recording() && Lists.record(() -> glBlendFunc(source, destination)))) {
			set(FACTORS, (long) Gpu.blendFactor(source) << Gpu.SRC_SHIFT | (long) Gpu.blendFactor(destination) << Gpu.DST_SHIFT);
		}
	}

	public static void glBlendFuncSeparate(int source, int destination, int sourceAlpha, int destinationAlpha) {
		glBlendFunc(source, destination);
	}

	public static void glDepthMask(boolean write) {
		set(Gpu.DEPTH_WRITE, write ? -1L : 0L);
	}

	public static void glDepthFunc(int function) {
		set(DEPTH_FUNC, (long) (function & 7) << Gpu.DEPTH_FUNC_SHIFT);
	}

	public static void glCullFace(int face) {
		set(CULL_FRONT, face == 0x0404 ? -1L : 0L);
	}

	public static void glColorMask(boolean r, boolean g, boolean b, boolean a) {
		set(MASK, (long) ((r ? 1 : 0) | (g ? 2 : 0) | (b ? 4 : 0) | (a ? 8 : 0)) << Gpu.MASK_SHIFT);
	}

	public static void glAlphaFunc(int function, float reference) {
		// Only GL_GREATER is modelled, which is the only comparison beta (and nearly every mod) uses.
		if (alphaRef != reference) {
			Batch.flush();
			alphaRef = reference;
		}
	}

	public static void glPolygonOffset(float factor, float units) {
		uniform(Gpu.U_OFFSET, factor);
		uniform(Gpu.U_OFFSET + 1, units);
	}

	public static void glShadeModel(int mode) {
		flat = mode == 0x1D00;
	}

	public static void glLineWidth(float width) {
		lineWidth = width;
	}

	public static void glViewport(int x, int y, int width, int height) {
		if (viewport[0] != x || viewport[1] != y || viewport[2] != width || viewport[3] != height) {
			Batch.flush();
			viewport[0] = x;
			viewport[1] = y;
			viewport[2] = width;
			viewport[3] = height;
			applyViewport();
		}
	}

	public static void glScissor(int x, int y, int width, int height) {
		Batch.flush();
		scissor[0] = x;
		scissor[1] = y;
		scissor[2] = width;
		scissor[3] = height;
		Gpu.I.scissor(Math.round(x * worldScaleX), Math.round(y * worldScaleY),
			Math.round(width * worldScaleX), Math.round(height * worldScaleY));
	}

	public static void glClearColor(float r, float g, float b, float a) {
		clear[0] = r;
		clear[1] = g;
		clear[2] = b;
		clear[3] = a;
	}

	public static void glClear(int mask) {
		Batch.flush();
		Gpu.I.clear((mask & 0x4000) != 0, (mask & 0x100) != 0, clear[0], clear[1], clear[2], clear[3]);
	}

	public static void glPushAttrib(int mask) {
		ATTRIBS.push(new Saved(mask, caps, U.clone(), alphaRef, fogMode, color,
			new float[] { normalX, normalY, normalZ }, bound, lineWidth, viewport.clone(), scissor.clone(),
			matrixMode, clear.clone()));
	}

	public static void glPopAttrib() {
		Saved saved = ATTRIBS.poll();
		if (saved == null) {
			return;
		}
		Batch.flush();
		int mask = saved.mask;
		long restore = 0L;
		if ((mask & 0x2000) != 0) {   // enable
			restore |= Gpu.BLEND | Gpu.DEPTH_TEST | CULL | Gpu.POLYGON_OFFSET | Gpu.SCISSOR | TEXTURE | FOG | ALPHA_TEST | BAKED;
		}
		if ((mask & 0x4000) != 0) {   // colour buffer
			restore |= Gpu.BLEND | FACTORS | MASK | ALPHA_TEST;
			alphaRef = saved.alphaRef;
			System.arraycopy(saved.clear, 0, clear, 0, 4);
		}
		if ((mask & 0x100) != 0) {   // depth buffer
			restore |= Gpu.DEPTH_TEST | DEPTH_FUNC | Gpu.DEPTH_WRITE;
		}
		if ((mask & 0x8) != 0) {   // polygon
			restore |= CULL | CULL_FRONT | Gpu.POLYGON_OFFSET;
			System.arraycopy(saved.uniforms, Gpu.U_OFFSET, U, Gpu.U_OFFSET, 2);
		}
		if ((mask & 0x40000) != 0) {   // texture
			restore |= TEXTURE;
			bound = saved.bound;
		}
		if ((mask & 0x1) != 0) {   // current
			color = saved.color;
			normalX = saved.normal[0];
			normalY = saved.normal[1];
			normalZ = saved.normal[2];
		}
		if ((mask & 0x80) != 0) {   // fog
			restore |= FOG;
			fogMode = saved.fogMode;
			System.arraycopy(saved.uniforms, Gpu.U_FOG_COLOR, U, Gpu.U_FOG_COLOR, 7);
		}
		if ((mask & 0x40) != 0) {   // lighting
			restore |= BAKED;
		}
		if ((mask & 0x4) != 0) {   // line
			lineWidth = saved.lineWidth;
		}
		if ((mask & 0x800) != 0) {   // viewport
			glViewport(saved.viewport[0], saved.viewport[1], saved.viewport[2], saved.viewport[3]);
		}
		if ((mask & 0x80000) != 0) {   // scissor
			restore |= Gpu.SCISSOR;
			glScissor(saved.scissor[0], saved.scissor[1], saved.scissor[2], saved.scissor[3]);
		}
		if ((mask & 0x1000) != 0) {   // transform
			matrixMode = saved.matrixMode;
		}
		set(restore, saved.caps);
	}

	// ================= fog and light =================

	public static void glFogi(int name, int value) {
		if (name == 0x0B65) {   // mode: linear, exp, exp2
			float mode = value == 0x2601 ? 1.0F : value == 0x0800 ? 2.0F : 3.0F;
			if (mode != fogMode) {
				Batch.flush();
				fogMode = mode;
			}
		} else {
			glFogf(name, value);
		}
	}

	public static void glFogf(int name, float value) {
		switch (name) {
			case 0x0B63 -> uniform(Gpu.U_FOG, value);
			case 0x0B64 -> uniform(Gpu.U_FOG + 1, value);
			case 0x0B62 -> uniform(Gpu.U_FOG + 2, value);
			case 0x0B65 -> glFogi(name, (int) value);
			default -> {
			}
		}
	}

	public static void glFogfv(int name, FloatBuffer values) {
		if (name == 0x0B66 && values.remaining() >= 3) {
			for (int i = 0; i < 3; i++) {
				uniform(Gpu.U_FOG_COLOR + i, values.get(values.position() + i));
			}
		} else if (values.hasRemaining()) {
			glFogf(name, values.get(values.position()));
		}
	}

	public static void glLightfv(int light, int name, FloatBuffer values) {
		int index = light - 0x4000, at = values.position();
		if (index < 0 || index > 7 || values.remaining() < 3) {
			return;
		}
		float[] l = Lighting.LIGHTS[index];
		float x = values.get(at), y = values.get(at + 1), z = values.get(at + 2);
		switch (name) {
			case 0x1203 -> {   // position: a direction, carried into eye space by the modelview of the moment
				float[] m = modelview();
				float ex = m[0] * x + m[4] * y + m[8] * z, ey = m[1] * x + m[5] * y + m[9] * z,
					ez = m[2] * x + m[6] * y + m[10] * z;
				float length = (float) Math.sqrt(ex * ex + ey * ey + ez * ez);
				if (length > 0.0F) {
					l[0] = ex / length;
					l[1] = ey / length;
					l[2] = ez / length;
				}
			}
			case 0x1201 -> {
				l[3] = x;
				l[4] = y;
				l[5] = z;
			}
			case 0x1200 -> {
				l[6] = x;
				l[7] = y;
				l[8] = z;
			}
			default -> {
			}
		}
	}

	public static void glLightModelfv(int name, FloatBuffer values) {
		if (name == 0x0B53 && values.remaining() >= 3) {
			values.get(values.position(), Lighting.AMBIENT, 0, 3);
		}
	}

	// ================= current vertex attributes, glBegin =================

	private static int channel(float value) {
		return value <= 0.0F ? 0 : value >= 1.0F ? 255 : (int) (value * 255.0F + 0.5F);
	}

	public static void glColor4f(float r, float g, float b, float a) {
		int packed = channel(r) | channel(g) << 8 | channel(b) << 16 | channel(a) << 24;
		if (Lists.recording()) {
			Lists.record(new Lists.Color(packed));
		} else {
			color = packed;
		}
	}

	public static void glColor3f(float r, float g, float b) {
		glColor4f(r, g, b, 1.0F);
	}

	public static void glColor4d(double r, double g, double b, double a) {
		glColor4f((float) r, (float) g, (float) b, (float) a);
	}

	public static void glColor3d(double r, double g, double b) {
		glColor4f((float) r, (float) g, (float) b, 1.0F);
	}

	public static void glColor4ub(byte r, byte g, byte b, byte a) {
		glColor4f((r & 0xFF) / 255.0F, (g & 0xFF) / 255.0F, (b & 0xFF) / 255.0F, (a & 0xFF) / 255.0F);
	}

	public static void glColor3ub(byte r, byte g, byte b) {
		glColor4ub(r, g, b, (byte) -1);
	}

	public static void glNormal3f(float x, float y, float z) {
		if (!(Lists.recording() && Lists.record(() -> glNormal3f(x, y, z)))) {
			normalX = x;
			normalY = y;
			normalZ = z;
		}
	}

	public static void glTexCoord2f(float u, float v) {
		texU = u;
		texV = v;
	}

	public static void glTexCoord2d(double u, double v) {
		glTexCoord2f((float) u, (float) v);
	}

	public static void glBegin(int mode) {
		immediateMode = mode;
		immediateCount = 0;
	}

	public static void glVertex3f(float x, float y, float z) {
		int at = immediateCount++ * 32;
		if (at + 32 > immediate.capacity()) {
			immediate = ByteBuffer.allocateDirect(immediate.capacity() * 2).order(ByteOrder.nativeOrder())
				.put(0, immediate, 0, at);
			immediateFloats = immediate.asFloatBuffer();
		}
		immediate.putFloat(at, x).putFloat(at + 4, y).putFloat(at + 8, z).putFloat(at + 12, texU)
			.putFloat(at + 16, texV).putInt(at + 20, color).put(at + 24, (byte) (normalX * 127.0F))
			.put(at + 25, (byte) (normalY * 127.0F)).put(at + 26, (byte) (normalZ * 127.0F));
	}

	public static void glVertex3d(double x, double y, double z) {
		glVertex3f((float) x, (float) y, (float) z);
	}

	public static void glVertex2f(float x, float y) {
		glVertex3f(x, y, 0.0F);
	}

	public static void glVertex2d(double x, double y) {
		glVertex3f((float) x, (float) y, 0.0F);
	}

	public static void glVertex2i(int x, int y) {
		glVertex3f(x, y, 0.0F);
	}

	public static void glEnd() {
		geometry(immediateMode, immediateCount, immediateFloats, 0, 3, 8, immediateFloats, 3, 8,
			immediate, 20, 32, immediate, 24, 32);
		immediateCount = 0;
	}

	private static void geometry(int mode, int count, FloatBuffer position, int positionAt, int positionSize,
			int positionStride, FloatBuffer uv, int uvAt, int uvStride, ByteBuffer colour, int colourAt,
			int colourStride, ByteBuffer normal, int normalAt, int normalStride) {
		if (Lists.recording()) {
			Lists.capture(mode, count, position, positionAt, positionSize, positionStride, uv, uvAt, uvStride,
				colour, colourAt, colourStride, normal, normalAt, normalStride);
		} else {
			Batch.submit(mode, count, position, positionAt, positionSize, positionStride, uv, uvAt, uvStride,
				colour, colourAt, colourStride, normal, normalAt, normalStride);
		}
	}

	// ================= client arrays (how beta's Tessellator draws) =================
	// Strides are kept in the units each buffer counts in: floats for positions and texture
	// coordinates, bytes for colours and normals.

	public static void glVertexPointer(int size, int type, int stride, FloatBuffer pointer) {
		vertexArray = type == 0x1406 ? pointer : null;
		vertexAt = pointer.position();
		vertexSize = size;
		vertexStride = stride == 0 ? size : stride / 4;
	}

	public static void glVertexPointer(int size, int type, int stride, ByteBuffer pointer) {
		glVertexPointer(size, type, stride, pointer.asFloatBuffer());
	}

	public static void glTexCoordPointer(int size, int type, int stride, FloatBuffer pointer) {
		uvArray = type == 0x1406 && size >= 2 ? pointer : null;
		uvAt = pointer.position();
		uvStride = stride == 0 ? size : stride / 4;
	}

	public static void glTexCoordPointer(int size, int type, int stride, ByteBuffer pointer) {
		glTexCoordPointer(size, type, stride, pointer.asFloatBuffer());
	}

	public static void glColorPointer(int size, int type, int stride, ByteBuffer pointer) {
		colorArray = type == 0x1401 && size == 4 ? pointer : null;
		colorAt = pointer.position();
		colorStride = stride == 0 ? 4 : stride;
	}

	public static void glNormalPointer(int type, int stride, ByteBuffer pointer) {
		normalArray = type == 0x1400 ? pointer : null;
		normalAt = pointer.position();
		normalStride = stride == 0 ? 3 : stride;
	}

	public static void glEnableClientState(int array) {
		clientState(array, true);
	}

	public static void glDisableClientState(int array) {
		clientState(array, false);
	}

	private static void clientState(int array, boolean on) {
		switch (array) {
			case 0x8074 -> vertexOn = on;
			case 0x8078 -> uvOn = on;
			case 0x8076 -> colorOn = on;
			case 0x8075 -> normalOn = on;
			default -> {
			}
		}
	}

	public static void glDrawArrays(int mode, int first, int count) {
		if (!vertexOn || vertexArray == null) {
			return;
		}
		geometry(mode, count, vertexArray, vertexAt + first * vertexStride, vertexSize, vertexStride,
			uvOn ? uvArray : null, uvAt + first * uvStride, uvStride,
			colorOn ? colorArray : null, colorAt + first * colorStride, colorStride,
			normalOn ? normalArray : null, normalAt + first * normalStride, normalStride);
	}

	// ================= display lists =================

	public static int glGenLists(int count) {
		return Lists.generate(count);
	}

	public static void glNewList(int list, int mode) {
		Lists.begin(list);
	}

	public static void glEndList() {
		Lists.end();
	}

	public static void glCallList(int list) {
		if (!(Lists.recording() && Lists.record(() -> glCallList(list)))) {
			Lists.call(list);
		}
	}

	public static void glCallLists(IntBuffer lists) {
		for (int i = lists.position(); i < lists.limit(); i++) {
			glCallList(lists.get(i));
		}
	}

	public static void glDeleteLists(int list, int count) {
		Lists.delete(list, count);
	}

	// ================= textures =================

	public static int glGenTextures() {
		if (nextTexture == texHandle.length) {
			texHandle = Arrays.copyOf(texHandle, nextTexture * 2);
			texWidth = Arrays.copyOf(texWidth, nextTexture * 2);
			texHeight = Arrays.copyOf(texHeight, nextTexture * 2);
			texSampler = Arrays.copyOf(texSampler, nextTexture * 2);
			texAtlas = Arrays.copyOf(texAtlas, nextTexture * 2);
			texShadow = Arrays.copyOf(texShadow, nextTexture * 2);
			texLevels = Arrays.copyOf(texLevels, nextTexture * 2);
			texDirty = Arrays.copyOf(texDirty, nextTexture * 2);
		}
		texSampler[nextTexture] = Gpu.MAG_LINEAR | Gpu.MIN_LINEAR;
		return nextTexture++;
	}

	public static void glGenTextures(IntBuffer names) {
		for (int i = names.position(); i < names.limit(); i++) {
			names.put(i, glGenTextures());
		}
	}

	public static void glDeleteTextures(int name) {
		if (name > 0 && name < nextTexture && texHandle[name] != 0L) {
			Batch.flush();
			Gpu.I.texDelete(texHandle[name]);
			texHandle[name] = 0L;
			texWidth[name] = texHeight[name] = 0;
			texAtlas[name] = false;
			texShadow[name] = null;
			texLevels[name] = 0;
			texDirty[name] = null;
		}
	}

	public static void glDeleteTextures(IntBuffer names) {
		for (int i = names.position(); i < names.limit(); i++) {
			glDeleteTextures(names.get(i));
		}
	}

	public static void glBindTexture(int target, int name) {
		if (target != 0x0DE1 || Lists.recording() && Lists.record(() -> glBindTexture(target, name)) || name == bound) {
			return;
		}
		Batch.flush();
		bound = name > 0 && name < nextTexture ? name : 0;
	}

	public static void glTexParameteri(int target, int name, int value) {
		if (target != 0x0DE1) {
			return;
		}
		int sampler = texSampler[bound];
		switch (name) {
			case 0x2800 -> sampler = sampler & ~Gpu.MAG_LINEAR | ((value & 1) != 0 ? Gpu.MAG_LINEAR : 0);
			case 0x2801 -> sampler = sampler & ~Gpu.MIN_LINEAR | ((value & 1) != 0 ? Gpu.MIN_LINEAR : 0);
			case 0x2802, 0x2803 -> sampler = sampler & ~Gpu.CLAMP | (value != 0x2901 ? Gpu.CLAMP : 0);
			default -> {
			}
		}
		if (sampler != texSampler[bound]) {
			Batch.flush();
			texSampler[bound] = sampler;
		}
	}

	public static void glTexParameterf(int target, int name, float value) {
		glTexParameteri(target, name, (int) value);
	}

	public static void glPixelStorei(int name, int value) {
		if (name == 0x0CF5) {
			unpackAlignment = value;
		} else if (name == 0x0D05) {
			packAlignment = value;
		}
	}

	public static void glTexImage2D(int target, int level, int internalFormat, int width, int height, int border,
			int format, int type, ByteBuffer pixels) {
		texImage(target, level, width, height, format, type, pixels);
	}

	public static void glTexImage2D(int target, int level, int internalFormat, int width, int height, int border,
			int format, int type, IntBuffer pixels) {
		texImage(target, level, width, height, format, type, Pixels.bytes(pixels));
	}

	private static void texImage(int target, int level, int width, int height, int format, int type, ByteBuffer pixels) {
		if (target == 0x8064) {   // proxy: "would this size work?"
			boolean fits = width <= MAX_TEXTURE_SIZE && height <= MAX_TEXTURE_SIZE;
			proxyWidth = fits ? width : 0;
			proxyHeight = fits ? height : 0;
		}
		if (target != 0x0DE1 || level != 0 || bound == 0 || width <= 0 || height <= 0) {
			return;   // the game's own mip levels are ignored; the block atlas gets RetroDragon's (Mipmaps)
		}
		Batch.flush();
		if (texHandle[bound] == 0L || texWidth[bound] != width || texHeight[bound] != height) {
			if (texHandle[bound] != 0L) {
				Gpu.I.texDelete(texHandle[bound]);
			}
			texHandle[bound] = Gpu.I.texCreate(width, height);
			texWidth[bound] = width;
			texHeight[bound] = height;
			if (texAtlas[bound]) {   // a new size: the copy starts over, and the levels are rebuilt at the next terrain draw
				texShadow[bound] = new byte[width * height * 4];
				texLevels[bound] = 0;
				texDirty[bound] = null;
			}
		}
		if (pixels != null) {
			ByteBuffer rgba = Pixels.unpack(format, type, width, height, pixels, unpackAlignment);
			Gpu.I.texUpload(texHandle[bound], 0, 0, width, height, rgba);
			atlasUpload(bound, 0, 0, width, height, rgba);
		}
	}

	public static void glTexSubImage2D(int target, int level, int x, int y, int width, int height, int format,
			int type, ByteBuffer pixels) {
		texSubImage(target, level, x, y, width, height, format, type, pixels);
	}

	public static void glTexSubImage2D(int target, int level, int x, int y, int width, int height, int format,
			int type, IntBuffer pixels) {
		texSubImage(target, level, x, y, width, height, format, type, Pixels.bytes(pixels));
	}

	private static void texSubImage(int target, int level, int x, int y, int width, int height, int format,
			int type, ByteBuffer pixels) {
		if (target != 0x0DE1 || level != 0 || texHandle[bound] == 0L || x < 0 || y < 0
				|| x + width > texWidth[bound] || y + height > texHeight[bound]) {
			return;
		}
		Batch.flush();
		ByteBuffer rgba = Pixels.unpack(format, type, width, height, pixels, unpackAlignment);
		Gpu.I.texUpload(texHandle[bound], x, y, width, height, rgba);
		atlasUpload(bound, x, y, width, height, rgba);
	}

	public static void glCopyTexSubImage2D(int target, int level, int xOffset, int yOffset, int x, int y,
			int width, int height) {
		if (target == 0x0DE1 && level == 0 && texHandle[bound] != 0L) {
			Batch.flush();
			Gpu.I.copyToTexture(texHandle[bound], xOffset, yOffset, x, y, width, height);
		}
	}

	public static int glGetTexLevelParameteri(int target, int level, int name) {
		boolean proxy = target == 0x8064;
		if (level != 0 || !proxy && target != 0x0DE1) {
			return 0;
		}
		return name == 0x1000 ? proxy ? proxyWidth : texWidth[bound]
			: name == 0x1001 ? proxy ? proxyHeight : texHeight[bound] : 0;
	}

	public static void glReadPixels(int x, int y, int width, int height, int format, int type, ByteBuffer pixels) {
		Batch.flush();
		ByteBuffer rgba = Pixels.scratch(width * height * 4);
		Gpu.I.readPixels(x, y, width, height, rgba);
		Pixels.pack(rgba, format, width, height, pixels, packAlignment);
	}

	// ================= queries =================

	/** What every GPU this can run on manages; atlases larger than this are a mod's problem to split. */
	private static final int MAX_TEXTURE_SIZE = 8192;

	public static int glGetInteger(int name) {
		return switch (name) {
			case 0x0D33 -> MAX_TEXTURE_SIZE;
			case 0x8069 -> bound;
			case 0x0BA0 -> 0x1700 + matrixMode;
			default -> 0;
		};
	}

	public static void glGetIntegerv(int name, IntBuffer values) {
		if (name == 0x0BA2 && values.remaining() >= 4) {
			values.put(values.position(), viewport);
		} else if (values.hasRemaining()) {
			values.put(values.position(), glGetInteger(name));
		}
	}

	public static void glGetFloatv(int name, FloatBuffer values) {
		float[] source = switch (name) {
			case 0x0BA6 -> modelview();
			case 0x0BA7 -> projection();
			case 0x0BA8 -> STACK[2][TOP[2]];
			default -> null;
		};
		if (source != null && values.remaining() >= 16) {
			values.put(values.position(), source);
		}
	}

	public static String glGetString(int name) {
		return switch (name) {
			case 0x1F00 -> "RetroDragon";
			case 0x1F01 -> Gpu.I.name();
			case 0x1F02 -> "4.6 RetroDragon";
			default -> "";
		};
	}
}
