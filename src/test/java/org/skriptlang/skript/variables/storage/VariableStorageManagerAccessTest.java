package org.skriptlang.skript.variables.storage;

import ch.njol.skript.variables.SerializedVariable;
import org.junit.Before;
import org.junit.Test;
import org.skriptlang.skript.variables.VariableMap;
import org.skriptlang.skript.variables.storage.LoadedVariables.Ticket;
import org.skriptlang.skript.variables.storage.VariableStorage.Batch;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

/**
 * Tests that {@link VariableStorageManager} rejects every change to data that loads on demand and isn't loaded,
 * deletes included, while everything else goes through.
 */
public class VariableStorageManagerAccessTest {

	private static final String[] NO_KEYS = new String[0];
	private static final Object[] NO_VALUES = new Object[0];

	private VariableMap globals;
	private VariableStorageManager manager;
	private LoadedVariables loaded;

	@Before
	public void setUp() {
		globals = VariableMap.concurrent();
		manager = new VariableStorageManager(globals,
			value -> new SerializedVariable.Value("string", String.valueOf(value).getBytes(StandardCharsets.UTF_8)),
			(type, data) -> null, Runnable::run);
		loaded = manager.getLoadedVariables();
	}

	private static RecordingStorage storage(String... prefixes) {
		return new RecordingStorage().setPrefixesForTest(prefixes.length == 0 ? null : prefixes);
	}

	private static RecordingStorage onDemand(String... prefixes) {
		return storage(prefixes).loadOnDemandForTest();
	}

	private void use(VariableStorage... storages) {
		manager.setStorages(List.of(storages));
	}

	/**
	 * Holds a list as a script would, and finishes its load.
	 */
	private Ticket loadList(String prefix) {
		assertEquals(LoadedVariables.Next.LOAD, loaded.holdList(prefix));
		Ticket ticket = loaded.getListTicket(prefix);
		loaded.markLoaded(ticket);
		return ticket;
	}

	private void loadName(String name) {
		assertEquals(LoadedVariables.Next.LOAD, loaded.holdName(name));
		loaded.markLoaded(loaded.getNameTicket(name));
	}

	/**
	 * What a storage's queue holds: its clears, and its changes with values read back as strings (null if deleted).
	 */
	private record Queued(List<String> clears, Map<String, String> changes) {

		static Queued of(VariableStorage storage) {
			Batch batch = storage.queue().drain();
			Map<String, String> changes = new HashMap<>();
			for (SerializedVariable change : batch.changes())
				changes.put(change.name, change.value == null ? null : new String(change.value.data, StandardCharsets.UTF_8));
			return new Queued(batch.clears(), changes);
		}

	}

	private static void assertNothingQueued(VariableStorage storage) {
		assertTrue(storage.queue().drain().isEmpty());
	}

	// ---- single variables ----

	@Test
	public void aValueForAnUnloadedVariableIsRejected() {
		RecordingStorage storage = onDemand();
		use(storage);
		assertFalse(manager.isAccessible("coins"));
		assertFalse(manager.set("coins", "5"));
		assertNull("not in memory", globals.getVariable("coins"));
		assertNothingQueued(storage);
	}

	@Test
	public void aLoadedVariableCanBeWritten() {
		RecordingStorage storage = onDemand();
		use(storage);
		loadName("coins");
		assertTrue(manager.isAccessible("coins"));
		assertTrue(manager.set("coins", "5"));
		assertEquals("5", globals.getVariable("coins"));
		assertEquals(Map.of("coins", "5"), Queued.of(storage).changes());
		assertFalse("a name ticket only covers itself", manager.set("coins::1", "5"));
	}

	@Test
	public void aLoadedListCoversItsElementsAtEveryDepth() {
		use(onDemand());
		loadList("player::abc::");
		assertTrue(manager.set("player::abc::coins", "1"));
		assertTrue(manager.set("player::abc::stats::kills", "2"));
		assertFalse("another player's list", manager.set("player::def::coins", "1"));
		assertFalse("the list's parent variable", manager.set("player::abc", "1"));
	}

	@Test
	public void onlyALoadedTicketAllowsWrites() {
		use(onDemand());
		loaded.holdList("a::");
		Ticket ticket = loaded.getListTicket("a::");
		assertFalse("still loading", manager.set("a::1", "x"));
		loaded.markLoaded(ticket);
		assertTrue(manager.set("a::1", "x"));
		loaded.release(ticket);
		assertFalse("unloading", manager.set("a::1", "y"));
		assertEquals("x", globals.getVariable("a::1"));
	}

	@Test
	public void deletesOfUnloadedDataAreRejected() {
		RecordingStorage storage = onDemand();
		use(storage);
		assertFalse(manager.set("coins", null));
		assertFalse(manager.set("list::*", null));
		assertNothingQueued(storage);
	}

	@Test
	public void deletesOfLoadedDataGoThrough() {
		RecordingStorage storage = onDemand();
		use(storage);
		loadName("coins");
		loadList("list::");
		globals.setVariable("list::1", "x");
		assertTrue(manager.set("coins", null));
		assertTrue(manager.set("list::*", null));
		assertNull(globals.getVariable("list::1"));
		Queued queued = Queued.of(storage);
		assertEquals(List.of("list::"), queued.clears());
		Map<String, String> deleted = new HashMap<>();
		deleted.put("coins", null);
		assertEquals(deleted, queued.changes());
	}

	@Test
	public void withoutOnDemandStoragesEverythingIsAccessible() {
		use(storage());
		assertFalse(manager.hasOnDemandStorages());
		assertTrue(manager.isAccessible("a"));
		assertTrue(manager.isAccessible("a::"));
	}

	@Test
	public void beforeStoragesAreSetEverythingIsAccessible() {
		assertFalse(manager.hasOnDemandStorages());
		assertTrue(manager.isAccessible("a"));
	}

	@Test
	public void anOnDemandStorageIsNoticed() {
		use(storage("startup::"), onDemand());
		assertTrue(manager.hasOnDemandStorages());
	}

	@Test
	public void namesOfOtherStoragesAreAlwaysWritten() {
		RecordingStorage lazy = onDemand("lazy::");
		RecordingStorage startup = storage();
		use(lazy, startup);
		assertTrue("a startup storage's name", manager.set("money", "1"));
		assertTrue("an ephemeral name", manager.set("-temp", "1"));
		assertFalse(manager.set("lazy::x", "1"));
		assertEquals("1", globals.getVariable("money"));
		assertEquals("1", globals.getVariable("-temp"));
		assertNothingQueued(lazy);
		assertEquals(Map.of("money", "1"), Queued.of(startup).changes());
	}

	@Test
	public void unownedNamesAreAlwaysWritten() {
		use(onDemand("lazy::"));
		assertTrue(manager.isAccessible("other"));
		assertTrue(manager.set("other", "1"));
		assertEquals("1", globals.getVariable("other"));
	}

	@Test
	public void withoutOnDemandStoragesNothingChanges() {
		use(storage());
		assertTrue(manager.set("a", "1"));
		assertTrue(manager.setList("l", new String[]{"1"}, new Object[]{"x"}));
		assertTrue(manager.isAccessible("l::"));
	}

	// ---- lists ----

	@Test
	public void replacingAnUnloadedListChangesNothing() {
		RecordingStorage storage = onDemand();
		use(storage);
		loaded.holdList("l::"); // a load that hasn't finished
		globals.setVariable("l::old", "kept"); // as if the load had put it in memory already
		assertFalse(manager.setList("l", new String[]{"1"}, new Object[]{"x"}));
		assertEquals("not cleared", "kept", globals.getVariable("l::old"));
		assertNull(globals.getVariable("l::1"));
		assertNothingQueued(storage);
	}

	@Test
	public void clearingAnUnloadedListIsRejected() {
		RecordingStorage storage = onDemand();
		use(storage);
		loaded.holdList("l::"); // a load that hasn't finished
		globals.setVariable("l::1", "x"); // as if the load had put it in memory already
		assertFalse(manager.setList("l", NO_KEYS, NO_VALUES));
		assertEquals("not cleared", "x", globals.getVariable("l::1"));
		assertNothingQueued(storage);
	}

	@Test
	public void clearingAListInsideALoadedOneGoesThrough() {
		RecordingStorage storage = onDemand();
		use(storage);
		loadList("l::");
		globals.setVariable("l::inner::1", "x");
		assertTrue(manager.setList("l::inner", NO_KEYS, NO_VALUES));
		assertNull(globals.getVariable("l::inner::1"));
		assertEquals(List.of("l::inner::"), Queued.of(storage).clears());
	}

	@Test
	public void aListCanBeReplacedWhenItOrOneAroundItIsLoaded() {
		RecordingStorage storage = onDemand();
		use(storage);
		loadList("l::");
		assertTrue(manager.setList("l", new String[]{"1"}, new Object[]{"x"}));
		assertTrue("inside the loaded list", manager.setList("l::inner", new String[]{"1"}, new Object[]{"y"}));
		assertEquals("x", globals.getVariable("l::1"));
		assertEquals("y", globals.getVariable("l::inner::1"));
	}

	@Test
	public void aListInsideIsntEnoughToReplaceTheOuterOne() {
		use(onDemand());
		loadList("l::inner::");
		globals.setVariable("l::other", "kept");
		assertFalse("would clear l::other, which isn't loaded", manager.setList("l", new String[]{"1"}, new Object[]{"x"}));
		assertFalse(manager.isAccessible("l::"));
		assertTrue(manager.isAccessible("l::inner::"));
		assertEquals("kept", globals.getVariable("l::other"));
	}

	@Test
	public void aListPartlyInAnOnDemandStorageNeedsLoading() {
		// the list's element l::lazy::* goes to an on-demand storage, the rest loads at startup
		RecordingStorage lazy = onDemand("l::lazy::");
		RecordingStorage startup = storage();
		use(lazy, startup);
		assertTrue("l::x goes to the startup storage", manager.isAccessible("l::x"));
		assertFalse("but replacing the list would clear l::lazy::*", manager.isAccessible("l::"));
		assertFalse(manager.setList("l", new String[]{"1"}, new Object[]{"x"}));
		assertNothingQueued(startup);
		loadList("l::");
		assertTrue(manager.setList("l", new String[]{"1"}, new Object[]{"x"}));
	}

	@Test
	public void aListOutsideOnDemandStoragesIsAlwaysWritable() {
		use(onDemand("lazy::"), storage());
		assertTrue(manager.isAccessible("other::"));
		assertTrue(manager.setList("other", new String[]{"1"}, new Object[]{"x"}));
	}

}
