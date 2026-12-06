package com.periut.retrodragon.gpu;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.util.HashMap;
import java.util.Map;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/**
 * The Objective-C runtime through java.lang.foreign: {@code objc_msgSend} called as whatever
 * signature the method has. Objects, selectors and integers are all {@code long}; every integer
 * argument Metal takes is register-sized, and a void return read as a long is harmless.
 */
final class ObjC {
	private static final Linker LINKER = Linker.nativeLinker();
	private static final Arena ARENA = Arena.global();
	private static final SymbolLookup LOOKUP;

	static {
		System.load("/System/Library/Frameworks/Metal.framework/Metal");
		System.load("/System/Library/Frameworks/QuartzCore.framework/QuartzCore");
		LOOKUP = SymbolLookup.loaderLookup().or(LINKER.defaultLookup());
	}

	private static final MemorySegment MSG_SEND = symbol("objc_msgSend");
	private static final Map<String, Long> SELECTORS = new HashMap<>();

	static final MemoryLayout DOUBLE4 = MemoryLayout.structLayout(JAVA_DOUBLE, JAVA_DOUBLE, JAVA_DOUBLE, JAVA_DOUBLE);
	static final MemoryLayout DOUBLE6 = MemoryLayout.structLayout(JAVA_DOUBLE, JAVA_DOUBLE, JAVA_DOUBLE,
		JAVA_DOUBLE, JAVA_DOUBLE, JAVA_DOUBLE);
	static final MemoryLayout DOUBLE2 = MemoryLayout.structLayout(JAVA_DOUBLE, JAVA_DOUBLE);
	static final MemoryLayout LONG3 = MemoryLayout.structLayout(JAVA_LONG, JAVA_LONG, JAVA_LONG);
	static final MemoryLayout LONG4 = MemoryLayout.structLayout(JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG);
	static final MemoryLayout LONG6 = MemoryLayout.structLayout(JAVA_LONG, JAVA_LONG, JAVA_LONG,
		JAVA_LONG, JAVA_LONG, JAVA_LONG);

	private static final MethodHandle[] SEND = new MethodHandle[9];

	static {
		for (int args = 0; args < SEND.length; args++) {
			MemoryLayout[] layouts = new MemoryLayout[args + 2];
			java.util.Arrays.fill(layouts, JAVA_LONG);
			SEND[args] = LINKER.downcallHandle(MSG_SEND, FunctionDescriptor.of(JAVA_LONG, layouts));
		}
	}

	private static final MethodHandle S0 = SEND[0], S1 = SEND[1], S2 = SEND[2], S3 = SEND[3], S4 = SEND[4],
		S8 = SEND[8];
	static final MethodHandle C_FUNCTION_0 = LINKER.downcallHandle(FunctionDescriptor.of(JAVA_LONG));
	private static final MethodHandle C_FUNCTION_1 = LINKER.downcallHandle(FunctionDescriptor.of(JAVA_LONG, JAVA_LONG));
	private static final MethodHandle C_STRING = LINKER.downcallHandle(FunctionDescriptor.of(JAVA_LONG, ADDRESS));

	private ObjC() {
	}

	static MemorySegment symbol(String name) {
		return LOOKUP.find(name).orElseThrow(() -> new UnsatisfiedLinkError(name));
	}

	/** {@code objc_msgSend} as (self, _cmd, args...) with the given layouts; null return = void. */
	static MethodHandle message(MemoryLayout result, MemoryLayout... args) {
		MemoryLayout[] all = new MemoryLayout[args.length + 2];
		all[0] = all[1] = JAVA_LONG;
		System.arraycopy(args, 0, all, 2, args.length);
		return LINKER.downcallHandle(MSG_SEND,
			result == null ? FunctionDescriptor.ofVoid(all) : FunctionDescriptor.of(result, all));
	}

	static final MethodHandle SEND_DOUBLE = message(null, JAVA_DOUBLE);
	static final MethodHandle SEND_FLOAT3 = message(null, JAVA_FLOAT, JAVA_FLOAT, JAVA_FLOAT);

	static long call(String function) {
		try {
			return (long) C_FUNCTION_0.invokeExact(symbol(function));
		} catch (Throwable t) {
			throw new IllegalStateException(function, t);
		}
	}

	static long call(String function, long arg) {
		try {
			return (long) C_FUNCTION_1.invokeExact(symbol(function), arg);
		} catch (Throwable t) {
			throw new IllegalStateException(function, t);
		}
	}

	static long cls(String name) {
		try {
			return (long) C_STRING.invokeExact(symbol("objc_getClass"), ARENA.allocateFrom(name));
		} catch (Throwable t) {
			throw new IllegalStateException(name, t);
		}
	}

	static long sel(String name) {
		Long cached = SELECTORS.get(name);
		if (cached == null) {
			try {
				cached = (long) C_STRING.invokeExact(symbol("sel_registerName"), ARENA.allocateFrom(name));
			} catch (Throwable t) {
				throw new IllegalStateException(name, t);
			}
			SELECTORS.put(name, cached);
		}
		return cached;
	}

	static long send(long self, long sel) {
		try {
			return (long) S0.invokeExact(self, sel);
		} catch (Throwable t) {
			throw new IllegalStateException(t);
		}
	}

	static long send(long self, long sel, long a) {
		try {
			return (long) S1.invokeExact(self, sel, a);
		} catch (Throwable t) {
			throw new IllegalStateException(t);
		}
	}

	static long send(long self, long sel, long a, long b) {
		try {
			return (long) S2.invokeExact(self, sel, a, b);
		} catch (Throwable t) {
			throw new IllegalStateException(t);
		}
	}

	static long send(long self, long sel, long a, long b, long c) {
		try {
			return (long) S3.invokeExact(self, sel, a, b, c);
		} catch (Throwable t) {
			throw new IllegalStateException(t);
		}
	}

	static long send(long self, long sel, long a, long b, long c, long d) {
		try {
			return (long) S4.invokeExact(self, sel, a, b, c, d);
		} catch (Throwable t) {
			throw new IllegalStateException(t);
		}
	}

	static long send(long self, long sel, long a, long b, long c, long d, long e, long f, long g, long h) {
		try {
			return (long) S8.invokeExact(self, sel, a, b, c, d, e, f, g, h);
		} catch (Throwable t) {
			throw new IllegalStateException(t);
		}
	}

	static long send(long self, String sel) {
		return send(self, sel(sel));
	}

	static long send(long self, String sel, long a) {
		return send(self, sel(sel), a);
	}

	static long send(long self, String sel, long a, long b) {
		return send(self, sel(sel), a, b);
	}

	static long send(long self, String sel, long a, long b, long c) {
		return send(self, sel(sel), a, b, c);
	}

	static long send(long self, String sel, long a, long b, long c, long d) {
		return send(self, sel(sel), a, b, c, d);
	}

	/** An autoreleased NSString. */
	static long string(String text) {
		try (Arena arena = Arena.ofConfined()) {
			return send(cls("NSString"), "stringWithUTF8String:", arena.allocateFrom(text).address());
		}
	}

	static String string(long nsString) {
		if (nsString == 0L) {
			return "";
		}
		return MemorySegment.ofAddress(send(nsString, "UTF8String")).reinterpret(Long.MAX_VALUE).getString(0);
	}
}
