package com.periut.retrodragon.mixin.stapi;

import com.periut.retrodragon.terrain.Mesher;

import net.minecraft.client.render.Tessellator;
import net.modificationstation.stationapi.impl.client.arsenic.renderer.render.BakedModelRendererImpl;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * StationAPI's block models write quads straight into a Tessellator's array, past the methods
 * TessellatorMixin watches, through a reference it took to {@code Tessellator.INSTANCE} at start-up.
 * On the mesher's thread that reference is swapped for the mesher's own Tessellator here.
 */
@Mixin(BakedModelRendererImpl.class)
public class BakedModelRendererMixin {
	@Redirect(method = "renderQuad", require = 1, at = @At(value = "FIELD", opcode = Opcodes.GETFIELD,
		target = "Lnet/modificationstation/stationapi/impl/client/arsenic/renderer/render/BakedModelRendererImpl;"
			+ "tessellator:Lnet/minecraft/client/render/Tessellator;"))
	private Tessellator retrodragon$meshTessellator(BakedModelRendererImpl self) {
		Mesher.bakedQuad();   // not the standard cube renderer's: kept out of greedy meshing
		Tessellator mine = Mesher.redirect(Tessellator.INSTANCE);
		return mine != null ? mine : Tessellator.INSTANCE;
	}
}
