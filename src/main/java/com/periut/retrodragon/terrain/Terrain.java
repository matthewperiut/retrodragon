package com.periut.retrodragon.terrain;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.ArrayDeque;
import java.util.Map;
import java.util.TreeMap;

import com.periut.retrodragon.gl.Gl;
import com.periut.retrodragon.gpu.Gpu;

import net.minecraft.client.render.chunk.ChunkBuilder;
import org.lwjgl.BufferUtils;

/**
 * Where meshed sections live on the GPU: one vertex buffer for all of them, so a layer of the
 * world is a single multi-draw. Each section with geometry also holds a slot, which is the index
 * its vertices carry to find the section's camera-relative origin.
 */
public final class Terrain {
	/** A section's place in the arena. Lives on its ChunkBuilder (see ChunkBuilderMixin). */
	public static final class Mesh {
		int slot = -1;
		final int[] first = new int[LAYERS], quads = new int[LAYERS];
	}

	/** What ChunkBuilderMixin adds to every ChunkBuilder. */
	public interface Section {
		Mesh retrodragon$mesh();

		/** A change is about to mark this section dirty: see {@link Batch#touch}. */
		void retrodragon$touch();

		/** A mesh of it is finished, whether or not it goes on screen yet. */
		void retrodragon$landed(Mesher.Result result);

		/** Meshed at least once since it last moved, so a change to it is a change the player can see. */
		boolean retrodragon$built();

		/** Changed while on screen: its next mesh is in a {@link Batch}. */
		boolean retrodragon$changed();

		/**
		 * Sends the section to the background mesher; false if it is already there, or the mesher is full and
		 * it is not {@code urgent}: changed on screen, which goes ahead of everything else.
		 */
		boolean retrodragon$queue(boolean urgent);

		void retrodragon$meshNow();

		void retrodragon$apply(Mesher.Result result);
	}

	/** Frames a freed range sits out before reuse, so no frame still on its way to the GPU reads it rewritten. */
	private static final int QUARANTINE = 4;
	private static final int MAX_SLOTS = 65536;

	private static long buffer, rects;   // vertices, and a rectangle of the atlas for every four of them
	private static int capacity;                                           // in vertices
	private static final TreeMap<Integer, Integer> FREE = new TreeMap<>();   // first vertex -> length
	private static final ArrayDeque<int[]> RETIRED = new ArrayDeque<>();     // first, length, frame
	private static final ArrayDeque<Integer> FREE_SLOTS = new ArrayDeque<>();
	private static int slots, frame;

	/**
	 * Beta has two layers: solid and cutout, then translucent. It draws the translucent one twice,
	 * depth alone and then colour, so that water does not show through its own waves. That also means
	 * only the nearest translucent surface is ever seen: look through ice, and the water behind it is
	 * gone. So translucent blocks that are not liquids are meshed apart, as layer {@code OVER}, and
	 * drawn after the liquids' colour, on top of them. Their depth goes in first, before the liquids'
	 * passes, so water is never seen through ice (as in vanilla) and only the nearest ice surface is
	 * drawn; what changes is that water no longer hides behind ice that is in front of nothing, e.g. the
	 * surface under a sheet of ice seen from the side, through the gap a liquid leaves below a block.
	 */
	public static final int LAYERS = 3, OVER = 2;

	private static int[] drawQuads = new int[4096], drawFirst = new int[4096], overQuads = new int[4096], overFirst = new int[4096];
	private static int lastDraws, lastOver;
	private static float lastDaylight;
	private static FloatBuffer offsets = BufferUtils.createFloatBuffer(4096 * 4);
	/** The one direct buffer meshes pass through on their way to the GPU. */
	private static ByteBuffer staging = BufferUtils.createByteBuffer(1 << 20);

	private Terrain() {
	}

	/** Replaces one layer of a section's mesh; null or empty clears it. */
	public static void upload(Mesh mesh, int layer, ByteBuffer vertices) {
		if (mesh.quads[layer] > 0) {
			RETIRED.add(new int[] { mesh.first[layer], mesh.quads[layer] * 4, frame });
			mesh.quads[layer] = 0;
		}
		// What the mesher hands over: every quad's four vertices, then every quad's rectangle.
		int count = vertices == null ? 0 : vertices.remaining() / Gpu.TERRAIN_QUAD * 4;
		if (count > 0 && mesh.slot < 0) {
			mesh.slot = FREE_SLOTS.isEmpty() ? slots < MAX_SLOTS ? slots++ : -1 : FREE_SLOTS.pop();
		}
		if (count == 0 || mesh.slot < 0) {
			releaseSlot(mesh);
			return;
		}
		for (int at = 0; at < count; at++) {   // stamp the slot into every vertex
			vertices.putShort(vertices.position() + at * Gpu.TERRAIN_VERTEX + 6, (short) mesh.slot);
		}
		int first = allocate(count), bytes = count * Gpu.TERRAIN_VERTEX;
		if (staging.capacity() < bytes) {
			staging = BufferUtils.createByteBuffer(Integer.highestOneBit(bytes) * 2);
		}
		staging.clear().put(0, vertices, vertices.position(), bytes).limit(bytes);
		Gpu.I.bufUpload(buffer, (long) first * Gpu.TERRAIN_VERTEX, staging);
		staging.clear().put(0, vertices, vertices.position() + bytes, count / 4 * Gpu.TERRAIN_RECT).limit(count / 4 * Gpu.TERRAIN_RECT);
		Gpu.I.bufUpload(rects, (long) first / 4 * Gpu.TERRAIN_RECT, staging);
		mesh.first[layer] = first;
		mesh.quads[layer] = count / 4;
	}

	public static void free(Mesh mesh) {
		for (int layer = 0; layer < LAYERS; layer++) {
			upload(mesh, layer, null);
		}
	}

	private static void releaseSlot(Mesh mesh) {
		if (mesh.slot >= 0 && mesh.quads[0] == 0 && mesh.quads[1] == 0 && mesh.quads[OVER] == 0) {
			FREE_SLOTS.push(mesh.slot);
			mesh.slot = -1;
		}
	}

	private static int allocate(int count) {
		for (Map.Entry<Integer, Integer> range : FREE.entrySet()) {
			if (range.getValue() >= count) {
				int first = range.getKey(), length = range.getValue();
				FREE.remove(first);
				if (length > count) {
					FREE.put(first + count, length - count);
				}
				return first;
			}
		}
		int grown = Math.max(Math.max(capacity * 2, 1 << 18), capacity + count);
		long bigger = Gpu.I.bufCreate((long) grown * Gpu.TERRAIN_VERTEX);
		long biggerRects = Gpu.I.bufCreate((long) grown / 4 * Gpu.TERRAIN_RECT);
		if (buffer != 0L) {
			Gpu.I.bufCopy(buffer, bigger, (long) capacity * Gpu.TERRAIN_VERTEX);
			Gpu.I.bufCopy(rects, biggerRects, (long) capacity / 4 * Gpu.TERRAIN_RECT);
			Gpu.I.bufDelete(buffer);
			Gpu.I.bufDelete(rects);
		}
		rects = biggerRects;
		release(capacity, grown - capacity);
		buffer = bigger;
		capacity = grown;
		return allocate(count);
	}

	private static void release(int first, int length) {
		Map.Entry<Integer, Integer> before = FREE.floorEntry(first), after = FREE.ceilingEntry(first);
		if (before != null && before.getKey() + before.getValue() == first) {
			first = before.getKey();
			length += before.getValue();
		}
		if (after != null && first + length == after.getKey()) {
			length += FREE.remove(after.getKey());
		}
		FREE.put(first, length);
	}

	/** Quads in the sections' meshes right now, and the arena's size in bytes, for the self-test's log. */
	public static String stats() {
		long free = 0;
		for (int length : FREE.values()) {
			free += length;
		}
		for (int[] range : RETIRED) {
			free += range[1];
		}
		return String.format("%d quads in the arena (%.1f MB of %.1f MB)", (capacity - free) / 4,
			(capacity - free) / 4 * (double) Gpu.TERRAIN_QUAD / (1 << 20), capacity / 4 * (double) Gpu.TERRAIN_QUAD / (1 << 20));
	}

	/** Once a frame: ranges freed long enough ago become reusable. */
	public static void endFrame() {
		frame++;
		while (!RETIRED.isEmpty() && frame - RETIRED.peek()[2] >= QUARANTINE) {
			int[] range = RETIRED.poll();
			release(range[0], range[1]);
		}
	}

	/** Draws {@code layer} of every visible section in {@code sections[from, to)}. */
	public static int draw(ChunkBuilder[] sections, int from, int to, int layer, double cameraX, double cameraY,
			double cameraZ, float daylight) {
		if (to - from > drawQuads.length) {
			drawQuads = new int[to - from];
			drawFirst = new int[to - from];
			overQuads = new int[to - from];
			overFirst = new int[to - from];
		}
		if (slots * 4 > offsets.capacity()) {
			offsets = BufferUtils.createFloatBuffer(Integer.highestOneBit(slots) * 8);
		}
		offsets.clear();
		int draws = 0, over = 0;
		for (int i = from; i < to; i++) {
			ChunkBuilder section = sections[i];
			if (section.renderLayerEmpty[layer] || !section.inFrustum) {
				continue;
			}
			Mesh mesh = ((Section) section).retrodragon$mesh();
			if (layer == 1 && mesh.quads[OVER] > 0) {
				overQuads[over] = mesh.quads[OVER];
				overFirst[over++] = mesh.first[OVER];
			} else if (mesh.quads[layer] == 0) {
				continue;
			}
			if (mesh.quads[layer] > 0) {
				drawQuads[draws] = mesh.quads[layer];
				drawFirst[draws++] = mesh.first[layer];
			}
			offsets.put(mesh.slot * 4, (float) (section.x - cameraX)).put(mesh.slot * 4 + 1, (float) (section.y - cameraY))
				.put(mesh.slot * 4 + 2, (float) (section.z - cameraZ));
		}
		lastDraws = draws;
		lastOver = over;
		lastDaylight = daylight;
		// Before the liquids' first pass (depth-only with fancy graphics, the only one with fast): ice into
		// depth alone, so water behind any ice face fails the depth test, and only the nearest ice surface
		// passes it (LEQUAL, equal depth) when its colour is drawn after the liquids. See OVER.
		if (over > 0) {
			int mask = Gl.colorMask();
			Gl.glColorMask(false, false, false, false);
			Gl.drawTerrain(buffer, rects, overQuads, overFirst, over, offsets.limit(Math.max(slots, 1) * 4).position(0), daylight);
			Gl.glColorMask((mask & 1) != 0, (mask & 2) != 0, (mask & 4) != 0, (mask & 8) != 0);
		}
		redraw();
		return draws + over;
	}

	/** The last {@link #draw} again, under whatever GL state is current now. */
	public static void redraw() {
		if (lastDraws > 0) {
			Gl.drawTerrain(buffer, rects, drawQuads, drawFirst, lastDraws, offsets.limit(Math.max(slots, 1) * 4).position(0),
				lastDaylight);
		}
		// Colour only: its depth went in before the liquids' passes (see draw). Skipped in the depth-only pass.
		if (lastOver > 0 && Gl.writesColor()) {
			Gl.drawTerrain(buffer, rects, overQuads, overFirst, lastOver, offsets.limit(Math.max(slots, 1) * 4).position(0),
				lastDaylight);
		}
		// F4: the layer's polygons over it as lines, once its colour is down (not in a depth-only pass).
		if (com.periut.retrodragon.Settings.wireframe && Gl.writesColor()) {
			Gl.drawTerrainWire(buffer, rects, drawQuads, drawFirst, lastDraws, offsets.limit(Math.max(slots, 1) * 4).position(0));
			Gl.drawTerrainWire(buffer, rects, overQuads, overFirst, lastOver, offsets.limit(Math.max(slots, 1) * 4).position(0));
		}
	}
}
