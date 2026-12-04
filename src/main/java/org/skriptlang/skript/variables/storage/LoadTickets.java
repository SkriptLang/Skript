package org.skriptlang.skript.variables.storage;

import ch.njol.skript.lang.Variable;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Tracks loading tickets for on demand variables.
 * As scripts request variables to be loaded, they are tracked here via the Ticket object, which holds the current state
 * of the variables and how many places are currently requesting their loading (think reference counting in GC).
 * <p>
 * At 0 requests, they begin the unloading process, and at 1+, they begin (or continue) the loading process.
 * Requests made while a var in unloading will stop it from unloading.
 * <p>
 * This behavior is driven by a state machine:
 * A ticket usually goes from UNLOADED -> LOADING -> LOADED -> UNLOADING -> no ticket.
 * Each transition is covered by the {@link Next} enum, which tells the manager what to do next with this ticket.
 * In cases where a load is requested before unloading runs, we can save effort and move a UNLOADING ticket back to LOADED.
 * And if a ticket is requested that's already covered by an existing ticket in memory, we can move it directly from UNLOADED to LOADED.
 */
final class LoadTickets {

	/**
	 * What state a specific variable's ticket is in.
	 */
	enum State {
		LOADING,
		LOADED,
		UNLOADING,
		UNLOADED
	}

	/**
	 * future proofing for redis claims
	 */
	enum Mode {
		SHARED
	}

	/**
	 * What the caller has to do after a change.
	 */
	enum Next {
		NOTHING, // done: the values are in memory, or nothing changed
		WAIT,    // a load or unload is already running so resume once the ticket is loaded
		LOAD,    // start a load of this ticket now
		UNLOAD   // start unloading this ticket now
	}

	/**
	 * Keeps a list of global variables, or a single one, loaded while its count is above zero.
	 */
	static final class Ticket {
		final String key;    // the list's prefix, ending with "::", or the exact name
		final boolean list;
		State state = State.UNLOADED;
		int count;
		Mode mode = Mode.SHARED;
		CompletableFuture<Void> whenLoaded = CompletableFuture.completedFuture(null);
		Map<VariableStorage, Long> versions = Map.of();

		Ticket(String key, boolean list) {
			this.key = key;
			this.list = list;
		}
	}

	private final Map<String, Ticket> lists = new HashMap<>();
	private final Map<String, Ticket> names = new HashMap<>();
	private int loading; // how many tickets are LOADING, so overlap checks can skip the scan when none are

	/**
	 * Holds a list and every variable under it, making a ticket for the list if it has none.
	 *
	 * @param prefix the list's prefix, ending in the separator, such as {@code a::}
	 * @return what the caller has to do next, as described on {@link #hold(Ticket)}
	 * @throws IllegalArgumentException if the prefix doesn't end in the separator
	 */
	Next holdList(String prefix) {
		// check if prefix is properly formed
		if (!prefix.endsWith(Variable.SEPARATOR))
			throw new IllegalArgumentException("List prefixes must end in a separator, like `a::`.");

		Ticket ticket = lists.computeIfAbsent(prefix, key -> new Ticket(key, true));
		return hold(ticket);
	}

	/**
	 * Holds a single variable, making a ticket for it if it has none.
	 *
	 * @param name the variable's name
	 * @return what the caller has to do next, as described on {@link #hold(Ticket)}
	 */
	Next holdName(String name) {
		Ticket ticket = names.computeIfAbsent(name, key -> new Ticket(key, false));
		return hold(ticket);
	}

	/**
	 * Adds a hold to a ticket. Each hold must be matched by a release, or the ticket is never unloaded.
	 * What happens depends on the ticket's state:
	 * <ul>
	 *     <li>{@code LOADING}: the load already running covers this hold too, so {@link Next#WAIT} for it.</li>
	 *     <li>{@code LOADED}: {@link Next#NOTHING}.</li>
	 *     <li>{@code UNLOADING}: its values are still in memory, so the unload is cancelled and the ticket goes back
	 *     to {@code LOADED}. {@link Next#NOTHING}; the unload job drops itself once it sees the state change.</li>
	 *     <li>{@code UNLOADED}, a new ticket or one whose load failed: if another ticket already has its values in memory
	 *     (see {@link #hasInMemory}), it starts {@code LOADED}, and {@link Next#NOTHING}. Otherwise it becomes
	 *     {@code LOADING} with a new {@link Ticket#whenLoaded} future, and {@link Next#LOAD}: the caller must
	 *     start the load.</li>
	 * </ul>
	 *
	 * @param ticket the ticket to hold
	 * @return what the caller has to do next
	 */
	Next hold(Ticket ticket) {
		ticket.count++;
		return switch (ticket.state) {
			case LOADING -> Next.WAIT;
			case LOADED -> Next.NOTHING;
			case UNLOADING -> {
				ticket.state = State.LOADED;
				yield Next.NOTHING;
			}
			case UNLOADED -> { // new ticket
				// check if we already loaded this with some other ticket (like if this is an element of a loaded list)
				if (hasInMemory(ticket.key, ticket)) {
					ticket.state = State.LOADED;
					yield Next.NOTHING;
				}
				ticket.state = State.LOADING;
				loading++;
				ticket.whenLoaded = new CompletableFuture<>();
				yield Next.LOAD;
			}
		};
	}

	/**
	 * Takes away one hold. When the last hold of a {@code LOADED} ticket is released, it becomes {@code UNLOADING},
	 * and this returns {@link Next#UNLOAD}: the caller must start the unload.
	 * While the ticket is {@code LOADING}, only the count drops, and {@link #markLoaded(Ticket)} starts the unload
	 * if no holds are left once it's loaded.
	 * <p>
	 * A ticket whose load failed is {@code UNLOADED}, and is removed once its last hold is released.
	 * <p>
	 * A null ticket, or one with no holds, is ignored, so a release that has nothing to release does no harm.
	 *
	 * @param ticket the ticket to release, or null if the name has none
	 * @return {@link Next#UNLOAD} if the caller must start an unload, otherwise {@link Next#NOTHING}
	 */
	Next release(Ticket ticket) {
		if (ticket == null || ticket.count == 0)
			return Next.NOTHING;

		return switch (ticket.state) {
			case LOADING, UNLOADING -> {
				ticket.count--;
				yield Next.NOTHING;
			}
			case LOADED -> {
				if (--ticket.count == 0) {
					ticket.state = State.UNLOADING;
					yield Next.UNLOAD;
				}
				yield Next.NOTHING;
			}
			case UNLOADED -> {
				if (--ticket.count == 0)
					removeTicket(ticket);
				yield Next.NOTHING;
			}
		};
	}

	/**
	 * Takes away every hold at once, for when the values must leave memory whatever still holds them.
	 * Otherwise the same as {@link #release(Ticket)}: a {@code LOADED} ticket becomes {@code UNLOADING} and this
	 * returns {@link Next#UNLOAD}, and a {@code LOADING} one is unloaded by {@link #markLoaded(Ticket)} once it loads.
	 * A ticket whose load failed is removed. The holders aren't told; their own releases later find nothing to release.
	 *
	 * @param ticket the ticket to release, or null if the name has none
	 * @return {@link Next#UNLOAD} if the caller must start an unload, otherwise {@link Next#NOTHING}
	 */
	Next forceRelease(Ticket ticket) {
		if (ticket == null || ticket.count == 0)
			return Next.NOTHING;

		ticket.count = 0;
		return switch (ticket.state) {
			case LOADING, UNLOADING -> Next.NOTHING;
			case LOADED -> {
				ticket.state = State.UNLOADING;
				yield Next.UNLOAD;
			}
			case UNLOADED -> {
				removeTicket(ticket);
				yield Next.NOTHING;
			}
		};
	}

	/**
	 * Marks a ticket's load as finished, once its values are in memory. If it's still held, it becomes
	 * {@code LOADED}. If every hold was released while it loaded, it goes straight to {@code UNLOADING}, and this
	 * returns {@link Next#UNLOAD}: the caller must start the unload.
	 * Doesn't complete {@link Ticket#whenLoaded}; that's up to the caller.
	 *
	 * @param ticket the ticket whose load finished
	 * @return {@link Next#UNLOAD} if the caller must start an unload, otherwise {@link Next#NOTHING}
	 * @throws IllegalStateException if the ticket isn't {@code LOADING}
	 */
	Next markLoaded(Ticket ticket) {
		if (ticket == null || ticket.state != State.LOADING)
			throw new IllegalStateException("A ticket must be in the LOADING state to be marked as loaded.");
		loading--;
		if (ticket.count > 0) {
			ticket.state = State.LOADED;
			return Next.NOTHING;
		}
		ticket.state = State.UNLOADING;
		return Next.UNLOAD;
	}

	/**
	 * Marks a ticket's load as failed. It becomes {@code UNLOADED} but keeps its holds, so each holder's release
	 * still takes away its own hold, and the ticket is removed with the last one (or right away if none are left).
	 * A hold on it before then tries the load again, with a new {@link Ticket#whenLoaded}.
	 * Doesn't fail {@link Ticket#whenLoaded}; that's up to the caller.
	 *
	 * @param ticket the ticket whose load failed
	 * @throws IllegalStateException if the ticket isn't {@code LOADING}
	 */
	void markLoadFailed(Ticket ticket) {
		if (ticket == null || ticket.state != State.LOADING)
			throw new IllegalStateException("A ticket must be in the LOADING state to be marked as failed to load.");
		loading--;
		ticket.state = State.UNLOADED;
		if (ticket.count == 0)
			removeTicket(ticket);
	}

	/**
	 * Marks a ticket's unload as finished, once its values are out of memory, and removes the ticket.
	 *
	 * @param ticket the ticket whose unload finished
	 * @return {@link Next#NOTHING}
	 * @throws IllegalStateException if the ticket isn't {@code UNLOADING}, or is held. A hold would have put it
	 * back to {@code LOADED}, so either means the caller didn't check the state first.
	 */
	Next markUnloaded(Ticket ticket) {
		if (ticket == null || ticket.state != State.UNLOADING)
			throw new IllegalStateException("A ticket must be in the UNLOADING state to be marked as unloaded.");
		if (ticket.count > 0)
			throw new IllegalStateException("A held ticket can't be unloaded.");
		ticket.state = State.UNLOADED;
		removeTicket(ticket);
		return Next.NOTHING;
	}

	/**
	 * Stops tracking a ticket, without changing its state. Only removes that exact ticket: if another ticket has
	 * taken its key since, that one stays.
	 *
	 * @param ticket the ticket to remove
	 */
	void removeTicket(Ticket ticket) {
		if (ticket.list) {
			lists.remove(ticket.key, ticket);
		} else {
			names.remove(ticket.key, ticket);
		}
	}

	/**
	 * Checks whether a specific variable name (or prefix) is already covered by a loaded ticket.
	 *
	 * @param name The variable name/prefix to check.
	 * @return Whether a ticket exists that has loaded this name.
	 */
	boolean isLoaded(String name) {
		return isLoaded(name, null);
	}

	/**
	 * Whether a loaded ticket other than the given one covers the name. For applying a load, and unloading.
	 *
	 * @param name   The variable name/prefix to check.
	 * @param except A ticket to skip in the checks.
	 * @return Whether a ticket exists that has loaded this name.
	 */
	boolean isLoaded(String name, Ticket except) {
		// the same loop, skipping the given ticket
		Ticket ticket = names.get(name);
		if (ticket != null && ticket.state == State.LOADED && ticket != except)
			return true;
		if (lists.isEmpty())
			return false;
		// we iterate each level to check if any prefixes loaded this
		for (int i = name.indexOf("::"); i >= 0; i = name.indexOf("::", i + 2)) {
			ticket = lists.get(name.substring(0, i + 2));
			if (ticket != null && ticket.state == State.LOADED && ticket != except)
				return true;
		}
		return false;
	}

	/**
	 * @param name   The variable name to check
	 * @param except A ticket to exclude from checking
	 * @return Whether this variable name is in memory currently (either loaded or unloading)
	 */
	boolean hasInMemory(String name, @Nullable Ticket except) {
		Ticket ticket = names.get(name);
		if (ticket != null && ticket != except && inMemory(ticket))
			return true;
		if (lists.isEmpty())
			return false;
		for (int i = name.indexOf("::"); i >= 0; i = name.indexOf("::", i + 2)) {
			ticket = lists.get(name.substring(0, i + 2));
			if (ticket != null && ticket != except && inMemory(ticket))
				return true;
		}
		return false;
	}

	private static boolean inMemory(Ticket ticket) {
		return ticket.state == State.LOADED || ticket.state == State.UNLOADING;
	}

	/**
	 * @param ticket the ticket to check
	 * @return Whether this ticket is covered by another loading ticket, or this one covers another loading ticket.
	 */
	boolean hasLoadingOverlap(Ticket ticket) {
		if (loading == 0)
			return false;
		// check if this covers/is covered by another list
		for (Ticket other : lists.values()) {
			if (other != ticket && other.state == State.LOADING
				&& (ticket.key.startsWith(other.key) || ticket.list && other.key.startsWith(ticket.key)))
				return true;
		}
		// single ticket, can't overlap with anything but itself now
		if (!ticket.list) {
			return false;
		}
		// if this is a list and it covers some other single ticket
		for (Ticket other : names.values()) {
			if (other.state == State.LOADING && other.key.startsWith(ticket.key))
				return true;
		}
		return false;
	}

	@Nullable Ticket getListTicket(String prefix) {
		if (!prefix.endsWith(Variable.SEPARATOR))
			throw new IllegalArgumentException("List prefixes must end in a separator, like `a::`.");
		return lists.get(prefix);
	}

	@Nullable Ticket getNameTicket(String name) {
		return names.get(name);
	}

}
