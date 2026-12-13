package com.periut.retrodragon.gpu;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.periut.retrodragon.gpu.ObjC.cls;
import static com.periut.retrodragon.gpu.ObjC.sel;
import static com.periut.retrodragon.gpu.ObjC.send;
import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/**
 * Metal, driven straight from Java. Uses nothing newer than Metal 2 (macOS 10.13): one render
 * pipeline per blend/mask combination, a shared vertex stream, and the drawable as the only colour
 * target.
 *
 * <p>GL's "clear whenever" becomes a render pass boundary: a clear ends the current pass and the
 * next draw opens one whose load action does the clearing.
 */
public final class MetalGpu extends Gpu {
	private static final int BGRA8 = 80, RGBA8 = 70, DEPTH32F = 252;
	private static final int[] BLEND_FACTOR = { 0, 1, 2, 3, 4, 5, 8, 9, 6, 7, 10 };
	private static final int STREAM_BYTES = 8 << 20;

	private static final MethodHandle CLEAR_COLOR = ObjC.message(null, ObjC.DOUBLE4);
	private static final MethodHandle VIEWPORT = ObjC.message(null, ObjC.DOUBLE6);
	private static final MethodHandle SCISSOR_RECT = ObjC.message(null, ObjC.LONG4);
	private static final MethodHandle DRAWABLE_SIZE = ObjC.message(null, ObjC.DOUBLE2);
	private static final MethodHandle REPLACE_REGION = ObjC.message(null, ObjC.LONG6, JAVA_LONG, JAVA_LONG, JAVA_LONG);
	private static final MethodHandle GET_BYTES = ObjC.message(null, JAVA_LONG, JAVA_LONG, ObjC.LONG6, JAVA_LONG);
	private static final MethodHandle BLIT = ObjC.message(null, JAVA_LONG, JAVA_LONG, JAVA_LONG, ObjC.LONG3, ObjC.LONG3,
		JAVA_LONG, JAVA_LONG, JAVA_LONG, ObjC.LONG3);

	// Selectors on the per-draw path, resolved once.
	private static final long SET_PIPELINE = sel("setRenderPipelineState:"), SET_DEPTH = sel("setDepthStencilState:"),
		SET_CULL = sel("setCullMode:"), SET_FILL = sel("setTriangleFillMode:"), SET_DEPTH_BIAS = sel("setDepthBias:slopeScale:clamp:"),
		SET_VERTEX_BYTES = sel("setVertexBytes:length:atIndex:"),
		SET_FRAGMENT_BYTES = sel("setFragmentBytes:length:atIndex:"),
		SET_TEXTURE = sel("setFragmentTexture:atIndex:"), SET_SAMPLER = sel("setFragmentSamplerState:atIndex:"),
		SET_VERTEX_BUFFER = sel("setVertexBuffer:offset:atIndex:"),
		DRAW = sel("drawPrimitives:vertexStart:vertexCount:"),
		DRAW_INDEXED = sel("drawIndexedPrimitives:indexCount:indexType:indexBuffer:indexBufferOffset:"
			+ "instanceCount:baseVertex:baseInstance:");

	private final Arena arena = Arena.ofShared();
	private final MemorySegment scratch = arena.allocate(64, 8);
	private final MemorySegment uniformBytes = arena.allocate(U_SIZE * 4L, 16);
	private final long layer, device, queue;
	private final long vertexMain, terrainMain, fragmentMain, postVertex, postFragment, vertexLayout, terrainLayout, white;
	private final Map<Integer, Long> pipelines = new HashMap<>();
	private final long[] depthStates = new long[32];
	private final long[] samplers = new long[16];

	private int width, height;
	private long depthTexture;

	// the world target, while one is in use, and the pass that resamples it into the drawable
	private boolean world;
	private long worldColor, worldDepth, postPipeline, postSampler;
	private int worldWidth, worldHeight;
	private final MemorySegment postParams = arena.allocate(16, 16);

	// frame
	private long pool, commands, drawable, encoder;
	private boolean clearColor, clearDepth;
	private final double[] clearRgba = new double[4];
	private final int[] viewport = new int[4], scissor = new int[4];

	// what the open encoder has bound
	private long boundPipeline, boundDepth, boundTexture, boundSampler, boundBuffer;
	private int boundCull, boundFill;
	private float boundBiasFactor, boundBiasUnits;
	private boolean boundScissor;
	private final float[] boundUniforms = new float[U_SIZE];

	// vertex stream: buffers go back on the free list once the frame that used them has completed
	private record Stream(long buffer, ByteBuffer bytes) {
	}

	private record Flight(long commands, List<Stream> streams) {
	}

	private final ArrayDeque<Stream> freeStreams = new ArrayDeque<>();
	private final ArrayDeque<Flight> inFlight = new ArrayDeque<>();
	private List<Stream> frameStreams = new ArrayList<>();
	private Stream stream;
	private int streamAt;

	private long quadIndices;
	private int quadCapacity;

	public MetalGpu(long caMetalLayer) {
		layer = caMetalLayer;
		device = ObjC.call("MTLCreateSystemDefaultDevice");
		if (device == 0L) {
			throw new IllegalStateException("no Metal device");
		}
		queue = send(device, "newCommandQueue");
		send(layer, "setDevice:", device);
		send(layer, "setPixelFormat:", BGRA8);
		send(layer, "setFramebufferOnly:", 0);   // screenshots and glCopyTexSubImage2D read it back
		send(layer, "setDisplaySyncEnabled:", 0);
		// Tag the layer sRGB so the window server colour-manages it like every other window.
		long srgb = ObjC.call("CGColorSpaceCreateWithName",
			ObjC.symbol("kCGColorSpaceSRGB").reinterpret(8).get(JAVA_LONG, 0));
		send(layer, "setColorspace:", srgb);

		long error = scratch.address();
		scratch.set(JAVA_LONG, 0, 0L);
		long library = send(device, "newLibraryWithSource:options:error:", ObjC.string(SHADERS), 0L, error);
		if (library == 0L) {
			throw new IllegalStateException("Metal shaders failed to compile: "
				+ ObjC.string(send(scratch.get(JAVA_LONG, 0), "localizedDescription")));
		}
		vertexMain = send(library, "newFunctionWithName:", ObjC.string("vertexMain"));
		terrainMain = send(library, "newFunctionWithName:", ObjC.string("terrainMain"));
		fragmentMain = send(library, "newFunctionWithName:", ObjC.string("fragmentMain"));
		postVertex = send(library, "newFunctionWithName:", ObjC.string("postVertex"));
		postFragment = send(library, "newFunctionWithName:", ObjC.string("postFragment"));
		// MTLVertexFormat: float3 30, float2 29, uchar4Normalized 9, short4 18, ushort2 13
		vertexLayout = layout(VERTEX, 30, 0, 29, 12, 9, 20);
		terrainLayout = layout(TERRAIN_VERTEX, 18, 0, 13, 8, 9, 12);

		white = texCreate(1, 1);
		ByteBuffer pixel = ByteBuffer.allocateDirect(4).putInt(0, -1);
		texUpload(white, 0, 0, 1, 1, pixel);
	}

	private static long layout(int stride, int... formatAndOffset) {
		long descriptor = send(send(cls("MTLVertexDescriptor"), "vertexDescriptor"), "retain");
		long attributes = send(descriptor, "attributes");
		for (int i = 0; i < formatAndOffset.length / 2; i++) {
			long attribute = send(attributes, "objectAtIndexedSubscript:", i);
			send(attribute, "setFormat:", formatAndOffset[i * 2]);
			send(attribute, "setOffset:", formatAndOffset[i * 2 + 1]);
			send(attribute, "setBufferIndex:", 0);
		}
		send(send(send(descriptor, "layouts"), "objectAtIndexedSubscript:", 0), "setStride:", stride);
		return descriptor;
	}

	@Override
	public String name() {
		return "Metal (" + ObjC.string(send(device, "name")) + ")";
	}

	@Override
	public void resize(int newWidth, int newHeight) {
		if (newWidth == width && newHeight == height || newWidth <= 0 || newHeight <= 0) {
			return;
		}
		width = newWidth;
		height = newHeight;
		scratch.set(JAVA_DOUBLE, 0, width);
		scratch.set(JAVA_DOUBLE, 8, height);
		try {
			DRAWABLE_SIZE.invokeExact(layer, sel("setDrawableSize:"), scratch);
		} catch (Throwable t) {
			throw new IllegalStateException(t);
		}
		if (depthTexture != 0L) {
			send(depthTexture, "release");
		}
		long descriptor = send(cls("MTLTextureDescriptor"), "texture2DDescriptorWithPixelFormat:width:height:mipmapped:",
			DEPTH32F, width, height, 0);
		send(descriptor, "setUsage:", 4);        // render target
		send(descriptor, "setStorageMode:", 2);  // private
		depthTexture = send(device, "newTextureWithDescriptor:", descriptor);
	}

	@Override
	public void vsync(boolean on) {
		send(layer, "setDisplaySyncEnabled:", on ? 1 : 0);
	}

	// ---- frame and pass ----

	private void frame() {
		if (commands != 0L) {
			return;
		}
		pool = ObjC.call("objc_autoreleasePoolPush");
		while (!inFlight.isEmpty() && send(inFlight.peek().commands, "status") >= 4) {   // completed or error
			Flight done = inFlight.poll();
			send(done.commands, "release");
			freeStreams.addAll(done.streams);
		}
		commands = send(queue, "commandBuffer");
		drawable = depthTexture == 0L ? 0L : send(layer, "nextDrawable");
		stream = null;
	}

	/** Opens a render pass if none is open. False when there is nothing to draw into this frame. */
	private boolean pass() {
		frame();
		if (drawable == 0L) {
			return false;
		}
		if (encoder != 0L) {
			return true;
		}
		long descriptor = send(cls("MTLRenderPassDescriptor"), "renderPassDescriptor");
		long color = send(send(descriptor, "colorAttachments"), "objectAtIndexedSubscript:", 0);
		send(color, "setTexture:", world ? worldColor : send(drawable, "texture"));
		send(color, "setLoadAction:", clearColor ? 2 : 1);
		send(color, "setStoreAction:", 1);
		long depth = send(descriptor, "depthAttachment");
		send(depth, "setTexture:", world ? worldDepth : depthTexture);
		send(depth, "setLoadAction:", clearDepth ? 2 : 1);
		send(depth, "setStoreAction:", 1);
		try {
			for (int i = 0; i < 4; i++) {
				scratch.setAtIndex(JAVA_DOUBLE, i, clearRgba[i]);
			}
			CLEAR_COLOR.invokeExact(color, sel("setClearColor:"), scratch);
			ObjC.SEND_DOUBLE.invokeExact(depth, sel("setClearDepth:"), 1.0);
		} catch (Throwable t) {
			throw new IllegalStateException(t);
		}
		clearColor = clearDepth = false;
		encoder = send(commands, "renderCommandEncoderWithDescriptor:", descriptor);
		send(encoder, "setFrontFacingWinding:", 1);   // counter-clockwise, as GL
		boundPipeline = boundDepth = boundTexture = boundSampler = boundBuffer = 0L;
		boundCull = -1;
		boundFill = 0;   // MTLTriangleFillModeFill, a new encoder's default
		boundBiasFactor = boundBiasUnits = 0.0F;
		boundScissor = false;
		boundUniforms[U_MISC + 3] = Float.NaN;   // never equal, so the first draw uploads
		applyViewport();
		return true;
	}

	private void endPass() {
		if (encoder != 0L) {
			send(encoder, "endEncoding");
			encoder = 0L;
		}
	}

	private int targetWidth() {
		return world ? worldWidth : width;
	}

	private int targetHeight() {
		return world ? worldHeight : height;
	}

	private void applyViewport() {
		int width = targetWidth(), height = targetHeight();
		int w = viewport[2] > 0 ? viewport[2] : width, h = viewport[3] > 0 ? viewport[3] : height;
		double[] values = { viewport[0], height - viewport[1] - h, w, h, 0.0, 1.0 };
		for (int i = 0; i < 6; i++) {
			scratch.setAtIndex(JAVA_DOUBLE, i, values[i]);
		}
		try {
			VIEWPORT.invokeExact(encoder, sel("setViewport:"), scratch);
		} catch (Throwable t) {
			throw new IllegalStateException(t);
		}
	}

	private void applyScissor(boolean on) {
		int width = targetWidth(), height = targetHeight();
		long x = 0, y = 0, w = width, h = height;
		if (on) {
			x = Math.clamp(scissor[0], 0, width);
			w = Math.clamp(scissor[0] + scissor[2], (int) x, width) - x;
			long top = Math.clamp(height - scissor[1] - scissor[3], 0, height);
			h = Math.clamp(height - scissor[1], (int) top, height) - top;
			y = top;
		}
		scratch.setAtIndex(JAVA_LONG, 0, x);
		scratch.setAtIndex(JAVA_LONG, 1, y);
		scratch.setAtIndex(JAVA_LONG, 2, w);
		scratch.setAtIndex(JAVA_LONG, 3, h);
		try {
			SCISSOR_RECT.invokeExact(encoder, sel("setScissorRect:"), scratch);
		} catch (Throwable t) {
			throw new IllegalStateException(t);
		}
	}

	@Override
	public void present() {
		if (commands == 0L) {
			return;
		}
		if (clearColor || clearDepth) {
			pass();
		}
		endPass();
		if (drawable != 0L) {
			send(commands, "presentDrawable:", drawable);
		}
		send(commands, "commit");
		inFlight.add(new Flight(send(commands, "retain"), frameStreams));
		frameStreams = new ArrayList<>();
		commands = drawable = 0L;
		ObjC.call("objc_autoreleasePoolPop", pool);
	}

	@Override
	public void clear(boolean color, boolean depth, float r, float g, float b, float a) {
		frame();
		endPass();
		if (color) {
			clearColor = true;
			clearRgba[0] = r;
			clearRgba[1] = g;
			clearRgba[2] = b;
			clearRgba[3] = a;
		}
		clearDepth |= depth;
	}

	@Override
	public void viewport(int x, int y, int w, int h) {
		viewport[0] = x;
		viewport[1] = y;
		viewport[2] = w;
		viewport[3] = h;
		if (encoder != 0L) {
			applyViewport();
		}
	}

	@Override
	public void scissor(int x, int y, int w, int h) {
		scissor[0] = x;
		scissor[1] = y;
		scissor[2] = w;
		scissor[3] = h;
		boundScissor = false;
		if (encoder != 0L) {
			applyScissor(false);
		}
	}

	// ---- textures ----

	@Override
	public long texCreate(int w, int h, int levels) {
		long descriptor = send(cls("MTLTextureDescriptor"), "texture2DDescriptorWithPixelFormat:width:height:mipmapped:",
			RGBA8, w, h, levels > 1 ? 1 : 0);
		if (levels > 1) {
			send(descriptor, "setMipmapLevelCount:", levels);
		}
		return send(device, "newTextureWithDescriptor:", descriptor);
	}

	@Override
	public void texRead(long tex, int w, int h, ByteBuffer rgba) {
		region(0, 0, w, h);
		try {
			GET_BYTES.invokeExact(tex, sel("getBytes:bytesPerRow:fromRegion:mipmapLevel:"),
				MemorySegment.ofBuffer(rgba).address(), w * 4L, scratch, 0L);
		} catch (Throwable t) {
			throw new IllegalStateException(t);
		}
	}

	@Override
	public void beginWorld(int w, int h) {
		frame();
		if (clearColor || clearDepth) {
			pass();   // a clear meant for the window lands there before drawing moves away
		}
		endPass();
		if (w != worldWidth || h != worldHeight) {
			if (worldColor != 0L) {
				send(worldColor, "release");
				send(worldDepth, "release");
			}
			worldWidth = w;
			worldHeight = h;
			worldColor = target(BGRA8, w, h, 5);   // render target and shader read
			worldDepth = target(DEPTH32F, w, h, 4);
		}
		world = true;
	}

	private long target(int format, int w, int h, int usage) {
		long descriptor = send(cls("MTLTextureDescriptor"), "texture2DDescriptorWithPixelFormat:width:height:mipmapped:",
			format, w, h, 0);
		send(descriptor, "setUsage:", usage);
		send(descriptor, "setStorageMode:", 2);   // private
		return send(device, "newTextureWithDescriptor:", descriptor);
	}

	@Override
	public void endWorld(int filter, boolean fxaa) {
		frame();
		if (clearColor || clearDepth) {
			pass();
		}
		endPass();
		world = false;
		if (drawable == 0L) {
			return;
		}
		if (postPipeline == 0L) {
			long descriptor = send(send(cls("MTLRenderPipelineDescriptor"), "alloc"), "init");
			send(descriptor, "setVertexFunction:", postVertex);
			send(descriptor, "setFragmentFunction:", postFragment);
			send(send(send(descriptor, "colorAttachments"), "objectAtIndexedSubscript:", 0), "setPixelFormat:", BGRA8);
			scratch.set(JAVA_LONG, 0, 0L);
			postPipeline = send(device, "newRenderPipelineStateWithDescriptor:error:", descriptor, scratch.address());
			if (postPipeline == 0L) {
				throw new IllegalStateException("Metal resample pipeline: "
					+ ObjC.string(send(scratch.get(JAVA_LONG, 0), "localizedDescription")));
			}
			send(descriptor, "release");
			long samplerDescriptor = send(send(cls("MTLSamplerDescriptor"), "alloc"), "init");
			send(samplerDescriptor, "setMagFilter:", 1);
			send(samplerDescriptor, "setMinFilter:", 1);
			postSampler = send(device, "newSamplerStateWithDescriptor:", samplerDescriptor);   // clamp to edge by default
			send(samplerDescriptor, "release");
		}
		long descriptor = send(cls("MTLRenderPassDescriptor"), "renderPassDescriptor");
		long color = send(send(descriptor, "colorAttachments"), "objectAtIndexedSubscript:", 0);
		send(color, "setTexture:", send(drawable, "texture"));
		send(color, "setLoadAction:", 0);   // every pixel is written
		send(color, "setStoreAction:", 1);
		long post = send(commands, "renderCommandEncoderWithDescriptor:", descriptor);
		postParams.set(JAVA_FLOAT, 0, filter);
		postParams.set(JAVA_FLOAT, 4, fxaa ? 1.0F : 0.0F);
		postParams.set(JAVA_FLOAT, 8, 1.0F / width);
		postParams.set(JAVA_FLOAT, 12, 1.0F / height);
		send(post, SET_PIPELINE, postPipeline);
		send(post, SET_TEXTURE, worldColor, 0);
		send(post, SET_SAMPLER, postSampler, 0);
		send(post, SET_FRAGMENT_BYTES, postParams.address(), 16L, 0);
		send(post, DRAW, 3, 0, 3);
		send(post, "endEncoding");
		clearDepth = true;   // what comes next must not be hidden by the window's stale depth
	}

	private void region(int x, int y, int w, int h) {
		long[] values = { x, y, 0, w, h, 1 };
		for (int i = 0; i < 6; i++) {
			scratch.setAtIndex(JAVA_LONG, i, values[i]);
		}
	}

	@Override
	public void texUpload(long tex, int level, int x, int y, int w, int h, ByteBuffer rgba) {
		region(x, y, w, h);
		try {
			REPLACE_REGION.invokeExact(tex, sel("replaceRegion:mipmapLevel:withBytes:bytesPerRow:"), scratch, (long) level,
				MemorySegment.ofBuffer(rgba).address(), w * 4L);
		} catch (Throwable t) {
			throw new IllegalStateException(t);
		}
	}

	@Override
	public void texDelete(long tex) {
		if (boundTexture == tex) {
			boundTexture = 0L;
		}
		send(tex, "release");
	}

	// ---- state ----

	private long pipeline(int key) {
		boolean terrain = (key & 1 << 30) != 0;
		long descriptor = send(send(cls("MTLRenderPipelineDescriptor"), "alloc"), "init");
		send(descriptor, "setVertexFunction:", terrain ? terrainMain : vertexMain);
		send(descriptor, "setFragmentFunction:", fragmentMain);
		send(descriptor, "setVertexDescriptor:", terrain ? terrainLayout : vertexLayout);
		send(descriptor, "setDepthAttachmentPixelFormat:", DEPTH32F);
		long color = send(send(descriptor, "colorAttachments"), "objectAtIndexedSubscript:", 0);
		send(color, "setPixelFormat:", BGRA8);
		int mask = key >> MASK_SHIFT & 15;   // r g b a -> MTLColorWriteMask red 8, green 4, blue 2, alpha 1
		send(color, "setWriteMask:", (mask & 1) << 3 | (mask & 2) << 1 | (mask & 4) >> 1 | (mask & 8) >> 3);
		if ((key & BLEND) != 0) {
			int src = BLEND_FACTOR[key >> SRC_SHIFT & 15], dst = BLEND_FACTOR[key >> DST_SHIFT & 15];
			send(color, "setBlendingEnabled:", 1);
			send(color, "setSourceRGBBlendFactor:", src);
			send(color, "setSourceAlphaBlendFactor:", src);
			send(color, "setDestinationRGBBlendFactor:", dst);
			send(color, "setDestinationAlphaBlendFactor:", dst);
		}
		scratch.set(JAVA_LONG, 0, 0L);
		long state = send(device, "newRenderPipelineStateWithDescriptor:error:", descriptor, scratch.address());
		if (state == 0L) {
			throw new IllegalStateException("Metal pipeline: "
				+ ObjC.string(send(scratch.get(JAVA_LONG, 0), "localizedDescription")));
		}
		send(descriptor, "release");
		return state;
	}

	private long depthState(int key) {
		long descriptor = send(send(cls("MTLDepthStencilDescriptor"), "alloc"), "init");
		boolean test = (key & 1) != 0;
		send(descriptor, "setDepthCompareFunction:", test ? key >> 1 & 7 : 7);   // GL and Metal agree on the order
		send(descriptor, "setDepthWriteEnabled:", test && (key & 16) != 0 ? 1 : 0);
		long state = send(device, "newDepthStencilStateWithDescriptor:", descriptor);
		send(descriptor, "release");
		return state;
	}

	private long sampler(int key) {
		long descriptor = send(send(cls("MTLSamplerDescriptor"), "alloc"), "init");
		send(descriptor, "setMagFilter:", key & MAG_LINEAR);
		send(descriptor, "setMinFilter:", (key & MIN_LINEAR) >> 1);
		send(descriptor, "setMipFilter:", (key & MIPMAP) != 0 ? 2 : 0);   // linear between levels, or none
		int address = (key & CLAMP) != 0 ? 0 : 2;   // clamp to edge / repeat
		send(descriptor, "setSAddressMode:", address);
		send(descriptor, "setTAddressMode:", address);
		long state = send(device, "newSamplerStateWithDescriptor:", descriptor);
		send(descriptor, "release");
		return state;
	}

	private void bind(boolean terrain, long state, long tex, int samplerKey, float[] uniforms) {
		int key = (int) (state & (BLEND | 0xFFL << SRC_SHIFT | 15L << MASK_SHIFT)) | (terrain ? 1 << 30 : 0);
		Long pipeline = pipelines.get(key);
		if (pipeline == null) {
			pipelines.put(key, pipeline = pipeline(key));
		}
		if (pipeline != boundPipeline) {
			send(encoder, SET_PIPELINE, boundPipeline = pipeline);
		}
		int depthKey = (int) (state >> 9) & 31;
		if (depthStates[depthKey] == 0L) {
			depthStates[depthKey] = depthState(depthKey);
		}
		if (depthStates[depthKey] != boundDepth) {
			send(encoder, SET_DEPTH, boundDepth = depthStates[depthKey]);
		}
		int cull = (state & CULL_BACK) != 0 ? 2 : (state & CULL_FRONT) != 0 ? 1 : 0;
		if (cull != boundCull) {
			send(encoder, SET_CULL, boundCull = cull);
		}
		int fill = (state & WIREFRAME) != 0 ? 1 : 0;   // MTLTriangleFillModeLines
		if (fill != boundFill) {
			send(encoder, SET_FILL, boundFill = fill);
		}
		boolean offset = (state & POLYGON_OFFSET) != 0;
		float factor = offset ? uniforms[U_OFFSET] : 0.0F, units = offset ? uniforms[U_OFFSET + 1] : 0.0F;
		if (factor != boundBiasFactor || units != boundBiasUnits) {
			try {
				ObjC.SEND_FLOAT3.invokeExact(encoder, SET_DEPTH_BIAS, boundBiasUnits = units, boundBiasFactor = factor, 0.0F);
			} catch (Throwable t) {
				throw new IllegalStateException(t);
			}
		}
		if ((state & SCISSOR) != 0 != boundScissor) {
			applyScissor(boundScissor = !boundScissor);
		}
		if (!Arrays.equals(uniforms, boundUniforms)) {
			System.arraycopy(uniforms, 0, boundUniforms, 0, U_SIZE);
			MemorySegment.copy(uniforms, 0, uniformBytes, JAVA_FLOAT, 0, U_SIZE);
			send(encoder, SET_VERTEX_BYTES, uniformBytes.address(), U_SIZE * 4L, 1);
			send(encoder, SET_FRAGMENT_BYTES, uniformBytes.address(), U_SIZE * 4L, 1);
		}
		if (tex == 0L) {
			tex = white;
		}
		if (tex != boundTexture) {
			send(encoder, SET_TEXTURE, boundTexture = tex, 0);
		}
		if (samplers[samplerKey & 15] == 0L) {
			samplers[samplerKey & 15] = sampler(samplerKey & 15);
		}
		if (samplers[samplerKey & 15] != boundSampler) {
			send(encoder, SET_SAMPLER, boundSampler = samplers[samplerKey & 15], 0);
		}
	}

	// ---- drawing ----

	/** Room for {@code bytes} in the frame's vertex stream; returns the offset to write at. */
	private int reserve(int bytes) {
		if (stream == null || streamAt + bytes > stream.bytes.capacity()) {
			stream = freeStreams.poll();
			if (stream == null || stream.bytes.capacity() < bytes) {
				if (stream != null) {
					send(stream.buffer, "release");
				}
				stream = newStream(Math.max(STREAM_BYTES, bytes));
			}
			frameStreams.add(stream);
			streamAt = 0;
		}
		int at = streamAt;
		streamAt += (bytes + VERTEX - 1) / VERTEX * VERTEX;   // keeps vertexStart a whole number
		return at;
	}

	private Stream newStream(int bytes) {
		long buffer = send(device, "newBufferWithLength:options:", bytes, 0);
		return new Stream(buffer, MemorySegment.ofAddress(send(buffer, "contents")).reinterpret(bytes)
			.asByteBuffer().order(ByteOrder.nativeOrder()));
	}

	@Override
	public void draw(ByteBuffer vertices, int count, long state, long tex, int sampler, float[] uniforms) {
		if (!pass()) {
			return;
		}
		int at = reserve(count * VERTEX);
		stream.bytes.put(at, vertices, vertices.position(), count * VERTEX);
		bind(false, state, tex, sampler, uniforms);
		if (boundBuffer != stream.buffer) {
			send(encoder, SET_VERTEX_BUFFER, boundBuffer = stream.buffer, 0, 0);
		}
		send(encoder, DRAW, 3, at / VERTEX, count);
	}

	@Override
	public void drawTerrain(long buf, long rects, int[] quads, int[] bases, int draws, FloatBuffer offsets,
			long state, long tex, int sampler, float[] uniforms) {
		if (draws == 0 || !pass()) {
			return;
		}
		int most = 0;
		for (int i = 0; i < draws; i++) {
			most = Math.max(most, quads[i]);
		}
		if (most > quadCapacity) {
			if (quadIndices != 0L) {
				send(quadIndices, "release");
			}
			quadCapacity = Math.max(most, 16384);
			quadIndices = send(device, "newBufferWithLength:options:", quadCapacity * 24L, 0);
			MemorySegment.ofAddress(send(quadIndices, "contents")).reinterpret(quadCapacity * 24L)
				.asByteBuffer().order(ByteOrder.nativeOrder()).asIntBuffer().put(quadIndexPattern(quadCapacity));
		}
		int at = reserve(offsets.remaining() * 4);
		stream.bytes.asFloatBuffer().put(at / 4, offsets, offsets.position(), offsets.remaining());
		bind(true, state, tex, sampler, uniforms);
		send(encoder, SET_VERTEX_BUFFER, stream.buffer, at, 2);
		send(encoder, SET_VERTEX_BUFFER, rects, 0, 3);
		send(encoder, SET_VERTEX_BUFFER, boundBuffer = buf, 0, 0);
		for (int i = 0; i < draws; i++) {
			send(encoder, DRAW_INDEXED, 3, quads[i] * 6L, 1, quadIndices, 0, 1, bases[i], 0);
		}
	}

	// ---- readback ----

	@Override
	public void readPixels(int x, int y, int w, int h, ByteBuffer rgba) {
		frame();
		if (drawable == 0L || x < 0 || y < 0 || x + w > width || y + h > height) {
			return;
		}
		if (clearColor || clearDepth) {
			pass();
		}
		endPass();
		long descriptor = send(cls("MTLTextureDescriptor"), "texture2DDescriptorWithPixelFormat:width:height:mipmapped:",
			BGRA8, w, h, 0);
		send(descriptor, "setStorageMode:", 0);   // shared: managed would need a synchronise on Intel
		long staging = send(device, "newTextureWithDescriptor:", descriptor);
		long blit = send(commands, "blitCommandEncoder");
		try (Arena local = Arena.ofConfined()) {
			MemorySegment origin = local.allocate(ObjC.LONG3), size = local.allocate(ObjC.LONG3),
				zero = local.allocate(ObjC.LONG3);
			origin.setAtIndex(JAVA_LONG, 0, x);
			origin.setAtIndex(JAVA_LONG, 1, height - y - h);
			size.setAtIndex(JAVA_LONG, 0, w);
			size.setAtIndex(JAVA_LONG, 1, h);
			size.setAtIndex(JAVA_LONG, 2, 1);
			BLIT.invokeExact(blit, sel("copyFromTexture:sourceSlice:sourceLevel:sourceOrigin:sourceSize:"
				+ "toTexture:destinationSlice:destinationLevel:destinationOrigin:"),
				send(drawable, "texture"), 0L, 0L, origin, size, staging, 0L, 0L, zero);
			send(blit, "endEncoding");
			// The frame so far has to actually run before it can be read, so it is split in two here.
			send(commands, "commit");
			send(commands, "waitUntilCompleted");
			commands = send(queue, "commandBuffer");
			MemorySegment bgra = local.allocate(w * 4L * h);
			region(0, 0, w, h);
			GET_BYTES.invokeExact(staging, sel("getBytes:bytesPerRow:fromRegion:mipmapLevel:"), bgra.address(), w * 4L,
				scratch, 0L);
			ByteBuffer source = bgra.asByteBuffer();
			int base = rgba.position();
			for (int row = 0; row < h; row++) {
				int from = (h - 1 - row) * w * 4, to = base + row * w * 4;
				for (int i = 0; i < w * 4; i += 4) {
					rgba.put(to + i, source.get(from + i + 2)).put(to + i + 1, source.get(from + i + 1))
						.put(to + i + 2, source.get(from + i)).put(to + i + 3, source.get(from + i + 3));
				}
			}
		} catch (Throwable t) {
			throw new IllegalStateException(t);
		}
		send(staging, "release");
	}

	/**
	 * Stays on the GPU. GL's framebuffer rows run bottom-up and a blit cannot flip, so the
	 * rectangle is copied a row at a time; that is a few hundred cheap commands and no readback.
	 */
	@Override
	public void copyToTexture(long tex, int dx, int dy, int x, int y, int w, int h) {
		frame();
		if (drawable == 0L || x < 0 || y < 0 || x + w > width || y + h > height) {
			return;
		}
		if (clearColor || clearDepth) {
			pass();
		}
		endPass();
		long blit = send(commands, "blitCommandEncoder"), source = send(drawable, "texture");
		long copy = sel("copyFromTexture:sourceSlice:sourceLevel:sourceOrigin:sourceSize:"
			+ "toTexture:destinationSlice:destinationLevel:destinationOrigin:");
		try (Arena local = Arena.ofConfined()) {
			MemorySegment from = local.allocate(ObjC.LONG3), size = local.allocate(ObjC.LONG3), to = local.allocate(ObjC.LONG3);
			from.setAtIndex(JAVA_LONG, 0, x);
			to.setAtIndex(JAVA_LONG, 0, dx);
			size.setAtIndex(JAVA_LONG, 0, w);
			size.setAtIndex(JAVA_LONG, 1, 1);
			size.setAtIndex(JAVA_LONG, 2, 1);
			for (int row = 0; row < h; row++) {
				from.setAtIndex(JAVA_LONG, 1, height - 1 - (y + row));
				to.setAtIndex(JAVA_LONG, 1, dy + row);
				BLIT.invokeExact(blit, copy, source, 0L, 0L, from, size, tex, 0L, 0L, to);
			}
		} catch (Throwable t) {
			throw new IllegalStateException(t);
		}
		send(blit, "endEncoding");
	}

	// ---- buffers ----

	@Override
	public long bufCreate(long bytes) {
		return send(device, "newBufferWithLength:options:", bytes, 0);
	}

	@Override
	public void bufUpload(long buf, long offset, ByteBuffer data) {
		MemorySegment.ofAddress(send(buf, "contents") + offset).reinterpret(data.remaining())
			.copyFrom(MemorySegment.ofBuffer(data));
	}

	@Override
	public void bufCopy(long from, long to, long bytes) {
		MemorySegment.ofAddress(send(to, "contents")).reinterpret(bytes)
			.copyFrom(MemorySegment.ofAddress(send(from, "contents")).reinterpret(bytes));
	}

	@Override
	public void bufDelete(long buf) {
		send(buf, "release");   // a frame still drawing from it holds its own reference
	}

	@Override
	public void destroy() {
		present();
		send(queue, "release");
	}

	private static final String SHADERS = """
		#include <metal_stdlib>
		using namespace metal;
		struct Uniforms { float4x4 proj; float4x4 view; float4 fogColor; float4 fog; float4 misc; float4 offset; };
		struct Varyings { float4 position [[position]]; float4 color; float2 uv; float3 eye; float4 rect [[flat]]; };
		struct Vertex { float3 position [[attribute(0)]]; float2 uv [[attribute(1)]]; float4 color [[attribute(2)]]; };
		struct TerrainVertex { float4 position [[attribute(0)]]; float2 uv [[attribute(1)]]; float4 color [[attribute(2)]]; };

		static Varyings project(float4 eye, float4 color, float2 uv, constant Uniforms& u) {
			Varyings out;
			out.position = u.proj * eye;
			out.position.z = (out.position.z + out.position.w) * 0.5;   // GL clip depth to Metal's
			out.color = color;
			out.uv = uv;
			out.eye = eye.xyz;
			out.rect = float4(0.0, 0.0, 1.0, 1.0);
			return out;
		}

		vertex Varyings vertexMain(Vertex in [[stage_in]], constant Uniforms& u [[buffer(1)]]) {
			return project(float4(in.position, 1.0), in.color, in.uv, u);
		}

		vertex Varyings terrainMain(TerrainVertex in [[stage_in]], uint id [[vertex_id]], constant Uniforms& u [[buffer(1)]],
				const device float4* offsets [[buffer(2)]], const device ushort* rects [[buffer(3)]]) {
			float3 origin = offsets[int(in.position.w) & 0xFFFF].xyz;
			float4 eye = u.view * float4(in.position.xyz * (1.0 / 1024.0) + origin, 1.0);
			Varyings out = project(eye, float4(in.color.rgb * max(u.misc.z, in.color.a), 1.0), in.uv * (1.0 / 2048.0), u);
			// The quad's rectangle of the atlas: four unorm16 for every four vertices.
			uint quad = (id >> 2) * 4;
			out.rect = float4(rects[quad], rects[quad + 1], rects[quad + 2], rects[quad + 3]) * (1.0 / 65535.0);
			return out;
		}

		fragment float4 fragmentMain(Varyings in [[stage_in]], constant Uniforms& u [[buffer(1)]],
				texture2d<float> tex [[texture(0)]], sampler smp [[sampler(0)]]) {
			if (u.misc.w > 0.5) {   // the F4 terrain wireframe: one solid colour
				return float4(0.25, 1.0, 0.25, 1.0);
			}
			float4 c = in.color;
			float2 uvdx = dfdx(in.uv), uvdy = dfdy(in.uv);
			if (u.misc.y > 0.5 && u.offset.w > 0.0) {
				// Terrain: the quad's rectangle of the atlas, repeated once a block, with the mip level
				// taken from the unwrapped coordinate. The GL fragment shader in GlGpu explains it.
				float2 size = in.rect.zw - in.rect.xy;
				float2 at = in.rect.xy + clamp(in.uv - max(ceil(in.uv - 1e-4) - 1.0, float2(0.0)), float2(0.0), float2(1.0)) * size;
				float2 dx = uvdx * size, dy = uvdy * size;
				if (u.offset.z > 0.5) {
					// RGSS: four samples on a rotated grid inside the pixel, each kept on the rectangle, and
					// the block, the pixel's centre is on, so none can reach a neighbouring sprite.
					float2 edge = 0.5 / float2(tex.get_width(), tex.get_height()), mid = 0.5 * (in.rect.xy + in.rect.zw);
					float2 lo = min(in.rect.xy + edge, mid), hi = max(in.rect.zw - edge, mid);
					// One level sharper than the GPU picks (half the gradient): four samples do the smoothing the coarser level would.
					float2 hx = dx * 0.5, hy = dy * 0.5;
					float4 t0 = tex.sample(smp, clamp(at + dx * 0.125 + dy * 0.375, lo, hi), gradient2d(hx, hy)), t1 = tex.sample(smp, clamp(at - dx * 0.375 + dy * 0.125, lo, hi), gradient2d(hx, hy)),
						t2 = tex.sample(smp, clamp(at + dx * 0.375 - dy * 0.125, lo, hi), gradient2d(hx, hy)), t3 = tex.sample(smp, clamp(at - dx * 0.125 - dy * 0.375, lo, hi), gradient2d(hx, hy));
					// Colour weighted by alpha: a sample that lands on a transparent texel adds no colour,
					// only less coverage. A plain mean pulls in whatever is stored there, black or white.
					float cover = t0.a + t1.a + t2.a + t3.a;
					c *= float4((t0.rgb * t0.a + t1.rgb * t1.a + t2.rgb * t2.a + t3.rgb * t3.a) / max(cover, 1e-4), cover * 0.25);
				} else {
					c *= tex.sample(smp, at, gradient2d(dx, dy));
				}
			} else if (u.misc.y > 0.5) {
				c *= tex.sample(smp, in.uv);
			}
			if (c.a <= u.misc.x) discard_fragment();
			float mode = u.fog.w;
			if (mode > 0.5) {
				float d = length(in.eye);
				float f = mode < 1.5 ? (u.fog.y - d) / (u.fog.y - u.fog.x)
					: mode < 2.5 ? exp(-u.fog.z * d) : exp(-u.fog.z * u.fog.z * d * d);
				c.rgb = mix(u.fogColor.rgb, c.rgb, saturate(f));
			}
			return c;
		}

		struct PostVaryings { float4 position [[position]]; float2 uv; };

		vertex PostVaryings postVertex(uint id [[vertex_id]]) {
			float2 p = float2((id << 1) & 2, id & 2);
			PostVaryings out;
			out.position = float4(p * 2.0 - 1.0, 0.0, 1.0);
			out.uv = float2(p.x, 1.0 - p.y);
			return out;
		}

		static float luma(float3 c) { return dot(c, float3(0.299, 0.587, 0.114)); }

		static float3 fxaa(texture2d<float> src, sampler s, float2 at, float2 r) {
			float3 nw = src.sample(s, at + float2(-1.0, -1.0) * r).rgb, ne = src.sample(s, at + float2(1.0, -1.0) * r).rgb;
			float3 sw = src.sample(s, at + float2(-1.0, 1.0) * r).rgb, se = src.sample(s, at + float2(1.0, 1.0) * r).rgb;
			float3 m = src.sample(s, at).rgb;
			float lnw = luma(nw), lne = luma(ne), lsw = luma(sw), lse = luma(se), lm = luma(m);
			float lo = min(lm, min(min(lnw, lne), min(lsw, lse))), hi = max(lm, max(max(lnw, lne), max(lsw, lse)));
			float2 dir = float2(-((lnw + lne) - (lsw + lse)), (lnw + lsw) - (lne + lse));
			float reduce = max((lnw + lne + lsw + lse) * 0.25 * (1.0 / 8.0), 1.0 / 128.0);
			dir = clamp(dir / (min(abs(dir.x), abs(dir.y)) + reduce), -8.0, 8.0) * r;
			float3 a = 0.5 * (src.sample(s, at + dir * (1.0 / 3.0 - 0.5)).rgb + src.sample(s, at + dir * (2.0 / 3.0 - 0.5)).rgb);
			float3 b = a * 0.5 + 0.25 * (src.sample(s, at - dir * 0.5).rgb + src.sample(s, at + dir * 0.5).rgb);
			float lb = luma(b);
			return lb < lo || lb > hi ? a : b;
		}

		static float4 weights(float t) {
			float t2 = t * t, t3 = t2 * t;
			return float4(-0.5 * t3 + t2 - 0.5 * t, 1.5 * t3 - 2.5 * t2 + 1.0, -1.5 * t3 + 2.0 * t2 + 0.5 * t, 0.5 * t3 - 0.5 * t2);
		}

		// The world target into the drawable: nearest, bilinear (box-averaged when shrinking), bicubic, or FXAA.
		fragment float4 postFragment(PostVaryings in [[stage_in]], texture2d<float> src [[texture(0)]],
				sampler s [[sampler(0)]], constant float4& p [[buffer(0)]]) {
			int2 isize = int2(src.get_width(), src.get_height());
			float2 size = float2(isize), r = 1.0 / size;
			float3 c = float3(0.0);
			if (p.y > 0.5) {
				c = fxaa(src, s, in.uv, r);
			} else if (p.x < 0.5) {
				c = src.read(uint2(clamp(int2(in.uv * size), int2(0), isize - 1))).rgb;
			} else if (p.x < 1.5) {
				float2 footprint = size * p.zw;
				int k = int(clamp(ceil(max(footprint.x, footprint.y)), 1.0, 4.0));
				for (int j = 0; j < k; j++) {
					for (int i = 0; i < k; i++) {
						c += src.sample(s, in.uv + ((float2(i, j) + 0.5) / float(k) - 0.5) * footprint * r).rgb;
					}
				}
				c /= float(k * k);
			} else {
				float2 at = in.uv * size - 0.5, f = fract(at);
				int2 base = int2(floor(at));
				float4 wx = weights(f.x), wy = weights(f.y);
				for (int j = 0; j < 4; j++) {
					for (int i = 0; i < 4; i++) {
						c += src.read(uint2(clamp(base + int2(i - 1, j - 1), int2(0), isize - 1))).rgb * wx[i] * wy[j];
					}
				}
				c = saturate(c);
			}
			return float4(c, 1.0);
		}
		""";
}
