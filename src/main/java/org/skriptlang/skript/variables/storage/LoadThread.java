package org.skriptlang.skript.variables.storage;

import ch.njol.skript.lang.Variable;
import ch.njol.skript.variables.SerializedVariable;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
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
	/**
	 * How many queued loads are read together at most. Loads queued while a read runs are read as one request,
	 * which saves a round trip each on MySQL.
	 */
	static final int MAX_BATCH = 64;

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
			List<LoadJob> batch = new ArrayList<>();
			batch.add(job);
			while (batch.size() < MAX_BATCH) {
				LoadJob next = loadJobs.pollFirst();
				if (next == null)
					break;
				if (next == STOP) {
					loadJobs.offerFirst(STOP);
					break;
				}
				if (!next.future().isDone())
					batch.add(next);
			}
			read(batch);
		}
	}

	/**
	 * Reads a batch of loads as one request, and gives each load only what its own request covers.
	 * If the read fails, every load in the batch fails with it.
	 *
	 * @param batch The loads to read, none of them done yet
	 */
	private void read(List<LoadJob> batch) {
		try {
			if (batch.size() == 1) {
				batch.getFirst().future().complete(reader.read(batch.getFirst().request()));
				return;
			}
			// which jobs asked for each name and prefix, so each row finds its jobs without checking every job
			Map<String, List<LoadJob>> byName = new HashMap<>();
			Map<String, List<LoadJob>> byPrefix = new HashMap<>();
			Map<LoadJob, List<SerializedVariable>> values = new IdentityHashMap<>();
			for (LoadJob job : batch) {
				for (String name : job.request().names())
					byName.computeIfAbsent(name, k -> new ArrayList<>(1)).add(job);
				for (String prefix : job.request().prefixes())
					byPrefix.computeIfAbsent(prefix, k -> new ArrayList<>(1)).add(job);
				values.put(job, new ArrayList<>());
			}
			LoadResult result = reader.read(LoadRequest.of(byPrefix.keySet(), byName.keySet()));
			for (SerializedVariable value : result.values()) {
				String name = value.name;
				addTo(byName.get(name), value, values);
				// prefixes end with the separator, so only the name's own levels can cover it
				for (int i = name.indexOf(Variable.SEPARATOR); i >= 0; i = name.indexOf(Variable.SEPARATOR, i + Variable.SEPARATOR.length()))
					addTo(byPrefix.get(name.substring(0, i + Variable.SEPARATOR.length())), value, values);
			}
			for (LoadJob job : batch)
				job.future().complete(new LoadResult(values.get(job), result.version()));
		} catch (Throwable e) { // nothing may kill this thread, or every later load would hang until it times out
			for (LoadJob job : batch)
				job.future().completeExceptionally(e);
		}
	}

	/**
	 * Helper to add a value read to the results of each load that asked for it.
	 *
	 * @param jobs   The loads that asked for it, or null if none did this way
	 * @param value  The value read
	 * @param values The results so far, by load
	 */
	private static void addTo(@Nullable List<LoadJob> jobs, SerializedVariable value, Map<LoadJob, List<SerializedVariable>> values) {
		if (jobs == null)
			return;
		for (LoadJob job : jobs)
			values.get(job).add(value);
	}

}
