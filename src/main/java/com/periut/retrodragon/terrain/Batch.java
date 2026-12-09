package com.periut.retrodragon.terrain;

import java.util.ArrayList;

/**
 * Sections changed together go on screen together. A block dug out at a section's edge re-meshes
 * two sections: its own, now with a hole where the block was, and the neighbour whose faces behind
 * it are now exposed. Shown as each finished, the first could be drawn a frame or more before the
 * other, and through the gap the player saw through the ground.
 *
 * <p>So the sections one change marks dirty form a batch, and a finished mesh is held until its
 * whole batch is meshed. The mesher reads the live world, so a mesh still on its way can already
 * show a newer change; a change that touches a section with a mesh still on its way, or still
 * waiting to be asked for, merges that mesh's batch into its own.
 *
 * <p>Only sections already built join a batch, and only for a change of a block or two (see
 * {@link #small}), so loading the world is never held back; and nothing finished is held much longer
 * than {@link #TIMEOUT}.
 */
public final class Batch {
	/**
	 * How long a finished mesh may be held for the rest of its batch: at least this long and this many
	 * frames. A section touched again while its mesh is on the way needs two trips, two frames each.
	 */
	private static final long TIMEOUT = 150_000_000L;
	private static final int TIMEOUT_FRAMES = 8;

	private static Batch open;
	/** Batches not yet released and not merged into another. */
	private static final ArrayList<Batch> PENDING = new ArrayList<>();
	private static int frame;
	private static boolean settling, small;

	private Batch parent = this;
	/** Meshes of it not yet finished. */
	private int missing;
	private final ArrayList<Mesher.Result> held = new ArrayList<>();
	private long since = Long.MAX_VALUE;
	private int sinceFrame = Integer.MAX_VALUE, born = frame;
	/** Released: whatever of it still comes back goes straight in. */
	private boolean over;

	private Batch() {
	}

	private Batch root() {
		Batch batch = this;
		while (batch.parent != batch) {
			batch = batch.parent = batch.parent.parent;
		}
		return batch;
	}

	private static Batch open() {
		if (open == null) {
			open = new Batch();
			PENDING.add(open);
		}
		return open = open.root();
	}

	/**
	 * A change is about to mark sections dirty: they form a new batch. {@code small} if it is a block or
	 * two rather than whole chunks arriving.
	 */
	public static void change(boolean small) {
		open = null;
		Batch.small = small;
	}

	/** Whether the change being marked is a block or two, whose sections join a batch; not a chunk arriving. */
	public static boolean small() {
		return small;
	}

	/** A section with something on screen has just been marked dirty: its next mesh is one of this change's batch. */
	public static Batch join() {
		Batch batch = open();
		batch.missing++;
		return batch;
	}

	/** This change touches a section with a mesh of {@code batch} not yet on screen: they go live together. */
	public static void touch(Batch batch) {
		if (batch == null) {
			return;
		}
		Batch other = batch.root(), into = open();
		if (other == into || other.over) {
			return;
		}
		other.parent = into;
		into.missing += other.missing;
		into.held.addAll(other.held);
		other.held.clear();
		into.since = Math.min(into.since, other.since);
		into.sinceFrame = Math.min(into.sinceFrame, other.sinceFrame);
		into.born = Math.min(into.born, other.born);
		PENDING.remove(other);
	}

	/** A mesh of {@code batch} will not be made after all. */
	public static void leave(Batch batch) {
		batch = batch.root();
		if (!batch.over) {
			batch.missing--;
			settle();
		}
	}

	/** Once a frame, before any meshing: batches waited out go live. */
	public static void nextFrame() {
		open = null;
		small = false;
		frame++;
		if (!PENDING.isEmpty()) {
			settle();
		}
	}

	/** Puts a finished mesh in place, or holds it until the rest of its batch is finished too. */
	public static void arrive(Mesher.Result result) {
		Terrain.Section section = (Terrain.Section) result.job.section();
		section.retrodragon$landed(result);
		Batch batch = result.job.batch() == null ? null : result.job.batch().root();
		if (batch == null || batch.over) {
			section.retrodragon$apply(result);
			return;
		}
		if (batch.held.isEmpty()) {
			batch.since = System.nanoTime();
			batch.sinceFrame = frame;
		}
		batch.held.add(result);
		batch.missing--;
		settle();
	}

	/** Releases every batch, but the one still gathering, that is finished or has been held too long. */
	private static void settle() {
		if (settling) {   // a mesh being put in place failed and was redone: the next call sees to it
			return;
		}
		settling = true;
		try {
			long now = System.nanoTime();
			Batch gathering = open == null ? null : open.root();
			for (int i = PENDING.size() - 1; i >= 0; i--) {
				Batch batch = PENDING.get(i);
				boolean late = batch.held.isEmpty() ? frame - batch.born > 600   // nothing came back at all: forgotten
					: now - batch.since > TIMEOUT && frame - batch.sinceFrame >= TIMEOUT_FRAMES;
				if (batch != gathering && (batch.missing <= 0 || late)) {
					PENDING.remove(i);
					batch.release();
				}
			}
		} finally {
			settling = false;
		}
	}


	private void release() {
		over = true;
		for (Mesher.Result result : held) {
			((Terrain.Section) result.job.section()).retrodragon$apply(result);
		}
		held.clear();
	}
}
