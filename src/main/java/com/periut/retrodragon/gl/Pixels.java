package com.periut.retrodragon.gl;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;

import org.lwjgl.system.MemoryUtil;

/** Client pixel formats to and from the RGBA8 every texture is stored as. */
final class Pixels {
	private static ByteBuffer scratch = ByteBuffer.allocateDirect(1 << 20).order(ByteOrder.nativeOrder());

	private Pixels() {
	}

	static ByteBuffer scratch(int bytes) {
		if (scratch.capacity() < bytes) {
			scratch = ByteBuffer.allocateDirect(Integer.highestOneBit(bytes - 1) << 1).order(ByteOrder.nativeOrder());
		}
		return scratch.clear().limit(bytes);
	}

	/** The same memory as bytes, in memory order. */
	static ByteBuffer bytes(IntBuffer ints) {
		return ints == null ? null : MemoryUtil.memByteBuffer(MemoryUtil.memAddress(ints), ints.remaining() * 4);
	}

	/** Where each of r, g, b, a sits in a source pixel (-1 for "all ones"), then the pixel's size. */
	private static int[] layout(int format, int type) {
		boolean reversed = type == 0x8035;   // UNSIGNED_INT_8_8_8_8: bytes run the other way on little-endian
		return switch (format) {
			case 0x1908 -> reversed ? new int[] { 3, 2, 1, 0, 4 } : new int[] { 0, 1, 2, 3, 4 };   // RGBA
			case 0x80E1 -> reversed ? new int[] { 1, 2, 3, 0, 4 } : new int[] { 2, 1, 0, 3, 4 };   // BGRA
			case 0x1907 -> new int[] { 0, 1, 2, -1, 3 };    // RGB
			case 0x80E0 -> new int[] { 2, 1, 0, -1, 3 };    // BGR
			case 0x1909 -> new int[] { 0, 0, 0, -1, 1 };    // LUMINANCE
			case 0x190A -> new int[] { 0, 0, 0, 1, 2 };     // LUMINANCE_ALPHA
			case 0x1906 -> new int[] { -1, -1, -1, 0, 1 };  // ALPHA
			default -> null;
		};
	}

	static ByteBuffer unpack(int format, int type, int width, int height, ByteBuffer pixels, int alignment) {
		int[] layout = layout(format, type);
		if (layout == null) {
			return scratch(width * height * 4).put(0, new byte[width * height * 4]);
		}
		int size = layout[4];
		if (size == 4 && layout[0] == 0 && layout[2] == 2) {
			return pixels;
		}
		int row = type == 0x1401 ? (width * size + alignment - 1) / alignment * alignment : width * size;
		ByteBuffer out = scratch(width * height * 4);
		for (int y = 0, to = 0; y < height; y++) {
			int from = pixels.position() + y * row;
			for (int x = 0; x < width; x++, from += size) {
				for (int channel = 0; channel < 4; channel++) {
					out.put(to++, layout[channel] < 0 ? (byte) -1 : pixels.get(from + layout[channel]));
				}
			}
		}
		return out;
	}

	/** glReadPixels: {@code rgba} into the format the caller asked for. */
	static void pack(ByteBuffer rgba, int format, int width, int height, ByteBuffer out, int alignment) {
		int[] layout = layout(format, 0x1401);
		if (layout == null) {
			return;
		}
		int size = layout[4], row = (width * size + alignment - 1) / alignment * alignment, base = out.position();
		for (int y = 0; y < height; y++) {
			for (int x = 0; x < width; x++) {
				int from = (y * width + x) * 4, to = base + y * row + x * size;
				for (int channel = 0; channel < 4; channel++) {
					if (layout[channel] >= 0 && to + layout[channel] < out.limit()) {
						out.put(to + layout[channel], rgba.get(from + channel));
					}
				}
			}
		}
	}
}
