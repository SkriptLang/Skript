package org.skriptlang.skript.variables.storage;

import ch.njol.skript.log.BlockingLogHandler;
import ch.njol.skript.variables.SerializedVariable;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.skriptlang.skript.test.util.ExpectedExceptions;
import org.skriptlang.skript.variables.VariableMap;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.*;
import static org.skriptlang.skript.variables.storage.ManagerTests.value;
import static org.skriptlang.skript.variables.storage.ManagerTests.storage;
import static org.skriptlang.skript.variables.storage.VariableStorageManagerLoadTest.savedBy;

/**
 * Tests what {@link VariableStorageManager} does with variables found in the wrong storage at startup,
 * and with changes storages report from outside the server.
 * Needs a server, since it logs through Skript.
 */
public class VariableStorageManagerMigrationTest {

	private VariableMap globals;
	private VariableStorageManager manager;
	private final List<Runnable> mainThreadTasks = new ArrayList<>();

	@Before
	public void setUp() {
		globals = VariableMap.concurrent();
		manager = ManagerTests.manager(globals, mainThreadTasks::add);
	}

	@After
	public void tearDown() {
		for (VariableStorage storage : manager.storages())
			storage.stopSaving();
	}

	private boolean loadStorages(VariableStorage... storages) {
		boolean loaded = ManagerTests.loadStorages(manager, storages);
		RecordingStorage.awaitSavingIdle(manager); // so the first save cycles can't drain what the test queues next
		return loaded;
	}

	private void runMainThreadTasks() {
		try (BlockingLogHandler ignored = new BlockingLogHandler().start()) {
			List<Runnable> tasks = new ArrayList<>(mainThreadTasks);
			mainThreadTasks.clear();
			tasks.forEach(Runnable::run);
		}
	}

	// runs main thread tasks until none are left, then the end of the tick, since a task stops once it's over its time
	// limit and leaves the rest to it, and a slow machine can reach that limit in fewer reports than a fast one
	private void runAllMainThreadTasks() {
		while (!mainThreadTasks.isEmpty())
			runMainThreadTasks();
		try (BlockingLogHandler ignored = new BlockingLogHandler().start()) {
			ManagerTests.runTickEnd(manager);
		}
	}

	// what a storage holds once it has stopped saving, values read back as text
	private static Map<String, String> stored(RecordingStorage storage) {
		storage.stopSaving();
		return ManagerTests.stored(storage);
	}

	// ---- moving variables at startup ----

	@Test
	public void aMisplacedVariableMovesToItsOwner() {
		RecordingStorage kills = storage("kills", "kills::"), all = storage("default");
		SerializedVariable.Value steve = value("3");
		all.saved.put("kills::steve", steve);
		all.saved.put("deaths::steve", value("1"));

		assertTrue(loadStorages(kills, all));
		assertEquals("3", globals.getVariable("kills::steve"));
		synchronized (kills.saved) {
			assertSame("the stored bytes are moved, not serialized again", steve, kills.saved.get("kills::steve"));
		}
		assertEquals(Map.of("deaths::steve", "1"), stored(all));
	}

	@Test
	public void theOwnersCopyWinsWhenItLoadsAfterAMisplacedOne() {
		RecordingStorage bank = storage("bank", "bank::"), kills = storage("kills", "kills::");
		bank.saved.put("kills::steve", value("stale")); // bank loads first, but doesn't own it
		kills.saved.put("kills::steve", value("owner"));

		assertTrue(loadStorages(bank, kills));
		assertEquals("owner", globals.getVariable("kills::steve"));
		assertEquals(Map.of("kills::steve", "owner"), stored(kills));
		assertEquals(Map.of(), stored(bank));
	}

	@Test
	public void theOwnersCopyWinsWhenItLoadsBeforeAMisplacedOne() {
		RecordingStorage kills = storage("kills", "kills::"), all = storage("default");
		kills.saved.put("kills::steve", value("owner"));
		all.saved.put("kills::steve", value("stale"));

		assertTrue(loadStorages(kills, all));
		assertEquals("owner", globals.getVariable("kills::steve"));
		assertEquals(Map.of("kills::steve", "owner"), stored(kills));
		assertEquals(Map.of(), stored(all));
	}

	@Test
	public void withTwoMisplacedCopiesTheFirstMovesAndBothAreDeleted() {
		RecordingStorage kills = storage("kills", "kills::"), bank = storage("bank", "bank::"), all = storage("default");
		bank.saved.put("kills::steve", value("first"));
		all.saved.put("kills::steve", value("second"));

		assertTrue(loadStorages(kills, bank, all));
		assertEquals("first", globals.getVariable("kills::steve"));
		assertEquals(Map.of("kills::steve", "first"), stored(kills));
		assertEquals(Map.of(), stored(bank));
		assertEquals(Map.of(), stored(all));
	}

	@Test
	public void ifTheOwnerCantSaveTheCopyIsKept() {
		RecordingStorage kills = storage("kills", "kills::"), all = storage("default");
		kills.failSaves.set(Integer.MAX_VALUE);
		all.saved.put("kills::steve", value("3"));

		assertTrue(loadStorages(kills, all));
		assertEquals("3", globals.getVariable("kills::steve"));
		assertEquals(Map.of("kills::steve", "3"), stored(all));
	}

	@Test
	public void anOnDemandOwnerThatCantSaveMovedVariablesRefusesLoadsUntilItDoes() {
		RecordingStorage kills = onDemand("kills", "kills::"), all = storage("default");
		kills.failSaves.set(Integer.MAX_VALUE); // until the test lets the retry through, as the saving thread retries too
		all.saved.put("kills::steve", value("3"));

		assertTrue(loadStorages(kills, all));
		assertTrue("its database doesn't have the moved variable yet", kills.hasUnsavedMigration());
		kills.failSaves.set(0);
		assertTrue(kills.flush()); // the retry saves it
		assertFalse(kills.hasUnsavedMigration());
		assertEquals(Map.of("kills::steve", "3"), stored(kills));
	}

	@Test
	public void aStartupOwnerThatCantSaveMovedVariablesIsntGated() {
		RecordingStorage kills = storage("kills", "kills::"), all = storage("default");
		kills.failSaves.set(Integer.MAX_VALUE);
		all.saved.put("kills::steve", value("3"));

		assertTrue(loadStorages(kills, all));
		assertFalse("its variables are in memory, so nothing is read later", kills.hasUnsavedMigration());
	}

	@Test
	public void movesThatSaveDontGate() {
		RecordingStorage kills = onDemand("kills", "kills::"), all = storage("default");
		all.saved.put("kills::steve", value("3"));

		assertTrue(loadStorages(kills, all));
		assertFalse(kills.hasUnsavedMigration());
	}

	@Test
	public void ifTheOwnerFailedToLoadTheCopyStaysWhereItIs() {
		RecordingStorage kills = storage("kills", "kills::"), all = storage("default");
		kills.failLoad = new IOException("unreachable");
		all.saved.put("kills::steve", value("3"));

		assertFalse(loadStorages(kills, all));
		assertEquals("3", globals.getVariable("kills::steve"));
		assertEquals(Map.of("kills::steve", "3"), stored(all));
	}

	@Test
	public void variablesNoStorageOwnsStayWhereTheyAre() {
		RecordingStorage kills = storage("kills", "kills::");
		kills.saved.put("deaths::steve", value("1"));
		kills.saved.put("-temp", value("2"));

		assertTrue(loadStorages(kills));
		assertEquals("1", globals.getVariable("deaths::steve"));
		assertEquals("2", globals.getVariable("-temp"));
		assertEquals(Map.of("deaths::steve", "1", "-temp", "2"), stored(kills));
	}

	@Test
	public void unreadableMisplacedVariablesStayWhereTheyAre() {
		RecordingStorage kills = storage("kills", "kills::"), all = storage("default");
		SerializedVariable.Value unreadable = new SerializedVariable.Value("removed addon type", new byte[] {1});
		all.saved.put("kills::steve", unreadable);

		assertTrue(loadStorages(kills, all));
		assertTrue(stored(kills).isEmpty());
		synchronized (all.saved) {
			assertSame(unreadable, all.saved.get("kills::steve"));
		}
	}

	// ---- moving variables with storages that load on demand ----

	private static RecordingStorage onDemand(String name, String... prefixes) {
		return storage(name, prefixes).loadOnDemandForTest();
	}

	@Test
	public void aStorageThatLoadsOnDemandPutsNothingInMemoryAndReadsNothingMore() {
		RecordingStorage kills = onDemand("kills", "kills::");
		kills.saved.put("kills::steve", value("3"));

		assertTrue(loadStorages(kills));
		assertNull(globals.getVariable("kills::steve"));
		assertEquals("nothing is misplaced, so nothing is read", List.of(), kills.requests);
		assertEquals(Map.of("kills::steve", "3"), stored(kills));
	}

	@Test
	public void aMisplacedVariableMovesOutOfAnOnDemandStorageIntoMemory() {
		RecordingStorage kills = storage("kills", "kills::"), old = onDemand("old");
		old.saved.put("kills::steve", value("3"));
		old.saved.put("deaths::steve", value("1"));

		assertTrue(loadStorages(kills, old));
		assertEquals("its owner loads at startup, so it's in memory", "3", globals.getVariable("kills::steve"));
		assertNull("the rest of the on-demand storage isn't loaded", globals.getVariable("deaths::steve"));
		assertEquals(1, old.requests.size());
		assertEquals(Set.of("kills::steve"), old.requests.get(0).names());
		assertEquals(Map.of("kills::steve", "3"), stored(kills));
		assertEquals(Map.of("deaths::steve", "1"), stored(old));
	}

	@Test
	public void aMisplacedVariableMovesIntoAnOnDemandStorageWithoutBeingLoaded() {
		RecordingStorage kills = onDemand("kills", "kills::"), all = storage("default");
		SerializedVariable.Value steve = value("3");
		all.saved.put("kills::steve", steve);

		assertTrue(loadStorages(kills, all));
		assertNull("its owner loads on demand, so it isn't in memory", globals.getVariable("kills::steve"));
		synchronized (kills.saved) {
			assertSame("the stored bytes are moved, not serialized again", steve, kills.saved.get("kills::steve"));
		}
		assertEquals(Map.of(), stored(all));
	}

	@Test
	public void aMisplacedVariableMovesBetweenOnDemandStoragesWhenTheCopyLoadsFirst() {
		RecordingStorage bank = onDemand("bank", "bank::"), kills = onDemand("kills", "kills::");
		bank.saved.put("kills::steve", value("3"));

		assertTrue(loadStorages(bank, kills));
		assertNull(globals.getVariable("kills::steve"));
		assertEquals(Map.of("kills::steve", "3"), stored(kills));
		assertEquals(Map.of(), stored(bank));
	}

	@Test
	public void aMisplacedVariableMovesBetweenOnDemandStoragesWhenTheOwnerLoadsFirst() {
		RecordingStorage kills = onDemand("kills", "kills::"), all = onDemand("default");
		all.saved.put("kills::steve", value("3"));

		assertTrue(loadStorages(kills, all));
		assertNull(globals.getVariable("kills::steve"));
		assertEquals("the owner is asked whether it has its own copy", 1, kills.requests.size());
		assertEquals(Map.of("kills::steve", "3"), stored(kills));
		assertEquals(Map.of(), stored(all));
	}

	@Test
	public void anOnDemandOwnersCopyWinsWhenItLoadsFirst() {
		RecordingStorage kills = onDemand("kills", "kills::"), all = onDemand("default");
		kills.saved.put("kills::steve", value("owner"));
		all.saved.put("kills::steve", value("stale"));

		assertTrue(loadStorages(kills, all));
		assertNull(globals.getVariable("kills::steve"));
		assertEquals("the losing copy's value is never read", List.of(), all.requests);
		assertEquals(Map.of("kills::steve", "owner"), stored(kills));
		assertEquals(Map.of(), stored(all));
	}

	@Test
	public void anOnDemandOwnersCopyWinsWhenItLoadsLast() {
		RecordingStorage bank = onDemand("bank", "bank::"), kills = onDemand("kills", "kills::");
		bank.saved.put("kills::steve", value("stale"));
		kills.saved.put("kills::steve", value("owner"));

		assertTrue(loadStorages(bank, kills));
		assertNull(globals.getVariable("kills::steve"));
		assertEquals("the owner already reported it while loading", List.of(), kills.requests);
		assertEquals(List.of(), bank.requests);
		assertEquals(Map.of("kills::steve", "owner"), stored(kills));
		assertEquals(Map.of(), stored(bank));
	}

	@Test
	public void anOnDemandOwnersCopyWinsOverAStartupCopy() {
		RecordingStorage kills = onDemand("kills", "kills::"), all = storage("default");
		kills.saved.put("kills::steve", value("owner"));
		all.saved.put("kills::steve", value("stale"));

		assertTrue(loadStorages(kills, all));
		assertNull("the stale copy never reaches memory", globals.getVariable("kills::steve"));
		assertEquals(Map.of("kills::steve", "owner"), stored(kills));
		assertEquals(Map.of(), stored(all));
	}

	@Test
	public void unownedVariablesInAnOnDemandStorageAreLoadedAndLeftThere() {
		RecordingStorage kills = onDemand("kills", "kills::");
		kills.saved.put("deaths::steve", value("1"));
		kills.saved.put("-temp", value("2"));

		assertTrue(loadStorages(kills));
		assertEquals("1", globals.getVariable("deaths::steve"));
		assertEquals("2", globals.getVariable("-temp"));
		assertEquals(Map.of("deaths::steve", "1", "-temp", "2"), stored(kills));
	}

	@Test
	public void theFirstUnownedCopyWins() {
		RecordingStorage kills = onDemand("kills", "kills::"), bank = storage("bank", "bank::");
		kills.saved.put("deaths::steve", value("first"));
		bank.saved.put("deaths::steve", value("second"));

		assertTrue(loadStorages(kills, bank));
		assertEquals("first", globals.getVariable("deaths::steve"));
	}

	@Test
	public void ifTheCopyCantBeReadItStaysWhereItIs() {
		RecordingStorage kills = storage("kills", "kills::"), old = onDemand("old");
		old.saved.put("kills::steve", value("3"));
		old.failRequests = new IOException("unreachable");

		assertTrue(loadStorages(kills, old));
		assertNull(globals.getVariable("kills::steve"));
		assertEquals(Map.of(), stored(kills));
		assertEquals(Map.of("kills::steve", "3"), stored(old));
	}

	@Test
	public void ifTheOnDemandOwnerCantBeAskedNothingIsTouched() {
		RecordingStorage kills = onDemand("kills", "kills::"), all = storage("default");
		kills.saved.put("kills::steve", value("owner"));
		all.saved.put("kills::steve", value("stale"));
		kills.failRequests = new IOException("unreachable");

		assertTrue(loadStorages(kills, all));
		assertNull(globals.getVariable("kills::steve"));
		assertEquals(Map.of("kills::steve", "owner"), stored(kills));
		assertEquals("which copy wins isn't known, so neither is deleted", Map.of("kills::steve", "stale"), stored(all));
	}

	@Test
	public void anUnreadableCopyStaysWhereItIs() {
		RecordingStorage kills = storage("kills", "kills::"), old = onDemand("old");
		old.saved.put("kills::steve", new SerializedVariable.Value("gone", new byte[] {1}));

		assertTrue(loadStorages(kills, old));
		assertNull(globals.getVariable("kills::steve"));
		assertEquals(Map.of(), stored(kills));
		synchronized (old.saved) {
			assertTrue(old.saved.containsKey("kills::steve"));
		}
	}

	@Test
	public void aCopyInAnOnDemandStorageThatFailedToLoadStaysThere() {
		RecordingStorage kills = storage("kills", "kills::"), old = onDemand("old");
		old.saved.put("kills::steve", value("3"));
		old.failLoad = new IOException("broke after reporting its names");

		assertFalse(loadStorages(kills, old));
		assertNull(globals.getVariable("kills::steve"));
		assertEquals("a closed storage isn't read", List.of(), old.requests);
		assertEquals(Map.of(), stored(kills));
	}

	// ---- reported changes ----

	@Test
	public void aReportedUpdateIsAppliedOnTheMainThread() {
		RecordingStorage kills = storage("kills", "kills::"), all = storage("default");
		assertTrue(loadStorages(kills, all));

		kills.reportUpdatedForTest("kills::steve", value("1"));
		kills.reportUpdatedForTest("kills::steve", value("2"));
		assertNull("applied only on the main thread", globals.getVariable("kills::steve"));
		runAllMainThreadTasks();
		assertEquals("2", globals.getVariable("kills::steve")); // in the order reported

		kills.reportUpdatedForTest("kills::steve", null);
		runAllMainThreadTasks();
		assertNull(globals.getVariable("kills::steve"));
	}

	@Test
	public void manyReportsShareOneMainThreadTask() {
		RecordingStorage kills = storage("kills", "kills::"), all = storage("default");
		assertTrue(loadStorages(kills, all));

		for (int i = 0; i < 1000; i++)
			kills.reportUpdatedForTest("kills::" + i, value(String.valueOf(i)));
		assertEquals(1, mainThreadTasks.size());
		runAllMainThreadTasks();
		assertEquals("999", globals.getVariable("kills::999"));
	}

	@Test
	public void reportsPastTheTimeLimitWaitForTheEndOfTheTick() {
		RecordingStorage kills = storage("kills", "kills::"), all = storage("default");
		assertTrue(loadStorages(kills, all));

		List<Integer> ran = new ArrayList<>();
		for (int i = 0; i < 4; i++) {
			int task = i;
			kills.runAfterReportsForTest(() -> {
				ran.add(task);
				sleep(3); // two of these are over the 5 ms limit
			});
		}
		kills.reportUpdatedForTest("kills::steve", value("1"));
		runMainThreadTasks();
		assertTrue("stops once over the limit: " + ran, ran.size() < 4);
		assertTrue("the rest are left for the end of the tick", mainThreadTasks.isEmpty());
		assertNull(globals.getVariable("kills::steve"));

		kills.reportUpdatedForTest("kills::alex", value("2"));
		assertTrue("a report queued meanwhile waits for the end of the tick too", mainThreadTasks.isEmpty());

		ManagerTests.runTickEnd(manager);
		assertEquals(List.of(0, 1, 2, 3), ran); // still in order
		assertEquals("1", globals.getVariable("kills::steve"));
		assertEquals("2", globals.getVariable("kills::alex"));
	}

	@Test
	public void aFailingReportTaskDoesntStopTheRest() {
		RecordingStorage kills = storage("kills", "kills::"), all = storage("default");
		assertTrue(loadStorages(kills, all));

		kills.runAfterReportsForTest(() -> {
			throw new IllegalStateException("broken on purpose");
		});
		kills.reportUpdatedForTest("kills::steve", value("1"));
		try (ExpectedExceptions exceptions = ExpectedExceptions.start()) {
			runAllMainThreadTasks();
			exceptions.assertReported("Applying a variable change reported by a database failed");
		}
		assertEquals("1", globals.getVariable("kills::steve"));

		kills.reportUpdatedForTest("kills::steve", value("2")); // and the queue still runs later reports
		runAllMainThreadTasks();
		assertEquals("2", globals.getVariable("kills::steve"));
	}

	private static void sleep(long millis) {
		try {
			Thread.sleep(millis);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new RuntimeException(e);
		}
	}

	@Test
	public void reportedChangesArentSavedAgain() {
		RecordingStorage kills = storage("kills", "kills::");
		assertTrue(loadStorages(kills));
		kills.reportUpdatedForTest("kills::steve", value("1"));
		kills.reportClearedForTest("kills::*");
		runAllMainThreadTasks();
		assertTrue(savedBy(kills).isEmpty());
	}

	@Test
	public void anUpdateFromAStorageThatDoesntSaveTheVariableIsIgnored() {
		RecordingStorage kills = storage("kills", "kills::"), all = storage("default");
		assertTrue(loadStorages(kills, all));
		manager.set("kills::steve", "local");

		all.reportUpdatedForTest("kills::steve", value("remote"));
		all.reportUpdatedForTest("-temp", value("remote"));
		runAllMainThreadTasks();
		assertEquals("local", globals.getVariable("kills::steve"));
		assertNull(globals.getVariable("-temp"));
	}

	@Test
	public void anUnreadableUpdateIsIgnored() {
		RecordingStorage all = storage("default");
		assertTrue(loadStorages(all));
		manager.set("a", "local");
		all.reportUpdatedForTest("a", new SerializedVariable.Value("removed addon type", new byte[] {1}));
		runAllMainThreadTasks();
		assertEquals("local", globals.getVariable("a"));
	}

	@Test
	public void aReportedClearOfAWholeListClearsIt() {
		RecordingStorage all = storage("default");
		assertTrue(loadStorages(all));
		manager.set("a::1", "1");
		manager.set("a::b::2", "2");
		manager.set("a", "own value");

		all.reportClearedForTest("a::*");
		assertEquals("1", globals.getVariable("a::1"));
		runAllMainThreadTasks();
		assertNull(globals.getVariable("a::1"));
		assertNull(globals.getVariable("a::b::2"));
		assertEquals("own value", globals.getVariable("a"));
	}

	@Test
	public void aReportedClearOnlyRemovesWhatTheStorageSaves() {
		RecordingStorage partB = storage("b", "a::b"), all = storage("default");
		assertTrue(loadStorages(partB, all));
		manager.set("a::b1", "1");
		manager.set("a::b::x", "2");
		manager.set("a::b", "3");
		manager.set("a::c", "4");
		manager.set("a::c::b", "5"); // starts with a::c, so it's not partB's

		partB.reportClearedForTest("a::*");
		runAllMainThreadTasks();
		assertNull(globals.getVariable("a::b1"));
		assertNull(globals.getVariable("a::b::x"));
		assertNull(globals.getVariable("a::b"));
		assertEquals("4", globals.getVariable("a::c"));
		assertEquals("5", globals.getVariable("a::c::b"));
	}

	@Test
	public void aClearFromAStorageThatDoesntSaveTheListIsIgnored() {
		RecordingStorage kills = storage("kills", "kills::"), all = storage("default");
		assertTrue(loadStorages(kills, all));
		manager.set("kills::steve", "1");
		all.reportClearedForTest("kills::*");
		runAllMainThreadTasks();
		assertEquals("1", globals.getVariable("kills::steve"));
	}

	@Test
	public void reportsAfterStoppingAreIgnored() {
		RecordingStorage all = storage("default");
		assertTrue(loadStorages(all));
		all.stopSaving();
		all.reportUpdatedForTest("a", value("1"));
		runAllMainThreadTasks();
		assertNull(globals.getVariable("a"));
	}

	@Test
	public void aFailedStorageReceivesNothing() {
		RecordingStorage kills = storage("kills", "kills::");
		kills.failLoad = new IOException("unreachable");
		assertFalse(loadStorages(kills));
		kills.reportUpdatedForTest("kills::steve", value("1")); // ignored rather than thrown
		assertTrue(mainThreadTasks.isEmpty());
	}

}
