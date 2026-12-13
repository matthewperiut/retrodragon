package com.periut.retrodragon.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.block.LiquidBlock;
import net.minecraft.block.material.Material;
import net.minecraft.world.BlockView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Draws the surface of water that lies under ice.
 *
 * <p>Beta never draws a liquid's face against ice. But water under a block stands 1/8 short of it, so
 * a sheet of ice has a thin gap of air under it, and from the side, through that gap, the water's
 * surface should be seen running in under the ice; instead it was missing, with the bed in its place.
 * The gap is only seen from an opening, and from a normal eye height only a little way in, so the top
 * face is drawn under ice within two blocks of air at the ice's level. Seen through ice it stays
 * hidden: ice goes into depth before the liquids are drawn (see Terrain.OVER). One material read per
 * liquid face, and up to twelve block reads, nearest first, only for those under ice.
 */
@Mixin(LiquidBlock.class)
public class WaterUnderIceMixin {
	@ModifyReturnValue(method = "isSideVisible(Lnet/minecraft/world/BlockView;IIII)Z", at = @At("RETURN"))
	private boolean retrodragon$underIce(boolean visible, BlockView view, int x, int y, int z, int side) {
		// The coordinates are the neighbour's: for the top face, the block above.
		// ponytail: 2 blocks in from an opening; deeper only shows with the eye almost at ice level.
		return visible || side == 1 && view.getMaterial(x, y, z) == Material.ICE && retrodragon$nearAir(view, x, y, z);
	}

	/** Air beside this ice (4 reads, the usual answer), else air two steps away (8 more). */
	private static boolean retrodragon$nearAir(BlockView view, int x, int y, int z) {
		if (view.getBlockId(x - 1, y, z) == 0 || view.getBlockId(x + 1, y, z) == 0
			|| view.getBlockId(x, y, z - 1) == 0 || view.getBlockId(x, y, z + 1) == 0) {
			return true;
		}
		return view.getBlockId(x - 2, y, z) == 0 || view.getBlockId(x + 2, y, z) == 0
			|| view.getBlockId(x, y, z - 2) == 0 || view.getBlockId(x, y, z + 2) == 0
			|| view.getBlockId(x - 1, y, z - 1) == 0 || view.getBlockId(x + 1, y, z - 1) == 0
			|| view.getBlockId(x - 1, y, z + 1) == 0 || view.getBlockId(x + 1, y, z + 1) == 0;
	}
}
