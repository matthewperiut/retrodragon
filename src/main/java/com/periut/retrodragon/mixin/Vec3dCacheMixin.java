package com.periut.retrodragon.mixin;

import java.util.ArrayList;
import java.util.List;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.periut.retrodragon.terrain.Mesher;

import net.minecraft.util.math.Vec3d;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * Makes {@code Vec3d}'s object pool per-thread.
 *
 * The vanilla pool is a static ArrayList plus a static counter. Fluid rendering allocates from it
 * (via {@code LiquidBlock.getFlow}), so meshing off-thread races the main thread's own use of the
 * pool and throws IndexOutOfBounds almost immediately.
 *
 * A pool only shrinks back when its thread calls {@code resetCacheCount}: the game does once a tick,
 * the mesher once a section. A thread that has never called it gets plain objects instead of a pool,
 * because a pool nothing resets keeps every vector it ever handed out.
 *
 * Inert until async meshing starts: one volatile read, then the vanilla path.
 */
@Mixin(Vec3d.class)
public class Vec3dCacheMixin {
	@Unique private static final ThreadLocal<List<Vec3d>> retrodragon$cache = ThreadLocal.withInitial(ArrayList::new);
	/** [0] vectors handed out since the last reset; [1] nonzero once this thread has reset at all. */
	@Unique private static final ThreadLocal<int[]> retrodragon$count = ThreadLocal.withInitial(() -> new int[2]);

	@WrapMethod(method = "createCached(DDD)Lnet/minecraft/util/math/Vec3d;")
	private static Vec3d retrodragon$createCached(double x, double y, double z, Operation<Vec3d> original) {
		if (!Mesher.threaded) {
			return original.call(x, y, z);
		}
		int[] count = retrodragon$count.get();
		if (count[1] == 0) {
			return Vec3d.create(x, y, z);
		}
		List<Vec3d> cache = retrodragon$cache.get();
		if (count[0] >= cache.size()) {
			cache.add(Vec3d.create(0.0, 0.0, 0.0));
		}
		Vec3d vec = cache.get(count[0]++);
		vec.x = x;
		vec.y = y;
		vec.z = z;
		return vec;
	}

	@WrapMethod(method = "resetCacheCount()V")
	private static void retrodragon$resetCacheCount(Operation<Void> original) {
		if (Mesher.threaded) {
			int[] count = retrodragon$count.get();
			count[0] = 0;
			count[1] = 1;
		} else {
			original.call();
		}
	}

	@WrapMethod(method = "clearCache()V")
	private static void retrodragon$clearCache(Operation<Void> original) {
		if (Mesher.threaded) {
			retrodragon$cache.get().clear();
			retrodragon$count.get()[0] = 0;
		} else {
			original.call();
		}
	}
}
