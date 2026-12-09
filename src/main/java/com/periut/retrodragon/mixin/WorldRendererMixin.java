package com.periut.retrodragon.mixin;

import java.util.Comparator;
import java.util.List;

import com.periut.retrodragon.gpu.Gpu;
import com.periut.retrodragon.terrain.Batch;
import com.periut.retrodragon.terrain.Mesher;
import com.periut.retrodragon.terrain.Terrain;

import net.minecraft.client.Minecraft;
import net.minecraft.client.render.WorldRenderer;
import net.minecraft.client.render.chunk.ChunkBuilder;
import net.minecraft.entity.LivingEntity;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Sends dirty sections to the mesher and draws meshed ones, where beta compiled and called lists. */
@Mixin(WorldRenderer.class)
public abstract class WorldRendererMixin {
	/** Squared distance to a section's centre within which an already-built section is re-meshed in the same frame. */
	private static final float NEAR = 28.0F * 28.0F;
	/** What one frame may spend here. Preparing a section can load or generate the chunks around it. */
	private static final long BUDGET = 4_000_000L;
	/**
	 * Squared distance within which a section changed on screen goes to the mesher ahead of everything,
	 * as the rest of its batch waits for it. Farther out, changes are mostly the world still loading.
	 */
	private static final float URGENT = 64.0F * 64.0F;

	@Shadow private Minecraft client;
	@Shadow private World world;
	@Shadow private ChunkBuilder[] sortedChunks;
	@Shadow private ChunkBuilder[] chunks;
	@Shadow private List<ChunkBuilder> dirtyChunks;
	@Shadow private int chunkCount;
	@Shadow private int chunkCountX;
	@Shadow private int chunkCountY;
	@Shadow private int chunkCountZ;
	@Shadow private int invisibleChunkCount;
	@Shadow private int compiledChunkCount;
	@Shadow private int emptyChunkCount;

	/**
	 * Nearest first. A section the player can already see and has just changed -- a block placed or
	 * broken, a torch lit -- is meshed here and now, so the change is on screen in the frame it
	 * happened. Everything else, which is to say world loading, goes to the background thread.
	 * Whatever does not fit in the frame's budget stays dirty for the next one.
	 */
	@Inject(method = "compileChunks(Lnet/minecraft/entity/LivingEntity;Z)Z", at = @At("HEAD"), cancellable = true)
	private void retrodragon$compileChunks(LivingEntity camera, boolean force, CallbackInfoReturnable<Boolean> cir) {
		if (Gpu.I == null) {
			return;
		}
		cir.setReturnValue(true);
		Batch.nextFrame();
		for (Mesher.Result result = Mesher.poll(); result != null; result = Mesher.poll()) {
			Batch.arrive(result);
		}
		if (Mesher.takeRemesh() && chunks != null) {   // greedy meshing was switched: every mesh is the other kind
			for (ChunkBuilder section : chunks) {
				if (section != null && !section.dirty) {
					dirtyChunks.add(section);
					section.dirty = true;   // not invalidate(): this is no change to batch (see Batch)
				}
			}
		}
		Mesher.backlog = dirtyChunks.size();
		if (dirtyChunks.isEmpty()) {
			return;
		}
		dirtyChunks.sort(Comparator.comparingDouble(section -> section.squaredDistanceTo(camera)));
		long deadline = System.nanoTime() + BUDGET;
		int kept = 0;
		for (int i = 0; i < dirtyChunks.size(); i++) {
			ChunkBuilder section = dirtyChunks.get(i);
			Terrain.Section mesh = (Terrain.Section) section;
			boolean sent = false;
			boolean urgent = mesh.retrodragon$changed() && section.squaredDistanceTo(camera) < URGENT;
			if (i == 0 || System.nanoTime() < deadline) {
				if (mesh.retrodragon$built() && section.squaredDistanceTo(camera) < NEAR) {
					mesh.retrodragon$meshNow();
					sent = true;
				} else {
					sent = mesh.retrodragon$queue(urgent);
				}
			} else if (urgent && System.nanoTime() < deadline + BUDGET) {
				sent = mesh.retrodragon$queue(true);   // quick to send, its chunks being loaded
			}
			if (sent) {
				section.dirty = false;
			} else {
				dirtyChunks.set(kept++, section);
			}
		}
		dirtyChunks.subList(kept, dirtyChunks.size()).clear();
	}

	/**
	 * A block or two changing (not a chunk's worth arriving) is about to mark these sections dirty: they go
	 * on screen together, and with any mesh of theirs not yet on screen (see Batch).
	 */
	@Inject(method = "markDirty(IIIIII)V", at = @At("HEAD"))
	private void retrodragon$markDirty(int minX, int minY, int minZ, int maxX, int maxY, int maxZ, CallbackInfo ci) {
		if (Gpu.I == null || chunks == null) {
			return;
		}
		boolean small = maxX - minX <= 3 && maxZ - minZ <= 3;
		Batch.change(small);
		if (!small) {
			return;
		}
		for (int sx = minX >> 4; sx <= maxX >> 4; sx++) {
			for (int sy = minY >> 4; sy <= maxY >> 4; sy++) {
				for (int sz = minZ >> 4; sz <= maxZ >> 4; sz++) {
					int ix = Math.floorMod(sx, chunkCountX), iy = Math.floorMod(sy, chunkCountY), iz = Math.floorMod(sz, chunkCountZ);
					((Terrain.Section) chunks[(iz * chunkCountY + iy) * chunkCountX + ix]).retrodragon$touch();
				}
			}
		}
	}

	@Inject(method = "renderChunks(IIID)I", at = @At("HEAD"), cancellable = true)
	private void retrodragon$renderChunks(int from, int to, int layer, double tickDelta, CallbackInfoReturnable<Integer> cir) {
		if (Gpu.I == null) {
			return;
		}
		if (layer == 0) {   // the F3 screen's counters
			for (int i = from; i < to; i++) {
				chunkCount++;
				if (sortedChunks[i].renderLayerEmpty[0]) {
					emptyChunkCount++;
				} else if (!sortedChunks[i].inFrustum) {
					invisibleChunkCount++;
				} else {
					compiledChunkCount++;
				}
			}
		}
		LivingEntity camera = client.camera;
		// The sun, as one number: beta's own brightness for full sky light at this hour.
		float daylight = world.dimension.lightLevelToLuminance[Math.max(15 - world.ambientDarkness, 0)];
		cir.setReturnValue(Terrain.draw(sortedChunks, from, to, layer,
			camera.lastTickX + (camera.x - camera.lastTickX) * tickDelta,
			camera.lastTickY + (camera.y - camera.lastTickY) * tickDelta,
			camera.lastTickZ + (camera.z - camera.lastTickZ) * tickDelta, daylight));
	}

	/** Beta draws water twice, depth first and then colour, by replaying the lists it just drew. */
	@Inject(method = "renderLastChunks(ID)V", at = @At("HEAD"), cancellable = true)
	private void retrodragon$renderLastChunks(int layer, double tickDelta, CallbackInfo ci) {
		if (Gpu.I != null) {
			ci.cancel();
			Terrain.redraw();
		}
	}

	/** Dusk and dawn are a shader uniform; nothing needs rebuilding. */
	@Inject(method = "notifyAmbientDarknessChanged()V", at = @At("HEAD"), cancellable = true)
	private void retrodragon$ambientDarkness(CallbackInfo ci) {
		if (Gpu.I != null) {
			ci.cancel();
		}
	}
}
