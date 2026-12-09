package com.periut.retrodragon.gl;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Display lists, as recorded calls. While a list is open, the calls worth keeping (geometry,
 * matrix and colour changes, texture binds, enables) are stored instead of run; calling the list
 * runs them. That is all beta needs -- a glyph is a quad followed by a translate.
 */
final class Lists {
	private static final Runnable[] EMPTY = {};
	/** By list name; names are handed out in order from 1, so an array does. */
	private static Runnable[][] lists = new Runnable[1024][];
	private static List<Runnable> open;
	private static int openName;
	private static int next = 1;
	/** Goes up whenever a list is defined or deleted, so a cache of lists can tell it is still good. */
	static int generation;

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
		open = new ArrayList<>(2);
		openName = list;
		store(list, EMPTY);
	}

	static void end() {
		if (open != null) {
			store(openName, open.toArray(EMPTY));
		}
		open = null;
	}

	private static void store(int list, Runnable[] calls) {
		if (list < 0) {
			return;
		}
		if (list >= lists.length) {
			lists = java.util.Arrays.copyOf(lists, Math.max(list + 1, lists.length * 2));
		}
		lists[list] = calls;
		generation++;
	}

	/** The calls list {@code list} was recorded with, or null if there is no such list. */
	static Runnable[] get(int list) {
		return list >= 0 && list < lists.length ? lists[list] : null;
	}

	static void call(int list) {
		Runnable[] calls = get(list);
		if (calls != null) {
			for (Runnable call : calls) {
				call.run();
			}
		}
	}

	static void delete(int list, int count) {
		for (int i = 0; i < count; i++) {
			if (list + i >= 0 && list + i < lists.length) {
				lists[list + i] = null;
			}
		}
		generation++;
	}

	/** A recorded glTranslatef. Kept as data, so {@link FastText} can read a glyph's advance. */
	record Translate(float x, float y, float z) implements Runnable {
		@Override
		public void run() {
			Gl.glTranslatef(x, y, z);
		}
	}

	/** A recorded glColor, as the packed colour it sets. */
	record Color(int color) implements Runnable {
		@Override
		public void run() {
			Gl.color = color;
		}
	}

	/** Recorded geometry: {@code count} vertices of 32 bytes, as {@link #capture} lays them out. */
	record Geometry(int mode, int count, ByteBuffer bytes, FloatBuffer floats, boolean hasUv, boolean hasColor,
			boolean hasNormal) implements Runnable {
		@Override
		public void run() {
			Batch.submit(mode, count, floats, 0, 3, 8, hasUv ? floats : null, 3, 8,
				hasColor ? bytes : null, 20, 32, hasNormal ? bytes : null, 24, 32);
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
		open.add(new Geometry(mode, count, bytes, floats, uv != null, color != null, normal != null));
	}
}
