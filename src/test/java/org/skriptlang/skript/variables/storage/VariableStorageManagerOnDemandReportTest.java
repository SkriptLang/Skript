package org.skriptlang.skript.variables.storage;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.skriptlang.skript.variables.VariableMap;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

/**
 * Tests changes reported by other servers to a storage that loads on demand: only what's in memory is changed,
 * so data that isn't loaded never ends up in memory with no ticket to unload it.
 */
public class VariableStorageManagerOnDemandReportTest {

	private final LinkedBlockingQueue<Runnable> mainTasks = new LinkedBlockingQueue<>();
	private VariableMap globals;
	private VariableStorageManager manager;
	private RecordingStorage storage;

	@Before
	public void setUp() {
		globals = VariableMap.concurrent();
		manager = ManagerTests.manager(globals, mainTasks::add);
		storage = ManagerTests.storage("on demand").loadOnDemandForTest();
		assertTrue(ManagerTests.loadStorages(manager, storage));
		storage.awaitSavingIdle();
	}

	@After
	public void tearDown() {
		ManagerTests.close(manager);
	}

	private void store(String name, String text) {
		synchronized (storage.saved) {
			storage.saved.put(name, ManagerTests.value(text));
		}
	}

	private void runMainTasks() {
		for (Runnable task; (task = mainTasks.poll()) != null; )
			task.run();
		ManagerTests.runTickEnd(manager);
	}

	private void loaded(String... roots) {
		CompletableFuture<Void> load = manager.hold(List.of(roots));
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
		while (!load.isDone()) {
			assertTrue("the load never finished", System.nanoTime() - deadline < 0);
			try {
				Runnable task = mainTasks.poll(10, TimeUnit.MILLISECONDS);
				if (task != null)
					task.run();
			} catch (InterruptedException e) {
				throw new AssertionError(e);
			}
			ManagerTests.runTickEnd(manager);
		}
		assertFalse("the load failed", load.isCompletedExceptionally());
	}

	private void report(String name, String text) {
		storage.reportUpdatedForTest(name, ManagerTests.value(text));
		runMainTasks();
	}

	@Test
	public void aChangeToAnUnloadedVariableIsIgnored() {
		report("a::1", "theirs");
		assertNull(globals.getVariable("a::1"));
		assertNull(globals.getVariable("a::*"));
	}

	@Test
	public void aChangeToALoadedVariableApplies() {
		store("a::1", "read");
		loaded("a::*");
		report("a::1", "theirs");
		assertEquals("theirs", globals.getVariable("a::1"));
		report("a::2", "new");
		assertEquals("a new variable in a loaded list", "new", globals.getVariable("a::2"));
	}

	@Test
	public void aClearOnlyDeletesWhatsLoaded() {
		store("a::1", "one");
		loaded("a::*");
		storage.reportClearedForTest("b::*");
		storage.reportClearedForTest("a::*");
		runMainTasks();
		assertNull(globals.getVariable("a::1"));
		assertNull(globals.getVariable("b::*"));
	}

}
