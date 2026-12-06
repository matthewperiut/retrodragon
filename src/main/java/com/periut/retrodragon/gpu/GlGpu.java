package com.periut.retrodragon.gpu;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.function.IntConsumer;

import org.lwjgl.BufferUtils;
import org.lwjgl.PointerBuffer;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GLCapabilities;

import static org.lwjgl.opengl.GL33C.*;
import static org.lwjgl.opengl.GL44C.GL_MAP_COHERENT_BIT;
import static org.lwjgl.opengl.GL44C.GL_MAP_PERSISTENT_BIT;
import static org.lwjgl.opengl.GL44C.glBufferStorage;

/**
 * OpenGL core profile. Everything here is 3.3, which is what macOS's 4.1 and any GPU since 2010
 * offer; on 4.4 and up the vertex stream is a persistently mapped buffer instead of a map and
 * unmap per batch.
 */
public final class GlGpu extends Gpu {
	private static final int STREAM_BYTES = 16 << 20;

	private final Runnable swap;
	private final IntConsumer swapInterval;
	private final String name;
	private boolean persistent;

	private final int[] programs = new int[2], uniformLocation = new int[2];
	private final float[][] programUniforms = new float[2][U_SIZE];
	private final FloatBuffer uniformBuffer = BufferUtils.createFloatBuffer(U_SIZE);
	private final int[] samplers = new int[8];

	private final int streamArray = glGenVertexArrays(), terrainArray = glGenVertexArrays();
	private int streamBuffer, streamAt;
	private ByteBuffer streamMap, scratchMap;
	private long terrainBuffer;
	private final int quadIndices = glGenBuffers(), offsetBuffer = glGenBuffers(), offsetTexture = glGenTextures();
	private int quadCapacity;
	private IntBuffer counts = BufferUtils.createIntBuffer(1024), bases = BufferUtils.createIntBuffer(1024);
	private PointerBuffer starts = BufferUtils.createPointerBuffer(1024);

	private long boundState = -1L, boundTexture;
	private int boundProgram = -1, boundSampler = -1;
	private float boundFactor, boundUnits;

	public GlGpu(Runnable swap, IntConsumer swapInterval) {
		this.swap = swap;
		this.swapInterval = swapInterval;
		GLCapabilities caps = GL.getCapabilities();
		persistent = caps.OpenGL44 || caps.GL_ARB_buffer_storage;
		programs[0] = program(VERTEX_SHADER, 0);
		programs[1] = program(TERRAIN_SHADER, 1);
		newStream();
		name = "OpenGL " + glGetString(GL_VERSION) + " (" + glGetString(GL_RENDERER) + ")"
			+ (persistent ? ", persistent stream" : "");
		glBindBuffer(GL_TEXTURE_BUFFER, offsetBuffer);
		glActiveTexture(GL_TEXTURE1);
		glBindTexture(GL_TEXTURE_BUFFER, offsetTexture);
		glTexBuffer(GL_TEXTURE_BUFFER, GL_RGBA32F, offsetBuffer);
		glActiveTexture(GL_TEXTURE0);
		glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
		glPixelStorei(GL_PACK_ALIGNMENT, 1);
	}

	private int program(String vertexSource, int index) {
		int program = glCreateProgram();
		for (int stage = 0; stage < 2; stage++) {
			int shader = glCreateShader(stage == 0 ? GL_VERTEX_SHADER : GL_FRAGMENT_SHADER);
			glShaderSource(shader, "#version 330 core\nuniform vec4 u[12];\n" + (stage == 0 ? vertexSource : FRAGMENT_SHADER));
			glCompileShader(shader);
			if (glGetShaderi(shader, GL_COMPILE_STATUS) == 0) {
				throw new IllegalStateException("shader failed to compile: " + glGetShaderInfoLog(shader));
			}
			glAttachShader(program, shader);
		}
		glLinkProgram(program);
		if (glGetProgrami(program, GL_LINK_STATUS) == 0) {
			throw new IllegalStateException("shader failed to link: " + glGetProgramInfoLog(program));
		}
		glUseProgram(program);
		glUniform1i(glGetUniformLocation(program, "tex"), 0);
		glUniform1i(glGetUniformLocation(program, "offsets"), 1);
		uniformLocation[index] = glGetUniformLocation(program, "u");
		programUniforms[index][0] = Float.NaN;
		return program;
	}

	/** A fresh stream buffer. Replacing it is how a persistent mapping is orphaned. */
	private void newStream() {
		if (streamBuffer != 0) {
			glDeleteBuffers(streamBuffer);
		}
		streamBuffer = glGenBuffers();
		streamAt = 0;
		glBindVertexArray(streamArray);
		glBindBuffer(GL_ARRAY_BUFFER, streamBuffer);
		if (persistent) {
			int flags = GL_MAP_WRITE_BIT | GL_MAP_PERSISTENT_BIT | GL_MAP_COHERENT_BIT;
			glBufferStorage(GL_ARRAY_BUFFER, STREAM_BYTES, flags);
			streamMap = glMapBufferRange(GL_ARRAY_BUFFER, 0, STREAM_BYTES, flags, streamMap);
			if (streamMap == null) {   // the driver advertised it and then declined; use the plain path from now on
				persistent = false;
				newStream();
				return;
			}
		} else {
			glBufferData(GL_ARRAY_BUFFER, STREAM_BYTES, GL_STREAM_DRAW);
		}
		attribute(0, 3, GL_FLOAT, false, VERTEX, 0);
		attribute(1, 2, GL_FLOAT, false, VERTEX, 12);
		attribute(2, 4, GL_UNSIGNED_BYTE, true, VERTEX, 20);
	}

	private static void attribute(int index, int size, int type, boolean normalized, int stride, int offset) {
		glEnableVertexAttribArray(index);
		glVertexAttribPointer(index, size, type, normalized, stride, offset);
	}

	@Override
	public String name() {
		return name;
	}

	@Override
	public void resize(int width, int height) {
	}

	@Override
	public void vsync(boolean on) {
		swapInterval.accept(on ? 1 : 0);
	}

	@Override
	public void present() {
		swap.run();
	}

	@Override
	public void clear(boolean color, boolean depth, float r, float g, float b, float a) {
		// glClear obeys the write masks and the scissor; beta never means it to.
		glColorMask(true, true, true, true);
		glDepthMask(true);
		glDisable(GL_SCISSOR_TEST);
		boundState = -1L;
		glClearColor(r, g, b, a);
		glClear((color ? GL_COLOR_BUFFER_BIT : 0) | (depth ? GL_DEPTH_BUFFER_BIT : 0));
	}

	@Override
	public void viewport(int x, int y, int width, int height) {
		glViewport(x, y, width, height);
	}

	@Override
	public void scissor(int x, int y, int width, int height) {
		glScissor(x, y, width, height);
	}

	@Override
	public long texCreate(int width, int height) {
		int tex = glGenTextures();
		glBindTexture(GL_TEXTURE_2D, tex);
		boundTexture = tex;
		glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAX_LEVEL, 0);
		glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, width, height, 0, GL_RGBA, GL_UNSIGNED_BYTE, (ByteBuffer) null);
		return tex;
	}

	@Override
	public void texUpload(long tex, int x, int y, int width, int height, ByteBuffer rgba) {
		texture(tex);
		glTexSubImage2D(GL_TEXTURE_2D, 0, x, y, width, height, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
	}

	@Override
	public void texDelete(long tex) {
		if (boundTexture == tex) {
			boundTexture = 0L;
		}
		glDeleteTextures((int) tex);
	}

	private void texture(long tex) {
		if (tex != boundTexture) {
			glBindTexture(GL_TEXTURE_2D, (int) (boundTexture = tex));
		}
	}

	private static int glFactor(long code) {
		return code <= 1 ? (int) code : (int) code - 2 + 0x300;
	}

	private void bind(int program, long state, long tex, int sampler, float[] uniforms) {
		long changed = boundState == -1L ? -1L : state ^ boundState;
		if (changed != 0L) {
			boundState = state;
			if ((changed & BLEND) != 0) {
				toggle(GL_BLEND, (state & BLEND) != 0);
			}
			if ((changed & 0xFFL << SRC_SHIFT) != 0) {
				glBlendFunc(glFactor(state >> SRC_SHIFT & 15), glFactor(state >> DST_SHIFT & 15));
			}
			if ((changed & DEPTH_TEST) != 0) {
				toggle(GL_DEPTH_TEST, (state & DEPTH_TEST) != 0);
			}
			if ((changed & 7L << DEPTH_FUNC_SHIFT) != 0) {
				glDepthFunc(0x200 + (int) (state >> DEPTH_FUNC_SHIFT & 7));
			}
			if ((changed & DEPTH_WRITE) != 0) {
				glDepthMask((state & DEPTH_WRITE) != 0);
			}
			if ((changed & (CULL_BACK | CULL_FRONT)) != 0) {
				toggle(GL_CULL_FACE, (state & (CULL_BACK | CULL_FRONT)) != 0);
				glCullFace((state & CULL_FRONT) != 0 ? GL_FRONT : GL_BACK);
			}
			if ((changed & 15L << MASK_SHIFT) != 0) {
				int mask = (int) (state >> MASK_SHIFT);
				glColorMask((mask & 1) != 0, (mask & 2) != 0, (mask & 4) != 0, (mask & 8) != 0);
			}
			if ((changed & POLYGON_OFFSET) != 0) {
				toggle(GL_POLYGON_OFFSET_FILL, (state & POLYGON_OFFSET) != 0);
			}
			if ((changed & SCISSOR) != 0) {
				toggle(GL_SCISSOR_TEST, (state & SCISSOR) != 0);
			}
		}
		if ((state & POLYGON_OFFSET) != 0 && (uniforms[U_OFFSET] != boundFactor || uniforms[U_OFFSET + 1] != boundUnits)) {
			glPolygonOffset(boundFactor = uniforms[U_OFFSET], boundUnits = uniforms[U_OFFSET + 1]);
		}
		if (program != boundProgram) {
			glUseProgram(programs[boundProgram = program]);
		}
		if (!Arrays.equals(uniforms, programUniforms[program])) {
			System.arraycopy(uniforms, 0, programUniforms[program], 0, U_SIZE);
			uniformBuffer.put(0, uniforms);
			glUniform4fv(uniformLocation[program], uniformBuffer);
		}
		texture(tex);
		if (sampler != boundSampler) {
			int key = sampler & 7;
			if (samplers[key] == 0) {
				samplers[key] = glGenSamplers();
				glSamplerParameteri(samplers[key], GL_TEXTURE_MAG_FILTER, (key & MAG_LINEAR) != 0 ? GL_LINEAR : GL_NEAREST);
				glSamplerParameteri(samplers[key], GL_TEXTURE_MIN_FILTER, (key & MIN_LINEAR) != 0 ? GL_LINEAR : GL_NEAREST);
				int wrap = (key & CLAMP) != 0 ? GL_CLAMP_TO_EDGE : GL_REPEAT;
				glSamplerParameteri(samplers[key], GL_TEXTURE_WRAP_S, wrap);
				glSamplerParameteri(samplers[key], GL_TEXTURE_WRAP_T, wrap);
			}
			glBindSampler(0, samplers[boundSampler = key]);
		}
	}

	private static void toggle(int capability, boolean on) {
		if (on) {
			glEnable(capability);
		} else {
			glDisable(capability);
		}
	}

	@Override
	public void draw(ByteBuffer vertices, int count, long state, long tex, int sampler, float[] uniforms) {
		int bytes = count * VERTEX;
		glBindVertexArray(streamArray);
		if (persistent) {
			if (streamAt + bytes > STREAM_BYTES) {
				newStream();
			}
			streamMap.put(streamAt, vertices, vertices.position(), bytes);
		} else {
			glBindBuffer(GL_ARRAY_BUFFER, streamBuffer);
			if (streamAt + bytes > STREAM_BYTES) {
				glBufferData(GL_ARRAY_BUFFER, STREAM_BYTES, GL_STREAM_DRAW);   // orphan what the GPU still reads
				streamAt = 0;
			}
			write(GL_ARRAY_BUFFER, streamAt, vertices);
		}
		bind(0, state, tex, sampler, uniforms);
		glDrawArrays(GL_TRIANGLES, streamAt / VERTEX, count);
		streamAt += bytes;
	}

	/**
	 * Writes into a range nothing in flight reads (the stream only appends; the terrain arena
	 * quarantines what it frees), so the driver is told not to wait for the GPU first -- which
	 * glBufferSubData does, at a third of a millisecond a call on some drivers.
	 */
	private void write(int target, long offset, ByteBuffer data) {
		ByteBuffer mapped = glMapBufferRange(target, offset, data.remaining(),
			GL_MAP_WRITE_BIT | GL_MAP_INVALIDATE_RANGE_BIT | GL_MAP_UNSYNCHRONIZED_BIT, scratchMap);
		if (mapped == null) {
			glBufferSubData(target, offset, data);
			return;
		}
		scratchMap = mapped;
		mapped.put(0, data, data.position(), data.remaining());
		glUnmapBuffer(target);
	}

	@Override
	public void drawTerrain(long buf, int[] quads, int[] firsts, int draws, FloatBuffer offsets,
			long state, long tex, int sampler, float[] uniforms) {
		if (draws == 0) {
			return;
		}
		glBindVertexArray(terrainArray);
		if (buf != terrainBuffer) {
			terrainBuffer = buf;
			glBindBuffer(GL_ARRAY_BUFFER, (int) buf);
			attribute(0, 3, GL_SHORT, false, TERRAIN_VERTEX, 0);
			glEnableVertexAttribArray(3);
			glVertexAttribIPointer(3, 1, GL_UNSIGNED_SHORT, TERRAIN_VERTEX, 6);
			attribute(1, 2, GL_UNSIGNED_SHORT, true, TERRAIN_VERTEX, 8);
			attribute(2, 4, GL_UNSIGNED_BYTE, true, TERRAIN_VERTEX, 12);
			glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, quadIndices);
		}
		if (draws > counts.capacity()) {
			counts = BufferUtils.createIntBuffer(draws * 2);
			bases = BufferUtils.createIntBuffer(draws * 2);
			starts = BufferUtils.createPointerBuffer(draws * 2);
		}
		counts.clear();
		int most = 0;
		for (int i = 0; i < draws; i++) {
			most = Math.max(most, quads[i]);
			counts.put(i, quads[i] * 6);
		}
		counts.limit(draws);
		bases.clear().put(firsts, 0, draws).flip();
		starts.clear().limit(draws);
		if (most > quadCapacity) {
			quadCapacity = Math.max(most, 16384);
			glBufferData(GL_ELEMENT_ARRAY_BUFFER, MetalGpu.quadIndexPattern(quadCapacity), GL_STATIC_DRAW);
		}
		glBindBuffer(GL_TEXTURE_BUFFER, offsetBuffer);
		glBufferData(GL_TEXTURE_BUFFER, offsets, GL_STREAM_DRAW);
		bind(1, state, tex, sampler, uniforms);
		glMultiDrawElementsBaseVertex(GL_TRIANGLES, counts, GL_UNSIGNED_INT, starts, bases);
	}

	@Override
	public void readPixels(int x, int y, int width, int height, ByteBuffer rgba) {
		glReadPixels(x, y, width, height, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
	}

	@Override
	public void copyToTexture(long tex, int dx, int dy, int x, int y, int width, int height) {
		texture(tex);
		glCopyTexSubImage2D(GL_TEXTURE_2D, 0, dx, dy, x, y, width, height);
	}

	@Override
	public long bufCreate(long bytes) {
		int buffer = glGenBuffers();
		glBindBuffer(GL_COPY_WRITE_BUFFER, buffer);
		glBufferData(GL_COPY_WRITE_BUFFER, bytes, GL_DYNAMIC_DRAW);
		return buffer;
	}

	@Override
	public void bufUpload(long buf, long offset, ByteBuffer data) {
		glBindBuffer(GL_COPY_WRITE_BUFFER, (int) buf);
		write(GL_COPY_WRITE_BUFFER, offset, data);
	}

	@Override
	public void bufCopy(long from, long to, long bytes) {
		glBindBuffer(GL_COPY_READ_BUFFER, (int) from);
		glBindBuffer(GL_COPY_WRITE_BUFFER, (int) to);
		glCopyBufferSubData(GL_COPY_READ_BUFFER, GL_COPY_WRITE_BUFFER, 0, 0, bytes);
	}

	@Override
	public void bufDelete(long buf) {
		if (terrainBuffer == buf) {
			terrainBuffer = 0L;
		}
		glDeleteBuffers((int) buf);
	}

	@Override
	public void destroy() {
	}

	private static final String VERTEX_SHADER = """
		layout(location = 0) in vec3 aPosition; layout(location = 1) in vec2 aUv; layout(location = 2) in vec4 aColor;
		out vec4 vColor; out vec2 vUv; out vec3 vEye;
		void main() {
			vEye = aPosition; vColor = aColor; vUv = aUv;
			gl_Position = mat4(u[0], u[1], u[2], u[3]) * vec4(aPosition, 1.0);
		}
		""";

	private static final String TERRAIN_SHADER = """
		layout(location = 0) in vec3 aPosition; layout(location = 1) in vec2 aUv; layout(location = 2) in vec4 aColor;
		layout(location = 3) in int aSlot;
		uniform samplerBuffer offsets;
		out vec4 vColor; out vec2 vUv; out vec3 vEye;
		void main() {
			vec4 eye = mat4(u[4], u[5], u[6], u[7]) * vec4(aPosition * (1.0 / 1024.0) + texelFetch(offsets, aSlot).xyz, 1.0);
			vEye = eye.xyz; vColor = vec4(aColor.rgb * max(u[10].z, aColor.a), 1.0); vUv = aUv;
			gl_Position = mat4(u[0], u[1], u[2], u[3]) * eye;
		}
		""";

	private static final String FRAGMENT_SHADER = """
		in vec4 vColor; in vec2 vUv; in vec3 vEye;
		uniform sampler2D tex;
		out vec4 color;
		void main() {
			vec4 c = vColor;
			if (u[10].y > 0.5) c *= texture(tex, vUv);
			if (c.a <= u[10].x) discard;
			float mode = u[9].w;
			if (mode > 0.5) {
				float d = length(vEye);
				float f = mode < 1.5 ? (u[9].y - d) / (u[9].y - u[9].x)
					: mode < 2.5 ? exp(-u[9].z * d) : exp(-u[9].z * u[9].z * d * d);
				c.rgb = mix(u[8].rgb, c.rgb, clamp(f, 0.0, 1.0));
			}
			color = c;
		}
		""";
}
