package org.skriptlang.skript.variables.storage;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.skriptlang.skript.variables.VariableMap;
import org.skriptlang.skript.variables.storage.LoadTickets.State;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class VariableStorageManagerUnloadTest {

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
		storage.failSaves.set(0);
		if (!closed)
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

	private void tick() {
		long now = System.nanoTime();
		manager.tickEnd(now, now + A_DAY);
	}

	private void tickWithNoTimeLeft() {
		long now = System.nanoTime();
		manager.tickEnd(now, now - 1);
	}

	private void tickThroughARefreshPass() {
		manager.tickEnd(System.nanoTime(), System.nanoTime() + A_DAY);
		manager.tickEnd(System.nanoTime() + A_DAY, System.nanoTime() + A_DAY);
	}

	private void saveAndTick() {
		assertTrue(storage.flush());
		tick();
	}

	private LoadTickets.Ticket listTicket(String prefix) {
		return manager.getLoadTickets().getListTicket(prefix);
	}

	private void assertUnloaded(String prefix) {
		assertNull("the ticket is gone", listTicket(prefix));
		assertFalse(manager.isAccessible(prefix));
	}

	// ---- the save counters ----

	@Test
	public void aSuccessfulSaveCatchesUpWithEveryDrain() {
		load(storage);
		long before = storage.drainCount();
		assertTrue(storage.flush());
		assertEquals(before + 1, storage.drainCount());
		assertEquals(storage.drainCount(), storage.savedThrough());
	}

	@Test
	public void aFailedSaveLeavesItsDrainUnsaved() {
		load(storage);
		loaded("a::*");
		assertTrue(manager.set("a::1", "one"));
		storage.failSaves.set(Integer.MAX_VALUE);
		long saved = storage.savedThrough();
		assertFalse(storage.flush());
		assertEquals(saved, storage.savedThrough());
		assertFalse(storage.flush());
		assertEquals("the retry doesn't drain again", saved, storage.savedThrough());

		storage.failSaves.set(0);
		assertTrue(storage.flush());
		assertEquals(storage.drainCount(), storage.savedThrough());
	}

	// ---- unloading ----

	@Test
	public void aWholeListLeavesMemoryWithItsNestedListsButNotTheListsOwnVariable() {
		store("a", "zero");
		store("a::1", "one");
		store("a::b", "nested own value");
		store("a::b::c", "nested");
		load(storage);
		loaded("a", "a::*");
		release("a::*");
		tick();
		saveAndTick();
		assertUnloaded("a::");
		assertNull(globals.getVariable("a::1"));
		assertNull(globals.getVariable("a::b"));
		assertNull(globals.getVariable("a::b::c"));
		assertNull(globals.getVariable("a::*"));
		assertEquals("{a} has its own ticket", "zero", globals.getVariable("a"));
	}

	@Test
	public void aListWithAHeldVariableLeavesOnlyTheRest() {
		store("a::1", "one");
		store("a::b::c", "held");
		load(storage);
		loaded("a::*", "a::b::c");
		release("a::*");
		tick();
		saveAndTick();
		assertUnloaded("a::");
		assertNull(globals.getVariable("a::1"));
		assertEquals("held", globals.getVariable("a::b::c"));
		assertTrue(manager.isAccessible("a::b::c"));
	}

	@Test
	public void releasedValuesLeaveMemoryOnceSavedAndCanBeLoadedAgain() {
		store("a::1", "one");
		load(storage);
		loaded("a::*");
		assertTrue(manager.set("a::2", "two"));
		release("a::*");
		tick();
		assertEquals("not saved yet", "two", globals.getVariable("a::2"));
		assertEquals(State.UNLOADING, listTicket("a::").state);

		saveAndTick();
		assertNull(globals.getVariable("a::1"));
		assertNull(globals.getVariable("a::2"));
		assertUnloaded("a::");
		assertTrue("removing queues no deletes", storage.queue().drain().isEmpty());
		assertEquals(Map.of("a::1", "one", "a::2", "two"), ManagerTests.stored(storage));

		loaded("a::*");
		assertEquals("one", globals.getVariable("a::1"));
		assertEquals("two", globals.getVariable("a::2"));
		assertEquals(2, storage.requests.size());
	}

	@Test
	public void aNameUnloadsToo() {
		store("coins", "5");
		load(storage);
		loaded("coins");
		release("coins");
		tick();
		saveAndTick();
		assertNull(globals.getVariable("coins"));
		assertNull(manager.getLoadTickets().getNameTicket("coins"));
	}

	@Test
	public void unchangedValuesArentSavedAgain() {
		store("a::1", "one");
		load(storage);
		loaded("a::*");
		release("a::*");
		tick();
		assertTrue(storage.queue().drain().isEmpty());
	}

	@Test
	public void aValueChangedInPlaceIsSavedBeforeItsRemoved() {
		load(storage);
		loaded("a::*");
		StringBuilder value = new StringBuilder("x");
		assertTrue(manager.set("a::1", value));
		assertTrue(storage.flush());
		tickThroughARefreshPass();
		value.append("y");

		release("a::*");
		tick();
		saveAndTick();
		assertNull(globals.getVariable("a::1"));
		assertEquals(Map.of("a::1", "xy"), ManagerTests.stored(storage));
	}

	@Test
	public void valuesStayWhileSavesFail() {
		load(storage);
		loaded("a::*");
		assertTrue(manager.set("a::1", "one"));
		storage.failSaves.set(Integer.MAX_VALUE);
		release("a::*");
		tick();
		assertFalse(storage.flush());
		tick();
		assertFalse(storage.flush());
		tick();
		assertEquals("one", globals.getVariable("a::1"));
		assertEquals(State.UNLOADING, listTicket("a::").state);

		storage.failSaves.set(0);
		saveAndTick();
		assertNull(globals.getVariable("a::1"));
		assertEquals(Map.of("a::1", "one"), ManagerTests.stored(storage));
	}

	@Test
	public void aSaveFromBeforeTheCheckDoesntCount() {
		load(storage);
		loaded("a::*");
		assertTrue(manager.set("a::1", "one"));
		storage.failSaves.set(Integer.MAX_VALUE);
		assertFalse(storage.flush());
		release("a::*");
		tick();
		storage.failSaves.set(0);
		assertTrue(storage.flush());
		tick();
		assertEquals(Map.of("a::1", "one"), ManagerTests.stored(storage));
		assertNull(globals.getVariable("a::1"));
	}

	@Test
	public void forceReleaseUnloadsDespiteSeveralHolds() {
		store("a::1", "one");
		load(storage);
		loaded("a::*");
		loaded("a::*");
		manager.forceRelease(List.of("a::*"));
		tick();
		saveAndTick();
		assertUnloaded("a::");
		assertNull(globals.getVariable("a::1"));
	}

	@Test
	public void theCheckIsSlicedAcrossTicks() {
		for (int i = 0; i < 100; i++)
			store("a::" + i, String.valueOf(i));
		load(storage);
		loaded("a::*");
		release("a::*");
		int ticks = 0;
		while (globals.getVariable("a::0") != null) {
			assertTrue("never finished", ++ticks < 100);
			tickWithNoTimeLeft();
			assertTrue(storage.flush());
		}
		assertTrue("one tick couldn't check all 100", ticks > 1);
		assertUnloaded("a::");
	}

	// ---- holding again ----

	@Test
	public void aHoldWhileUnloadingCancelsIt() {
		store("a::1", "one");
		load(storage);
		loaded("a::*");
		release("a::*");
		tick();

		loaded("a::*");
		saveAndTick();
		saveAndTick();
		assertEquals("one", globals.getVariable("a::1"));
		assertEquals(State.LOADED, listTicket("a::").state);
		assertEquals("no read", 1, storage.requests.size());

		release("a::*");
		tick();
		saveAndTick();
		assertUnloaded("a::");
	}

	@Test
	public void aWriteBetweenTwoUnloadsIsSaved() {
		load(storage);
		loaded("a::*");
		release("a::*");
		tick();
		loaded("a::*");
		assertTrue(manager.set("a::1", "written"));
		release("a::*");
		tick();
		saveAndTick();
		assertEquals(Map.of("a::1", "written"), ManagerTests.stored(storage));
		assertNull(globals.getVariable("a::1"));
	}

	// ---- nesting and overlaps ----

	@Test
	public void anOuterUnloadKeepsWhatAnInnerRootHolds() {
		store("a::b::1", "inner");
		store("a::c", "outer");
		load(storage);
		loaded("a::*");
		loaded("a::b::*");
		release("a::*");
		tick();
		saveAndTick();
		assertUnloaded("a::");
		assertEquals("inner", globals.getVariable("a::b::1"));
		assertNull(globals.getVariable("a::c"));
		assertTrue(manager.isAccessible("a::b::1"));
	}

	@Test
	public void anUnloadWaitsForAnOverlappingLoad() throws Exception {
		store("a::b::1", "old");
		store("a::c", "c");
		load(storage);
		loaded("a::b::*");
		assertTrue(manager.set("a::b::1", "new"));
		release("a::b::*");
		tick();

		storage.requestStarted = new CountDownLatch(1);
		storage.blockRequests = new CountDownLatch(1);
		CompletableFuture<Void> outer = manager.hold(List.of("a::*"));
		assertTrue(storage.requestStarted.await(10, TimeUnit.SECONDS));
		saveAndTick();
		assertEquals("waits while the outer root loads", State.UNLOADING, listTicket("a::b::").state);
		assertEquals("new", globals.getVariable("a::b::1"));

		CountDownLatch block = storage.blockRequests;
		storage.blockRequests = null;
		block.countDown();
		await(outer);
		tick();
		assertNull(listTicket("a::b::"));
		assertEquals("the outer root keeps the newer value", "new", globals.getVariable("a::b::1"));
		assertEquals("c", globals.getVariable("a::c"));
	}

	@Test
	public void aSplitListsStartupPartStaysInMemory() {
		RecordingStorage startup = ManagerTests.storage("startup", "a::s::");
		store(startup, "a::s::1", "always loaded");
		store("a::x", "on demand");
		load(startup, storage);
		loaded("a::*");
		release("a::*");
		tick();
		assertTrue(startup.flush());
		saveAndTick();
		assertUnloaded("a::");
		assertEquals("always loaded", globals.getVariable("a::s::1"));
		assertNull(globals.getVariable("a::x"));
	}

	// ---- shutdown ----

	@Test
	public void closingDuringAnUnloadSavesTheValues() {
		load(storage);
		loaded("a::*");
		StringBuilder value = new StringBuilder("x");
		assertTrue(manager.set("a::1", value));
		assertTrue(storage.flush());
		tickThroughARefreshPass();
		value.append("y");
		release("a::*");

		ManagerTests.close(manager);
		closed = true;
		assertEquals(Map.of("a::1", "xy"), ManagerTests.stored(storage));
	}

}
