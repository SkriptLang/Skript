package org.skriptlang.skript.variables.storage;

import ch.njol.skript.variables.SerializedVariable;
import org.junit.After;
import org.junit.Test;
import org.skriptlang.skript.variables.storage.LoadThread.LoadResult;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/**
 * Tests {@link LoadThread}: order, force loads, timeouts and late results, errors, and stopping.
 * The reader is a lambda that records what it read, and can be held in the middle of a read.
 */
public class LoadThreadTest {

	private static final long TEST_TIMEOUT_MILLIS = 5_000; // how long a test waits for anything

	private final List<String> reads = new CopyOnWriteArrayList<>(); // the sorted names of each request read, in order
	private volatile CountDownLatch hold = new CountDownLatch(0);   // a read waits on it before finishing
	private volatile CountDownLatch reading = new CountDownLatch(1); // counted down when a read starts
	private volatile Thread readThread;
	private LoadThread loader;

	@After
	public void tearDown() {
		hold.countDown(); // don't leave a read stuck
		if (loader != null)
			loader.stop(TEST_TIMEOUT_MILLIS);
	}

	private LoadThread loader(long timeoutMillis) {
		loader = new LoadThread("test", request -> {
			readThread = Thread.currentThread();
			String name = new TreeSet<>(request.names()).first(); // in a batch, the failing name decides
			for (String requested : request.names()) {
				if (requested.startsWith("io") || requested.startsWith("runtime"))
					name = requested;
			}
			reads.add(String.join(",", new TreeSet<>(request.names())));
			reading.countDown();
			try {
				if (!hold.await(TEST_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS))
					throw new AssertionError("a read was held for too long");
			} catch (InterruptedException e) {
				throw new AssertionError(e);
			}
			if (name.startsWith("io"))
				throw new IOException("failing on purpose");
			if (name.startsWith("runtime"))
				throw new IllegalStateException("failing on purpose");
			return new LoadResult(List.of(new SerializedVariable(name, null)));
		}, timeoutMillis);
		loader.start();
		return loader;
	}

	/**
	 * @return the one name a test read returned, which is what it was asked to read
	 */
	private static String readName(LoadResult result) {
		return result.values().getFirst().name;
	}

	private LoadThread loader() {
		return loader(TEST_TIMEOUT_MILLIS);
	}

	private CompletableFuture<LoadResult> submit(String name, boolean force) {
		return loader.submit(LoadRequest.names(List.of(name)), force);
	}

	private CompletableFuture<LoadResult> submit(String name) {
		return submit(name, false);
	}

	/**
	 * Submits a read and holds it once it starts, so the jobs submitted after it stay queued.
	 */
	private CompletableFuture<LoadResult> holdARead(String name) throws InterruptedException {
		hold = new CountDownLatch(1);
		reading = new CountDownLatch(1);
		CompletableFuture<LoadResult> future = submit(name);
		assertTrue("the read didn't start", reading.await(TEST_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS));
		return future;
	}

	private static LoadResult get(CompletableFuture<LoadResult> future) throws Exception {
		return future.get(TEST_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
	}

	/**
	 * @return what the future failed with
	 */
	private static Throwable failure(CompletableFuture<LoadResult> future) throws Exception {
		try {
			future.get(TEST_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
		} catch (ExecutionException e) {
			return e.getCause();
		}
		throw new AssertionError("the future didn't fail");
	}

	// ---- reading ----

	@Test
	public void aLoadCompletesWithWhatWasRead() throws Exception {
		loader();
		assertEquals("abcd", readName(get(submit("abcd"))));
		assertEquals(List.of("abcd"), reads);
	}

	@Test
	public void readsRunOnTheLoadThreadOneAtATime() throws Exception {
		loader();
		get(submit("a"));
		assertNotSame(Thread.currentThread(), readThread);
		assertTrue("so it doesn't keep the server running", readThread.isDaemon());
		assertEquals("Skript variable storage test load thread", readThread.getName());
	}

	@Test
	public void loadsQueuedDuringAReadAreReadTogetherAfterIt() throws Exception {
		loader();
		CompletableFuture<LoadResult> first = holdARead("first");
		CompletableFuture<LoadResult> second = submit("second"), third = submit("third");
		hold.countDown();
		get(first);
		get(second);
		get(third);
		assertEquals(List.of("first", "second,third"), reads);
	}

	@Test
	public void aBatchGivesEachLoadOnlyWhatItAskedFor() throws Exception {
		loader = new LoadThread("test", request -> {
			reading.countDown();
			try {
				if (!hold.await(TEST_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS))
					throw new AssertionError("a read was held for too long");
			} catch (InterruptedException e) {
				throw new AssertionError(e);
			}
			List<SerializedVariable> values = new ArrayList<>();
			for (String name : List.of("a::1", "a::2", "b::1", "c"))
				values.add(new SerializedVariable(name, null));
			return new LoadResult(values);
		}, TEST_TIMEOUT_MILLIS);
		loader.start();
		hold = new CountDownLatch(1);
		reading = new CountDownLatch(1);
		CompletableFuture<LoadResult> running = loader.submit(LoadRequest.names(List.of("c")), false);
		assertTrue(reading.await(TEST_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS));
		CompletableFuture<LoadResult> a = loader.submit(LoadRequest.of(List.of("a::"), List.of()), false);
		CompletableFuture<LoadResult> b = loader.submit(LoadRequest.of(List.of(), List.of("b::1", "c")), false);
		hold.countDown();
		get(running);
		assertEquals(List.of("a::1", "a::2"), get(a).values().stream().map(value -> value.name).toList());
		assertEquals(List.of("b::1", "c"), get(b).values().stream().map(value -> value.name).toList());
	}

	@Test
	public void aBatchHoldsAtMostMaxBatchLoads() throws Exception {
		loader();
		CompletableFuture<LoadResult> first = holdARead("first");
		List<CompletableFuture<LoadResult>> queued = new ArrayList<>();
		for (int i = 0; i < LoadThread.MAX_BATCH + 1; i++)
			queued.add(submit("q" + i));
		hold.countDown();
		get(first);
		for (CompletableFuture<LoadResult> future : queued)
			get(future);
		assertEquals(3, reads.size());
		assertEquals(LoadThread.MAX_BATCH, reads.get(1).split(",").length);
		assertEquals(1, reads.get(2).split(",").length);
	}

	@Test
	public void aFailedBatchFailsEveryLoadInIt() throws Exception {
		loader();
		CompletableFuture<LoadResult> first = holdARead("first");
		CompletableFuture<LoadResult> io = submit("io"), other = submit("other");
		hold.countDown();
		get(first);
		assertTrue(failure(io) instanceof IOException);
		assertTrue(failure(other) instanceof IOException);
	}

	@Test
	public void aForceLoadGoesBeforeQueuedLoadsButNotTheRunningOne() throws Exception {
		loader();
		CompletableFuture<LoadResult> running = holdARead("running");
		CompletableFuture<LoadResult> queued = submit("queued"), forced = submit("forced", true);
		hold.countDown();
		get(running);
		get(queued);
		get(forced);
		assertEquals(List.of("running", "forced,queued"), reads);
	}

	// ---- timeouts ----

	@Test
	public void aSlowReadTimesOutAndItsLateResultIsDropped() throws Exception {
		loader(100);
		CompletableFuture<LoadResult> slow = holdARead("slow");
		assertTrue(failure(slow) instanceof TimeoutException);
		hold.countDown(); // the read finishes after the timeout
		assertEquals("the loader carries on", "next", readName(get(submit("next"))));
		assertTrue("the late result didn't replace the timeout", slow.isCompletedExceptionally());
	}

	@Test
	public void aLoadThatTimedOutWhileQueuedIsNeverRead() throws Exception {
		loader(100);
		CompletableFuture<LoadResult> running = holdARead("running");
		CompletableFuture<LoadResult> queued = submit("queued");
		assertTrue(failure(queued) instanceof TimeoutException);
		hold.countDown();
		failure(running); // timed out too
		loader.stop(TEST_TIMEOUT_MILLIS); // the thread has gone through the queue by the time it stops
		assertEquals(List.of("running"), reads);
	}

	// ---- errors ----

	@Test
	public void aReadsExceptionFailsItsLoad() throws Exception {
		loader();
		assertTrue(failure(submit("io")) instanceof IOException);
		assertTrue(failure(submit("runtime")) instanceof IllegalStateException);
		assertEquals("one failing read doesn't stop the thread", "a", readName(get(submit("a"))));
	}

	// ---- starting and stopping ----

	@Test
	public void loadsBeforeStartingOrAfterStoppingFail() throws Exception {
		loader = new LoadThread("test", request -> new LoadResult(List.of()), TEST_TIMEOUT_MILLIS);
		assertTrue(failure(submit("before")) instanceof IllegalStateException);
		loader.start();
		assertTrue(loader.stop(TEST_TIMEOUT_MILLIS));
		assertTrue(failure(submit("after")) instanceof IllegalStateException);
	}

	@Test
	public void itCanOnlyStartOnce() {
		loader();
		assertThrows(IllegalStateException.class, loader::start);
		loader.stop(TEST_TIMEOUT_MILLIS);
		assertThrows("not after stopping either", IllegalStateException.class, loader::start);
	}

	@Test
	public void stoppingAnIdleLoaderEndsItsThread() throws Exception {
		loader();
		get(submit("a"));
		assertTrue(loader.stop(TEST_TIMEOUT_MILLIS));
		assertFalse(readThread.isAlive());
		assertTrue("stopping again is fine", loader.stop(TEST_TIMEOUT_MILLIS));
	}

	@Test
	public void stoppingNeverStartedIsFine() {
		loader = new LoadThread("test", request -> new LoadResult(List.of()), TEST_TIMEOUT_MILLIS);
		assertTrue(loader.stop(TEST_TIMEOUT_MILLIS));
	}

	@Test
	public void stoppingFailsQueuedLoadsAndWaitsForTheRunningRead() throws Exception {
		loader();
		CompletableFuture<LoadResult> running = holdARead("running");
		CompletableFuture<LoadResult> queued = submit("queued");
		assertFalse("the read is still running", loader.stop(50));
		assertTrue(failure(queued) instanceof IllegalStateException);
		hold.countDown();
		get(running); // a read in progress still finishes; callers ignore it once stopped
		assertTrue("its thread ends once the read is done", loader.stop(TEST_TIMEOUT_MILLIS));
		assertFalse(readThread.isAlive());
		assertEquals(List.of("running"), reads);
	}

	@Test
	public void aLoadSubmittedWhileStoppingIsNeverStranded() throws Exception {
		loader();
		CompletableFuture<LoadResult> running = holdARead("running");
		AtomicReference<CompletableFuture<LoadResult>> late = new AtomicReference<>();
		Thread submitter = new Thread(() -> late.set(submit("late")));
		loader.stop(50);
		submitter.start();
		submitter.join(TEST_TIMEOUT_MILLIS);
		// it fails at once, not after the timeout
		assertTrue(failure(late.get()) instanceof IllegalStateException);
		hold.countDown();
		get(running);
	}

}
