package com.periut.retrodragon.terrain;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.LinkedBlockingQueue;

import com.periut.retrodragon.RetroDragon;
import com.periut.retrodragon.gpu.Gpu;

import net.minecraft.block.Block;
import net.minecraft.client.render.Tessellator;
import net.minecraft.util.math.Vec3d;
import net.minecraft.client.render.block.BlockRenderManager;
import net.minecraft.client.render.chunk.ChunkBuilder;
import net.minecraft.world.LightType;
import net.minecraft.world.World;
import net.minecraft.world.WorldRegion;
import net.minecraft.world.biome.source.BiomeSource;
import net.minecraft.world.chunk.Chunk;

/**
 * Turns a 16x16x16 section into terrain vertices by running beta's own block renderer -- so every
 * block, vanilla or modded, looks exactly as it would have -- and reading what it tessellated.
 *
 * <p>Most sections are meshed on one background thread. Beta's renderer keeps per-block state in
 * shared objects, so more threads would only queue behind {@link #LOCK}; one is enough to keep the
 * render thread free, which is the point.
 *
 * <h2>Light without re-meshing</h2>
 *
 * A section is walked with the sun fully up, and, if any sky light reached it, again with the sun
 * fully down. The vertex keeps the daytime colour plus night/day as a ratio, and the shader takes
 * {@code day * max(daylight, ratio)}. Dusk is then one uniform, not a rebuild of the world.
 */
public final class Mesher {
	/** Held around anything that reads or writes a Block's shared render bounds. */
	public static final Object LOCK = new Object();

	/** {@code region} is built on the render thread: looking a chunk up can load it, which no other thread may do. */
	public record Job(ChunkBuilder section, WorldRegion region, int x, int y, int z, int generation) {
	}

	public static final class Result {
		public final Job job;
		/** Per render layer: {@link Gpu#TERRAIN_VERTEX}-byte vertices, four per quad. Null when empty. */
		public final ByteBuffer[] layers = new ByteBuffer[2];
		public int[] blockEntities = new int[0];
		public boolean failed;

		Result(Job job) {
			this.job = job;
		}
	}

	private static final class Pass {
		int darkness;
		boolean sawSky;
	}

	private static final LinkedBlockingQueue<Job> QUEUE = new LinkedBlockingQueue<>();
	private static final ConcurrentLinkedQueue<Result> DONE = new ConcurrentLinkedQueue<>();
	private static Thread worker;
	private static Tessellator workerTessellator;
	private static volatile Pass workerPass, renderPass;
	public static volatile boolean threaded;
	private static int queued;

	private Mesher() {
	}

	// ---- the render thread's side ----

	public static boolean hasRoom() {
		return queued < 64;
	}

	public static void submit(Job job) {
		if (worker == null) {
			workerTessellator = new RoutingTessellator(2097152);
			worker = new Thread(Mesher::work, "RetroDragon mesher");
			worker.setDaemon(true);
			worker.setPriority(Thread.NORM_PRIORITY - 1);
			threaded = true;
			worker.start();
		}
		queued++;
		QUEUE.add(job);
	}

	public static Result poll() {
		Result result = DONE.poll();
		if (result != null) {
			queued--;
		}
		return result;
	}

	/** Mesh now, on the calling (render) thread. */
	public static Result meshNow(Job job) {
		Pass pass = renderPass = new Pass();
		try {
			return mesh(job, Tessellator.INSTANCE, pass);
		} finally {
			renderPass = null;
		}
	}

	private static void work() {
		Pass pass = workerPass = new Pass();
		while (true) {
			Job job;
			try {
				job = QUEUE.take();
			} catch (InterruptedException e) {
				return;
			}
			Result result;
			try {
				result = mesh(job, workerTessellator, pass);
			} catch (Throwable t) {
				RetroDragon.LOGGER.error("meshing a section failed; it will be retried", t);
				((MeshSource) workerTessellator).retrodragon$take();
				result = new Result(job);
				result.failed = true;
			}
			DONE.add(result);
		}
	}

	// ---- hooks the mixins call ----

	/** Where a Tessellator call should really go: the mesher's own, when this is the worker thread. */
	public static Tessellator redirect(Object tessellator) {
		return tessellator == Tessellator.INSTANCE && Thread.currentThread() == worker ? workerTessellator : null;
	}

	/** True while {@code tessellator} is collecting a section rather than drawing. */
	public static boolean meshing(Object tessellator) {
		return tessellator == workerTessellator ? tessellator != null
			: tessellator == Tessellator.INSTANCE && renderPass != null && Thread.currentThread() != worker;
	}

	public static boolean onWorker() {
		return Thread.currentThread() == worker;
	}

	private static World biomeWorld;
	private static BiomeSource biomeSource;

	/** The worker thread's own biome source for {@code world}. */
	public static BiomeSource biomes(World world) {
		if (world != biomeWorld) {
			biomeWorld = world;
			biomeSource = new BiomeSource(world);
		}
		return biomeSource;
	}

	private static Pass pass() {
		return Thread.currentThread() == worker ? workerPass : renderPass;
	}

	/** {@code world.ambientDarkness}, as the meshing walk in progress wants it. */
	public static int darkness(World world) {
		Pass pass = pass();
		if (pass == null) {
			return world.ambientDarkness;
		}
		pass.sawSky = true;   // only read directly for blocks above the world, which are all sky
		return pass.darkness;
	}

	/** {@code chunk.getLight(x, y, z, darkness)}, likewise. */
	public static int light(Chunk chunk, int x, int y, int z, int darkness) {
		Pass pass = pass();
		if (pass == null) {
			return chunk.getLight(x, y, z, darkness);
		}
		int sky = chunk.getLight(LightType.SKY, x, y, z);
		if (sky > 0) {
			pass.sawSky = true;
		}
		return Math.max(sky - pass.darkness, chunk.getLight(LightType.BLOCK, x, y, z));
	}

	// ---- meshing ----

	private static Result mesh(Job job, Tessellator tessellator, Pass pass) {
		if (onWorker()) {
			// This thread's Vec3d pool (see Vec3dCacheMixin) is reused from the top for each section.
			// On the render thread the game resets its own, and vectors of its are live right now.
			Vec3d.resetCacheCount();
		}
		Result result = new Result(job);
		WorldRegion region = job.region;
		pass.darkness = 0;
		pass.sawSky = false;
		int[][] day = walk(job, region, tessellator, result);
		int[][] night = null;
		if (pass.sawSky) {
			pass.darkness = 15;
			night = walk(job, region, tessellator, null);
		}
		for (int layer = 0; layer < 2; layer++) {
			if (day[layer] != null) {
				int[] dark = night != null && night[layer] != null && night[layer].length == day[layer].length
					? night[layer] : null;
				result.layers[layer] = pack(day[layer], dark);
			}
		}
		return result;
	}

	/** One pass of beta's renderer over the section. Returns each layer's raw Tessellator vertices. */
	private static int[][] walk(Job job, WorldRegion region, Tessellator tessellator, Result result) {
		int[][] layers = new int[2][];
		BlockRenderManager renderer = new BlockRenderManager(region);
		int blockEntities = 0;
		for (int layer = 0; layer < 2; layer++) {
			boolean otherLayer = false, started = false;
			for (int y = job.y; y < job.y + 16; y++) {
				for (int z = job.z; z < job.z + 16; z++) {
					for (int x = job.x; x < job.x + 16; x++) {
						int id = region.getBlockId(x, y, z);
						if (id <= 0) {
							continue;
						}
						Block block = Block.BLOCKS[id];
						if (block == null) {
							continue;
						}
						if (result != null && layer == 0 && Block.BLOCKS_WITH_ENTITY[id]) {
							if (blockEntities + 3 > result.blockEntities.length) {
								result.blockEntities = java.util.Arrays.copyOf(result.blockEntities, blockEntities * 2 + 12);
							}
							result.blockEntities[blockEntities++] = x;
							result.blockEntities[blockEntities++] = y;
							result.blockEntities[blockEntities++] = z;
						}
						if (block.getRenderLayer() != layer) {
							otherLayer = true;
							continue;
						}
						if (!started) {
							started = true;
							tessellator.startQuads();
							tessellator.setOffset(-job.x, -job.y, -job.z);
						}
						synchronized (LOCK) {
							renderer.render(block, x, y, z);
						}
					}
				}
			}
			if (started) {
				tessellator.setOffset(0.0, 0.0, 0.0);
				layers[layer] = ((MeshSource) tessellator).retrodragon$take();
			}
			if (!otherLayer) {
				break;
			}
		}
		if (result != null) {
			result.blockEntities = java.util.Arrays.copyOf(result.blockEntities, blockEntities);
		}
		return layers;
	}

	/**
	 * Tessellator vertices (eight ints each, every quad split into two triangles as v0 v1 v2 v0 v2
	 * v3) to terrain vertices, four per quad.
	 */
	private static ByteBuffer pack(int[] day, int[] night) {
		int quads = day.length / 48;
		if (quads == 0) {
			return null;
		}
		// On the heap: thousands of short-lived direct buffers exhaust direct memory faster than the
		// collector releases it, and the JVM answers that with a full, stop-the-world collection.
		ByteBuffer out = ByteBuffer.allocate(quads * 4 * Gpu.TERRAIN_VERTEX).order(ByteOrder.nativeOrder());
		int at = 0;
		for (int quad = 0; quad < quads; quad++) {
			float minU = Float.POSITIVE_INFINITY, maxU = Float.NEGATIVE_INFINITY;
			float minV = Float.POSITIVE_INFINITY, maxV = Float.NEGATIVE_INFINITY;
			for (int corner = 0; corner < 4; corner++) {
				int from = (quad * 6 + (corner == 3 ? 5 : corner)) * 8;
				float u = Float.intBitsToFloat(day[from + 3]), v = Float.intBitsToFloat(day[from + 4]);
				minU = Math.min(minU, u);
				maxU = Math.max(maxU, u);
				minV = Math.min(minV, v);
				maxV = Math.max(maxV, v);
			}
			for (int corner = 0; corner < 4; corner++) {
				int from = (quad * 6 + (corner == 3 ? 5 : corner)) * 8;
				out.putShort(at, fixed(day[from])).putShort(at + 2, fixed(day[from + 1])).putShort(at + 4, fixed(day[from + 2]));
				out.putShort(at + 8, unit(day[from + 3], minU, maxU)).putShort(at + 10, unit(day[from + 4], minV, maxV));
				int color = day[from + 5];
				int ratio = 255;
				if (night != null) {
					int bright = (color & 0xFF) + (color >> 8 & 0xFF) + (color >> 16 & 0xFF);
					int dark = (night[from + 5] & 0xFF) + (night[from + 5] >> 8 & 0xFF) + (night[from + 5] >> 16 & 0xFF);
					ratio = bright == 0 ? 255 : Math.min(255, (dark * 255 + bright / 2) / bright);
				}
				out.putInt(at + 12, color & 0xFFFFFF | ratio << 24);
				at += Gpu.TERRAIN_VERTEX;
			}
		}
		return out;
	}

	/** A section-relative coordinate in 1/1024 blocks: exact for every 1/16 and good to +-32 blocks. */
	private static short fixed(int floatBits) {
		return (short) Math.clamp(Math.round(Float.intBitsToFloat(floatBits) * 1024.0F), -32768, 32767);
	}

	/**
	 * A texture coordinate as unorm16, rounded toward the inside of its quad's texture rectangle. On a
	 * 2048+ texel atlas one step is wider than the 0.01 texel inset vanilla leaves at sprite edges, so
	 * rounding to nearest can put an edge on the neighbouring sprite's first texel.
	 */
	private static short unit(int floatBits, float min, float max) {
		float uv = Float.intBitsToFloat(floatBits);
		double scaled = uv * 65535.0;
		long packed = min < max && uv == min ? (long) Math.ceil(scaled)
			: min < max && uv == max ? (long) Math.floor(scaled) : Math.round(scaled);
		return (short) Math.clamp(packed, 0, 65535);
	}

	/** Implemented on Tessellator by mixin. */
	public interface MeshSource {
		/** The vertices tessellated since {@code start}, leaving the Tessellator idle and empty. */
		int[] retrodragon$take();

		/** Whether {@code start} has been called without a {@code draw} or {@code take} since. */
		boolean retrodragon$drawing();
	}
}
