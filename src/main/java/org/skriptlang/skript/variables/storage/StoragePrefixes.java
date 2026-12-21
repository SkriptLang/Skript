package org.skriptlang.skript.variables.storage;

import ch.njol.skript.Skript;
import ch.njol.skript.config.SectionNode;
import ch.njol.skript.variables.Variables;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Mainly a utility class covering useful methods for routing names based on prefixes to a storage.
 * Holds some config-reading code too.
 */
final class StoragePrefixes {

	static final StoragePrefixes ALL = new StoragePrefixes(null);

	private final String @Nullable [] prefixes;

	StoragePrefixes(String @Nullable [] prefixes) {
		this.prefixes = prefixes;
	}

	/**
	 * @param name a variable's name, such as {@code a::1}
	 * @return whether the name starts with one of the prefixes; always true for {@link #ALL}
	 * @see VariableStorage#accept(String)
	 */
	boolean accept(String name) {
		String[] prefixes = this.prefixes;
		if (prefixes == null)
			return true;
		for (String prefix : prefixes) {
			if (name.startsWith(prefix))
				return true;
		}
		return false;
	}

	/**
	 * Whether a list could have variables here: the name starts with one of the prefixes, or one of the prefixes
	 * starts with the name. For example, a storage with the prefix {@code a::b::} could hold part of {@code a::}.
	 * For finding every storage a list may be spread across.
	 *
	 * @param name a list's prefix, such as {@code a::}, or a variable's name
	 * @return whether the storage could hold the name or something under it; always true for {@link #ALL}
	 * @see VariableStorage#couldAccept(String)
	 */
	boolean couldAccept(String name) {
		String[] prefixes = this.prefixes;
		if (prefixes == null)
			return true;
		for (String prefix : prefixes) {
			if (name.startsWith(prefix) || prefix.startsWith(name))
				return true;
		}
		return false;
	}

	@Nullable @Unmodifiable List<String> list() {
		return prefixes == null ? null : List.of(prefixes);
	}

	/**
	 * Reads the {@code prefix} option, or translates the old {@code pattern} option if there is no prefix.
	 * If neither exists, the storage matches every variable name.
	 * Config files are updated from {@code pattern} to {@code prefix} once, when Skript updates the config,
	 * so a {@code pattern} is only left here if that update was skipped or the pattern couldn't be translated.
	 *
	 * @param node the configuration node
	 * @param storageName the storage's name, for errors
	 * @return the prefixes, or null if the options are invalid; an error is printed in that case
	 */
	static @Nullable StoragePrefixes read(SectionNode node, String storageName) {
		String configuredPrefix = node.getValue("prefix");
		String configuredPattern = node.getValue("pattern");

		List<String> translated = null;
		if (configuredPattern != null) {
			translated = patternToPrefixes(configuredPattern);
			if (translated == null) {
				Skript.error("The 'pattern' of the database '" + storageName + "' is '" + configuredPattern + "', "
					+ "which must be replaced with a 'prefix' entry instead. Databases now pick their variables "
					+ "by the start of their names only, such as 'prefix: kills::' or 'prefix: a_, b_'.");
				return null;
			}
		}

		if (configuredPrefix != null && translated != null
			&& !Objects.equals(asSet(normalizePrefixes(splitPrefixes(configuredPrefix))), asSet(normalizePrefixes(translated)))) {
			Skript.error("The database '" + storageName + "' has both a 'prefix' ('" + configuredPrefix + "') "
				+ "and a 'pattern' ('" + configuredPattern + "') that don't match. Remove the 'pattern'.");
			return null;
		}

		if (configuredPrefix != null)
			return new StoragePrefixes(normalizePrefixes(splitPrefixes(configuredPrefix)));
		return translated == null ? ALL : new StoragePrefixes(normalizePrefixes(translated));
	}

	/**
	 * Splits a configured {@code prefix} value into its prefixes, which are separated by commas.
	 *
	 * @param configured the configured value, such as {@code bank::, tax::}
	 * @return the prefixes, trimmed, without empty ones
	 */
	private static List<String> splitPrefixes(String configured) {
		List<String> split = new ArrayList<>();
		for (String part : configured.split(",")) {
			String trimmed = part.trim();
			if (!trimmed.isEmpty())
				split.add(trimmed);
		}
		return split;
	}

	/**
	 * @param configured prefixes from the config or a translated pattern
	 * @return the prefixes to match names with, without duplicates, lowercased if variables are case-insensitive
	 * since their names are lowercased too. Null if every name is accepted: when there are no prefixes, or one of them
	 * is empty, {@code .*} or {@code .+}.
	 */
	private static String @Nullable [] normalizePrefixes(List<String> configured) {
		Set<String> normalized = new LinkedHashSet<>();
		for (String prefix : configured) {
			if (prefix.isEmpty() || prefix.equals(".*") || prefix.equals(".+"))
				return null; // accepts every name
			normalized.add(Variables.caseInsensitiveVariables ? prefix.toLowerCase(Locale.ENGLISH) : prefix);
		}
		return normalized.isEmpty() ? null : normalized.toArray(new String[0]);
	}

	private static @Nullable Set<String> asSet(String @Nullable [] prefixes) {
		return prefixes == null ? null : Set.of(prefixes);
	}

	/**
	 * Translates an old regex {@code pattern} into prefixes, if the pattern only matched by fixed starts.
	 * <ul>
	 *     <li>{@code .*}, {@code .+} and {@code (?!-).*} matched every name ({@code -} names aren't saved anyway),
	 *     so they become no prefixes, which accepts every name.</li>
	 *     <li>A literal followed by {@code .*} or {@code .+} becomes that literal.
	 *     Backslash escapes like {@code \.} are resolved.</li>
	 *     <li>A group of literal alternatives followed by {@code .*} or {@code .+}, such as {@code (bank|tax).*},
	 *     becomes one prefix per alternative.</li>
	 *     <li>Both may start with {@code (?i)}, in which case the prefixes are lowercased.</li>
	 *     <li>Anything else, such as {@code (?!x_).*}, {@code db[0-9]::.*} or {@code kills::(a|b).*},
	 *     can't be translated.</li>
	 * </ul>
	 *
	 * @param pattern the old pattern
	 * @return the prefixes, empty for every name, or null if the pattern can't be translated
	 */
	static @Nullable List<String> patternToPrefixes(String pattern) {
		String rest = pattern.trim();
		if (rest.equals(".*") || rest.equals(".+") || rest.equals("(?!-).*") || rest.equals("(?!-).+"))
			return List.of();
		boolean ignoreCase = rest.startsWith("(?i)");
		if (ignoreCase)
			rest = rest.substring(4);
		if (!rest.endsWith(".*") && !rest.endsWith(".+"))
			return null;
		rest = rest.substring(0, rest.length() - 2);

		List<String> alternatives;
		if (rest.startsWith("(") && rest.endsWith(")") && !rest.endsWith("\\)")) {
			String group = rest.substring(rest.startsWith("(?:") ? 3 : 1, rest.length() - 1);
			alternatives = splitAlternatives(group);
		} else {
			alternatives = List.of(rest);
		}

		List<String> prefixes = new ArrayList<>(alternatives.size());
		for (String alternative : alternatives) {
			String literal = regexLiteral(alternative);
			if (literal == null)
				return null;
			if (literal.isEmpty())
				return List.of(); // an empty alternative matched every name
			// prefixes can't ignore case, but lowercase ones match the names case-insensitive variables are saved under
			prefixes.add(ignoreCase ? literal.toLowerCase(Locale.ENGLISH) : literal);
		}
		return prefixes;
	}

	/**
	 * Splits a group's contents at its unescaped {@code |}s, keeping escapes for {@link #regexLiteral(String)}.
	 */
	private static List<String> splitAlternatives(String group) {
		List<String> alternatives = new ArrayList<>();
		StringBuilder current = new StringBuilder();
		for (int i = 0; i < group.length(); i++) {
			char c = group.charAt(i);
			if (c == '\\' && i + 1 < group.length()) {
				current.append(c).append(group.charAt(++i));
			} else if (c == '|') {
				alternatives.add(current.toString());
				current.setLength(0);
			} else {
				current.append(c);
			}
		}
		alternatives.add(current.toString());
		return alternatives;
	}

	/**
	 * @param regex part of a pattern
	 * @return the text it matches, if it only matches that one text, otherwise null
	 */
	private static @Nullable String regexLiteral(String regex) {
		StringBuilder literal = new StringBuilder(regex.length());
		for (int i = 0; i < regex.length(); i++) {
			char c = regex.charAt(i);
			if (c == '\\') {
				if (++i == regex.length())
					return null; // a lone backslash at the end
				char escaped = regex.charAt(i);
				if (Character.isLetterOrDigit(escaped))
					return null; // \d, \w, \Q, back references and the like aren't literals
				literal.append(escaped);
			} else if ("[](){}|?+*^$.".indexOf(c) >= 0) {
				return null; // has regex syntax, so it isn't just a literal
			} else {
				literal.append(c);
			}
		}
		return literal.toString();
	}

}
