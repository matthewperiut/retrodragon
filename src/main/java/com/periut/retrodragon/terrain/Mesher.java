package com.periut.retrodragon.terrain;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Semaphore;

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

	/**
	 * {@code region} is built on the render thread: looking a chunk up can load it, which no other thread may do.
	 * {@code batch}, if any, is what the result waits for before it is shown (see {@link Batch}).
	 */
	public record Job(ChunkBuilder section, WorldRegion region, int x, int y, int z, int generation, Batch batch) {
	}

	public static final class Result {
		public final Job job;
		/** Per render layer: {@link Gpu#TERRAIN_QUAD} bytes a quad, all the vertices and then all the rectangles. Null when empty. */
		public final ByteBuffer[] layers = new ByteBuffer[Terrain.LAYERS];
		public int[] blockEntities = new int[0];
		public boolean failed;

		Result(Job job) {
			this.job = job;
		}
	}

	private static final class Pass {
		int darkness;
		boolean sawSky;
		/** Set when a StationAPI baked model wrote a quad: the block being walked is not the standard cube. */
		boolean baked;
		/**
		 * Per render layer, its blocks in the order they were walked: where each one's vertices end in the
		 * Tessellator's array, with the low bit set when the block is a candidate for {@link Greedy}.
		 */
		final int[][] marks = new int[Terrain.LAYERS][1024];
		final int[] markCount = new int[Terrain.LAYERS];
		final Greedy greedy = new Greedy();
	}

	/** The render thread's, kept between sections for the scratch space it holds. */
	private static final Pass RENDER_PASS = new Pass();

	/** Sections to mesh, and ahead of them those changed on screen near the player, which the rest of their batch waits for. */
	private static final ConcurrentLinkedQueue<Job> QUEUE = new ConcurrentLinkedQueue<>(), FIRST = new ConcurrentLinkedQueue<>();
	private static final Semaphore JOBS = new Semaphore(0);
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

	/** {@code first}: ahead of everything not also first. */
	public static void submit(Job job, boolean first) {
		if (worker == null) {
			workerTessellator = new RoutingTessellator(2097152);
			worker = new Thread(Mesher::work, "RetroDragon mesher");
			worker.setDaemon(true);
			worker.setPriority(Thread.NORM_PRIORITY - 1);
			threaded = true;
			worker.start();
		}
		queued++;
		(first ? FIRST : QUEUE).add(job);
		JOBS.release();
	}

	/** Nothing is waiting for the background thread or on its way back from it. */
	public static boolean idle() {
		return queued == 0 && backlog == 0;
	}

	/** Sections still waiting their turn to be meshed, as of the last frame. */
	public static int backlog;

	public static Result poll() {
		Result result = DONE.poll();
		if (result != null) {
			queued--;
		}
		return result;
	}

	/** Mesh now, on the calling (render) thread. */
	public static Result meshNow(Job job) {
		Pass pass = renderPass = RENDER_PASS;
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
				JOBS.acquire();
				job = FIRST.isEmpty() ? QUEUE.poll() : FIRST.poll();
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

	/** A StationAPI baked model is writing a quad; see {@code stapi.BakedModelRendererMixin}. */
	public static void bakedQuad() {
		Pass pass = pass();
		if (pass != null) {
			pass.baked = true;
		}
	}

	private static volatile boolean remesh;

	/** Asks for every section to be meshed again: a setting that changes the meshes was switched. */
	public static void remeshAll() {
		remesh = true;
	}

	/** True once after {@link #remeshAll}; the render thread then marks every section dirty. */
	public static boolean takeRemesh() {
		if (!remesh) {
			return false;
		}
		remesh = false;
		return true;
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
		long start = System.nanoTime();
		boolean greedy = com.periut.retrodragon.Settings.greedy();
		int[][] day, night;
		for (int tries = 1; ; tries++) {
			pass.darkness = 0;
			pass.sawSky = false;
			java.util.Arrays.fill(pass.markCount, 0);
			day = walk(job, region, tessellator, result, greedy ? pass : null);
			night = null;
			if (pass.sawSky) {
				pass.darkness = 15;
				night = walk(job, region, tessellator, null, null);
			}
			// The walks read the live world. A block that changed between them (on the main thread, while
			// this is the worker) leaves night with other vertices than day, and a mesh without its night
			// colours stays at full daylight until something re-meshes it: dusk does not. Walk again, and
			// failing that, have the render thread mesh it, where the world holds still.
			int bad = night == null ? -1 : disagreement(day, night);
			if (bad < 0) {
				break;
			}
			if (tries == 2 || !onWorker()) {
				reportDisagreement(job, bad, day[bad], night[bad], tries);
				if (onWorker()) {
					result.failed = true;
					return result;
				}
				break;
			}
			if (onWorker()) {
				Vec3d.resetCacheCount();
			}
		}
		long walked = System.nanoTime();
		if (greedy) {
			pass.greedy.begin(day);
		}
		for (int layer = 0; layer < Terrain.LAYERS; layer++) {
			if (day[layer] != null) {
				int[] dark = night != null && night[layer] != null && night[layer].length == day[layer].length
					? night[layer] : null;
				result.layers[layer] = pass.greedy.pack(day[layer], dark, greedy ? pass.marks[layer] : null, pass.markCount[layer], layer);
				STAT_QUADS_IN.add(day[layer].length / 48);
				STAT_QUADS_OUT.add(result.layers[layer] == null ? 0 : result.layers[layer].remaining() / Gpu.TERRAIN_QUAD);
			}
		}
		STAT_SECTIONS.increment();
		STAT_WALK.add(walked - start);
		STAT_PACK.add(System.nanoTime() - walked);
		return result;
	}

	/** The first layer whose day and night walks did not produce the same vertices, or -1. */
	private static int disagreement(int[][] day, int[][] night) {
		for (int layer = 0; layer < Terrain.LAYERS; layer++) {
			int[] d = day[layer], n = night[layer];
			if (d == null ? n != null : n == null || n.length != d.length) {
				return layer;
			}
		}
		return -1;
	}

	private static final java.util.concurrent.atomic.AtomicInteger DISAGREEMENTS = new java.util.concurrent.atomic.AtomicInteger();

	private static void reportDisagreement(Job job, int layer, int[] day, int[] night, int tries) {
		int seen = DISAGREEMENTS.incrementAndGet();
		if (seen <= 20 || Integer.bitCount(seen) == 1) {
			RetroDragon.LOGGER.warn("section {} {} {}: day and night walks disagree in layer {} ({} vs {} ints) after {} walk(s) on {}; "
				+ "{} so far", job.x, job.y, job.z, layer, day == null ? 0 : day.length, night == null ? 0 : night.length, tries,
				onWorker() ? "the worker, handing it to the render thread" : "the render thread, night dropped", seen);
		}
	}

	private static final java.util.concurrent.atomic.LongAdder STAT_SECTIONS = new java.util.concurrent.atomic.LongAdder(),
		STAT_QUADS_IN = new java.util.concurrent.atomic.LongAdder(), STAT_QUADS_OUT = new java.util.concurrent.atomic.LongAdder(),
		STAT_WALK = new java.util.concurrent.atomic.LongAdder(), STAT_PACK = new java.util.concurrent.atomic.LongAdder();

	/** What meshing has cost since the last call, for the self-test's log; then the counters start over. */
	public static String stats() {
		long sections = STAT_SECTIONS.sumThenReset(), in = STAT_QUADS_IN.sumThenReset(), out = STAT_QUADS_OUT.sumThenReset();
		long walk = STAT_WALK.sumThenReset(), pack = STAT_PACK.sumThenReset();
		return String.format("%d sections meshed, %d quads from the block renderer, %d after merging (%.1f%%): "
			+ "%d faces became %d whole quads and %d fan quads; %.1f ms in the block renderer, %.1f ms packing and merging",
			sections, in, out, in == 0 ? 100.0 : out * 100.0 / in, Greedy.FACES_MERGED.sumThenReset(),
			Greedy.QUADS_PLAIN.sumThenReset(), Greedy.QUADS_FANNED.sumThenReset(), walk / 1.0e6, pack / 1.0e6);
	}

	/** One pass of beta's renderer over the section. Returns each layer's raw Tessellator vertices. */
	private static int[][] walk(Job job, WorldRegion region, Tessellator tessellator, Result result, Pass marking) {
		int[][] layers = new int[Terrain.LAYERS][];
		BlockRenderManager renderer = new BlockRenderManager(region);
		int blockEntities = 0;
		for (int layer = 0; layer < Terrain.LAYERS; layer++) {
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
						// Beta's second layer, split: liquids stay in it, ice and the like go to a third.
						// See Terrain.OVER.
						int wants = block.getRenderLayer();
						if (wants == 1 && !(block instanceof net.minecraft.block.LiquidBlock)) {
							wants = Terrain.OVER;
						}
						if (wants != layer) {
							otherLayer |= wants > layer;
							continue;
						}
						if (!started) {
							started = true;
							tessellator.startQuads();
							tessellator.setOffset(-job.x, -job.y, -job.z);
						}
						if (marking != null) {
							marking.baked = false;
							synchronized (LOCK) {
								renderer.render(block, x, y, z);
							}
							// What may be merged: the standard cube renderer (opaque or not: stone, glass, leaves,
							// ice), and liquids in their own layer. Greedy still checks every quad it is given
							// (whole face, one colour, one rectangle; flat for liquids), so this only has to rule
							// renderers out.
							boolean candidate = !marking.baked && (layer == 1
								? block instanceof net.minecraft.block.LiquidBlock : block.getRenderType() == 0);
							int[] marks = marking.marks[layer];
							if (marking.markCount[layer] == marks.length) {
								marking.marks[layer] = marks = java.util.Arrays.copyOf(marks, marks.length * 2);
							}
							marks[marking.markCount[layer]++] = ((MeshSource) tessellator).retrodragon$position() << 1 | (candidate ? 1 : 0);
							continue;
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

	/** Implemented on Tessellator by mixin. */
	public interface MeshSource {
		/** The vertices tessellated since {@code start}, leaving the Tessellator idle and empty. */
		int[] retrodragon$take();

		/** How many ints of vertices have been tessellated since {@code start}. */
		int retrodragon$position();

		/** Whether {@code start} has been called without a {@code draw} or {@code take} since. */
		boolean retrodragon$drawing();
	}
}
