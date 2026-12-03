package org.skriptlang.skript.variables.storage;

import org.jetbrains.annotations.Nullable;
import org.skriptlang.skript.variables.storage.VariableStorage.Batch;

import java.time.Clock;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Saves a storage's changes on a thread of its own, and makes its backups. Each storage that saves has one.
 * <p>
 * About every save interval, a cycle drains the storage's {@link ChangeQueue} into a {@link Batch} and hands it to
 * {@link VariableStorage#save(Batch)}. If the save fails, the batch is kept and retried, with a backoff that doubles
 * from 1 to 60 seconds, and nothing more is drained until it succeeds. Changes made in the meantime wait in the queue,
 * so at most one batch is ever held here. Backups are made between cycles, and only while nothing is unsaved.
 * <p>
 * Cycles are numbered: {@link #drainCount()} counts the drains, and {@link #savedThrough()} is the last drain that
 * has been saved, along with every drain before it. A change queued now is saved once {@code savedThrough()} reaches
 * {@code drainCount() + 1}, which is what unloads wait for before removing values from memory.
 * <p>
 * {@link #flush()} and the final saves in {@link #stop()} run a cycle on the caller's thread. All cycles hold the same
 * lock, so only one runs at a time. A stop waits for the thread to finish its cycle, then tries the remaining changes
 * a few times before giving up on them.
 */
final class SaveThread {

	private static final int FINAL_SAVE_ATTEMPTS = 3;

	private final VariableStorage storage;
	private final ReentrantLock saveLock = new ReentrantLock();
	private @Nullable Batch failedBatch;
	private int failures;
	private long intervalNanos;
	private volatile boolean saving;
	private volatile @Nullable Thread thread;
	private @Nullable StorageBackups backups;
	private volatile long drained;
	private volatile long savedThrough;

	SaveThread(VariableStorage storage) {
		this.storage = storage;
	}

	void start(long intervalNanos, long backupIntervalNanos, int backupsToKeep) {
		if (thread != null)
			throw new IllegalStateException("Saving thread already started");
		this.intervalNanos = intervalNanos;
		if (backupIntervalNanos > 0 || backupsToKeep == 0) {
			saveLock.lock();
			try {
				backups = new StorageBackups(storage.getName(), storage.backupFolder(), storage.compressBackups(),
					backupIntervalNanos, backupsToKeep, System.nanoTime(), Clock.systemDefaultZone(), storage::writeBackup,
					storage::reportSaveFailure);
				backups.start();
			} finally {
				saveLock.unlock();
			}
		}
		saving = true;
		Thread thread = new Thread(this::loop, "Skript variable storage " + storage.getName() + " saving thread");
		thread.setDaemon(true);
		this.thread = thread;
		thread.start();
	}

	/**
	 * Stops the thread, waiting up to {@link VariableStorage#stopTimeoutMillis()} for its current cycle, then makes
	 * up to {@value #FINAL_SAVE_ATTEMPTS} final saves on the calling thread, without backoff.
	 *
	 * @return false if the thread is still inside a save after the wait, in which case the storage must stay open;
	 * true otherwise, including when the final saves failed (that's reported) or the thread never started
	 * @see VariableStorage#stopSaving()
	 */
	boolean stop() {
		Thread thread = this.thread;
		if (thread == null)
			return true;
		saving = false;
		LockSupport.unpark(thread);
		long timeout = storage.stopTimeoutMillis();
		try {
			thread.join(timeout);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		if (thread.isAlive()) {
			// stuck inside save() and holding saveLock, so a final save would get stuck too
			storage.reportSaveFailure(null, "The saving thread of the database '" + storage.getName() + "' did not finish after "
				+ timeout / 1000 + " seconds; its unsaved changes are lost, and the database is left open");
			return false;
		}
		this.thread = null;

		// save thread is done, so we can save what is left on this thread. This is the last chance to save anything.
		saveLock.lock();
		try {
			for (int attempt = 0; attempt < FINAL_SAVE_ATTEMPTS; attempt++) {
				cycle();
				if (failedBatch == null)
					return true;
			}
			int unsaved = failedBatch.clears().size() + failedBatch.changes().size() + storage.queue().count();
			storage.reportSaveFailure(null, "Could not save " + unsaved + " variable changes to the database '" + storage.getName()
				+ "' before shutting down; they are lost");
			return true;
		} finally {
			saveLock.unlock();
		}
	}

	/**
	 * Runs a cycle on the calling thread, after any cycle the thread is in the middle of. A failed batch is retried
	 * right away, ignoring the backoff.
	 *
	 * @return true if every change queued before the call is now saved, false if a save failed
	 * @see VariableStorage#flush()
	 */
	boolean flush() {
		saveLock.lock();
		try {
			cycle();
			return failedBatch == null;
		} finally {
			saveLock.unlock();
		}
	}

	/**
	 * Counts the drains of the queue, each of which is one batch. A change queued now is in drain
	 * {@code drainCount() + 1} at the latest, so it's saved once {@link #savedThrough()} reaches that.
	 *
	 * @return how many times the queue has been drained
	 */
	long drainCount() {
		return drained;
	}

	/**
	 * Batches are saved in the order they were drained, and a failed one is retried before anything else is drained,
	 * so this only ever moves forward, and never past a drain that isn't saved.
	 *
	 * @return the last drain that has been saved, along with every drain before it
	 */
	long savedThrough() {
		return savedThrough;
	}

	private void loop() {
		while (saving) {
			long start = System.nanoTime();
			long next = intervalNanos;
			try {
				next = cycle();
				backupIfDue();
			} catch (Throwable t) { // never let the thread die, or nothing is saved again
				storage.reportSaveFailure(t, "Unexpected error while saving variables to '" + storage.getName() + "'");
			}
			long wait = next - (System.nanoTime() - start);
			if (wait > 0)
				LockSupport.parkNanos(storage, wait);
		}
	}

	private long cycle() {
		saveLock.lock();
		try {
			if (failedBatch != null) {
				if (!trySave(failedBatch))
					return backoffNanos();            // still failing: don't drain, keep at most one held batch
				failedBatch = null;
				batchSaved();
			}
			// drain and save the next batch. If it fails, keep it for the next cycle.
			drained++;
			failedBatch = storage.queue().drain();
			if (!failedBatch.isEmpty()) {
				if (!trySave(failedBatch))
					return backoffNanos();
				batchSaved();
			}
			failedBatch = null;
			savedThrough = drained;
			storage.cycleSaved();
			storage.saveCycleEnded();
			return intervalNanos;
		} finally {
			saveLock.unlock();
		}
	}

	private void batchSaved() {
		if (backups != null)
			backups.changed();
	}

	private boolean trySave(Batch batch) {
		try {
			storage.save(batch);
		} catch (Throwable e) {
			failures++;
			if (failures == 1 || failures % 10 == 0)
				storage.reportSaveFailure(e, "Could not save " + batch.changes().size() + " variable changes to '" + storage.getName()
					+ "' (attempt " + failures + "); retrying");
			return false;
		}
		if (failures > 0) {
			storage.reportSaveRecovered(failures);
			failures = 0;
		}
		return true;
	}

	private long backoffNanos() {
		return TimeUnit.SECONDS.toNanos(Math.min(60, 1 << Math.min(failures - 1, 6)));
	}

	private void backupIfDue() {
		saveLock.lock();
		try {
			if (backups != null && backups.isOn() && failedBatch == null)
				backups.backupIfDue(System.nanoTime());
		} finally {
			saveLock.unlock();
		}
	}

}
