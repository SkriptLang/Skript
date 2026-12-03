package org.skriptlang.skript.variables.storage;

import ch.njol.skript.variables.SerializedVariable;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.TimeUnit;

/**
 * Reads variables from a storage on demand, on a thread of its own. Each storage that loads on demand has one,
 * separate from its saving thread, so a load never waits behind a save.
 * <p>
 * Loads are queued and read one at a time, in the order they were submitted, except that force loads go to the
 * front of the queue. Each load is a {@link CompletableFuture} that completes on this thread with what was read,
 * or fails if the read throws. Moving the values into memory is up to the caller, on the main thread.
 * <p>
 * A load that isn't done within the timeout fails, and the time it spent waiting in the queue counts. A read that's
 * already running can't be cancelled, so it carries on and its result is dropped; a load that timed out while
 * queued is skipped.
 * <p>
 * Reads can't be interrupted reliably (JDBC may close the connection or ignore it), so the thread is stopped by
 * queueing a marker instead. Stopping fails every load still queued, and waits a while for the read in progress to finish.
 */
final class LoadThread {

	/**
	 * A response from an on-demand storage load
	 *
	 * @param values  The names/values of the variables read in the order the storage returned them
	 * @param version The version counter as of the read, or {@link VariableStorage#UNKNOWN_VERSION} if none.
	 */
	record LoadResult(List<SerializedVariable> values, long version) {}

	/**
	 * A single loading job
	 *
	 * @param request the request storing what to load
	 * @param future  a future that will complete when the request is fulfilled
	 */
	private record LoadJob(LoadRequest request, CompletableFuture<LoadResult> future) {}

	/**
	 * The actual reading mechanism for a storage
	 */
	@FunctionalInterface
	interface Reader {
		LoadResult read(LoadRequest request) throws IOException;
	}

	private static final LoadJob STOP = new LoadJob(LoadRequest.names(List.of()), new CompletableFuture<>());

	private final String storageName;
	private final Reader reader;
	private final long timeoutMillis;

	private final LinkedBlockingDeque<LoadJob> loadJobs = new LinkedBlockingDeque<>();
	private final Object loadJobsLock = new Object();
	private boolean loadingStopped;
	private @Nullable Thread loadThread;

	/**
	 * @param storageName   the storage's name, for the thread's name and error messages
	 * @param reader        reads a request from the storage
	 * @param timeoutMillis how long a load may take, counted from when it's submitted, so waiting in the queue counts
	 */
	LoadThread(String storageName, Reader reader, long timeoutMillis) {
		this.storageName = storageName;
		this.reader = reader;
		this.timeoutMillis = timeoutMillis;
	}

	/**
	 * Starts the load thread. Called once, after the storage has loaded.
	 *
	 * @throws IllegalStateException if it was already started, or stopped
	 */
	void start() {
		synchronized (loadJobsLock) {
			if (loadThread != null || loadingStopped)
				throw new IllegalStateException("The load thread of '" + storageName + "' was already started");
			Thread thread = new Thread(this::loadLoop, "Skript variable storage " + storageName + " load thread");
			thread.setDaemon(true);
			loadThread = thread;
			thread.start();
		}
	}

	/**
	 * Queues a read of what the request covers. A force load gets priority,
	 * but not before the one already running.
	 *
	 * @param request what to read
	 * @param force   whether to read it before every queued load
	 * @return completes with what was read, or with an exception if there was a timeout or invalid storage state.
	 * It may complete on the load thread or on the JDK's timer thread, so its callbacks must only hand the result on.
	 */
	CompletableFuture<LoadResult> submit(LoadRequest request, boolean force) {
		CompletableFuture<LoadResult> future = new CompletableFuture<LoadResult>()
			.orTimeout(timeoutMillis, TimeUnit.MILLISECONDS);
		synchronized (loadJobsLock) {
			// checked and queued in one step, so stop() can't drain the queue between the two and strand the job
			if (loadThread == null || loadingStopped) {
				future.completeExceptionally(new IllegalStateException("The database '" + storageName + "' isn't loading"));
				return future;
			}
			LoadJob job = new LoadJob(request, future);
			if (force) {
				loadJobs.offerFirst(job);
			} else {
				loadJobs.offerLast(job);
			}
		}
		return future;
	}

	/**
	 * Stops the load thread and fails every load still queued. Waits up to {@code waitMillis} for a read
	 * in progress to finish. Calling it again only waits again.
	 *
	 * @param waitMillis how long to wait for a read in progress
	 * @return false if a read is still running after the wait (meaning the storage can't be closed yet), true otherwise, including if never started
	 */
	boolean stop(long waitMillis) {
		Thread thread;
		synchronized (loadJobsLock) {
			thread = loadThread;
			if (!loadingStopped) {
				loadingStopped = true;
				// fail everything queued. nothing new gets in after this block
				for (LoadJob job; (job = loadJobs.pollFirst()) != null; )
					job.future().completeExceptionally(new IllegalStateException("The database '" + storageName + "' is closing"));
				if (thread != null)
					loadJobs.offerFirst(STOP);
			}
		}
		if (thread == null)
			return true;
		try {
			thread.join(waitMillis);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		return !thread.isAlive();
	}

	private void loadLoop() {
		while (true) {
			LoadJob job;
			try {
				job = loadJobs.take();
			} catch (InterruptedException e) {
				return; // nothing interrupts this thread, but if something does, stop rather than spin
			}
			if (job == STOP)
				return;
			if (job.future().isDone())
				continue; // already timed out before we got to it
			try {
				job.future().complete(reader.read(job.request()));
			} catch (Throwable e) { // nothing may kill this thread, or every later load would hang until it times out
				job.future().completeExceptionally(e);
			}
		}
	}

}
