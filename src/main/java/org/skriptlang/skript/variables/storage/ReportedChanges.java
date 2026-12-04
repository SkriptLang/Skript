package org.skriptlang.skript.variables.storage;

import ch.njol.skript.Skript;
import ch.njol.skript.lang.Variable;
import ch.njol.skript.variables.SerializedVariable;
import org.jetbrains.annotations.Nullable;
import org.skriptlang.skript.variables.VariableList;
import org.skriptlang.skript.variables.VariableMap;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiFunction;

/**
 * Class that manages all the reported changes from monitored storages
 * Responsible for taking in new reported changes and queuing them for deserialization and application to main memory
 */
final class ReportedChanges {

	private final VariableStorageManager manager;
	private final VariableMap globals;
	private final BiFunction<String, byte[], @Nullable Object> deserializer;
	private final VariableRefresher refresher;
	private final Executor mainThread;

	ReportedChanges(VariableStorageManager manager, VariableMap globals,
					BiFunction<String, byte[], @Nullable Object> deserializer, VariableRefresher refresher, Executor mainThread) {
		this.manager = manager;
		this.globals = globals;
		this.deserializer = deserializer;
		this.refresher = refresher;
		this.mainThread = mainThread;
	}

	VariableStorage.ChangeHandler handler() {
		return handler;
	}

	/**
	 * How long a {@link #mainThread} task may spend on reported changes. It runs before the tick's work, when there's
	 * no telling how much of the tick that work needs, so it only gets this much. Whatever is left is applied at the end
	 * of the tick, by {@link #tick}, with the time the tick has left over.
	 */
	private static final long REPORT_BUDGET_NANOS = TickBudget.REPORT_MIN_NANOS;

	// reported changes and afterReports tasks waiting for the main thread, in the order they were reported
	private final Queue<Runnable> pendingReports = new ConcurrentLinkedQueue<>();
	// whether something will apply them: a task queued on the main thread, or the end of the tick for what a task left.
	// While it's set, queueing a report schedules nothing, so only one task is ever queued
	private final AtomicBoolean reportsScheduled = new AtomicBoolean();

	/**
	 * Applies the changes storages report from outside this server. They are handed to the main thread,
	 * in the order they were reported, since some types can only be deserialized there. Ignored once closed.
	 */
	private final VariableStorage.ChangeHandler handler = new VariableStorage.ChangeHandler() {

		@Override
		public void updated(VariableStorage source, String name, SerializedVariable.@Nullable Value value) {
			if (!manager.isClosed())
				queue(() -> applyUpdate(source, name, value));
		}

		@Override
		public void cleared(VariableStorage source, String listName) {
			if (!manager.isClosed())
				queue(() -> applyClear(source, listName));
		}

		@Override
		public void afterReports(VariableStorage source, Runnable task) {
			if (!manager.isClosed())
				queue(task); // same queue, so it runs after every report before it
		}

	};

	/**
	 * Queues a task to run on the main thread after every task queued before it, and makes sure the main thread
	 * will apply the queue. Any thread may call this.
	 */
	void queue(Runnable task) {
		pendingReports.add(task);
		if (reportsScheduled.compareAndSet(false, true))
			mainThread.execute(() -> applyReports(System.nanoTime() + REPORT_BUDGET_NANOS));
	}

	/**
	 * Applies what's left of the reported changes at the end of a tick, until the deadline.
	 * Called on the main thread at the end of every tick, by {@link VariableTicker}.
	 *
	 * @param deadline the {@link System#nanoTime()} to stop by
	 */
	void tick(long deadline) {
		if (!pendingReports.isEmpty())
			applyReports(deadline);
	}

	/**
	 * Runs queued report tasks on the main thread, in order, until the deadline. If any are left,
	 * {@link #reportsScheduled} stays set, and the end of the tick carries on with them.
	 *
	 * @param deadline the {@link System#nanoTime()} to stop by
	 */
	private void applyReports(long deadline) {
		while (true) {
			Runnable task = pendingReports.poll();
			if (task == null) {
				reportsScheduled.set(false);
				// a task queued between the poll and clearing the flag didn't schedule this, so take it on now
				if (pendingReports.isEmpty() || !reportsScheduled.compareAndSet(false, true))
					return;
				continue;
			}
			try {
				task.run();
			} catch (RuntimeException e) {
				// one broken report mustn't stop the ones after it
				Skript.exception(e, "Applying a variable change reported by a database failed");
			}
			// an Error is thrown on, leaving the rest to the end of the tick, like when the time is up
			// nanoTime values may overflow, so they're only ever compared by their difference
			if (System.nanoTime() - deadline >= 0 && !pendingReports.isEmpty())
				return; // still scheduled, so nothing queues another task: the end of the tick carries on
		}
	}

	/**
	 * Applies a reported change to a variable, on the main thread. Ignored if the reporting storage doesn't save
	 * the variable, or the value can't be read. Drops any unsaved local change to the variable,
	 * and never queues the change for saving.
	 *
	 * @param source the storage that reported the change
	 * @param name   the variable's name
	 * @param value  the new stored value, or null if the variable was deleted
	 */
	private void applyUpdate(VariableStorage source, String name, SerializedVariable.@Nullable Value value) {
		if (manager.route(name) != source) { // closed, ephemeral, or saved by another storage here
			if (!manager.isClosed())
				Skript.debug("Ignoring a change to '" + name + "' from the database '" + source.getName() + "', which doesn't save it");
			return;
		}
		// unloaded data isn't in memory, and putting it there would leave it with no ticket to ever unload it
		if (source.loadsOnDemand() && !manager.getLoadTickets().hasInMemory(name, null)) {
			Skript.debug("Ignoring a change to '" + name + "' from the database '" + source.getName() + "', which isn't loaded");
			return;
		}
		Object deserialized = null;
		if (value != null) {
			deserialized = deserializer.apply(value.type, value.data);
			if (deserialized == null) {
				Skript.debug("Ignoring a change to '" + name + "' from the database '" + source.getName() + "', which couldn't be read");
				return;
			}
		}
		Object newValue = deserialized;
		source.queue().externalWrite(name, () -> globals.setVariable(name, newValue));
		if (value != null) // the storage has this value already, so the refresh mustn't save it back
			refresher.recordSaved(name, value);
	}

	/**
	 * Applies a reported deletion of a list, on the main thread, under the reporting storage's exclusive lock.
	 * Only the variables in the list that the storage saves are deleted, so other storages' parts of the list stay.
	 * Ignored if the storage saves no part of the list. Drops unsaved local changes under the list,
	 * and never queues the deletion for saving.
	 *
	 * @param source   the storage that reported the deletion
	 * @param listName the list's full name, such as {@code a::*}
	 */
	private void applyClear(VariableStorage source, String listName) {
		String listPrefix = listName.substring(0, listName.length() - 1);
		List<VariableStorage> involved = manager.involvedIn(listPrefix); // empty if closed or ephemeral
		if (!involved.contains(source)) {
			if (!manager.isClosed())
				Skript.debug("Ignoring a clear of '" + listName + "' from the database '" + source.getName() + "', which doesn't save it");
			return;
		}
		ChangeQueue queue = source.queue();
		long stamp = queue.lockExclusive();
		try {
			// drops the unsaved local changes under the list, without asking the storage to delete it again
			queue.recordClear(listPrefix, false);
			if (involved.size() == 1 && source.accept(listPrefix)) {
				globals.setVariable(listName, null); // the whole list is this storage's
			} else {
				// only delete what this storage saves, so other storages' parts of the list stay
				List<String> owned = new ArrayList<>();
				collectOwned(source, listPrefix, globals.getVariable(listName), owned);
				for (String name : owned)
					globals.setVariable(name, null);
			}
		} finally {
			queue.unlockExclusive(stamp);
		}
	}

	/**
	 * Collects the names of the variables in a list, including nested lists, that a storage saves.
	 * Skips nested lists the storage can't save any part of.
	 *
	 * @param source     the storage
	 * @param listPrefix the list's name with {@code ::} instead of {@code ::*} at the end
	 * @param list       the list from the map, or null if there is none
	 * @param owned      where to add the names
	 */
	private void collectOwned(VariableStorage source, String listPrefix, @Nullable Object list, List<String> owned) {
		if (!(list instanceof VariableList variables))
			return;
		for (Map.Entry<String, Object> child : variables.children().entrySet()) {
			String name = listPrefix + child.getKey();
			if (child.getValue() instanceof VariableList nested) {
				if (nested.ownValue() != null && manager.route(name) == source)
					owned.add(name);
				String nestedPrefix = name + Variable.SEPARATOR;
				if (source.couldAccept(nestedPrefix))
					collectOwned(source, nestedPrefix, nested, owned);
			} else if (manager.route(name) == source) {
				owned.add(name);
			}
		}
	}

}
