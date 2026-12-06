package com.periut.retrodragon.mixin;

import com.periut.retrodragon.terrain.Mesher;

import net.minecraft.world.World;
import net.minecraft.world.WorldRegion;
import net.minecraft.world.biome.source.BiomeSource;
import net.minecraft.world.chunk.Chunk;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** What the block renderer sees of the world while a section is being meshed. */
@Mixin(WorldRegion.class)
public class WorldRegionMixin {
	@Shadow private World world;

	/** Light with the sun where the meshing pass wants it, rather than where it is this minute. */
	@Redirect(method = "getRawBrightness(IIIZ)I",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/world/chunk/Chunk;getLight(IIII)I"))
	private int retrodragon$light(Chunk chunk, int x, int y, int z, int darkness) {
		return Mesher.light(chunk, x, y, z, darkness);
	}

	/** The same for blocks above the build limit, which beta lights without asking a chunk. */
	@Redirect(method = "getRawBrightness(IIIZ)I",
		at = @At(value = "FIELD", opcode = Opcodes.GETFIELD, target = "Lnet/minecraft/world/World;ambientDarkness:I",
			ordinal = 0))
	private int retrodragon$darkness(World world) {
		return Mesher.darkness(world);
	}

	/**
	 * A biome source of the mesher's own. Beta's hands back shared scratch arrays that the caller
	 * reads after the call returns, which two threads cannot do at once; a subclass a mod has
	 * installed is left alone, since it cannot be copied.
	 */
	@Inject(method = "getBiomeSource()Lnet/minecraft/world/biome/source/BiomeSource;", at = @At("HEAD"), cancellable = true)
	private void retrodragon$biomeSource(CallbackInfoReturnable<BiomeSource> cir) {
		if (Mesher.onWorker() && world.getBiomeSource().getClass() == BiomeSource.class) {
			cir.setReturnValue(Mesher.biomes(world));
		}
	}
}
