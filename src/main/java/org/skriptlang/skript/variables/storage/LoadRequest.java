package org.skriptlang.skript.variables.storage;

import ch.njol.skript.lang.Variable;
import org.jetbrains.annotations.Unmodifiable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The variables a storage that loads on demand should read.
 * <p>
 * A request never overlaps itself: a prefix inside another prefix and a name a prefix covers are dropped,
 * so a storage reading each prefix and each name once reads every variable once.
 */
public final class LoadRequest {

	private final @Unmodifiable List<String> prefixes; // sorted
	private final @Unmodifiable Set<String> names;

	/**
	 * @param prefixes the prefixes of the lists to read, each ending with {@link Variable#SEPARATOR},
	 *                 such as {@code player::<uuid>::} for every variable in {@code {player::<uuid>::*}}
	 * @param names    the exact names of single variables to read
	 * @return the request with overlapping prefixes removed
	 * @throws IllegalArgumentException if a prefix doesn't end with {@link Variable#SEPARATOR}
	 */
	public static LoadRequest of(Collection<String> prefixes, Collection<String> names) {
		return new LoadRequest(prefixes, names);
	}

	/**
	 * @param names the exact names of single variables to read
	 * @return a request for just those names
	 */
	public static LoadRequest names(Collection<String> names) {
		return of(List.of(), names);
	}

	private LoadRequest(Collection<String> prefixes, Collection<String> names) {
		List<String> sorted = new ArrayList<>(prefixes.size());
		for (String prefix : prefixes) {
			if (!prefix.endsWith(Variable.SEPARATOR)) {
				// otherwise 'a' would cover 'ab', and storages couldn't bound a prefix's range by its last character
				throw new IllegalArgumentException("The prefix '" + prefix + "' must end with '" + Variable.SEPARATOR + "'");
			}
			sorted.add(prefix);
		}
		sorted.sort(null);

		// since it's sorted, we can just check the last kept one to see if they overlap
		List<String> kept = new ArrayList<>(sorted.size());
		for (String prefix : sorted) {
			if (kept.isEmpty() || !prefix.startsWith(kept.getLast()))
				kept.add(prefix);
		}
		this.prefixes = List.copyOf(kept);

		// don't save names that are covered by prefixes already
		Set<String> uncovered = new HashSet<>(names.size());
		for (String name : names) {
			if (!coveredByPrefix(name))
				uncovered.add(name);
		}
		this.names = Set.copyOf(uncovered);
	}

	/**
	 * @return the prefixes of the lists to read, sorted, none starting with another
	 */
	public @Unmodifiable List<String> prefixes() {
		return prefixes;
	}

	/**
	 * @return the exact names of single variables to read
	 */
	public @Unmodifiable Set<String> names() {
		return names;
	}

	/**
	 * @return whether the request reads nothing
	 */
	public boolean isEmpty() {
		return prefixes.isEmpty() && names.isEmpty();
	}

	/**
	 * @param name a variable's name
	 * @return whether this request reads the variable, i.e. its name is one of the names, or starts with one of the prefixes
	 */
	public boolean covers(String name) {
		return names.contains(name) || coveredByPrefix(name);
	}

	private boolean coveredByPrefix(String name) {
		for (String prefix : prefixes) {
			if (name.startsWith(prefix))
				return true;
		}
		return false;
	}

	@Override
	public String toString() {
		return "LoadRequest{prefixes=" + prefixes + ", names=" + names + "}";
	}

}
