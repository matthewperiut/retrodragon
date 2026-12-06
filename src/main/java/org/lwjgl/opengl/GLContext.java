package org.lwjgl.opengl;

/** LWJGL 2's capability query. See {@link ContextCapabilities} for why it reports almost nothing. */
public final class GLContext {
	private static final ContextCapabilities CAPABILITIES = new ContextCapabilities();

	private GLContext() {
	}

	public static ContextCapabilities getCapabilities() {
		return CAPABILITIES;
	}
}
