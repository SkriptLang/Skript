package org.skriptlang.skript.variables.storage;

import ch.njol.skript.Skript;
import ch.njol.skript.variables.SerializedVariable;
import org.jetbrains.annotations.Nullable;
import org.skriptlang.skript.variables.VariableMap;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * Finds the variables loaded from storages that don't own them, and moves them once every storage has loaded.
 * It only records these exceptions, so variables already in the storage they belong to cost nothing extra.
 */
final class Migrator {

	// queues a storage write without changing the map, for values that are only moving between storages
	private static final Runnable NO_MAP_WRITE = () -> {
	};

	private final List<VariableStorage> configured;
	private final VariableMap globals;
	private final BiFunction<String, byte[], @Nullable Object> deserializer;
	private final VariableRefresher refresher;

	private final Map<String, MisplacedVariable> misplaced = new HashMap<>();
	private int duplicates;
	private int unowned;

	// unowned variables found in on-demand storages
	private final Map<VariableStorage, List<String>> unownedToRead = new LinkedHashMap<>();
	private final Set<String> unownedPending = new HashSet<>();
	// misplaced names whose values or owner couldn't be read, which are left where they are
	private final Set<String> unresolved = new HashSet<>();
	private int unreadable;

	/**
	 * @param configured   the configured storages, in config order, which is the order owners are found in
	 * @param globals      the global variables being loaded, to tell which names a storage already loaded
	 * @param deserializer turns a stored value back into the object it was
	 * @param refresher    told about values read into memory, which are what's saved
	 */
	Migrator(List<VariableStorage> configured, VariableMap globals,
			 BiFunction<String, byte[], @Nullable Object> deserializer, VariableRefresher refresher) {
		this.configured = configured;
		this.globals = globals;
		this.deserializer = deserializer;
		this.refresher = refresher;
	}

	/**
	 * Finds the storage that saves a variable, by the same rule as routing. Routing only starts once loading
	 * is done, so this goes through the configured storages instead, including any that failed to load.
	 *
	 * @param name the variable's name
	 * @return the first storage, in config order, that accepts the name,
	 * or null if the name is ephemeral or no storage accepts it
	 */
	private @Nullable VariableStorage ownerOf(String name) {
		return VariableStorageManager.ownerAmong(configured, name);
	}

	/**
	 * Records a loaded variable if it's misplaced or a duplicate, and decides whether its value goes in the map:
	 * the owner's copy always wins, otherwise the first copy loaded does.
	 *
	 * @param source the storage that loaded the variable
	 * @param name   the variable's name
	 * @param value  its stored value, kept so it can be moved without serializing it again. Nullable if this var
	 *               is loaded on demand.
	 * @return whether the value should be put in the map
	 */
	boolean keep(VariableStorage source, String name, SerializedVariable.@Nullable Value value) {
		VariableStorage owner = ownerOf(name);
		MisplacedVariable entry = misplaced.get(name);
		if (owner == source) {
			// we are the source of truth
			if (entry != null) {
				// if there's an imposter (sus) we overrule
				entry.ownerHasIt();
				duplicates++;
			}
			return value != null;
		}
		// we are not the owner atp
		if (owner == null) {
			// no real owner
			if (globals.getVariable(name) != null || unownedPending.contains(name)) {
				// if someone already loaded it, it's a duplicate and we leave the existing value be
				duplicates++;
				return false;
			}
			// no one loaded it, so we should load it and mark as unowned. Without a value, it's read in resolve()
			if (value == null) {
				unownedPending.add(name);
				unownedToRead.computeIfAbsent(source, storage -> new ArrayList<>()).add(name);
				return false;
			}
			unowned++;
			return true;
		}
		// there is an owner and it is not us
		if (entry != null) {
			// someone already marked this as misplaced, so just add ourselves to the list
			entry.others.add(source);
			duplicates++;
			return false;
		}
		if (globals.getVariable(name) != null) {
			// there is no entry but there is a value/owner, so we are the first misplaced copy
			// therefore create entry
			entry = new MisplacedVariable(owner, null, null);
			entry.others.add(source);
			misplaced.put(name, entry);
			duplicates++;
			return false;
		}
		// there is an owner but it did not load this var, so it's simply misplaced.
		misplaced.put(name, new MisplacedVariable(owner, source, value));
		return value != null && !owner.loadsOnDemand(); // variable not loaded yet
	}

	/**
	 * Moves each misplaced variable to its owner, reusing its stored value, and flushes each owner.
	 * The other copies are deleted only once the owner has saved the variable, so a failed save loses nothing.
	 * Variables whose owner failed to load, or whose value or owner couldn't be read, stay where they are.
	 * Logs a summary of what was done. Called once, after every storage has loaded and before saving starts.
	 */
	void resolve() {
		// on-demand storages reported names without values. Settle those first, so the moves below work as for the rest
		readUnowned();
		checkOnDemandOwners();
		readMovingValues();

		Map<VariableStorage, List<String>> moves = new LinkedHashMap<>();
		int ownerFailed = 0;
		int notRead = 0;
		for (Map.Entry<String, MisplacedVariable> entry : misplaced.entrySet()) {
			String name = entry.getKey();
			MisplacedVariable variable = entry.getValue();
			if (variable.owner.loadFailed) {
				ownerFailed++; // left where it is, since the owner can't save it
			} else if (unresolved.contains(name)) {
				notRead++; // left where it is, since its value or its owner couldn't be read
			} else if (variable.keeper == null) {
				variable.deleteCopies(name); // the owner has its own copy
			} else {
				moves.computeIfAbsent(variable.owner, owner -> new ArrayList<>()).add(name);
			}
		}

		int moved = 0;
		int notMoved = 0;
		for (Map.Entry<VariableStorage, List<String>> entry : moves.entrySet()) {
			VariableStorage owner = entry.getKey();
			List<String> names = entry.getValue();
			for (String name : names)
				owner.queue().write(name, misplaced.get(name).value, NO_MAP_WRITE); // reuses the stored bytes
			if (owner.flush()) {
				for (String name : names)
					misplaced.get(name).deleteCopies(name);
				moved += names.size();
			} else {
				// still queued for the owner, which keeps retrying. the copies stay until a later start
				// finds the owner has the variable
				notMoved += names.size();
				// its database doesn't have them yet, so loading from it would miss them until they're saved
				if (owner.loadsOnDemand())
					owner.markMigrationUnsaved();
			}
		}
		misplaced.clear();

		if (moved > 0)
			Skript.info("Moved " + moved + " variables to the databases they belong to");
		if (notMoved > 0) {
			Skript.warning(notMoved + " variables couldn't be moved to the databases they belong to, since saving to"
				+ " them failed. They're kept where they were, and are moved on a later start.");
		}
		if (ownerFailed > 0) {
			Skript.warning(ownerFailed + " variables weren't moved to the databases they belong to,"
				+ " since those failed to load.");
		}
		if (notRead > 0) {
			Skript.warning(notRead + " variables weren't moved to the databases they belong to, since they couldn't be"
				+ " read. They're kept where they were, and are moved on a later start.");
		}
		if (unreadable > 0) {
			Skript.warning(unreadable + " variables couldn't be read from databases that load on demand, probably because"
				+ " their type no longer exists. They are left in the database as they are.");
		}
		if (duplicates > 0)
			Skript.warning("A total of " + duplicates + " variables were loaded more than once from different databases");
		if (unowned > 0) {
			Skript.warning(unowned + " variables were loaded from databases that don't save them, since their names"
				+ " don't start with any database's prefix. They're left where they are, but changes to them won't be saved.");
		}
	}

	/**
	 * Reads the unowned variables on-demand storages reported, and puts them in the map, as {@link #keep} does
	 * for unowned variables loaded at startup.
	 */
	private void readUnowned() {
		unownedToRead.forEach((source, names) -> read(source, names, (name, value) -> {
			Object deserialized = deserializer.apply(value.type, value.data);
			if (deserialized == null) {
				unreadable++;
				return;
			}
			globals.setVariable(name, deserialized);
			refresher.recordSaved(name, value);
			unowned++;
		}));
		unownedToRead.clear();
		unownedPending.clear();
	}

	/**
	 * Asks on-demand owners whether they have their own copy of a misplaced variable.
	 */
	private void checkOnDemandOwners() {
		misplacedByStorage(variable -> variable.keeper != null && variable.owner.loadsOnDemand() ? variable.owner : null)
			.forEach((owner, names) -> {
				// only names the owner has come back, and their values are dropped. Those are rare duplicates
				boolean read = read(owner, names, (name, value) -> {
					misplaced.get(name).ownerHasIt();
					duplicates++;
				});
				if (!read)
					unresolved.addAll(names); // can't tell which copy wins, so nothing is touched
			});
	}

	/**
	 * Reads the values of the misplaced variables that still have to move, but were reported without one,
	 * and puts them in the map if their owner loads at startup.
	 */
	private void readMovingValues() {
		misplacedByStorage(variable -> variable.keeper != null && variable.value == null ? variable.keeper : null)
			.forEach((keeper, names) -> {
				// ignore closed storages + attempt to read the variables
				if (keeper.loadFailed || !read(keeper, names, (name, value) -> misplaced.get(name).value = value)) {
					unresolved.addAll(names);
					return;
				}
				for (String name : names) {
					MisplacedVariable variable = misplaced.get(name);
					SerializedVariable.Value value = variable.value;
					if (value == null) {
						unresolved.add(name); // its row was gone or skipped as bad, so there's nothing to move
						continue;
					}
					if (variable.owner.loadsOnDemand())
						continue; // an on-demand owner's variables aren't in memory until a script loads them
					Object deserialized = deserializer.apply(value.type, value.data);
					if (deserialized == null) {
						unreadable++;
						unresolved.add(name); // left where it is, like an unreadable variable at startup
						continue;
					}
					// set in memory since the true owner loads on startup
					globals.setVariable(name, deserialized);
					refresher.recordSaved(name, value);
				}
			});
	}

	/**
	 * Groups misplaced variables by the storage to ask about them. Leaves out those whose owner failed to load
	 * or that are already unresolved, since they stay where they are anyway.
	 *
	 * @param storage the storage to ask about a variable, or null to leave it out
	 * @return the names to ask about. grouped by storage
	 */
	private Map<VariableStorage, List<String>> misplacedByStorage(Function<MisplacedVariable, @Nullable VariableStorage> storage) {
		Map<VariableStorage, List<String>> grouped = new LinkedHashMap<>();
		misplaced.forEach((name, variable) -> {
			if (variable.owner.loadFailed || unresolved.contains(name))
				return;
			VariableStorage ask = storage.apply(variable);
			if (ask != null)
				grouped.computeIfAbsent(ask, key -> new ArrayList<>()).add(name);
		});
		return grouped;
	}

	/**
	 * Reads the named variables from a storage, logging a failure, so callers only decide what to leave alone.
	 *
	 * @return whether the read worked
	 */
	private static boolean read(VariableStorage storage, List<String> names, LoadListener listener) {
		try {
			storage.load(LoadRequest.names(names), listener);
			return true;
		} catch (IOException | RuntimeException e) {
			Skript.warning("Couldn't read " + names.size() + " variables from the database '" + storage.getName()
				+ "' while sorting out which databases variables belong to: " + e.getMessage());
			return false;
		}
	}

	/**
	 * A variable loaded from a storage that doesn't own it, or loaded by more than one storage.
	 * Records whose copy is in the map, and which storages hold copies to delete once it's resolved.
	 */
	private static final class MisplacedVariable {

		private final VariableStorage owner;
		// the storage whose copy is in the map, null if the owner had its own copy
		private @Nullable VariableStorage keeper;
		private SerializedVariable.@Nullable Value value;
		// other storages with a copy, which is deleted
		private final List<VariableStorage> others = new ArrayList<>(1);

		/**
		 * @param owner  the storage that owns the variable
		 * @param keeper the storage whose copy is in the map, or null if the owner's is
		 * @param value  the stored value of the keeper's copy, or null if there's no keeper
		 */
		MisplacedVariable(VariableStorage owner, @Nullable VariableStorage keeper, SerializedVariable.@Nullable Value value) {
			this.owner = owner;
			this.keeper = keeper;
			this.value = value;
		}

		/**
		 * Notes that the owner loaded its own copy, which wins, so the keeper's copy becomes one to delete.
		 */
		void ownerHasIt() {
			if (keeper != null) {
				others.add(keeper);
				keeper = null;
				value = null;
			}
		}

		/**
		 * Queues the deletion of every copy outside the owner, except in storages that failed to load.
		 *
		 * @param name the variable's name
		 */
		void deleteCopies(String name) {
			if (keeper != null && !keeper.loadFailed)
				keeper.queue().write(name, null, NO_MAP_WRITE);
			for (VariableStorage other : others) {
				if (!other.loadFailed)
					other.queue().write(name, null, NO_MAP_WRITE);
			}
		}

	}

}
