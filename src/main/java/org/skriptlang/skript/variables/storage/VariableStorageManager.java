package org.skriptlang.skript.variables.storage;

import ch.njol.skript.Skript;
import ch.njol.skript.config.EntryNode;
import ch.njol.skript.config.Node;
import ch.njol.skript.config.SectionNode;
import ch.njol.skript.lang.Variable;
import ch.njol.skript.log.SkriptLogger;
import ch.njol.skript.variables.SerializedVariable;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;
import org.skriptlang.skript.addon.SkriptAddon;
import org.skriptlang.skript.variables.VariableList;
import org.skriptlang.skript.variables.VariableMap;
import org.skriptlang.skript.variables.storage.LoadedVariables.Next;
import org.skriptlang.skript.variables.storage.LoadedVariables.Ticket;
import org.skriptlang.skript.variables.storage.OnDemandLoader.LoadResult;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * Connects Skript's global variables to the storages that save them.
 * <p>
 * Skript keeps every global variable in one in-memory {@link VariableMap} and serves all reads from it.
 * This class does everything around saving: it keeps the registered storage types, creates and loads the storages
 * configured in the {@code databases} section, routes every change to the storage that saves it, applies
 * changes that storages report, and shuts the storages down.
 * <p>
 * Routing: a variable is saved to the first storage, in config order, that {@link VariableStorage#accept accepts}
 * its name. Names starting with {@code -} are never saved. The same order is the order in which storages are locked
 * when a change has to lock several of them, so that two such changes can't deadlock.
 * <p>
 * {@code Variables} holds the one instance, built from its global map, its serializer and deserializer,
 * and the server's main thread. Tests build their own, with a plain map and test storages.
 */
@ApiStatus.Internal
public final class VariableStorageManager {

	private final VariableMap globals;
	private final Function<@Nullable Object, SerializedVariable.@Nullable Value> serializer;
	private final BiFunction<String, byte[], @Nullable Object> deserializer;
	private final Executor mainThread;
	private final VariableRefresher refresher;

	private static final String[] NO_KEYS = new String[0];
	private static final Object[] NO_VALUES = new Object[0];

	// registered storage types, in registration order.
	private final List<StorageType<?>> types = new ArrayList<>();
	// the loaded storages in config order, which is the routing and locking order.
	private volatile @Unmodifiable List<VariableStorage> storages = List.of();
	// whether storages have been set up, after which no more types can be registered.
	private boolean started;
	// whether loading has begun, after which no more types can be registered either.
	private boolean loading;
	// whether the storages have been shut down, after which changes only reach the map
	private volatile boolean closed;

	/**
	 * @param globals      the map holding every global variable, which reads are served from
	 * @param serializer   serializes a value for saving, on the thread that sets it; null for a deleted variable
	 * @param deserializer turns a stored value's type and data back into a value, or null if it can't
	 * @param mainThread   runs tasks on the server's main thread, for changes that storages report
	 */
	public VariableStorageManager(VariableMap globals,
								  Function<@Nullable Object, SerializedVariable.@Nullable Value> serializer,
								  BiFunction<String, byte[], @Nullable Object> deserializer,
								  Executor mainThread) {
		this(globals, serializer, deserializer, mainThread, BufferedSerializer.of(serializer));
	}

	/**
	 * @param globals           the map holding every global variable, which reads are served from
	 * @param serializer        serializes a value for saving, on the thread that sets it; null for a deleted variable
	 * @param deserializer      turns a stored value's type and data back into a value, or null if it can't
	 * @param mainThread        runs tasks on the server's main thread, for changes that storages report
	 * @param refreshSerializer serializes values for the refresh, the same way as {@code serializer},
	 *                          but into a buffer it reuses, since the refresh serializes every variable
	 */
	public VariableStorageManager(VariableMap globals,
								  Function<@Nullable Object, SerializedVariable.@Nullable Value> serializer,
								  BiFunction<String, byte[], @Nullable Object> deserializer,
								  Executor mainThread,
								  BufferedSerializer refreshSerializer) {
		this.globals = globals;
		this.serializer = serializer;
		this.deserializer = deserializer;
		this.mainThread = mainThread;
		this.refresher = new VariableRefresher(globals, refreshSerializer, this::route, () -> storages, VariableStorage::report);
	}

	// ---------------------------- REGISTRATION ----------------------------

	/**
	 * Registers a storage type, which users then pick by one of its names with the {@code type} option
	 * of a section in the config's {@code databases}.
	 *
	 * @param addon       the addon registering the type
	 * @param storage     the class of the storages it creates
	 * @param constructor creates a storage, given the registering addon and the type name the config used
	 * @param names       the names users can give as the {@code type}, such as {@code csv}; matched ignoring case
	 * @param <T>         the class of the storages it creates
	 * @return true if the type was registered, false if one of its names is already used by another type
	 * @throws IllegalArgumentException if this class, a subclass or a superclass of it is already registered,
	 *                                  or no names (or blank ones) are given
	 * @throws IllegalStateException    if storages have already been set up, so the type could never be used
	 */
	public synchronized <T extends VariableStorage> boolean register(SkriptAddon addon, Class<T> storage,
																	 BiFunction<SkriptAddon, String, T> constructor,
																	 String... names) {
		if (started || loading)
			throw new IllegalStateException("Storage types must be registered before variables are loaded: " + storage.getName());
		StorageType<T> type = new StorageType<>(addon, storage, constructor, names); // checks the names
		for (StorageType<?> registered : types) {
			Class<?> other = registered.storageClass();
			if (other.isAssignableFrom(storage) || storage.isAssignableFrom(other)) {
				throw new IllegalArgumentException("Can't register " + storage.getName() + " as a storage type, since "
					+ (other == storage ? "it is" : "the related class " + other.getName() + " is") + " already registered");
			}
		}
		for (StorageType<?> registered : types) {
			if (registered.sharesNameWith(type))
				return false;
		}
		types.add(type);
		return true;
	}

	/**
	 * @param configuredType a {@code type} from the config
	 * @return the registered type with that name, ignoring case, or null if there is none
	 */
	synchronized @Nullable StorageType<?> typeFor(String configuredType) {
		for (StorageType<?> type : types) {
			if (type.matches(configuredType))
				return type;
		}
		return null;
	}

	/**
	 * @return the registered storage types, in registration order
	 */
	synchronized @Unmodifiable List<StorageType<?>> types() {
		return List.copyOf(types);
	}

	// ---------------------------- STORAGES ----------------------------

	/**
	 * Sets the loaded storages, in config order, and stops new types from being registered.
	 * Called once, when loading is done; package-private so tests can set storages without a config.
	 *
	 * @param loaded the storages that loaded, in config order
	 * @throws IllegalStateException if storages were already set
	 */
	synchronized void setStorages(List<VariableStorage> loaded) {
		if (started)
			throw new IllegalStateException("Storages have already been set up");
		started = true;
		hasOnDemand = loaded.stream().anyMatch(VariableStorage::loadsOnDemand); // before storages, which is volatile
		storages = List.copyOf(loaded);
	}

	/**
	 * @return the loaded storages in config order, which is the order names are routed and storages are locked in.
	 * Empty before variables are loaded.
	 */
	public @Unmodifiable List<VariableStorage> storages() {
		return storages;
	}

	/**
	 * @return whether the storages have been shut down, after which changes are no longer saved
	 */
	public boolean isClosed() {
		return closed;
	}

	// ---------------------------- ROUTING ----------------------------

	/**
	 * Finds the storage a change to a variable is queued for.
	 *
	 * @param name the variable's name, which isn't a list name
	 * @return the first storage, in config order, that accepts the name, or null if the change isn't saved:
	 * the name is ephemeral, no storage accepts it, the storage that does failed to load, or the storages are closed
	 */
	private @Nullable VariableStorage route(String name) {
		if (closed)
			return null;
		VariableStorage owner = ownerAmong(storages, name);
		// a storage that failed to load still owns its names, so they don't end up saved somewhere else
		return owner == null || owner.loadFailed ? null : owner;
	}

	/**
	 * The routing rule, for every place that needs it: a name is owned by the first storage, in config order,
	 * that accepts it, and names starting with {@code -} are never owned.
	 *
	 * @param candidates the storages to look in, in config order. Failed storages are included, since they still
	 *                   own their names
	 * @param name       the variable's name
	 * @return the storage that owns the name, which may have failed to load, or null if none does
	 */
	static @Nullable VariableStorage ownerAmong(List<VariableStorage> candidates, String name) {
		if (name.startsWith(Variable.EPHEMERAL_VARIABLE_TOKEN))
			return null;
		for (VariableStorage storage : candidates) {
			if (storage.accept(name))
				return storage;
		}
		return null;
	}

	/**
	 * Sets a global variable in the map and queues the change for the storage that saves it, as one step,
	 * so that the storage saves changes in the order the map got them.
	 * Deleting a list, such as {@code a::*}, deletes everything in it, from every storage that saves part of it.
	 * <p>
	 * The value is serialized on the calling thread, before any lock is taken.
	 *
	 * @param name  the variable's name, lowercased if variables are case-insensitive
	 * @param value the new value, already converted for saving, or null to delete the variable
	 * @return false if the variable goes to a storage that loads on demand and isn't loaded, in which case
	 * nothing is changed or saved. This includes deletes, and clearing a list
	 * @throws IllegalArgumentException if {@code name} is a list's name and {@code value} isn't null
	 */
	public boolean set(String name, @Nullable Object value) {
		if (name.endsWith(Variable.LIST_SUFFIX)) {
			if (value != null) {
				throw new IllegalArgumentException("Cannot set a list to a non-null value! (var: '" + name + "', value: " + value + ")");
			}
			// clearing a list is replacing it with nothing
			return setList(name.substring(0, name.length() - Variable.LIST_SUFFIX.length()), NO_KEYS, NO_VALUES);
		}
		VariableStorage storage = route(name);
		if (storage == null) {
			// no owner, just put in map and call it there
			globals.setVariable(name, value);
			return true;
		}
		// unloaded data can't be used at all, so scripts can't act on what they wrongly read as unset
		if (!isAccessible(name, storage))
			return false;
		// serialize first. things that fail to serialize will be removed from the storage but stay in the map
		SerializedVariable.Value serialized = value == null ? null : serializer.apply(value);
		// write it to the storage (it will be put in the map under the storage lock to maintain coherence
		storage.queue().write(name, serialized, () -> globals.setVariable(name, value));
		refresher.invalidate(name);
		return true;
	}

	/**
	 * @param listPrefix a list's name with {@code ::} instead of {@code ::*} at the end, such as {@code a::}
	 * @return the storages that may save part of the list, in config order: every storage whose prefixes overlap it,
	 * up to and including the first one that accepts the whole list. Storages that failed to load are included,
	 * so they are locked too. Empty if the list is ephemeral or the storages are closed.
	 */
	private List<VariableStorage> involvedIn(String listPrefix) {
		if (listPrefix.startsWith(Variable.EPHEMERAL_VARIABLE_TOKEN) || closed) {
			return List.of();
		}
		List<VariableStorage> involvedStorages = new ArrayList<>();
		for (VariableStorage storage : storages) {
			if (storage.couldAccept(listPrefix)) {
				involvedStorages.add(storage);
				// if this storage owns the whole list, then we don't care about the rest
				if (storage.accept(listPrefix))
					break;
			}
		}
		return involvedStorages;
	}

	/**
	 * Runs an action while holding the exclusive lock of each storage's queue.
	 * The locks are taken in the order given, which must be config order so that two callers can't deadlock,
	 * and are released in reverse, even if the action throws.
	 *
	 * @param storages the storages to lock, in config order
	 * @param action   what to do while they're locked
	 */
	private void underLocks(List<VariableStorage> storages, Runnable action) {
		long[] stamps = new long[storages.size()];
		int locked = 0;
		try {
			// lock them all
			for (; locked < storages.size(); locked++)
				stamps[locked] = storages.get(locked).queue().lockExclusive();
			// action!
			action.run();
		} finally {
			// unlock in reverse order
			while (locked-- > 0)
				storages.get(locked).queue().unlockExclusive(stamps[locked]);
		}
	}

	/**
	 * Replaces a global list with the given keys and values, and queues the same changes for saving as deleting
	 * the list and setting each element would, under the exclusive locks of every storage involved, so that
	 * no single write can land between the map and the queues. With no keys, this deletes the list.
	 * The values are serialized on the calling thread, before any lock is taken.
	 *
	 * @param listName the list's name, without {@code ::*}, lowercased if variables are case-insensitive
	 * @param keys     the keys, lowercased if needed, without separators; if a key repeats, the last value wins
	 * @param values   the values, one per key, already converted for saving; none of them null
	 * @return false if part of the list goes to a storage that loads on demand and the whole list isn't loaded,
	 * in which case nothing is changed or saved. This includes clearing it
	 */
	public boolean setList(String listName, String[] keys, Object[] values) {
		String listPrefix = listName + Variable.SEPARATOR;
		// we have to find all storages that can hold parts of this list
		// (e.g. clear a::*, storage 1 holds a::b::*, storage 2 holds a::c::*, both need to be involved here).
		List<VariableStorage> involvedStorages = involvedIn(listPrefix);
		if (involvedStorages.isEmpty()) {
			globals.setList(listName, keys, values);
			return true;
		}

		// checked before anything is cleared, so a rejected set changes nothing
		if (!isListAccessible(listPrefix, involvedStorages))
			return false;

		// route and serialize outside the locks, since serializing can be slow
		String[] names = new String[keys.length];
		VariableStorage[] owners = new VariableStorage[keys.length]; // null if the element isn't saved
		SerializedVariable.Value[] serialized = new SerializedVariable.Value[keys.length];
		// usual case: one storage owns the whole list, so it owns every element
		VariableStorage onlyOwner = involvedStorages.size() == 1 && involvedStorages.getFirst().accept(listPrefix)
			? involvedStorages.getFirst() : null;
		// determine owner for each key
		for (int i = 0; i < keys.length; i++) {
			names[i] = listPrefix + keys[i];
			// storages that aren't involved can't accept any name in the list, so the owner is one of these
			owners[i] = onlyOwner != null ? onlyOwner : ownerAmong(involvedStorages, names[i]);
			// owned by a storage that failed to load: not saved
			if (owners[i] != null && owners[i].loadFailed)
				owners[i] = null;
			// don't serialize if we aren't gonna store it
			if (owners[i] != null)
				serialized[i] = serializer.apply(values[i]);
		}

		underLocks(involvedStorages, () -> {
			// clear first! the changes have to come after the clear, or draining drops them
			for (VariableStorage storage : involvedStorages) {
				if (!storage.loadFailed)
					storage.queue().recordClear(listPrefix, true);
			}
			globals.setList(listName, keys, values);
			// in order, so a repeated key's last value wins, as in the map
			for (int i = 0; i < names.length; i++) {
				if (owners[i] != null)
					owners[i].queue().putPending(names[i], serialized[i]);
			}
		});
		for (int i = 0; i < names.length; i++) {
			if (owners[i] != null)
				refresher.invalidate(names[i]);
		}
		return true;
	}

	// -------------------------- LAZY LOADING GUARDRAILS --------------------

	private final LoadedVariables loaded = new LoadedVariables();
	private boolean hasOnDemand; // whether any storage loads on demand. written before storages, read after it

	LoadedVariables getLoadedVariables() {
		return loaded;
	}

	/**
	 * @return whether any storage loads on demand. If none does, every variable can always be read and changed
	 */
	public boolean hasOnDemandStorages() {
		return !storages.isEmpty() && hasOnDemand; // reads storages first, so hasOnDemand is up to date
	}

	/**
	 * Whether a variable can be read and changed: true unless it goes to a storage that loads on demand
	 * and no loaded ticket covers it.
	 *
	 * @param name a variable's name, or a list's prefix such as {@code a::}, to ask about the whole list.
	 *             Lowercased if variables are case-insensitive
	 * @return whether the variable can be read and changed
	 */
	public boolean isAccessible(String name) {
		if (!hasOnDemandStorages())
			return true;
		if (name.endsWith(Variable.SEPARATOR))
			return isListAccessible(name, involvedIn(name));
		return isAccessible(name, route(name));
	}

	/**
	 * A list's elements can be in several storages, so the list can only be used if none of those loads on
	 * demand, or the whole list is loaded. Loading part of it, such as {@code a::b::*}, isn't enough.
	 *
	 * @param listPrefix       the list's prefix, such as {@code a::}
	 * @param involvedStorages the storages that may save part of it, from {@link #involvedIn(String)}
	 */
	private boolean isListAccessible(String listPrefix, List<VariableStorage> involvedStorages) {
		for (VariableStorage storage : involvedStorages) {
			if (storage.loadsOnDemand())
				return loaded.isLoaded(listPrefix);
		}
		return true;
	}

	/**
	 * @param name    the variable's name
	 * @param storage the storage it goes to, from {@link #route(String)}
	 * @return whether the variable can be read and changed
	 */
	private boolean isAccessible(String name, @Nullable VariableStorage storage) {
		return storage == null || !storage.loadsOnDemand() || loaded.isLoaded(name);
	}

	/**
	 * Place a hold on a list of variable names for on-demand loading.
	 * Main thread only!
	 *
	 * @param roots The variable names to load: `a`, `b::*`.
	 * @return A future that completes when all of the roots have been loaded or fails if any timed out/fail.
	 */
	public CompletableFuture<Void> hold(Collection<String> roots) {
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
			if (next == Next.LOAD)
				startLoad(ticket, sources);
			// add to list of futures, unless it's already fully loaded.
			if (next != Next.NOTHING)
				waits.add(whenLoaded);
		}
		return CompletableFuture.allOf(waits.toArray(new CompletableFuture[0]));
	}

	/**
	 * Release holds on a set of variable names
	 * Main thread only!
	 *
	 * @param roots The variable names to release
	 */
	public void release(Collection<String> roots) {
		release(roots, false);
	}

	/**
	 * Forcibly releases all holds on a set of variable names
	 * Main thread only!
	 *
	 * @param roots The variable names to release
	 */
	public void forceRelease(Collection<String> roots) {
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
		if (!hasOnDemandStorages())
			return List.of();
		//  ez pz non-list, can only be a single storage
		if (!list) {
			VariableStorage storage = route(key);
			return storage != null && storage.loadsOnDemand() ? List.of(storage) : List.of();
		}
		// if list, we check every possible involved in for on-demand
		List<VariableStorage> sources = new ArrayList<>();
		for (VariableStorage storage : involvedIn(key)) {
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
	 */
	private void startLoad(Ticket ticket, List<VariableStorage> sources) {
		List<VariableStorage> reading = new ArrayList<>();
		for (VariableStorage storage : sources) {
			// safety check
			if (storage.hasUnsavedMigration()) {
				failLoad(ticket, new IllegalStateException("The database '" + storage.getName()
					+ "' is still saving variables moved to it at startup"));
				return;
			}
			// mark as ready to read
			if (!storage.loadFailed)
				reading.add(storage);
		}
		// form a request
		LoadRequest request = ticket.list
			? LoadRequest.of(List.of(ticket.key), List.of())
			: LoadRequest.names(List.of(ticket.key));
		List<CompletableFuture<LoadResult>> reads = new ArrayList<>(reading.size());
		// for each storage, queue the reads and get the load futures back
		for (VariableStorage storage : reading)
			reads.add(storage.submit(request, false));
		// when they're all done loading, queue on main thread for deserialization and insertion to memory (see finishLoad)
		CompletableFuture.allOf(reads.toArray(new CompletableFuture[0]))
			.whenComplete((ignored, error) -> queueReport(() -> finishLoad(ticket, reading, reads, error)));
	}

	/**
	 * Complete loading by deserializing and writing to memory, or unloading if no one wants it anymore.
	 *
	 * @param ticket  The ticket finishing loading
	 * @param reading The storages that were involved in loading
	 * @param reads   The reading futures that return the loading results (all complete)
	 * @param error   any error thrown during loading
	 */
	private void finishLoad(Ticket ticket, List<VariableStorage> reading, List<CompletableFuture<LoadResult>> reads,
	                        @Nullable Throwable error) {
		// sanity checks
		if (ticket.state != LoadedVariables.State.LOADING)
			return;
		if (closed) {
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
				if (serialized == null || route(variable.name) != storage || loaded.hasInMemory(variable.name, ticket))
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
		whenLoaded.complete(null);
	}

	private void failLoad(Ticket ticket, Throwable error) {
		CompletableFuture<Void> whenLoaded = ticket.whenLoaded;
		loaded.markLoadFailed(ticket);
		whenLoaded.completeExceptionally(error);
	}

	private void startUnload(Ticket ticket) {
	}

	// ---------------------------- CONFIG UPDATE ----------------------------

	/**
	 * Rewrites the old {@code pattern} entries of the config's {@code databases} as {@code prefix} entries.
	 * Called once, when Skript updates its config to a new version.
	 * A pattern that matched every name is removed, and one that can't be written as prefixes is left
	 * for loading to report. A database that already has a {@code prefix} is left alone.
	 *
	 * @param databases the {@code databases} section of the config
	 * @return whether anything was changed
	 */
	public static boolean migratePatterns(SectionNode databases) {
		List<Node> nodes = new ArrayList<>();
		databases.forEach(nodes::add); // copied, since nodes are removed
		boolean changed = false;
		for (Node node : nodes) {
			if (!(node instanceof SectionNode section) || section.get("prefix") != null)
				continue;
			if (!(section.get("pattern") instanceof EntryNode pattern))
				continue;
			List<String> prefixes = VariableStorage.patternToPrefixes(pattern.getValue());
			if (prefixes == null)
				continue;
			// the prefix entry is split at commas and trimmed, so such prefixes can only stay patterns
			if (prefixes.stream().anyMatch(prefix -> prefix.contains(",") || !prefix.equals(prefix.trim())))
				continue;
			if (prefixes.isEmpty()) {
				pattern.remove();
			} else {
				pattern.rename("prefix");
				pattern.setValue(String.join(", ", prefixes));
			}
			changed = true;
		}
		return changed;
	}

	// ---------------------------- STARTUP ----------------------------

	/**
	 * Creates, configures and loads the storages in the config's {@code databases} section, then starts them.
	 * Called once, when Skript enables. Each problem is reported as an error, and loading carries on with
	 * the other databases, so that as many variables as possible are loaded.
	 *
	 * @param databases the {@code databases} section of the config
	 * @return true if every database loaded without problems
	 * @throws IllegalStateException if variables have already been loaded
	 * @see #loadStorages(List)
	 */
	public boolean load(SectionNode databases) {
		synchronized (this) {
			if (started || loading)
				throw new IllegalStateException("Variables have already been loaded");
			loading = true; // no more types can be registered
		}

		boolean successful = true;
		List<VariableStorage> configured = new ArrayList<>();
		// backup folders are named after the storage, so two names mapping to one folder would mix their backups.
		// ignoring case, since some file systems do
		Map<String, String> backupNames = new HashMap<>();
		try {
			for (Node node : databases) {
				// parse each database
				SkriptLogger.setNode(node);
				if (!(node instanceof SectionNode section)) {
					Skript.error("Invalid line in databases: databases must be defined as sections");
					successful = false;
					continue;
				}
				String name = section.getKey();
				assert name != null;

				// a database that can't be set up still takes its place in the routing order, failed, so that the
				// variables it saves aren't saved to a database after it until it's fixed. Otherwise they'd end up in
				// the catch-all, and be overwritten by the old copies once this database is back.

				// check type
				String typeName = section.getValue("type");
				if (typeName == null) {
					Skript.error("Missing entry 'type' in database definition");
					successful = false;
					keepFailed(placeholder(section), configured);
					continue;
				}
				if (typeName.equalsIgnoreCase("disabled") || typeName.equalsIgnoreCase("none"))
					continue;
				StorageType<?> type = typeFor(typeName);
				if (type == null) {
					Skript.error("Invalid database type '" + typeName + "'");
					successful = false;
					keepFailed(placeholder(section), configured);
					continue;
				}

				// check for name repeats
				String clash = backupNames.putIfAbsent(StorageBackups.safeName(name).toLowerCase(Locale.ENGLISH), name);
				if (clash != null) {
					Skript.error("The databases '" + clash + "' and '" + name + "' would share a backup folder. Please rename one of them.");
					successful = false;
					keepFailed(placeholder(section), configured);
					continue;
				}

				// create storage and loadConfig
				VariableStorage storage;
				try {
					storage = type.create(typeName);
				} catch (RuntimeException e) {
					//noinspection ThrowableNotThrown
					Skript.exception(e, "Failed to create the database '" + name + "' of type '" + typeName + "'");
					successful = false;
					keepFailed(placeholder(section), configured);
					continue;
				}
				if (!storage.loadConfig(section)) { // reports its own errors and releases its file
					successful = false;
					keepFailed(storage, configured); // its prefixes are read first, so it has them unless they were the problem
					continue;
				}
				configured.add(storage);
			}
		} finally {
			SkriptLogger.setNode(null);
		}

		// finish loading (intentional not to short-circuit)
		return loadStorages(configured) && successful;
	}

	/**
	 * @param section the database's section
	 * @return a storage standing in for a database that couldn't be created, with the database's name and prefixes,
	 * or accepting every name if its prefixes are invalid too
	 */
	private static VariableStorage placeholder(SectionNode section) {
		Placeholder placeholder = new Placeholder();
		placeholder.loadRouting(section); // reports invalid prefixes itself
		return placeholder;
	}

	/**
	 * Adds a database that couldn't be set up to the routing order as failed, so it keeps owning its names
	 * without saving them, like a storage that fails to load. Warns which variables aren't saved because of it.
	 *
	 * @param storage    the storage, or a {@link #placeholder(SectionNode)} for it
	 * @param configured the storages so far, in config order
	 */
	private static void keepFailed(VariableStorage storage, List<VariableStorage> configured) {
		storage.loadFailed = true;
		configured.add(storage);
		List<String> prefixes = storage.getPrefixes();
		if (prefixes == null) {
			Skript.warning("Until the database '" + storage.getName() + "' is fixed, it keeps every variable that"
				+ " databases after it would save, so those aren't saved either");
		} else {
			Skript.warning("Until the database '" + storage.getName() + "' is fixed, variables starting with "
				+ String.join(", ", prefixes) + " aren't saved");
		}
	}

	/**
	 * Stands in for a database whose type is missing or unknown, or that couldn't be created,
	 * so it can take its place in the routing order. It's never loaded, started or closed.
	 */
	private static final class Placeholder extends VariableStorage {

		Placeholder() {
			super(null, "none"); // no addon registered it, since its type doesn't exist
		}

		@Override
		protected boolean configure(SectionNode node) {
			return false;
		}

		@Override
		protected void load(LoadListener listener) {
			throw new UnsupportedOperationException("placeholder databases are never loaded");
		}

		@Override
		protected void save(Batch batch) {
			throw new UnsupportedOperationException("placeholder databases never save");
		}

		@Override
		public void close() {
		}

		@Override
		protected boolean requiresFile() {
			return false;
		}

	}

	/**
	 * Loads configured storages into the map, one at a time and in order. Then moves misplaced variables
	 * to the storages that own them, starts saving, and makes the storages live for routing and reported changes.
	 * <p>
	 * A storage that fails to load is closed but keeps its place in the routing order, so its variables stay
	 * in the map without being saved to another storage. Package-private so tests can load storages without a config.
	 *
	 * @param configured the configured storages, in config order. Ones already marked as failed couldn't be set up,
	 *                   and are only kept for routing
	 * @return true if there was at least one storage, and every storage loaded and started
	 * @throws IllegalStateException if storages have already been set up
	 */
	boolean loadStorages(List<VariableStorage> configured) {
		synchronized (this) {
			if (started)
				throw new IllegalStateException("Variables have already been loaded");
			loading = true;
		}

		// start loading variables
		boolean successful = true;
		LoadProgress progress = new LoadProgress();
		Migrator migrator = new Migrator(configured, globals, deserializer, refresher);
		for (VariableStorage storage : configured) {
			if (storage.loadFailed)
				continue; // couldn't be set up, so it only holds its place in the routing order
			long start = System.nanoTime();
			if (Skript.logVeryHigh())
				Skript.info("Loading database '" + storage.getName() + "'...");

			Loader listener = new Loader(storage, progress, migrator);
			try {
				storage.load(listener);
			} catch (IOException e) {
				Skript.error("Failed to load the database '" + storage.getName() + "': " + e.getMessage()
					+ ". Its variables won't be saved until it loads after a restart.");
				failed(storage);
				successful = false;
				continue;
			} catch (RuntimeException e) {
				//noinspection ThrowableNotThrown
				Skript.exception(e, "Failed to load the database '" + storage.getName() + "'."
					+ " Its variables won't be saved until it loads after a restart.");
				failed(storage);
				successful = false;
				continue;
			}

			if (listener.unreadable > 0) {
				Skript.warning(listener.unreadable + " variables in the database '" + storage.getName() + "' couldn't be read,"
					+ " probably because their type no longer exists. They are left in the database as they are.");
			}
			if (Skript.logVeryHigh()) {
				Skript.info("Loaded " + listener.loaded + " variables from the database '" + storage.getName() + "' in "
					+ (TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) / 100) / 10.0 + " seconds");
				if (listener.stored > 0) {
					Skript.info(listener.stored + " variables were found but not loaded yet. Use the 'load variable' syntax to access them.");
				}
			}
		}

		// move variables to the storages that own them, before saving starts
		migrator.resolve();

		// start saving and loading threads for each successful storage
		for (VariableStorage storage : configured) {
			if (storage.loadFailed)
				continue;
			try {
				storage.startLoading();
			} catch (RuntimeException e) {
				//noinspection ThrowableNotThrown
				Skript.exception(e, "Failed to start loading from the on-demand database '" + storage.getName() + "'.");
				failed(storage);
				successful = false;
			}
			if (!storage.loadFailed) {
				try {
					storage.startSaving();
				} catch (RuntimeException e) {
					//noinspection ThrowableNotThrown
					Skript.exception(e, "Failed to start saving the database '" + storage.getName() + "'."
						+ " Its variables won't be saved until the server restarts.");
					failed(storage);
					successful = false;
				}
			}
		}

		// failed storages stay in the routing order, so the names they own aren't saved to a storage after them
		setStorages(configured);
		// only now, so a reported change is checked against the storages that are running
		for (VariableStorage storage : configured) {
			if (!storage.loadFailed)
				storage.startReceiving(reports);
		}

		if (configured.isEmpty()) {
			Skript.error("No databases to store variables are defined. Please enable at least the default database, even if you don't use variables at all.");
			return false;
		}
		if (configured.stream().noneMatch(storage -> storage.getPrefixes() == null)) {
			StringJoiner prefixes = new StringJoiner(", ");
			for (VariableStorage storage : configured) {
				assert storage.getPrefixes() != null;
				storage.getPrefixes().forEach(prefixes::add);
			}
			Skript.warning("No database saves every variable, so variables whose names don't start with one of these"
				+ " prefixes won't be saved: " + prefixes);
		}
		return successful;
	}

	/**
	 * Marks a storage as failed: it keeps owning its names, but nothing is queued for it and its reported changes
	 * are ignored. It's closed and its file is released right away.
	 *
	 * @param storage the storage that failed to load or start
	 */
	private static void failed(VariableStorage storage) {
		storage.loadFailed = true;
		storage.stopReceiving();
		storage.stopLoading();
		closeQuietly(storage);
	}

	/**
	 * Closes a storage and releases its file, reporting anything it throws instead of passing it on,
	 * so that one storage failing to close never stops the others.
	 *
	 * @param storage the storage to close
	 */
	private static void closeQuietly(VariableStorage storage) {
		try {
			storage.close();
		} catch (Throwable e) {
			//noinspection ThrowableNotThrown
			Skript.exception(e, "Failed to close the database '" + storage.getName() + "'");
		} finally {
			storage.releaseFile();
		}
	}

	/**
	 * Counts the variables loaded across all storages, and logs the count every second, or every five seconds
	 * at low verbosity, so it's clear that loading many variables is still going.
	 */
	private static final class LoadProgress {

		private final long intervalNanos = TimeUnit.SECONDS.toNanos(Skript.logNormal() ? 1 : 5);
		private long count;
		private long lastLog = System.nanoTime();

		/**
		 * Counts one loaded variable, and logs the count if it's been long enough since the last time.
		 */
		void loaded() {
			count++;
			long now = System.nanoTime();
			if (now - lastLog >= intervalNanos) {
				lastLog = now;
				Skript.info("Loaded " + count + " variables so far...");
			}
		}

	}

	/**
	 * Puts the variables one storage loads into the map, and passes each to the {@link Migrator},
	 * so misplaced and duplicate variables can be resolved once every storage has loaded.
	 * <p>
	 * Storages load one at a time, on the thread loading variables, which is the main thread while Skript enables.
	 * So this needs no locking, and can deserialize types that need the main thread.
	 */
	private final class Loader implements LoadListener {

		private final VariableStorage source;
		private final LoadProgress progress;
		private final Migrator migrator;
		private int loaded;
		private int unreadable;
		private int stored;

		/**
		 * @param source    the storage that is loading
		 * @param progress  the progress shared by all storages
		 * @param migrator the migration shared by all storages
		 */
		Loader(VariableStorage source, LoadProgress progress, Migrator migrator) {
			this.source = source;
			this.progress = progress;
			this.migrator = migrator;
		}

		@Override
		public void loaded(String name, SerializedVariable.Value value) {
			// older versions could save values under list names, which can't exist
			if (name.endsWith(Variable.LIST_SUFFIX)) {
				Skript.warning("Skipping the stored variable '" + name + "', since variables can't have the same name as a list.");
				return;
			}
			Object deserialized = deserializer.apply(value.type, value.data);
			if (deserialized == null) {
				unreadable++; // left in the storage, so it's back once the type is
				return;
			}
			if (migrator.keep(source, name, value)) {
				globals.setVariable(name, deserialized);
				refresher.recordSaved(name, value); // what's stored is what's in memory now, so the refresh needn't save it
			}
			loaded++;
			progress.loaded();
		}

		@Override
		public void stored(String name) {
			if (name.endsWith(Variable.LIST_SUFFIX))
				return;
			stored++;
			migrator.keep(source, name, null);
		}

	}

	// ---------------------------- SHUTDOWN ----------------------------

	/**
	 * Saves what is left for each storage and closes it. Called once, when Skript disables; later calls do nothing.
	 * From the moment this starts, changes only reach the map, and reported changes are ignored.
	 * A storage that fails to save or close is reported, and doesn't stop the others.
	 */
	public synchronized void close() {
		if (closed)
			return;
		// before the final refresh, so a storage that finds it lost data can still request a resave
		for (VariableStorage storage : storages) {
			if (storage.loadFailed)
				continue;
			try {
				storage.checkIntegrity();
			} catch (IOException | RuntimeException e) {
				//noinspection ThrowableNotThrown
				Skript.exception(e, "Failed to check the database '" + storage.getName() + "' while shutting down");
			}
		}
		// before closing, since routing stops once closed, and the queues must still take the refreshed values
		// Throwable throughout: nothing that goes wrong here may stop the other storages from saving
		try {
			refresher.refreshAll();
		} catch (Throwable e) {
			//noinspection ThrowableNotThrown
			Skript.exception(e, "Failed to save variables that changed in memory while shutting down");
		}
		closed = true; // routing only changes the map from now on, and reports are ignored
		for (VariableStorage storage : storages) {
			if (storage.loadFailed)
				continue; // already closed when it failed
			boolean stopped = true;
			try {
				// stop any more loads if this is on-demand
				stopped &= storage.stopLoading();
			} catch (Throwable e) {
				//noinspection ThrowableNotThrown
				Skript.exception(e, "Failed to stop the loads from the database '" + storage.getName() + "' while shutting down");
			}
			try {
				// closes its queue first, so nothing racing this can be queued after the final save
				stopped &= storage.stopSaving();
			} catch (Throwable e) {
				//noinspection ThrowableNotThrown
				Skript.exception(e, "Failed to save the database '" + storage.getName() + "' while shutting down");
			}
			if (stopped) {
				closeQuietly(storage);
			} else {
				// its saving thread is stuck in save(), so closing would pull the storage out from under it
				storage.releaseFile();
			}
		}
	}

	/**
	 * Runs this tick's share of the refresh, which saves values that changed in memory without being set again.
	 * Called on the main thread at the end of every tick, by {@link VariableRefreshTicker}.
	 *
	 * @param now      {@link System#nanoTime()} now
	 * @param deadline the {@link System#nanoTime()} to stop by
	 */
	void refreshTick(long now, long deadline) {
		if (!closed)
			refresher.tick(now, deadline);
	}

	/**
	 * Saves every running storage's queued changes now, on the calling thread, which waits until they are saved.
	 * Synchronized with {@link #close()}, so it never saves to a storage that is closing.
	 *
	 * @return true if every storage saved, or the storages are already closed; false if a save failed
	 */
	public synchronized boolean flushAll() {
		if (closed)
			return true; // close() already saved everything it could
		boolean saved = true;
		for (VariableStorage storage : storages) {
			if (storage.loadFailed)
				continue;
			if (!storage.flush()) // keeps going, so every storage gets its chance
				saved = false;
		}
		return saved;
	}

	// ---------------------------- REPORTED CHANGES ----------------------------

	/**
	 * How long a {@link #mainThread} task may spend on reported changes. It runs before the tick's work, when there's
	 * no telling how much of the tick that work needs, so it only gets this much. Whatever is left is applied at the end
	 * of the tick, by {@link #reportTick}, with the time the tick has left over.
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
	private final VariableStorage.ChangeHandler reports = new VariableStorage.ChangeHandler() {

		@Override
		public void updated(VariableStorage source, String name, SerializedVariable.@Nullable Value value) {
			if (!closed)
				queueReport(() -> applyUpdate(source, name, value));
		}

		@Override
		public void cleared(VariableStorage source, String listName) {
			if (!closed)
				queueReport(() -> applyClear(source, listName));
		}

		@Override
		public void afterReports(VariableStorage source, Runnable task) {
			if (!closed)
				queueReport(task); // same queue, so it runs after every report before it
		}

	};

	/**
	 * Queues a task to run on the main thread after every task queued before it, and makes sure the main thread
	 * will apply the queue. Any thread may call this.
	 */
	private void queueReport(Runnable task) {
		pendingReports.add(task);
		if (reportsScheduled.compareAndSet(false, true))
			mainThread.execute(() -> applyReports(System.nanoTime() + REPORT_BUDGET_NANOS));
	}

	/**
	 * Applies what's left of the reported changes at the end of a tick, until the deadline.
	 * Called on the main thread at the end of every tick, by {@link VariableRefreshTicker}.
	 *
	 * @param deadline the {@link System#nanoTime()} to stop by
	 */
	void reportTick(long deadline) {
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
		if (route(name) != source) { // closed, ephemeral, or saved by another storage here
			if (!closed)
				Skript.debug("Ignoring a change to '" + name + "' from the database '" + source.getName() + "', which doesn't save it");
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
		List<VariableStorage> involved = involvedIn(listPrefix); // empty if closed or ephemeral
		if (!involved.contains(source)) {
			if (!closed)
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
				if (nested.ownValue() != null && route(name) == source)
					owned.add(name);
				String nestedPrefix = name + Variable.SEPARATOR;
				if (source.couldAccept(nestedPrefix))
					collectOwned(source, nestedPrefix, nested, owned);
			} else if (route(name) == source) {
				owned.add(name);
			}
		}
	}

}
