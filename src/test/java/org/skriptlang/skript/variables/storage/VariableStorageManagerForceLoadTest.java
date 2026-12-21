package org.skriptlang.skript.variables.storage;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.skriptlang.skript.variables.VariableMap;
import org.skriptlang.skript.variables.storage.LoadTickets.State;
import org.skriptlang.skript.variables.storage.LoadTickets.Ticket;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class VariableStorageManagerForceLoadTest {

	private static final long A_DAY = TimeUnit.DAYS.toNanos(1);
	private static final long FIVE_SECONDS = TimeUnit.SECONDS.toNanos(5);
	private static final long SHORT = TimeUnit.MILLISECONDS.toNanos(100);

	private final LinkedBlockingQueue<Runnable> mainTasks = new LinkedBlockingQueue<>();
	private VariableMap globals;
	private VariableStorageManager manager;
	private RecordingStorage storage;

	@Before
	public void setUp() {
		globals = VariableMap.concurrent();
		manager = ManagerTests.manager(globals, mainTasks::add);
		storage = ManagerTests.storage("on demand").loadOnDemandForTest();
	}

	@After
	public void tearDown() {
		unblockRequests();
		ManagerTests.close(manager);
	}

	private void load(RecordingStorage... storages) {
		assertTrue(ManagerTests.loadStorages(manager, storages));
		for (RecordingStorage recording : storages)
			recording.awaitSavingIdle();
	}

	private static void store(RecordingStorage storage, String name, String text) {
		synchronized (storage.saved) {
			storage.saved.put(name, ManagerTests.value(text));
		}
	}

	private void store(String name, String text) {
		store(storage, name, text);
	}

	private boolean forceLoad(long timeoutNanos, String... roots) {
		return manager.forceLoad(List.of(roots), timeoutNanos);
	}

	private void runMainTasks() {
		for (Runnable task; (task = mainTasks.poll()) != null; )
			task.run();
		ManagerTests.runTickEnd(manager);
	}

	private void await(CompletableFuture<?> future) {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
		while (!future.isDone()) {
			if (System.nanoTime() - deadline > 0)
				fail("the load never finished");
			try {
				Runnable task = mainTasks.poll(10, TimeUnit.MILLISECONDS);
				if (task != null)
					task.run();
			} catch (InterruptedException e) {
				throw new AssertionError(e);
			}
			ManagerTests.runTickEnd(manager);
		}
	}

	private void awaitMainTask() throws InterruptedException {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
		while (mainTasks.isEmpty()) {
			assertTrue("the read never finished", System.nanoTime() - deadline < 0);
			Thread.sleep(5);
		}
	}

	private void blockRequests() {
		storage.requestStarted = new CountDownLatch(1);
		storage.blockRequests = new CountDownLatch(1);
	}

	private void awaitRequest() throws InterruptedException {
		assertTrue("the read didn't start", storage.requestStarted.await(10, TimeUnit.SECONDS));
	}

	private void unblockRequests() {
		CountDownLatch block = storage.blockRequests;
		storage.blockRequests = null;
		if (block != null)
			block.countDown();
	}

	private void release(String... roots) {
		manager.release(List.of(roots));
	}

	private void tick() {
		long now = System.nanoTime();
		manager.tickEnd(now, now + A_DAY);
	}

	private void saveAndTick() {
		assertTrue(storage.flush());
		tick();
	}

	private Ticket listTicket(String prefix) {
		return manager.getLoadTickets().getListTicket(prefix);
	}

	// ---- loading ----

	@Test
	public void theValuesAreInMemoryWhenItReturns() {
		store("a::1", "one");
		store("coins", "5");
		load(storage);
		assertTrue(forceLoad(FIVE_SECONDS, "a::*", "coins"));
		assertEquals("one", globals.getVariable("a::1"));
		assertEquals("5", globals.getVariable("coins"));
		assertTrue(manager.isAccessible("a::"));
		assertEquals(State.LOADED, listTicket("a::").state);
		assertEquals(1, listTicket("a::").count);

		assertTrue("nothing is queued to finish it again", mainTasks.isEmpty());
		runMainTasks();
		assertEquals(1, listTicket("a::").count);
		// read once each, together or apart depending on whether the load thread batched them
		assertEquals(List.of("a::"), storage.requests.stream().flatMap(request -> request.prefixes().stream()).toList());
		assertEquals(List.of("coins"), storage.requests.stream().flatMap(request -> request.names().stream()).toList());
	}

	@Test
	public void rootsThatDontLoadOnDemandAreLoadedAlready() {
		RecordingStorage startup = ManagerTests.storage("startup", "s::");
		load(startup, storage);
		assertTrue(forceLoad(0, "s::*"));
		assertTrue(storage.requests.isEmpty());
	}

	@Test
	public void aLoadedRootIsOnlyHeldAgain() {
		store("a::1", "one");
		load(storage);
		assertTrue(forceLoad(FIVE_SECONDS, "a::*"));
		assertTrue(forceLoad(0, "a::*"));
		assertEquals(2, listTicket("a::").count);
		assertEquals(1, storage.requests.size());
	}

	@Test
	public void itJumpsAheadOfQueuedLoadsButNotTheRunningOne() throws Exception {
		load(storage);
		blockRequests();
		manager.hold(List.of("x::*"));
		awaitRequest();
		manager.hold(List.of("y::*"));
		assertFalse(forceLoad(SHORT, "z::*"));

		unblockRequests();
		await(listTicket("y::").whenLoaded);
		await(listTicket("z::").whenLoaded);
		// the force load was queued first, and the queued y:: was read with it
		assertEquals(List.of(List.of("x::"), List.of("y::", "z::")), storage.requests.stream().map(LoadRequest::prefixes).toList());
	}

	// ---- timeouts ----

	@Test
	public void aTimeoutKeepsTheHoldAndTheLoadFinishesLater() throws Exception {
		store("a::1", "one");
		load(storage);
		blockRequests();
		long start = System.nanoTime();
		assertFalse(forceLoad(SHORT, "a::*"));
		assertTrue("waited about the timeout", System.nanoTime() - start < TimeUnit.SECONDS.toNanos(5));
		assertEquals(State.LOADING, listTicket("a::").state);
		assertEquals(1, listTicket("a::").count);
		assertFalse(manager.isAccessible("a::1"));

		unblockRequests();
		await(listTicket("a::").whenLoaded);
		assertEquals("one", globals.getVariable("a::1"));
		assertEquals(State.LOADED, listTicket("a::").state);

		release("a::*");
		assertEquals(State.UNLOADING, listTicket("a::").state);
	}

	@Test
	public void aZeroTimeoutReturnsAtOnce() throws Exception {
		load(storage);
		blockRequests();
		assertFalse(forceLoad(0, "a::*"));
		awaitRequest();
		unblockRequests();
		await(listTicket("a::").whenLoaded);
		assertEquals(State.LOADED, listTicket("a::").state);
	}

	// ---- loads already running ----

	@Test
	public void anAsyncReadThatsBackIsFinishedInsteadOfReadAgain() throws Exception {
		store("a::1", "one");
		load(storage);
		CompletableFuture<Void> async = manager.hold(List.of("a::*"));
		awaitMainTask(); // the read is back, and its finish is queued
		assertTrue(forceLoad(FIVE_SECONDS, "a::*"));
		assertEquals(1, storage.requests.size());
		assertEquals("one", globals.getVariable("a::1"));
		assertFalse(async.isDone());

		runMainTasks();
		assertTrue(async.isDone());
		assertFalse(async.isCompletedExceptionally());
		assertEquals(State.LOADED, listTicket("a::").state);
		assertEquals(2, listTicket("a::").count);
	}

	@Test
	public void forcingALoadThatsRunningAppliesItOnce() {
		store("a::1", "one");
		load(storage);
		CompletableFuture<Void> async = manager.hold(List.of("a::*"));
		assertTrue(forceLoad(FIVE_SECONDS, "a::*"));
		assertEquals("one", globals.getVariable("a::1"));
		assertFalse("the async holder resumes later, not inside the force load", async.isDone());

		runMainTasks();
		assertTrue("the async hold is done too", async.isDone());
		assertFalse(async.isCompletedExceptionally());
		assertEquals(State.LOADED, listTicket("a::").state);
		assertEquals(2, listTicket("a::").count);
	}

	@Test
	public void aQueuedAsyncReadIsSkipped() throws Exception {
		load(storage);
		blockRequests();
		manager.hold(List.of("x::*"));
		awaitRequest();
		CompletableFuture<Void> async = manager.hold(List.of("a::*"));
		assertFalse(forceLoad(SHORT, "a::*"));

		unblockRequests();
		await(async);
		assertFalse(async.isCompletedExceptionally());
		await(listTicket("x::").whenLoaded);
		runMainTasks();
		assertEquals(List.of("x::", "a::"), storage.requests.stream().map(request -> request.prefixes().get(0)).toList());
	}

	@Test
	public void theCancelledReadDoesntFailASlowForcedOne() throws Exception {
		store("a::1", "one");
		load(storage);
		blockRequests();
		CompletableFuture<Void> async = manager.hold(List.of("a::*"));
		awaitRequest();
		assertFalse(forceLoad(SHORT, "a::*"));
		runMainTasks();
		assertEquals("the cancelled read's finish did nothing", State.LOADING, listTicket("a::").state);

		unblockRequests();
		await(async);
		assertFalse(async.isCompletedExceptionally());
		assertEquals("one", globals.getVariable("a::1"));
		assertEquals(2, listTicket("a::").count);
		assertEquals(2, storage.requests.size());
	}

	// ---- overlaps ----

	@Test
	public void anUnloadingRootIsHeldAgainWithoutARead() {
		store("a::1", "one");
		load(storage);
		assertTrue(forceLoad(FIVE_SECONDS, "a::*"));
		release("a::*");
		tick();
		assertEquals(State.UNLOADING, listTicket("a::").state);

		assertTrue(forceLoad(FIVE_SECONDS, "a::*"));
		assertEquals(State.LOADED, listTicket("a::").state);
		assertEquals(1, storage.requests.size());
		saveAndTick();
		assertEquals("one", globals.getVariable("a::1"));
	}

	@Test
	public void anInnerRootForcedWhileTheOuterLoadsKeepsItsValues() throws Exception {
		store("a::b::1", "old");
		store("a::c", "c");
		load(storage);
		CompletableFuture<Void> outer = manager.hold(List.of("a::*"));
		awaitMainTask();

		store("a::b::1", "new");
		assertTrue(forceLoad(FIVE_SECONDS, "a::b::*"));
		assertEquals("new", globals.getVariable("a::b::1"));

		await(outer);
		assertEquals("the outer load skips what the inner root holds", "new", globals.getVariable("a::b::1"));
		assertEquals("c", globals.getVariable("a::c"));
	}

	@Test
	public void anInnerRootForcedWhileTheOuterUnloadsStaysInMemory() {
		store("a::b::1", "inner");
		store("a::c", "outer");
		load(storage);
		assertTrue(forceLoad(FIVE_SECONDS, "a::*"));
		release("a::*");
		tick();

		assertTrue(forceLoad(FIVE_SECONDS, "a::b::*"));
		assertEquals(State.LOADED, listTicket("a::b::").state);
		assertEquals("no read", 1, storage.requests.size());
		saveAndTick();
		assertNull(listTicket("a::"));
		assertEquals("inner", globals.getVariable("a::b::1"));
		assertNull(globals.getVariable("a::c"));
	}

	// ---- failures ----

	@Test
	public void aFailedReadReturnsFalseAndKeepsTheHold() {
		store("a::1", "one");
		load(storage);
		storage.failRequests = new IOException("failing on purpose");
		assertFalse(forceLoad(FIVE_SECONDS, "a::*"));
		assertEquals(State.UNLOADED, listTicket("a::").state);
		assertEquals(1, listTicket("a::").count);
		assertNull(globals.getVariable("a::1"));

		storage.failRequests = null;
		assertTrue(forceLoad(FIVE_SECONDS, "a::*"));
		assertEquals("one", globals.getVariable("a::1"));
		release("a::*");
		assertEquals(State.LOADED, listTicket("a::").state);
		release("a::*");
		assertEquals(State.UNLOADING, listTicket("a::").state);
	}

	@Test
	public void theMigrationGateRefusesWithoutReading() {
		load(storage);
		storage.markMigrationUnsaved();
		assertFalse(forceLoad(FIVE_SECONDS, "a::*"));
		assertTrue(storage.requests.isEmpty());
		assertEquals(State.UNLOADED, listTicket("a::").state);
		release("a::*");
		assertNull(listTicket("a::"));
	}

	@Test
	public void oneFailedRootDoesntStopTheOthers() {
		RecordingStorage other = ManagerTests.storage("other", "b::").loadOnDemandForTest();
		store(other, "b::1", "b");
		store("a::1", "a");
		load(other, storage);
		other.failRequests = new IOException("failing on purpose");
		assertFalse(forceLoad(FIVE_SECONDS, "b::*", "a::*"));
		assertEquals("a", globals.getVariable("a::1"));
		assertEquals(State.LOADED, listTicket("a::").state);
		assertEquals(State.UNLOADED, listTicket("b::").state);
	}

}
