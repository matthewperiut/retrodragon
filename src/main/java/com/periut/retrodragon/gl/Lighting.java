package com.periut.retrodragon.gl;

/**
 * Fixed-function lighting, per vertex, as beta uses it: directional lights, a global ambient term
 * and the vertex colour as the material (GL_COLOR_MATERIAL, which beta never turns off).
 */
final class Lighting {
	/** Per light: eye-space direction xyz, diffuse rgb, ambient rgb. */
	static final float[][] LIGHTS = new float[8][9];
	static final float[] AMBIENT = { 0.2F, 0.2F, 0.2F };

	static {
		LIGHTS[0][3] = LIGHTS[0][4] = LIGHTS[0][5] = 1.0F;
		for (float[] light : LIGHTS) {
			light[2] = 1.0F;
		}
	}

	/** The normal matrix (inverse transpose of the modelview's 3x3) for the submit in progress. */
	private static final float[] N = new float[9];
	private static boolean normalize;

	// Consecutive vertices nearly always share a normal, so the last result is kept.
	private static int lastNormal;
	private static boolean cached;
	private static float red, green, blue;

	private Lighting() {
	}

	/**
	 * Before a lit submit. Normals are only brought back to unit length when the game asked for it
	 * (GL_NORMALIZE or GL_RESCALE_NORMAL); beta leaves both off for some scaled models, and their
	 * over-bright look is how they are meant to appear.
	 */
	static void begin(float[] m, boolean renormalize) {
		cached = false;
		normalize = renormalize;
		float a = m[0], b = m[4], c = m[8], d = m[1], e = m[5], f = m[9], g = m[2], h = m[6], i = m[10];
		float determinant = a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g);
		float scale = determinant == 0.0F ? 0.0F : 1.0F / determinant;
		N[0] = (e * i - f * h) * scale;
		N[1] = (f * g - d * i) * scale;
		N[2] = (d * h - e * g) * scale;
		N[3] = (c * h - b * i) * scale;
		N[4] = (a * i - c * g) * scale;
		N[5] = (b * g - a * h) * scale;
		N[6] = (b * f - c * e) * scale;
		N[7] = (c * d - a * f) * scale;
		N[8] = (a * e - b * d) * scale;
	}

	/** A normal from a GL_BYTE array, which GL reads as (2c + 1) / 255. */
	static int apply(int color, byte nx, byte ny, byte nz) {
		int packed = nx & 0xFF | (ny & 0xFF) << 8 | (nz & 0xFF) << 16;
		if (!cached || packed != lastNormal) {
			compute((2 * nx + 1) / 255.0F, (2 * ny + 1) / 255.0F, (2 * nz + 1) / 255.0F);
			lastNormal = packed;
			cached = true;
		}
		return scale(color);
	}

	static int apply(int color, float nx, float ny, float nz) {
		compute(nx, ny, nz);
		cached = false;
		return scale(color);
	}

	private static void compute(float nx, float ny, float nz) {
		float x = N[0] * nx + N[1] * ny + N[2] * nz, y = N[3] * nx + N[4] * ny + N[5] * nz,
			z = N[6] * nx + N[7] * ny + N[8] * nz;
		float length = normalize ? (float) Math.sqrt(x * x + y * y + z * z) : 1.0F;
		if (length > 0.0F) {
			x /= length;
			y /= length;
			z /= length;
		}
		float r = AMBIENT[0], g = AMBIENT[1], b = AMBIENT[2];
		for (int i = 0; i < 8; i++) {
			if ((Gl.caps & Gl.LIGHT0 << i) != 0) {
				float[] light = LIGHTS[i];
				float diffuse = Math.max(0.0F, x * light[0] + y * light[1] + z * light[2]);
				r += light[6] + light[3] * diffuse;
				g += light[7] + light[4] * diffuse;
				b += light[8] + light[5] * diffuse;
			}
		}
		red = Math.min(r, 1.0F);
		green = Math.min(g, 1.0F);
		blue = Math.min(b, 1.0F);
	}

	private static int scale(int color) {
		return (int) ((color & 0xFF) * red) | (int) ((color >> 8 & 0xFF) * green) << 8
			| (int) ((color >> 16 & 0xFF) * blue) << 16 | color & 0xFF000000;
	}
}
