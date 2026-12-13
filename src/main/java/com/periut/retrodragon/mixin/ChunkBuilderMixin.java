package com.periut.retrodragon.mixin;

import java.util.HashSet;
import java.util.List;

import com.periut.retrodragon.gpu.Gpu;
import com.periut.retrodragon.terrain.Batch;
import com.periut.retrodragon.terrain.Mesher;
import com.periut.retrodragon.terrain.Terrain;

import net.minecraft.block.entity.BlockEntity;
import net.minecraft.client.render.block.entity.BlockEntityRenderDispatcher;
import net.minecraft.client.render.chunk.ChunkBuilder;
import net.minecraft.world.World;
import net.minecraft.world.WorldRegion;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A section's mesh, in place of the three display lists beta kept for it. */
@Mixin(ChunkBuilder.class)
public abstract class ChunkBuilderMixin implements Terrain.Section {
	@Shadow public World world;
	@Shadow public int x;
	@Shadow public int y;
	@Shadow public int z;
	@Shadow public boolean[] renderLayerEmpty;
	@Shadow public List<BlockEntity> blockEntities;
	@Shadow private List<BlockEntity> currentBlockEntities;
	@Shadow private boolean built;
	@Shadow public boolean dirty;

	@Unique private final Terrain.Mesh retrodragon$mesh = new Terrain.Mesh();
	/** Bumped with every mesh asked for. */
	@Unique private int retrodragon$generation;
	/** The generation of the mesh on screen (after a reset, of the last one asked for): an older or equal result is dropped. */
	@Unique private int retrodragon$shown;
	@Unique private boolean retrodragon$pending;
	/** The batch its next mesh goes on screen with, from when it is marked dirty until that mesh is asked for. */
	@Unique private Batch retrodragon$batch;
	/** The batch of the mesh on the background thread, if any. */
	@Unique private Batch retrodragon$sent;

	@Override
	public Terrain.Mesh retrodragon$mesh() {
		return retrodragon$mesh;
	}

	@Override
	public void retrodragon$touch() {
		Batch.touch(retrodragon$batch);
		Batch.touch(retrodragon$sent);
	}

	@Override
	public void retrodragon$landed(Mesher.Result result) {
		if (result.job.generation() == retrodragon$generation) {
			retrodragon$pending = false;   // free to be sent again, even while this one is held
			retrodragon$sent = null;
		}
	}

	@Override
	public boolean retrodragon$changed() {
		return retrodragon$batch != null;
	}

	@Override
	public boolean retrodragon$built() {
		return built;
	}

	@Unique
	private Mesher.Job retrodragon$job() {
		Batch batch = retrodragon$batch;
		retrodragon$batch = null;
		return new Mesher.Job((ChunkBuilder) (Object) this,
			new WorldRegion(world, x - 1, y - 1, z - 1, x + 17, y + 17, z + 17), x, y, z, ++retrodragon$generation, batch);
	}

	@Override
	public boolean retrodragon$queue(boolean urgent) {
		if (retrodragon$pending || !urgent && !Mesher.hasRoom()) {
			return false;
		}
		retrodragon$pending = true;
		Mesher.Job job = retrodragon$job();
		retrodragon$sent = job.batch();
		Mesher.submit(job, urgent);
		return true;
	}

	@Override
	public void retrodragon$meshNow() {
		retrodragon$pending = false;
		retrodragon$sent = null;
		Batch.arrive(Mesher.meshNow(retrodragon$job()));
	}

	@Override
	public void retrodragon$apply(Mesher.Result result) {
		if (result.job.generation() <= retrodragon$shown || world == null) {
			return;
		}
		retrodragon$shown = result.job.generation();
		if (result.failed) {
			retrodragon$meshNow();   // once more, here, where nothing can change underneath it
			return;
		}
		ChunkBuilder.chunkUpdates++;
		for (int layer = 0; layer < Terrain.LAYERS; layer++) {
			Terrain.upload(retrodragon$mesh, layer, result.layers[layer]);
		}
		renderLayerEmpty[0] = result.layers[0] == null;
		renderLayerEmpty[1] = result.layers[1] == null && result.layers[Terrain.OVER] == null;
		HashSet<BlockEntity> before = new HashSet<>(blockEntities);
		blockEntities.clear();
		for (int i = 0; i < result.blockEntities.length; i += 3) {
			BlockEntity entity = world.getBlockEntity(result.blockEntities[i], result.blockEntities[i + 1],
				result.blockEntities[i + 2]);
			if (entity != null && BlockEntityRenderDispatcher.INSTANCE.hasRenderer(entity)) {
				blockEntities.add(entity);
			}
		}
		for (BlockEntity entity : blockEntities) {
			if (!before.remove(entity)) {
				currentBlockEntities.add(entity);
			}
		}
		currentBlockEntities.removeAll(before);
		built = true;
	}

	/**
	 * A section on screen, changed by a block or two: its new mesh goes on screen with the others changed
	 * alongside it. One never built, or changed by a chunk's worth arriving, is loading, and is shown as soon as it is meshed.
	 */
	@Inject(method = "invalidate()V", at = @At("HEAD"))
	private void retrodragon$invalidate(CallbackInfo ci) {
		if (Gpu.I != null && built && !dirty && retrodragon$batch == null && Batch.small()) {
			retrodragon$batch = Batch.join();
		}
	}

	@Inject(method = "reset()V", at = @At("HEAD"))
	private void retrodragon$reset(CallbackInfo ci) {
		if (Gpu.I != null) {
			if (retrodragon$batch != null) {
				Batch.leave(retrodragon$batch);
				retrodragon$batch = null;
			}
			retrodragon$sent = null;
			retrodragon$shown = ++retrodragon$generation;
			retrodragon$pending = false;
			Terrain.free(retrodragon$mesh);
		}
	}

	/** Anything that still asks for a rebuild directly gets one, immediately. */
	@Inject(method = "rebuild()V", at = @At("HEAD"), cancellable = true)
	private void retrodragon$rebuild(CallbackInfo ci) {
		if (Gpu.I != null) {
			ci.cancel();
			retrodragon$meshNow();
		}
	}
}
