package com.periut.retrodragon.gl;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Display lists, as recorded calls. While a list is open, the calls worth keeping (geometry,
 * matrix and colour changes, texture binds, enables) are stored instead of run; calling the list
 * runs them. That is all beta needs -- a glyph is a quad followed by a translate.
 */
final class Lists {
	private static final Map<Integer, List<Runnable>> LISTS = new HashMap<>();
	private static List<Runnable> open;
	private static int next = 1;

	private Lists() {
	}

	static boolean recording() {
		return open != null;
	}

	/** True if a list is open and has taken the call. */
	static boolean record(Runnable call) {
		if (open == null) {
			return false;
		}
		open.add(call);
		return true;
	}

	static int generate(int count) {
		int first = next;
		next += Math.max(count, 1);
		return first;
	}

	static void begin(int list) {
		LISTS.put(list, open = new ArrayList<>(2));
	}

	static void end() {
		open = null;
	}

	static void call(int list) {
		List<Runnable> calls = LISTS.get(list);
		if (calls != null) {
			for (int i = 0, size = calls.size(); i < size; i++) {
				calls.get(i).run();
			}
		}
	}

	static void delete(int list, int count) {
		for (int i = 0; i < count; i++) {
			LISTS.remove(list + i);
		}
	}

	/** Copies geometry out of the caller's buffers, which will not outlive the call. */
	static void capture(int mode, int count, FloatBuffer position, int positionAt, int positionSize, int positionStride,
			FloatBuffer uv, int uvAt, int uvStride, ByteBuffer color, int colorAt, int colorStride,
			ByteBuffer normal, int normalAt, int normalStride) {
		if (count <= 0) {
			return;
		}
		ByteBuffer bytes = ByteBuffer.allocate(count * 32).order(ByteOrder.nativeOrder());
		FloatBuffer floats = bytes.asFloatBuffer();
		for (int i = 0; i < count; i++) {
			for (int k = 0; k < positionSize; k++) {
				floats.put(i * 8 + k, position.get(positionAt + i * positionStride + k));
			}
			if (uv != null) {
				floats.put(i * 8 + 3, uv.get(uvAt + i * uvStride)).put(i * 8 + 4, uv.get(uvAt + i * uvStride + 1));
			}
			if (color != null) {
				bytes.put(i * 32 + 20, color, colorAt + i * colorStride, 4);
			}
			if (normal != null) {
				bytes.put(i * 32 + 24, normal, normalAt + i * normalStride, 3);
			}
		}
		boolean hasUv = uv != null, hasColor = color != null, hasNormal = normal != null;
		open.add(() -> Batch.submit(mode, count, floats, 0, 3, 8, hasUv ? floats : null, 3, 8,
			hasColor ? bytes : null, 20, 32, hasNormal ? bytes : null, 24, 32));
	}
}
