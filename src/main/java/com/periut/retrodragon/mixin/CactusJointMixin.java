package com.periut.retrodragon.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.block.Block;
import net.minecraft.client.render.block.BlockRenderManager;
import net.minecraft.world.BlockView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Drops the two faces beta draws between stacked cacti.
 *
 * <p>A cactus's sides sit a pixel in, its top and bottom do not, and the test for drawing them only
 * asks whether the neighbour is a full opaque cube. Cactus is not, so at every joint of a column the
 * lower block's top and the upper block's bottom are both drawn, in the same plane, a pixel proud of
 * the sides. They flicker against each other, and edge on, with RGSS, they show as a dark line round
 * the column.
 *
 * <p>Only the top and bottom against another block of the same kind: the top of a column and the
 * face on the sand stay. Cacti in the hand and the inventory never reach this test.
 */
@Mixin(BlockRenderManager.class)
public class CactusJointMixin {
	@WrapOperation(method = "renderCactus(Lnet/minecraft/block/Block;IIIFFF)Z",
		at = @At(value = "INVOKE", target = "Lnet/minecraft/block/Block;isSideVisible(Lnet/minecraft/world/BlockView;IIII)Z"))
	private boolean retrodragon$hideJoint(Block block, BlockView view, int x, int y, int z, int side, Operation<Boolean> original) {
		// The coordinates are already the neighbour's; sides 0 and 1 are down and up.
		return !(side <= 1 && view.getBlockId(x, y, z) == block.id) && original.call(block, view, x, y, z, side);
	}
}
