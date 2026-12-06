package com.periut.retrodragon.mixin;

import java.util.HashSet;
import java.util.List;

import com.periut.retrodragon.gpu.Gpu;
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

	@Unique private final Terrain.Mesh retrodragon$mesh = new Terrain.Mesh();
	/** Bumped whenever what is in flight stops being wanted, so a late result can be recognised. */
	@Unique private int retrodragon$generation;
	@Unique private boolean retrodragon$pending;

	@Override
	public Terrain.Mesh retrodragon$mesh() {
		return retrodragon$mesh;
	}

	@Override
	public boolean retrodragon$built() {
		return built;
	}

	@Unique
	private Mesher.Job retrodragon$job() {
		return new Mesher.Job((ChunkBuilder) (Object) this,
			new WorldRegion(world, x - 1, y - 1, z - 1, x + 17, y + 17, z + 17), x, y, z, retrodragon$generation);
	}

	@Override
	public boolean retrodragon$queue() {
		if (retrodragon$pending) {
			return false;
		}
		retrodragon$pending = true;
		Mesher.submit(retrodragon$job());
		return true;
	}

	@Override
	public void retrodragon$meshNow() {
		retrodragon$generation++;
		retrodragon$pending = false;
		retrodragon$apply(Mesher.meshNow(retrodragon$job()));
	}

	@Override
	public void retrodragon$apply(Mesher.Result result) {
		if (result.job.generation() != retrodragon$generation || world == null) {
			return;
		}
		retrodragon$pending = false;
		if (result.failed) {
			retrodragon$meshNow();   // once more, here, where nothing can change underneath it
			return;
		}
		ChunkBuilder.chunkUpdates++;
		for (int layer = 0; layer < 2; layer++) {
			Terrain.upload(retrodragon$mesh, layer, result.layers[layer]);
			renderLayerEmpty[layer] = result.layers[layer] == null;
		}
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

	@Inject(method = "reset()V", at = @At("HEAD"))
	private void retrodragon$reset(CallbackInfo ci) {
		if (Gpu.I != null) {
			retrodragon$generation++;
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
