package org.skriptlang.skript.variables.storage;

import org.junit.Test;
import org.skriptlang.skript.variables.storage.LoadedVariables.Next;
import org.skriptlang.skript.variables.storage.LoadedVariables.State;
import org.skriptlang.skript.variables.storage.LoadedVariables.Ticket;

import static org.junit.Assert.*;

/**
 * Tests {@link LoadedVariables}: the ticket state machine, counting, nesting, and which names are loaded.
 */
public class LoadedVariablesTest {

	private final LoadedVariables loaded = new LoadedVariables();

	private Ticket list(String prefix) {
		Ticket ticket = loaded.getListTicket(prefix);
		assertNotNull("no ticket for " + prefix, ticket);
		return ticket;
	}

	private Ticket name(String name) {
		Ticket ticket = loaded.getNameTicket(name);
		assertNotNull("no ticket for " + name, ticket);
		return ticket;
	}

	/**
	 * Holds a list and finishes its load, as the manager would.
	 */
	private Ticket loadList(String prefix) {
		assertEquals(Next.LOAD, loaded.holdList(prefix));
		Ticket ticket = list(prefix);
		assertEquals(Next.NOTHING, loaded.markLoaded(ticket));
		return ticket;
	}

	// ---- holding ----

	@Test
	public void aNewTicketStartsALoad() {
		assertEquals(Next.LOAD, loaded.holdList("a::"));
		Ticket ticket = list("a::");
		assertEquals(State.LOADING, ticket.state);
		assertEquals(1, ticket.count);
		assertTrue(ticket.list);
		assertEquals(LoadedVariables.Mode.SHARED, ticket.mode);

		assertEquals(Next.LOAD, loaded.holdName("money"));
		assertFalse(name("money").list);
	}

	@Test
	public void holdingALoadingTicketWaitsForIt() {
		loaded.holdList("a::");
		assertEquals(Next.WAIT, loaded.holdList("a::"));
		assertEquals(2, list("a::").count);
	}

	@Test
	public void holdingALoadedTicketIsCountedAndNeedsNothing() {
		Ticket ticket = loadList("a::");
		assertEquals(Next.NOTHING, loaded.holdList("a::"));
		assertEquals(2, ticket.count);
	}

	@Test
	public void holdingAnUnloadingTicketWaitsAndReloadsIt() {
		Ticket ticket = loadList("a::");
		assertEquals(Next.UNLOAD, loaded.release(ticket));
		assertEquals(Next.WAIT, loaded.holdList("a::"));
		assertEquals(Next.LOAD, loaded.markUnloaded(ticket));
		assertEquals(State.LOADING, ticket.state);
		assertEquals(1, ticket.count);
	}

	@Test
	public void aPrefixMustEndWithTheSeparator() {
		assertThrows(IllegalArgumentException.class, () -> loaded.holdList("a"));
		assertThrows(IllegalArgumentException.class, () -> loaded.holdList("a:"));
		assertThrows(IllegalArgumentException.class, () -> loaded.getListTicket("a"));
	}

	@Test
	public void aListAndANameWithTheSameTextAreSeparateTickets() {
		loaded.holdList("a::");
		assertNull(loaded.getNameTicket("a::"));
		assertEquals(Next.LOAD, loaded.holdName("a"));
		assertNull(loaded.getListTicket("a::b::"));
	}

	// ---- releasing ----

	@Test
	public void holdsAreCountedBeforeUnloading() {
		Ticket ticket = loadList("a::");
		loaded.holdList("a::");
		assertEquals(Next.NOTHING, loaded.release(ticket));
		assertEquals(State.LOADED, ticket.state);
		assertEquals(Next.UNLOAD, loaded.release(ticket));
		assertEquals(State.UNLOADING, ticket.state);
	}

	@Test
	public void releasingWhatIsntHeldDoesNothing() {
		assertEquals(Next.NOTHING, loaded.release(null));
		assertEquals(Next.NOTHING, loaded.forceRelease(null));
		Ticket ticket = loadList("a::");
		loaded.release(ticket);
		assertEquals("a second release of an unloading ticket", Next.NOTHING, loaded.release(ticket));
		assertEquals(0, ticket.count);
	}

	@Test
	public void releasingDuringALoadLetsItFinishThenUnloads() {
		loaded.holdList("a::");
		Ticket ticket = list("a::");
		assertEquals(Next.NOTHING, loaded.release(ticket));
		assertEquals(State.LOADING, ticket.state);
		assertEquals(Next.UNLOAD, loaded.markLoaded(ticket));
		assertEquals(State.UNLOADING, ticket.state);
	}

	@Test
	public void releasingDuringAnUnloadDoesntReload() {
		Ticket ticket = loadList("a::");
		loaded.release(ticket);
		loaded.holdList("a::");
		assertEquals(Next.NOTHING, loaded.release(ticket));
		assertEquals(Next.NOTHING, loaded.markUnloaded(ticket));
		assertNull("the ticket is gone", loaded.getListTicket("a::"));
	}

	@Test
	public void forceReleaseDropsEveryHold() {
		Ticket ticket = loadList("a::");
		loaded.holdList("a::");
		loaded.holdList("a::");
		assertEquals(Next.UNLOAD, loaded.forceRelease(ticket));
		assertEquals(0, ticket.count);
		assertEquals(State.UNLOADING, ticket.state);
	}

	@Test
	public void forceReleaseDuringALoadUnloadsOnceItFinishes() {
		loaded.holdList("a::");
		loaded.holdList("a::");
		Ticket ticket = list("a::");
		assertEquals(Next.NOTHING, loaded.forceRelease(ticket));
		assertEquals(Next.UNLOAD, loaded.markLoaded(ticket));
	}

	@Test
	public void forceReleaseDuringAnUnloadCancelsTheReload() {
		Ticket ticket = loadList("a::");
		loaded.release(ticket);
		loaded.holdList("a::");
		assertEquals(Next.NOTHING, loaded.forceRelease(ticket));
		assertEquals(Next.NOTHING, loaded.markUnloaded(ticket));
		assertNull(loaded.getListTicket("a::"));
	}

	// ---- finishing loads and unloads ----

	@Test
	public void aFailedLoadRemovesTheTicket() {
		loaded.holdList("a::");
		loaded.holdList("a::");
		loaded.markLoadFailed(list("a::"));
		assertNull(loaded.getListTicket("a::"));
		assertEquals("a later hold starts over", Next.LOAD, loaded.holdList("a::"));
		assertEquals(1, list("a::").count);
	}

	@Test
	public void anUnloadWithNoHoldsRemovesTheTicket() {
		Ticket ticket = loadList("a::");
		loaded.release(ticket);
		assertEquals(Next.NOTHING, loaded.markUnloaded(ticket));
		assertNull(loaded.getListTicket("a::"));
		assertFalse(loaded.isLoaded("a::1"));
	}

	@Test
	public void finishingInTheWrongStateThrows() {
		Ticket ticket = loadList("a::");
		assertThrows(IllegalStateException.class, () -> loaded.markLoaded(ticket));
		assertThrows(IllegalStateException.class, () -> loaded.markLoadFailed(ticket));
		assertThrows(IllegalStateException.class, () -> loaded.markUnloaded(ticket));

		loaded.holdName("b");
		Ticket loading = name("b");
		assertThrows(IllegalStateException.class, () -> loaded.markUnloaded(loading));

		loaded.release(ticket);
		assertThrows(IllegalStateException.class, () -> loaded.markLoaded(ticket));
		assertThrows(IllegalStateException.class, () -> loaded.markLoadFailed(ticket));
	}

	// ---- nesting ----

	@Test
	public void aTicketInsideALoadedOneIsLoadedAtOnce() {
		loadList("player::abc::");
		assertEquals(Next.NOTHING, loaded.holdList("player::abc::stats::"));
		assertEquals(State.LOADED, list("player::abc::stats::").state);
		assertEquals(Next.NOTHING, loaded.holdName("player::abc::coins"));
		assertEquals(State.LOADED, name("player::abc::coins").state);
		assertEquals(1, name("player::abc::coins").count);
	}

	@Test
	public void aTicketInsideALoadingOneGetsItsOwnLoad() {
		loaded.holdList("player::abc::");
		assertEquals(Next.LOAD, loaded.holdList("player::abc::stats::"));
		assertEquals(Next.LOAD, loaded.holdName("player::abc::coins"));
	}

	@Test
	public void aTicketAroundALoadedOneStillLoads() {
		loadList("player::abc::stats::");
		assertEquals("the outer list has names the inner doesn't", Next.LOAD, loaded.holdList("player::abc::"));
	}

	@Test
	public void unloadingTheOuterTicketKeepsWhatTheInnerCovers() {
		Ticket outer = loadList("player::abc::");
		loaded.holdList("player::abc::stats::");
		assertEquals(Next.UNLOAD, loaded.release(outer));

		assertTrue(loaded.isLoaded("player::abc::stats::kills", outer));
		assertFalse(loaded.isLoaded("player::abc::coins", outer));
		assertTrue("the inner ticket still loads its names", loaded.isLoaded("player::abc::stats::kills"));
		assertFalse("the outer one is unloading", loaded.isLoaded("player::abc::coins"));
	}

	// ---- which names are loaded ----

	@Test
	public void nothingIsLoadedInAnEmptyRegistry() {
		assertFalse(loaded.isLoaded("a"));
		assertFalse(loaded.isLoaded("a::b"));
		assertFalse(loaded.isLoaded(""));
	}

	@Test
	public void aLoadedListCoversEveryDepth() {
		loadList("a::");
		assertTrue(loaded.isLoaded("a::1"));
		assertTrue(loaded.isLoaded("a::b::2"));
		assertTrue(loaded.isLoaded("a::b::c::3"));
	}

	@Test
	public void aLoadedListAtAnyLevelCoversTheName() {
		loadList("player::abc::");
		assertTrue(loaded.isLoaded("player::abc::stats::kills"));
		loadList("x::y::z::");
		assertTrue(loaded.isLoaded("x::y::z::w"));
		assertFalse(loaded.isLoaded("x::y::w"));
	}

	@Test
	public void aLoadedListDoesntCoverItsParentOrSiblings() {
		loadList("a::");
		assertFalse("the list's own parent variable is its own name", loaded.isLoaded("a"));
		assertFalse(loaded.isLoaded("ab::x"));
		assertFalse(loaded.isLoaded("ab"));
		assertFalse(loaded.isLoaded("b::a::x"));
	}

	@Test
	public void aLoadedNameOnlyCoversItself() {
		loaded.holdName("money");
		loaded.markLoaded(name("money"));
		assertTrue(loaded.isLoaded("money"));
		assertFalse(loaded.isLoaded("money::1"));
		assertFalse(loaded.isLoaded("mone"));
	}

	@Test
	public void loadingAndUnloadingTicketsDontCount() {
		loaded.holdList("a::");
		assertFalse("still loading", loaded.isLoaded("a::1"));
		Ticket ticket = list("a::");
		loaded.markLoaded(ticket);
		assertTrue(loaded.isLoaded("a::1"));
		loaded.release(ticket);
		assertFalse("unloading", loaded.isLoaded("a::1"));
	}

	@Test
	public void manyListsAreEachChecked() {
		loadList("a::");
		loadList("b::");
		loadList("c::d::");
		assertTrue(loaded.isLoaded("a::1"));
		assertTrue(loaded.isLoaded("b::1"));
		assertTrue(loaded.isLoaded("c::d::1"));
		assertFalse(loaded.isLoaded("c::1"));
	}

	@Test
	public void isLoadedSkipsOnlyTheGivenTicket() {
		Ticket a = loadList("a::");
		assertFalse(loaded.isLoaded("a::1", a));
		assertEquals("inside a loaded list, so loaded at once", Next.NOTHING, loaded.holdList("a::b::"));
		Ticket ab = list("a::b::");
		assertTrue(loaded.isLoaded("a::b::1", a));
		assertTrue(loaded.isLoaded("a::b::1", ab));
		assertFalse(loaded.isLoaded("a::c::1", a));
	}

}
