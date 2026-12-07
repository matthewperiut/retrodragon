package com.periut.retrodragon.terrain;

import net.minecraft.client.render.Tessellator;

/**
 * Lets sections be meshed away from the render thread.
 *
 * <p>Block renderers, beta's and every mod's, write to the one static {@code Tessellator.INSTANCE}.
 * On the mesher's thread each of those calls is handed to the mesher's private Tessellator instead,
 * so the render thread's instance is never touched from outside. And while a Tessellator is being
 * meshed into, {@code draw()} draws nothing: the mesher collects the vertices itself.
 *
 * <p>This is a subclass and not a set of cancellable {@code @Inject}s because those allocate a
 * {@code CallbackInfo} per call, and {@code vertex} is called for every vertex in the game: it was most
 * of the garbage the client produced. {@code INSTANCE} and the mesher's own are both one of these
 * (see {@code TessellatorMixin}); the overloads not listed here reach these through virtual calls.
 */
public final class RoutingTessellator extends Tessellator {

	public RoutingTessellator(int bufferSize) {
		super(bufferSize);
	}

	@Override
	public void start(int mode) {
		Tessellator target = Mesher.redirect(this);
		if (target != null) {
			target.start(mode);
		} else if (!(((Mesher.MeshSource) (Object) this).retrodragon$drawing() && Mesher.meshing(this))) {
			super.start(mode);
		}
		// else: a renderer that draws and restarts mid-section just keeps appending
	}

	@Override
	public void draw() {
		if (Mesher.redirect(this) == null && !Mesher.meshing(this)) {
			super.draw();
		}
	}

	@Override
	public void vertex(double x, double y, double z) {
		Tessellator target = Mesher.redirect(this);
		if (target != null) {
			target.vertex(x, y, z);
		} else {
			super.vertex(x, y, z);
		}
	}

	@Override
	public void texture(double u, double v) {
		Tessellator target = Mesher.redirect(this);
		if (target != null) {
			target.texture(u, v);
		} else {
			super.texture(u, v);
		}
	}

	@Override
	public void color(int r, int g, int b, int a) {
		Tessellator target = Mesher.redirect(this);
		if (target != null) {
			target.color(r, g, b, a);
		} else {
			super.color(r, g, b, a);
		}
	}

	@Override
	public void normal(float x, float y, float z) {
		Tessellator target = Mesher.redirect(this);
		if (target != null) {
			target.normal(x, y, z);
		} else {
			super.normal(x, y, z);
		}
	}

	@Override
	public void disableColor() {
		Tessellator target = Mesher.redirect(this);
		if (target != null) {
			target.disableColor();
		} else {
			super.disableColor();
		}
	}

	@Override
	public void setOffset(double x, double y, double z) {
		Tessellator target = Mesher.redirect(this);
		if (target != null) {
			target.setOffset(x, y, z);
		} else {
			super.setOffset(x, y, z);
		}
	}

	@Override
	public void translate(float x, float y, float z) {
		Tessellator target = Mesher.redirect(this);
		if (target != null) {
			target.translate(x, y, z);
		} else {
			super.translate(x, y, z);
		}
	}
}
