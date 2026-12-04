package org.skriptlang.skript.variables.storage;

import ch.njol.skript.Skript;
import ch.njol.skript.lang.Variable;
import ch.njol.skript.variables.SerializedVariable;
import org.jetbrains.annotations.Nullable;
import org.skriptlang.skript.variables.VariableList;
import org.skriptlang.skript.variables.VariableMap;
import org.skriptlang.skript.variables.storage.LoadTickets.Next;
import org.skriptlang.skript.variables.storage.LoadTickets.Ticket;
import org.skriptlang.skript.variables.storage.LoadThread.LoadResult;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BiFunction;

/**
 * In charge of the variables loaded on demand, controlling what's loaded and how, managing unloads, putting them into
 * and taking them out of memory, deserialization, etc.
 */
final class OnDemandVariables {

	private final VariableStorageManager manager;
	private final VariableMap globals;
	private final BiFunction<String, byte[], @Nullable Object> deserializer;
	private final VariableRefresher refresher;
	private final LoadTickets loaded = new LoadTickets();

	OnDemandVariables(VariableStorageManager manager, VariableMap globals,
					BiFunction<String, byte[], @Nullable Object> deserializer, VariableRefresher refresher) {
		this.manager = manager;
		this.globals = globals;
		this.deserializer = deserializer;
		this.refresher = refresher;
	}

	/**
	 * @return Currently active ticket tracker
	 */
	LoadTickets tickets() {
		return loaded;
	}

	/**
	 * Place a hold on a list of variable names for on-demand loading.
	 * Main thread only!
	 *
	 * @param roots The variable names to load: `a`, `b::*`.
	 * @return A future that completes when all of the roots have been loaded or fails if any timed out/fail.
	 */
	CompletableFuture<Void> hold(Collection<String> roots) {
		List<CompletableFuture<Void>> waits = new ArrayList<>();
		for (String root : roots) {
			// acquire the source storage[s] for this root
			boolean list = root.endsWith(Variable.LIST_SUFFIX);
			String key = list ? root.substring(0, root.length() - 1) : root;
			List<VariableStorage> sources = onDemandSources(key, list);
			if (sources.isEmpty())
				continue;
			// place a hold on this variable and get an action to do
			Next next = list ? loaded.holdList(key) : loaded.holdName(key);
			Ticket ticket = ticket(key, list);
			assert ticket != null;
			CompletableFuture<Void> whenLoaded = ticket.whenLoaded;
			// start the load if needed
			if (next == Next.LOAD) {
				Attempt attempt = startLoad(ticket, sources, false);
				if (attempt != null)
					finishLater(ticket, attempt);
			}
			// add to list of futures, unless it's already fully loaded.
			if (next != Next.NOTHING)
				waits.add(whenLoaded);
		}
		runCompletions();
		return CompletableFuture.allOf(waits.toArray(new CompletableFuture[0]));
	}

	/**
	 * Release holds on a set of variable names
	 * Main thread only!
	 *
	 * @param roots The variable names to release
	 */
	void release(Collection<String> roots) {
		release(roots, false);
	}

	/**
	 * Forcibly load a set of variables. This blocks until all variables are loaded or the timeout is reached.
	 * If timeout is reached, the loads will continue in the background.
	 *
	 * @param roots        the variable names to load
	 * @param timeoutNanos how long to block at maximum
	 * @return true if every variable name loaded successfully.
	 */
	boolean forceLoad(Collection<String> roots, long timeoutNanos) {
		long deadline = System.nanoTime() + timeoutNanos;
		boolean allLoaded = true;
		List<Ticket> forced = new ArrayList<>();
		List<Attempt> forcedAttempts = new ArrayList<>();
		for (String root : roots) {
			// get source storages
			boolean list = root.endsWith(Variable.LIST_SUFFIX);
			String key = list ? root.substring(0, root.length() - 1) : root;
			List<VariableStorage> sources = onDemandSources(key, list);
			if (sources.isEmpty())
				continue;
			// place hold
			Next next = list ? loaded.holdList(key) : loaded.holdName(key);
			if (next == Next.NOTHING)
				continue;
			// get ticket
			Ticket ticket = ticket(key, list);
			assert ticket != null;
			// if we are already loading this async, cancel that one
			if (next == Next.WAIT) {
				Attempt running = attempts.get(ticket);
				// its read is back already, so finish it here instead of reading again
				if (running != null && running.all().isDone() && !running.all().isCompletedExceptionally()) {
					finishLoad(ticket, running, null);
					if (ticket.state != LoadTickets.State.LOADED)
						allLoaded = false;
					continue;
				}
				if (running != null)
					running.cancel();
			}
			// start a force load for this one
			Attempt attempt = startLoad(ticket, sources, true);
			if (attempt == null) {
				allLoaded = false;
				continue;
			}
			forced.add(ticket);
			forcedAttempts.add(attempt);
		}
		if (forced.isEmpty()) {
			resumeLater();
			return allLoaded;
		}

		// combined future
		CompletableFuture<Void> all = CompletableFuture.allOf(forcedAttempts.stream()
			.map(Attempt::all).toArray(CompletableFuture[]::new));
		try {
			// block until they finish or timeout
			all.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
		} catch (TimeoutException | ExecutionException ignored) {
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}

		//for any that finished, process the ones that are done and set the others up to finish async
		for (int i = 0; i < forced.size(); i++) {
			Ticket ticket = forced.get(i);
			Attempt attempt = forcedAttempts.get(i);
			if (attempt.all().isDone()) {
				finishLoad(ticket, attempt, attempt.error());
			} else {
				finishLater(ticket, attempt);
			}
			if (ticket.state != LoadTickets.State.LOADED)
				allLoaded = false;
		}
		resumeLater();
		return allLoaded;
	}

	/**
	 * Forcibly releases all holds on a set of variable names
	 * Main thread only!
	 *
	 * @param roots The variable names to release
	 */
	void forceRelease(Collection<String> roots) {
		release(roots, true);
	}

	private void release(Collection<String> roots, boolean force) {
		for (String root : roots) {
			// get ticket
			boolean list = root.endsWith(Variable.LIST_SUFFIX);
			Ticket ticket = ticket(list ? root.substring(0, root.length() - 1) : root, list);
			if (ticket == null)
				continue;
			// call release/force release and start unloading if needed.
			if ((force ? loaded.forceRelease(ticket) : loaded.release(ticket)) == Next.UNLOAD)
				startUnload(ticket);
		}
	}

	private @Nullable Ticket ticket(String key, boolean list) {
		return list ? loaded.getListTicket(key) : loaded.getNameTicket(key);
	}

	/**
	 * Determine which storages would need to be queried to load this variable
	 *
	 * @param key  The variable name/list prefix
	 * @param list Whether it's a list
	 * @return Which on-demand storages are responsible for this (usually just one)
	 */
	private List<VariableStorage> onDemandSources(String key, boolean list) {
		if (!manager.hasOnDemandStorages())
			return List.of();
		//  ez pz non-list, can only be a single storage
		if (!list) {
			VariableStorage storage = manager.route(key);
			return storage != null && storage.loadsOnDemand() ? List.of(storage) : List.of();
		}
		// if list, we check every possible involved in for on-demand
		List<VariableStorage> sources = new ArrayList<>();
		for (VariableStorage storage : manager.involvedIn(key)) {
			if (storage.loadsOnDemand())
				sources.add(storage);
		}
		return sources;
	}

	/**
	 * Starts loading a ticket from the relevant storages
	 *
	 * @param ticket  The ticket to load
	 * @param sources The storages it will load from
	 * @param force whether to insert it at the start or not
	 * @return the load attempt for this load
	 */
	private @Nullable Attempt startLoad(Ticket ticket, List<VariableStorage> sources, boolean force) {
		List<VariableStorage> reading = new ArrayList<>();
		for (VariableStorage storage : sources) {
			// safety check
			if (storage.hasUnsavedMigration()) {
				failLoad(ticket, new IllegalStateException("The database '" + storage.getName()
					+ "' is still saving variables moved to it at startup"));
				return null;
			}
			// mark as ready to read
			if (!storage.disabled)
				reading.add(storage);
		}
		// form a request
		LoadRequest request = ticket.list
			? LoadRequest.of(List.of(ticket.key), List.of())
			: LoadRequest.names(List.of(ticket.key));
		List<CompletableFuture<LoadResult>> reads = new ArrayList<>(reading.size());
		// for each storage, queue the reads and get the load futures back
		for (VariableStorage storage : reading)
			reads.add(storage.submit(request, force));
		Attempt attempt = new Attempt(reading, reads, CompletableFuture.allOf(reads.toArray(new CompletableFuture[0])));
		attempts.put(ticket, attempt);
		return attempt;
	}

	// helper to attach a main-thread call to finishLoad when they're done
	private void finishLater(Ticket ticket, Attempt attempt) {
		// when they're all done loading, queue on main thread for deserialization and insertion to memory (see finishLoad)
		attempt.all().whenComplete((ignored, error) -> manager.queueReport(() -> {
			finishLoad(ticket, attempt, error);
			runCompletions();
		}));
	}

	/**
	 * Complete loading by deserializing and writing to memory, or unloading if no one wants it anymore.
	 *
	 * @param ticket  The ticket finishing loading
	 * @param attempt The load attempt that finished; ignored if it isn't the ticket's current one
	 * @param error   any error thrown during loading
	 */
	private void finishLoad(Ticket ticket, Attempt attempt, @Nullable Throwable error) {
		// sanity checks
		if (ticket.state != LoadTickets.State.LOADING || attempts.get(ticket) != attempt)
			return;
		attempts.remove(ticket);
		List<VariableStorage> reading = attempt.reading();
		List<CompletableFuture<LoadResult>> reads = attempt.reads();
		if (manager.isClosed()) {
			failLoad(ticket, new IllegalStateException("Variables are being saved for shutdown"));
			return;
		}
		// something went wrong!
		if (error != null) {
			failLoad(ticket, error instanceof CompletionException && error.getCause() != null ? error.getCause() : error);
			return;
		}
		// for each storage
		Map<VariableStorage, Long> versions = new HashMap<>();
		for (int i = 0; i < reading.size(); i++) {
			VariableStorage storage = reading.get(i);
			// get the results
			LoadResult result = reads.get(i).join();
			// save version for monitor changes safety (since those go through main conn not load conn, could race)
			versions.put(storage, result.version());
			int unreadable = 0;
			for (SerializedVariable variable : result.values()) {
				// for each value read, we double-check routing and that it isn't already in memory somehow
				SerializedVariable.Value serialized = variable.value;
				if (serialized == null || manager.route(variable.name) != storage || loaded.hasInMemory(variable.name, ticket))
					continue;
				// deserialize and save to memory if valid
				Object value = deserializer.apply(serialized.type, serialized.data);
				if (value == null) {
					unreadable++;
					continue;
				}
				globals.setVariable(variable.name, value);
				refresher.recordSaved(variable.name, serialized);
			}
			if (unreadable > 0) {
				Skript.warning(unreadable + " variables in the database '" + storage.getName() + "' couldn't be read,"
					+ " probably because their type no longer exists. They are left in the database as they are.");
			}
		}
		ticket.versions = Map.copyOf(versions);
		// make sure we are still in fact wanted and mark loading complete
		CompletableFuture<Void> whenLoaded = ticket.whenLoaded;
		if (loaded.markLoaded(ticket) == Next.UNLOAD)
			startUnload(ticket);
		completions.add(new Completion(whenLoaded, null));
	}

	private void failLoad(Ticket ticket, Throwable error) {
		CompletableFuture<Void> whenLoaded = ticket.whenLoaded;
		loaded.markLoadFailed(ticket);
		completions.add(new Completion(whenLoaded, error));
	}

	/**
	 * Loads that finished or failed but haven't told their waiting scripts yet.
	 * Completing a load resumes the scripts waiting on it, so it's done once the loads are settled, never midway.
	 * Main thread only!
	 */
	private final List<Completion> completions = new ArrayList<>();

	/**
	 * A finished load that still has to complete its future.
	 *
	 * @param whenLoaded The ticket's future to complete
	 * @param error      What the load failed with, or null if it succeeded
	 */
	private record Completion(CompletableFuture<Void> whenLoaded, @Nullable Throwable error) {

		/**
		 * Completes the future, resuming every script waiting on it.
		 */
		void run() {
			if (error == null) {
				whenLoaded.complete(null);
			} else {
				whenLoaded.completeExceptionally(error);
			}
		}

	}

	/**
	 * Completes every pending load, resuming the scripts waiting on them right here.
	 * Keeps going until none are left, since resumed scripts can load (and finish loading) more.
	 * Main thread only!
	 */
	private void runCompletions() {
		while (!completions.isEmpty()) {
			// copied, since the scripts it resumes may load and finish more
			List<Completion> run = List.copyOf(completions);
			completions.clear();
			for (Completion completion : run)
				completion.run();
		}
	}

	/**
	 * For force loads: completes the pending loads without making the forcing script run other scripts mid-effect.
	 * Loads nothing waits on are completed now, since nothing resumes. The rest are queued with the reports,
	 * so their scripts resume at the end of this tick or the start of the next.
	 * Main thread only!
	 */
	private void resumeLater() {
		List<Completion> waitedOn = new ArrayList<>();
		for (Completion completion : completions) {
			if (completion.whenLoaded().getNumberOfDependents() == 0) {
				completion.run(); // nothing waits on it, so nothing resumes
			} else {
				waitedOn.add(completion);
			}
		}
		completions.clear();
		if (!waitedOn.isEmpty())
			manager.queueReport(() -> waitedOn.forEach(Completion::run));
	}

	// --------------------- UNLOADS -------------------------

	private static final long UNLOAD_BUDGET_NANOS = TimeUnit.MILLISECONDS.toNanos(5);
	private static final int UNLOAD_CHECK_EVERY = 32;
	private static final long LOAD_WAIT_NANOS = TimeUnit.MILLISECONDS.toNanos(2);

	private final Map<Ticket, Unload> unloads = new LinkedHashMap<>();
	/**
	 * The current load attempt of each loading ticket. {@link #finishLoad} ignores any attempt that isn't in here,
	 * so a cancelled async attempt can't finish (or fail) a ticket that a force load took over.
	 */
	private final Map<Ticket, Attempt> attempts = new HashMap<>();

	/**
	 * A single attempt at loading a ticket, used to tell separate force and async loads of the same ticket apart.
	 *
	 * @param reading The storages being read, in the same order as {@code reads}
	 * @param reads   The read of each storage
	 * @param all     Completes once every read is done, failed or cancelled
	 */
	private record Attempt(List<VariableStorage> reading, List<CompletableFuture<LoadResult>> reads,
	                       CompletableFuture<Void> all) {

		void cancel() {
			for (CompletableFuture<LoadResult> read : reads)
				read.cancel(false);
		}

		@Nullable Throwable error() {
			return all.handle((ignored, error) -> error).join();
		}

	}

	// helper class to assist in managing what to unload
	private static final class Unload {
		// the variable names to unload
		final Iterator<String> checking;
		// a map storing the drain numbers for each storage that we should wait for to ensure all the values are saved.
		@Nullable Map<VariableStorage, Long> waitFor;

		Unload(Iterator<String> checking) {
			this.checking = checking;
		}

	}

	// Queues an unload job
	private void startUnload(Ticket ticket) {
		unloads.put(ticket, new Unload(unloadable(ticket).iterator()));
	}

	// Return all single variable names to unload that are covered by this ticket
	private List<String> unloadable(Ticket ticket) {
		List<String> names = inMemoryUnder(ticket);
		names.removeIf(name -> mustStay(name, ticket));
		return names;
	}

	/**
	 * @param ticket The ticket to check
	 * @return Every variable name in memory that the ticket covers, whether or not it can be unloaded
	 */
	private List<String> inMemoryUnder(Ticket ticket) {
		List<String> names = new ArrayList<>();
		if (ticket.list) {
			// get all variables to unload under this ticket's list
			collectUnder(ticket.key, globals.getVariable(ticket.key + "*"), names);
		} else if (globals.getVariable(ticket.key) != null) {
			// just a single name
			names.add(ticket.key);
		}
		return names;
	}

	/**
	 * Makes sure we should actually be unloading this and that it's not held by some other ticket.
	 *
	 * @param name   The variable name to check
	 * @param ticket The ticket being unloaded
	 * @return Whether the variable has to stay in memory: it isn't saved, doesn't load on demand, or another ticket has it
	 */
	private boolean mustStay(String name, Ticket ticket) {
		VariableStorage storage = manager.route(name);
		return storage == null || !storage.loadsOnDemand() || loaded.hasInMemory(name, ticket);
	}

	/**
	 * Takes an unloaded ticket's variables out of memory, once they're saved. Only the ones that don't have to stay.
	 * If none have to stay, a list is cleared in one go instead of one variable at a time.
	 *
	 * @param ticket The ticket that finished unloading
	 */
	private void removeFromMemory(Ticket ticket) {
		List<String> names = inMemoryUnder(ticket);
		int found = names.size();
		names.removeIf(name -> mustStay(name, ticket));
		// nothing in the list has to stay, so it can go in one step instead of one variable at a time
		if (ticket.list && found > 0 && names.size() == found) {
			globals.setVariable(ticket.key + "*", null);
			return;
		}
		for (String name : names)
			globals.setVariable(name, null);
	}

	// helper to get all the names of the recursive children of a list from memory
	private static void collectUnder(String prefix, @Nullable Object list, List<String> names) {
		if (!(list instanceof VariableList variables))
			return;
		for (Map.Entry<String, Object> child : variables.children().entrySet()) {
			String name = prefix + child.getKey();
			if (child.getValue() instanceof VariableList nested) {
				if (nested.ownValue() != null)
					names.add(name);
				collectUnder(name + Variable.SEPARATOR, nested, names);
			} else {
				names.add(name);
			}
		}
	}

	/**
	 * Do a tick of the manager, processing pending unloads
	 * @param now Current nano time
	 * @param deadline When this must stop in nano time
	 */
	void tick(long now, long deadline) {
		if (!attempts.isEmpty()) {
			finishArrivedLoads(now, deadline);
			now = System.nanoTime();
		}
		if (!unloads.isEmpty())
			unloadTick(deadline - (now + UNLOAD_BUDGET_NANOS) < 0 ? deadline : now + UNLOAD_BUDGET_NANOS);
	}

	/**
	 * Finishes the loads whose reads are back, so the scripts waiting on them carry on this tick instead of the next.
	 * If the tick has time to spare, waits up to {@link #LOAD_WAIT_NANOS} for reads still running.
	 * Goes again while that window lasts, since the scripts it resumes may start loads of their own.
	 * Main thread only!
	 *
	 * @param now      Current nano time
	 * @param deadline When this tick's work must stop in nano time
	 */
	private void finishArrivedLoads(long now, long deadline) {
		// only wait out reads still running when the tick has time to spare: a server that's behind gets the
		// minimum budget, and shouldn't spend it waiting
		long waitUntil = deadline - now <= TickBudget.MIN_NANOS ? now
			: deadline - (now + LOAD_WAIT_NANOS) < 0 ? deadline : now + LOAD_WAIT_NANOS;
		while (true) {
			awaitRunningAttempts(waitUntil);
			boolean finishedAny = false;
			// copied, since finishing resumes scripts, which may start or finish other loads
			for (Map.Entry<Ticket, Attempt> entry : List.copyOf(attempts.entrySet())) {
				Attempt attempt = entry.getValue();
				if (attempt.all().isDone()) {
					finishLoad(entry.getKey(), attempt, attempt.error());
					finishedAny = true;
				}
			}
			runCompletions();
			// the scripts it resumed may have started loads of their own: go again while the window lasts
			if (!finishedAny || System.nanoTime() - waitUntil >= 0)
				return;
		}
	}

	/**
	 * Blocks until every running load attempt is done, or the time is up. Doesn't finish anything itself.
	 *
	 * @param waitUntil When to stop waiting in nano time
	 */
	private void awaitRunningAttempts(long waitUntil) {
		long timeout = waitUntil - System.nanoTime();
		if (timeout <= 0)
			return;
		List<CompletableFuture<Void>> running = new ArrayList<>();
		for (Attempt attempt : attempts.values()) {
			if (!attempt.all().isDone())
				running.add(attempt.all());
		}
		if (running.isEmpty())
			return;
		try {
			CompletableFuture.allOf(running.toArray(new CompletableFuture[0])).get(timeout, TimeUnit.NANOSECONDS);
		} catch (TimeoutException | ExecutionException ignored) {
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	// process unloads until done or deadline is reached
	private void unloadTick(long deadline) {
		int checked = 0;
		Iterator<Map.Entry<Ticket, Unload>> jobs = unloads.entrySet().iterator();
		while (jobs.hasNext()) {
			// for each unload job
			Map.Entry<Ticket, Unload> job = jobs.next();
			Ticket ticket = job.getKey();
			Unload unload = job.getValue();
			// remove invalid
			if (ticket.state != LoadTickets.State.UNLOADING) {
				jobs.remove();
				continue;
			}
			// make refresher update each if it was changed in place
			while (unload.checking.hasNext()) {
				if (++checked % UNLOAD_CHECK_EVERY == 0 && System.nanoTime() - deadline >= 0)
					return;
				refresher.check(unload.checking.next());
			}
			// figure out what drain number those updates will be processed on
			if (unload.waitFor == null)
				unload.waitFor = nextDrains(ticket);
			// if they haven't been processed yet or some are still loaded from other tickets, don't clear from memory
			if (!isSaved(unload.waitFor) || loaded.hasLoadingOverlap(ticket))
				continue;
			// once they're safely saved we can remove them all from memory and mark unloaded
			removeFromMemory(ticket);
			loaded.markUnloaded(ticket);
			jobs.remove();
		}
	}

	// helper to get the next drain number for each relevant source storage for a ticket
	private Map<VariableStorage, Long> nextDrains(Ticket ticket) {
		Map<VariableStorage, Long> drains = new HashMap<>();
		for (VariableStorage storage : onDemandSources(ticket.key, ticket.list)) {
			if (!storage.disabled)
				drains.put(storage, storage.drainCount() + 1);
		}
		return drains;
	}

	// helper to check if each variable storage in the map has saved up to the version in the waitFor map
	private static boolean isSaved(Map<VariableStorage, Long> waitFor) {
		for (Map.Entry<VariableStorage, Long> entry : waitFor.entrySet()) {
			if (entry.getKey().savedThrough() < entry.getValue())
				return false;
		}
		return true;
	}

}
