package com.periut.retrodragon.mixin;

import org.lwjgl.opengl.ARBVertexBufferObject;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL30;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Adds nothing. A mixin plugin is only shown the classes some mixin targets, and these have no
 * other; naming them here is what lets {@link com.periut.retrodragon.asm.MixinPlugin} rewrite them.
 */
@Mixin(value = { GL12.class, GL13.class, GL14.class, GL15.class, GL30.class, ARBVertexBufferObject.class }, remap = false)
public class GlClassesMixin {
}
