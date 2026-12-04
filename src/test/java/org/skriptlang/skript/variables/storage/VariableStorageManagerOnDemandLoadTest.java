package org.skriptlang.skript.variables.storage;

import ch.njol.skript.log.BlockingLogHandler;
import ch.njol.skript.variables.SerializedVariable;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.skriptlang.skript.variables.VariableMap;
import org.skriptlang.skript.variables.storage.LoadTickets.State;
import org.skriptlang.skript.variables.storage.LoadTickets.Ticket;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class VariableStorageManagerOnDemandLoadTest {

	private static final long A_DAY = TimeUnit.DAYS.toNanos(1);

	private final LinkedBlockingQueue<Runnable> mainTasks = new LinkedBlockingQueue<>();
	private VariableMap globals;
	private VariableStorageManager manager;
	private RecordingStorage storage;
	private boolean closed;

	@Before
	public void setUp() {
		globals = VariableMap.concurrent();
		manager = ManagerTests.manager(globals, mainTasks::add);
		storage = ManagerTests.storage("on demand").loadOnDemandForTest();
	}

	@After
	public void tearDown() {
		CountDownLatch block = storage.blockRequests;
		if (block != null)
			block.countDown();
		if (!closed)
			ManagerTests.close(manager);
	}

	private void load(RecordingStorage... storages) {
		assertTrue(ManagerTests.loadStorages(manager, storages));
		for (RecordingStorage recording : storages)
			recording.awaitSavingIdle();
	}

	private void store(RecordingStorage storage, String name, String text) {
		synchronized (storage.saved) {
			storage.saved.put(name, ManagerTests.value(text));
		}
	}

	private void store(String name, String text) {
		store(storage, name, text);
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

	private void loaded(String... roots) {
		CompletableFuture<Void> load = manager.hold(List.of(roots));
		await(load);
		assertFalse("the load failed", load.isCompletedExceptionally());
	}

	private void release(String... roots) {
		manager.release(List.of(roots));
	}

	private static Throwable failure(CompletableFuture<?> future) {
		try {
			future.join();
		} catch (Exception e) {
			Throwable cause = e;
			while (cause.getCause() != null && (cause instanceof ExecutionException || cause instanceof CompletionException))
				cause = cause.getCause();
			return cause;
		}
		throw new AssertionError("the future didn't fail");
	}

	private static void blockRequests(RecordingStorage storage) {
		storage.requestStarted = new CountDownLatch(1);
		storage.blockRequests = new CountDownLatch(1);
	}

	private static void awaitRequest(RecordingStorage storage) throws InterruptedException {
		assertTrue("the read didn't start", storage.requestStarted.await(10, TimeUnit.SECONDS));
	}

	private static void unblockRequests(RecordingStorage storage) {
		CountDownLatch block = storage.blockRequests;
		storage.blockRequests = null;
		if (block != null)
			block.countDown();
	}

	private Ticket listTicket(String prefix) {
		return manager.getLoadTickets().getListTicket(prefix);
	}

	// ---- loading ----

	@Test
	public void aHeldListIsReadAndPutInMemoryWithoutBeingSavedAgain() {
		store("a::1", "one");
		store("a::b::2", "two");
		store("b::1", "other");
		load(storage);
		assertFalse(manager.isAccessible("a::1"));

		loaded("a::*");
		assertEquals("one", globals.getVariable("a::1"));
		assertEquals("two", globals.getVariable("a::b::2"));
		assertNull("not asked for", globals.getVariable("b::1"));
		assertTrue(manager.isAccessible("a::1"));
		assertTrue(manager.isAccessible("a::"));
		assertFalse(manager.isAccessible("b::1"));
		assertEquals(1, storage.requests.size());
		assertEquals(List.of("a::"), storage.requests.get(0).prefixes());

		manager.tickEnd(System.nanoTime(), System.nanoTime() + A_DAY);
		manager.tickEnd(System.nanoTime() + A_DAY, System.nanoTime() + A_DAY);
		assertTrue("loaded values are already saved", storage.queue().drain().isEmpty());
	}

	@Test
	public void aReadBackByTickEndIsFinishedThereWithoutItsMainThreadTask() throws Exception {
		store("a::1", "one");
		load(storage);
		CompletableFuture<Void> load = manager.hold(List.of("a::*"));
		Runnable queuedFinish = mainTasks.poll(10, TimeUnit.SECONDS); // queued once the read is back
		assertNotNull("the read never finished", queuedFinish);

		manager.tickEnd(System.nanoTime(), System.nanoTime() + A_DAY);
		assertTrue(load.isDone());
		assertEquals("one", globals.getVariable("a::1"));

		queuedFinish.run(); // the attempt was already finished, so this does nothing
		assertEquals(1, storage.requests.size());
		assertEquals("one", globals.getVariable("a::1"));
		assertTrue(manager.isAccessible("a::1"));
	}

	@Test
	public void aTickWithNoTimeLeftDoesntWaitForReads() throws Exception {
		store("a::1", "one");
		load(storage);
		blockRequests(storage);
		CompletableFuture<Void> load = manager.hold(List.of("a::*"));
		awaitRequest(storage);

		long now = System.nanoTime();
		manager.tickEnd(now, now);
		assertTrue("it waited", System.nanoTime() - now < TimeUnit.MILLISECONDS.toNanos(1));
		assertFalse(load.isDone());

		unblockRequests(storage);
		await(load);
		assertEquals("one", globals.getVariable("a::1"));
	}

	@Test
	public void aHeldNameReadsOnlyItself() {
		store("coins", "5");
		store("coins::1", "in a list");
		load(storage);

		loaded("coins");
		assertEquals("5", globals.getVariable("coins"));
		assertNull(globals.getVariable("coins::1"));
		assertEquals(List.of(), storage.requests.get(0).prefixes());
		assertEquals(Set.of("coins"), storage.requests.get(0).names());
	}

	@Test
	public void theReadsVersionIsKeptPerStorage() {
		storage.requestVersion = 42;
		load(storage);
		loaded("a::*");
		assertEquals(Map.of(storage, 42L), listTicket("a::").versions);
	}

	@Test
	public void unreadableValuesAreSkipped() {
		synchronized (storage.saved) {
			storage.saved.put("a::1", new SerializedVariable.Value("unknown", new byte[0]));
		}
		store("a::2", "two");
		load(storage);
		try (BlockingLogHandler ignored = new BlockingLogHandler().start()) {
			loaded("a::*");
		}
		assertNull(globals.getVariable("a::1"));
		assertEquals("two", globals.getVariable("a::2"));
	}

	@Test
	public void aSecondHoldOnALoadedRootDoesntRead() {
		load(storage);
		loaded("a::*");
		CompletableFuture<Void> second = manager.hold(List.of("a::*"));
		assertTrue(second.isDone());
		assertEquals(1, storage.requests.size());
		assertEquals(2, listTicket("a::").count);
	}

	@Test
	public void holdsWhileLoadingShareOneRead() throws Exception {
		store("a::1", "one");
		load(storage);
		blockRequests(storage);
		CompletableFuture<Void> first = manager.hold(List.of("a::*"));
		awaitRequest(storage);
		CompletableFuture<Void> second = manager.hold(List.of("a::*"));
		assertFalse(second.isDone());

		unblockRequests(storage);
		await(first);
		await(second);
		assertFalse(second.isCompletedExceptionally());
		assertEquals(1, storage.requests.size());
		assertEquals("one", globals.getVariable("a::1"));
	}

	@Test
	public void namesThatDontLoadOnDemandNeedNoHold() {
		RecordingStorage startup = ManagerTests.storage("startup", "x::");
		load(startup, storage);
		CompletableFuture<Void> holds = manager.hold(List.of("x::1", "x::*", "-ephemeral", "-list::*"));
		assertTrue(holds.isDone());
		assertTrue(storage.requests.isEmpty());
		assertTrue(startup.requests.isEmpty());
		assertNull(listTicket("x::"));
	}

	@Test
	public void severalRootsAreHeldTogether() {
		store("a::1", "one");
		store("b", "two");
		load(storage);
		loaded("a::*", "b");
		assertEquals("one", globals.getVariable("a::1"));
		assertEquals("two", globals.getVariable("b"));
		// read once each, together or apart depending on whether the load thread batched them
		assertEquals(List.of("a::"), storage.requests.stream().flatMap(request -> request.prefixes().stream()).toList());
		assertEquals(List.of("b"), storage.requests.stream().flatMap(request -> request.names().stream()).toList());

		release("a::*", "b");
		assertEquals(State.UNLOADING, listTicket("a::").state);
		assertEquals(State.UNLOADING, manager.getLoadTickets().getNameTicket("b").state);
	}

	// ---- failures ----

	@Test
	public void aFailedReadFailsTheHoldAndALaterHoldReadsAgain() {
		store("a::1", "one");
		load(storage);
		storage.failRequests = new IOException("failing on purpose");
		CompletableFuture<Void> holds = manager.hold(List.of("a::*"));
		await(holds);
		assertTrue(failure(holds) instanceof IOException);
		assertEquals("the hold is kept", State.UNLOADED, listTicket("a::").state);
		assertFalse(manager.isAccessible("a::1"));
		assertNull(globals.getVariable("a::1"));
		release("a::*");
		assertNull("the ticket is gone", listTicket("a::"));

		storage.failRequests = null;
		loaded("a::*");
		assertEquals("one", globals.getVariable("a::1"));
		assertEquals(2, storage.requests.size());
		assertEquals(1, listTicket("a::").count);
	}

	@Test
	public void aStorageStillSavingMovedVariablesRefusesLoadsWithoutReading() {
		load(storage);
		storage.markMigrationUnsaved();
		CompletableFuture<Void> holds = manager.hold(List.of("a::*"));
		assertTrue("refused at once", holds.isCompletedExceptionally());
		assertTrue(failure(holds) instanceof IllegalStateException);
		assertTrue(storage.requests.isEmpty());
		assertEquals(State.UNLOADED, listTicket("a::").state);
		release("a::*");
		assertNull(listTicket("a::"));
	}

	@Test
	public void aHolderFromBeforeAFailedLoadReleasesOnlyItsOwnHold() {
		store("a::1", "one");
		load(storage);
		storage.failRequests = new IOException("failing on purpose");
		CompletableFuture<Void> failed = manager.hold(List.of("a::*"));
		await(failed);
		assertTrue(failed.isCompletedExceptionally());

		storage.failRequests = null;
		loaded("a::*");
		release("a::*");
		assertEquals(State.LOADED, listTicket("a::").state);
		assertEquals(1, listTicket("a::").count);
		assertEquals("one", globals.getVariable("a::1"));
	}

	@Test
	public void resultsArrivingAfterClosingAreDropped() throws Exception {
		store("a::1", "one");
		load(storage);
		storage.stopTimeoutMillis = 50;
		blockRequests(storage);
		CompletableFuture<Void> holds = manager.hold(List.of("a::*"));
		awaitRequest(storage);
		ManagerTests.close(manager);
		closed = true;

		unblockRequests(storage);
		await(holds);
		assertTrue(holds.isCompletedExceptionally());
		assertNull(globals.getVariable("a::1"));
	}

	// ---- releasing ----

	@Test
	public void releasingDuringALoadLeavesTheValuesUnloadingOnceRead() throws Exception {
		store("a::1", "one");
		load(storage);
		blockRequests(storage);
		CompletableFuture<Void> holds = manager.hold(List.of("a::*"));
		awaitRequest(storage);
		release("a::*");

		unblockRequests(storage);
		await(holds);
		assertEquals(State.UNLOADING, listTicket("a::").state);
		assertEquals("one", globals.getVariable("a::1"));
		assertFalse(manager.isAccessible("a::1"));
	}

	@Test
	public void eachReleaseCountsDownOneHoldAndStopsAtZero() {
		load(storage);
		loaded("a::*");
		loaded("a::*");
		release("a::*");
		assertEquals(1, listTicket("a::").count);
		assertEquals(State.LOADED, listTicket("a::").state);
		release("a::*");
		assertEquals(State.UNLOADING, listTicket("a::").state);
		release("a::*");
		assertEquals(0, listTicket("a::").count);
	}

	@Test
	public void releasingWhatWasNeverHeldDoesNothing() {
		load(storage);
		release("a::*", "b", "-ephemeral");
		manager.forceRelease(List.of("a::*"));
		assertNull(listTicket("a::"));
	}

	@Test
	public void forceReleaseDropsEveryHold() {
		load(storage);
		loaded("a::*");
		loaded("a::*");
		manager.forceRelease(List.of("a::*"));
		assertEquals(0, listTicket("a::").count);
		assertEquals(State.UNLOADING, listTicket("a::").state);
		assertFalse(manager.isAccessible("a::1"));
	}

	@Test
	public void holdingAnUnloadingRootCancelsTheUnloadWithoutReading() {
		store("a::1", "one");
		load(storage);
		loaded("a::*");
		release("a::*");
		assertEquals(State.UNLOADING, listTicket("a::").state);

		CompletableFuture<Void> again = manager.hold(List.of("a::*"));
		assertTrue(again.isDone());
		assertEquals(State.LOADED, listTicket("a::").state);
		assertEquals(1, storage.requests.size());
		assertTrue(manager.isAccessible("a::1"));
		assertEquals("one", globals.getVariable("a::1"));
	}

	// ---- nesting ----

	@Test
	public void anOuterLoadSkipsWhatAnInnerRootHasInMemory() {
		store("a::b::1", "old");
		store("a::b::2", "old two");
		store("a::c", "c");
		load(storage);
		loaded("a::b::*");
		assertTrue(manager.set("a::b::1", "new"));
		assertTrue(manager.set("a::b::2", null));

		loaded("a::*");
		assertEquals("new", globals.getVariable("a::b::1"));
		assertNull("a delete isn't undone", globals.getVariable("a::b::2"));
		assertEquals("c", globals.getVariable("a::c"));
	}

	@Test
	public void aChangeThroughAnInnerRootDuringAnOuterLoadSurvives() throws Exception {
		store("a::b::1", "old");
		store("a::c", "c");
		load(storage);
		loaded("a::b::*");

		blockRequests(storage);
		CompletableFuture<Void> outer = manager.hold(List.of("a::*"));
		awaitRequest(storage);
		assertTrue(manager.set("a::b::1", "new"));
		release("a::b::*");

		unblockRequests(storage);
		await(outer);
		assertFalse(outer.isCompletedExceptionally());
		assertEquals("new", globals.getVariable("a::b::1"));
		assertEquals("c", globals.getVariable("a::c"));
	}

	@Test
	public void anInnerHoldDuringAnOuterUnloadNeedsNoRead() {
		store("a::b::1", "one");
		load(storage);
		loaded("a::*");
		release("a::*");
		assertEquals(State.UNLOADING, listTicket("a::").state);

		CompletableFuture<Void> inner = manager.hold(List.of("a::b::*"));
		assertTrue(inner.isDone());
		assertEquals(State.LOADED, listTicket("a::b::").state);
		assertEquals(1, storage.requests.size());
		assertTrue(manager.isAccessible("a::b::1"));
		assertEquals("one", globals.getVariable("a::b::1"));
	}

	@Test
	public void anInnerHoldDuringAnOuterLoadReadsOnItsOwn() throws Exception {
		store("a::b::1", "one");
		load(storage);
		blockRequests(storage);
		CompletableFuture<Void> outer = manager.hold(List.of("a::*"));
		awaitRequest(storage);
		CompletableFuture<Void> inner = manager.hold(List.of("a::b::*"));
		unblockRequests(storage);
		await(outer);
		await(inner);
		assertEquals(2, storage.requests.size());
		assertEquals("one", globals.getVariable("a::b::1"));
	}

	// ---- lists split across storages ----

	@Test
	public void aSplitListIsReadFromEveryStorageAndLoadedOnlyOnceAllHaveRead() throws Exception {
		RecordingStorage first = ManagerTests.storage("first", "a::b::").loadOnDemandForTest();
		store(first, "a::b::1", "one");
		store(storage, "a::c", "two");
		load(first, storage);
		store(storage, "a::b::9", "not this storage's");

		blockRequests(first);
		CompletableFuture<Void> holds = manager.hold(List.of("a::*"));
		awaitRequest(first);
		assertFalse(holds.isDone());
		assertFalse(manager.isAccessible("a::"));

		unblockRequests(first);
		await(holds);
		assertFalse(holds.isCompletedExceptionally());
		assertEquals("one", globals.getVariable("a::b::1"));
		assertEquals("two", globals.getVariable("a::c"));
		assertNull(globals.getVariable("a::b::9"));
		assertEquals(1, first.requests.size());
		assertEquals(1, storage.requests.size());
		assertEquals(Set.of(first, storage), listTicket("a::").versions.keySet());
		assertTrue(manager.isAccessible("a::"));
	}

}
