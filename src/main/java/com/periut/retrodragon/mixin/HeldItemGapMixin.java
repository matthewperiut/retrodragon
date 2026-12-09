package com.periut.retrodragon.mixin;

import net.minecraft.client.render.item.HeldItemRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

/**
 * MC-73186: the slivers you can see through along the edges of a held tool, often with a pixel of
 * the wrong colour in them.
 *
 * <p>Beta stretches each item icon over 15.99 of its 16 texels, so that a filtered sample cannot
 * reach the next icon. The held item is that icon extruded into a slab, with side walls at exact
 * sixteenths; the texture under them is a little smaller, so along the outline the wall and the
 * front face's last texel do not meet. The icon is sampled nearest here, which needs no such margin,
 * so it gets all 16 texels and the slab closes.
 *
 * <p>Only {@code renderItem}: the overlays in this class are flat quads with no seams. Optional,
 * because StationAPI's renderer replaces the method.
 */
@Mixin(HeldItemRenderer.class)
public class HeldItemGapMixin {
	@ModifyConstant(method = "renderItem(Lnet/minecraft/entity/LivingEntity;Lnet/minecraft/item/ItemStack;)V",
		constant = @Constant(floatValue = 15.99F), require = 0) // skipped under StationAPI arsenic: see MixinPlugin
	private float retrodragon$wholeIcon(float zoomed) {
		return 16.0F;
	}
}
