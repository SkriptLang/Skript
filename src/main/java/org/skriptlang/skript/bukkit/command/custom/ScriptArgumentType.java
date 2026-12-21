package org.skriptlang.skript.bukkit.command.custom;

import ch.njol.skript.Skript;
import ch.njol.skript.classes.ClassInfo;
import ch.njol.skript.classes.registry.RegistryClassInfo;
import ch.njol.skript.lang.Literal;
import ch.njol.skript.lang.ParseContext;
import ch.njol.skript.lang.SkriptParser;
import ch.njol.skript.localization.ArgsMessage;
import ch.njol.skript.log.ParseLogHandler;
import ch.njol.skript.registrations.Classes;
import com.mojang.brigadier.LiteralMessage;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.Dynamic2CommandExceptionType;
import com.mojang.brigadier.exceptions.DynamicCommandExceptionType;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.argument.ArgumentTypes;
import io.papermc.paper.command.brigadier.argument.CustomArgumentType;
import io.papermc.paper.command.brigadier.argument.resolvers.FinePositionResolver;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.skriptlang.skript.bukkit.command.elements.structures.util.CommandSuggestionEvent.CommandSuggestion;
import org.skriptlang.skript.bukkit.command.elements.structures.util.ScriptSuggestionProvider;
import org.skriptlang.skript.bukkit.command.elements.structures.util.ScriptSuggestionProvider.FilteringMode;
import org.skriptlang.skript.bukkit.types.OfflinePlayerClassInfo;
import org.skriptlang.skript.lang.comparator.Comparator;
import org.skriptlang.skript.lang.comparator.Comparators;
import org.skriptlang.skript.lang.comparator.Relation;

import java.util.Arrays;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * A custom argument for wrapping {@link ch.njol.skript.classes.ClassInfo}s with a {@link ch.njol.skript.classes.Parser}.
 * This is natively a {@link StringArgumentType} with conversion occurring during execution.
 * @param <T> The real type of the argument.
 */
@ApiStatus.Internal
public class ScriptArgumentType<T> implements CustomArgumentType<Object, String> {

	/*
	 * Native Argument Handling
	 */

	/**
	 * Data about an available native argument type.
	 * A native argument type is one that is recognized by the client, providing enhanced validation features.
	 * @param supportsPlural Whether this argument type supports returning multiple values.
	 * @param supportsRange Whether this argument type supports minimum or maximum values.
	 * @param mapper A function for obtaining the native argument type from an argument data.
	 */
	public record NativeArgumentData(
		boolean supportsPlural,
		boolean supportsRange,
		Function<ArgumentData<?>, ArgumentType<?>> mapper
	) {

		public NativeArgumentData {
			if (!supportsPlural) {
				final var inputMapper = mapper;
				mapper = data -> data.isSingle() ? inputMapper.apply(data) : null;
			}
		}

		public NativeArgumentData(Function<ArgumentData<?>, ArgumentType<?>> mapper) {
			this(false, false, mapper);
		}

	}

	/**
	 * Pre-defined mappings of types that are acceptable to map to other native argument types.
	 */
	private static final Map<Class<?>, NativeArgumentData> ARGUMENT_TYPE_MAPPINGS = Map.ofEntries(
		Map.entry(Boolean.class, new NativeArgumentData(ignored -> BoolArgumentType.bool())),
		Map.entry(Long.class, new NativeArgumentData(false, true, data -> {
			Long min = (Long) data.min();
			Long max = (Long) data.max();
			if (min == null) {
				if (max == null) {
					return LongArgumentType.longArg();
				}
				return LongArgumentType.longArg(Long.MIN_VALUE, max);
			} else if (max == null) {
				return LongArgumentType.longArg(min);
			}
			return LongArgumentType.longArg(min, max);
		})),
		Map.entry(Number.class, new NativeArgumentData(false, true, data -> {
			Number min = (Number) data.min();
			Number max = (Number) data.max();
			if (min == null) {
				if (max == null) {
					return DoubleArgumentType.doubleArg();
				}
				return DoubleArgumentType.doubleArg(-Double.MAX_VALUE, max.doubleValue());
			} else if (max == null) {
				return DoubleArgumentType.doubleArg(min.doubleValue());
			}
			return DoubleArgumentType.doubleArg(min.doubleValue(), max.doubleValue());
		})),
		Map.entry(Player.class, new NativeArgumentData(true, false, data ->
			data.isSingle() ? ArgumentTypes.player() : ArgumentTypes.players())),
		Map.entry(Entity.class, new NativeArgumentData(true, false, data ->
			data.isSingle() ? ArgumentTypes.entity() : ArgumentTypes.entities())),
		Map.entry(GameMode.class, new NativeArgumentData(ignored -> ArgumentTypes.gameMode())),
		Map.entry(World.class, new NativeArgumentData(ignored -> ArgumentTypes.world())),
		Map.entry(UUID.class, new NativeArgumentData(ignored -> ArgumentTypes.uuid())),
		Map.entry(BlockData.class, new NativeArgumentData(ignored -> new Converted<BlockData, BlockState>() {
			@Override
			public @NotNull ArgumentType<BlockState> getNativeType() {
				return ArgumentTypes.blockState();
			}
			@Override
			public @NotNull BlockData convert(@NotNull BlockState blockState) {
				return blockState.getBlockData();
			}
		})),
		Map.entry(ItemStack.class, new NativeArgumentData(ignored -> ArgumentTypes.itemStack())),
		Map.entry(Location.class, new NativeArgumentData(ignored -> new LocationArgument()))
		/* Disabled because it only covers a subset of available EntityData
		Map.entry(EntityData.class, new NativeArgumentData(ignored -> new Converted<EntityData<?>, EntityType>() {
			@Override
			public @NotNull ArgumentType<EntityType> getNativeType() {
				return ArgumentTypes.resource(RegistryKey.ENTITY_TYPE);
			}
			@Override
			public @NotNull EntityData<?> convert(@NotNull EntityType entityType) throws CommandSyntaxException {
				EntityData<?> entityData = EntityUtils.toSkriptEntityData(entityType);
				if (entityData == null) {
					throw ERROR_INVALID_INPUT.create(entityType.getKey().toString(), "entity type");
				}
				return entityData;
			}
		}))*/
	);

	public static @Nullable NativeArgumentData getNativeData(ClassInfo<?> classInfo) {
		NativeArgumentData nativeArgumentData = ARGUMENT_TYPE_MAPPINGS.get(classInfo.getC());
		if (nativeArgumentData != null) {
			return nativeArgumentData;
		}
		if (classInfo instanceof RegistryClassInfo<?> registryClassInfo) {
			RegistryKey<?> key = registryClassInfo.registryKey();
			if (key != null) {
				return new NativeArgumentData(ignored -> ArgumentTypes.resource(key));
			}
		}
		return null;
	}

	/*
	 * Generic Argument Handling
	 */

	private static final ArgsMessage M_INVALID_INPUT = new ArgsMessage("commands.invalid input for type");
	private static final ArgsMessage M_TOO_MANY_VALUES = new ArgsMessage("commands.too many values");
	private static final ArgsMessage M_ARGUMENT_TOO_SMALL = new ArgsMessage("commands.argument too small");
	private static final ArgsMessage M_ARGUMENT_TOO_LARGE = new ArgsMessage("commands.argument too large");

	private static final DynamicCommandExceptionType ERROR_PARSER_ERROR = new DynamicCommandExceptionType(
		input -> new LiteralMessage((String) input));
	private static final Dynamic2CommandExceptionType ERROR_INVALID_INPUT = new Dynamic2CommandExceptionType(
		(input, type) -> new LiteralMessage(M_INVALID_INPUT.toString(input, type)));
	private static final DynamicCommandExceptionType ERROR_TOO_MANY_VALUES = new DynamicCommandExceptionType(
		type -> new LiteralMessage(M_TOO_MANY_VALUES.toString(type)));
	private static final Dynamic2CommandExceptionType ERROR_ARGUMENT_TOO_SMALL = new Dynamic2CommandExceptionType(
		(expected, provided) -> new LiteralMessage(M_ARGUMENT_TOO_SMALL.toString(expected, provided)));
	private static final Dynamic2CommandExceptionType ERROR_ARGUMENT_TOO_LARGE = new Dynamic2CommandExceptionType(
		(expected, provided) -> new LiteralMessage(M_ARGUMENT_TOO_LARGE.toString(expected, provided)));

	protected final ArgumentData<T> argument;
	protected final ArgumentType<String> stringType;

	public ScriptArgumentType(@NotNull ArgumentData<T> argument, @NotNull ArgumentType<String> stringType) {
		this.argument = argument;
		this.stringType = stringType;
	}

	@Override
	public @NotNull Object parse(@NotNull StringReader reader) throws CommandSyntaxException {
		throw new UnsupportedOperationException("This should never be called. Source is required.");
	}

	@Override
	public <S> @NotNull Object parse(@NotNull StringReader reader, @NotNull S source) throws CommandSyntaxException {
		int prevCursor = reader.getCursor();
		String input = parseWithStringType(reader, source);
		assert argument.type().getParser() != null;

		Literal<T> result;
		try (ParseLogHandler logHandler = new ParseLogHandler().start()) {
			//noinspection unchecked
			result = (Literal<T>) new SkriptParser(input, SkriptParser.PARSE_LITERALS, ParseContext.COMMAND)
				.parseExpression(argument.type().getC());
			if (result != null && argument.isSingle() && !result.canBeSingle()) { // provided many values but expected one
				reader.setCursor(prevCursor);
				throw ERROR_TOO_MANY_VALUES.createWithContext(reader, argument.type().getName().getSingular());
			}
			if (result == null) {
				reader.setCursor(prevCursor);
				if (logHandler.hasError()) {
					//noinspection ConstantConditions - getError is NotNull by hasError check
					throw ERROR_PARSER_ERROR.createWithContext(reader, logHandler.getError().getMessage());
				} else {
					throw ERROR_INVALID_INPUT.createWithContext(reader, input, argument.type().getName().getSingular());
				}
			}
		}

		boolean hasMin = argument.min() != null;
		boolean hasMax = argument.max() != null;
		if (hasMin || hasMax) {
			//noinspection rawtypes
			Comparator comparator = Comparators.getComparator(argument.type().getC(), argument.type().getC());
			assert comparator != null;
			for (T element : result.getAll()) {
				//noinspection unchecked
				if (hasMin && comparator.compare(element, argument.min()) == Relation.SMALLER) {
					reader.setCursor(prevCursor);
					throw ERROR_ARGUMENT_TOO_SMALL.createWithContext(reader, argument.min(), element);
				}
				//noinspection unchecked
				if (hasMax && comparator.compare(element, argument.max()) == Relation.GREATER) {
					reader.setCursor(prevCursor);
					throw ERROR_ARGUMENT_TOO_LARGE.createWithContext(reader, argument.max(), element);
				}
			}
		}

		return argument.isSingle() ? result.getSingle() : result.getArray();
	}

	protected <S> String parseWithStringType(StringReader reader, @NotNull S source) throws CommandSyntaxException {
		return stringType.parse(reader, source);
	}

	@Override
	public @NotNull ArgumentType<String> getNativeType() {
		return getNativeStringType(stringType);
	}

	/**
	 * Internal marker for argument classes that explicitly override
	 *  {@link CustomArgumentType#listSuggestions(CommandContext, SuggestionsBuilder)}.
	 */
	@ApiStatus.Internal
	public interface SuggestionsProviderMarker { }

	/**
	 * A {@link ScriptArgumentType} that also provides custom suggestions using a {@link ClassInfo}'s {@link ClassInfo#getSupplier()}.
	 */
	public static class Suggesting<T> extends ScriptArgumentType<T> implements SuggestionsProviderMarker {

		public Suggesting(@NotNull ArgumentData<T> argument, @NotNull ArgumentType<String> stringType) {
			super(argument, stringType);
		}

		@Override
		protected <S> String parseWithStringType(StringReader reader, @NotNull S source) throws CommandSyntaxException {
			return super.parseWithStringType(reader, source)
				.replace('_', ' ');
		}

		@Override
		public @NotNull CompletableFuture<Suggestions> listSuggestions(@NotNull CommandContext context, @NotNull SuggestionsBuilder builder) {
			return listSuggestions(context, builder, FilteringMode.STARTS_WITH);
		}

		public @NotNull CompletableFuture<Suggestions> listSuggestions(@NotNull CommandContext<?> context, @NotNull SuggestionsBuilder builder,
		                                                               @NotNull FilteringMode filteringMode) {
			Supplier<Iterator<T>> supplier = argument.type().getSupplier();
			assert supplier != null;
			Iterator<T> iterator = supplier.get();
			while (iterator.hasNext()) {
				String suggestion = Classes.toString(iterator.next()).toLowerCase(Locale.ENGLISH)
					.replace(' ', '_');
				ScriptSuggestionProvider.suggest(builder, new CommandSuggestion(suggestion, null), filteringMode);
			}
			return builder.buildFuture();
		}

	}

	/**
	 * An alternative to {@link StringArgumentType#string()} that accepts all characters until reaching a whitespace character.
	 * It also accepts quoted string arguments using the same behavior.
	 * @apiNote For versions OLDER than {@code 26.4}, it is extremely important to note that, for this argument to be recognized by the client,
	 *  it must be treated as a {@link StringArgumentType#greedyString()}.
	 * Unfortunately, this comes at the cost of disabling real-time command validation for all subsequent arguments.
	 */
	public static abstract sealed class ScriptStringArgument implements CustomArgumentType<String, String>
		permits ScriptStringArgument.Pattern, ScriptStringArgument.Legacy {

		public static final boolean HAS_PATTERN_ARGUMENT = Skript.isRunningMinecraft(26, 4);

		public static ScriptStringArgument string() {
			if (HAS_PATTERN_ARGUMENT) {
				return new ScriptStringArgument.Pattern();
			}
			return new ScriptStringArgument.Legacy();
		}

		private static final class Pattern extends ScriptStringArgument {

			private static final java.util.regex.Pattern ARGUMENT_PATTERN =
				java.util.regex.Pattern.compile("\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'|\\S+");

			@Override
			public @NotNull String parse(@NotNull StringReader reader) {
				throw new UnsupportedOperationException("This should never be called. Source is required.");
			}

			@Override
			public <S> @NotNull String parse(@NotNull StringReader reader, @NotNull S source) throws CommandSyntaxException {
				String parsed = getNativeType().parse(reader, source);
				if (parsed.charAt(0) == '"' && parsed.charAt(parsed.length() - 1) == '"') {
					return parsed.substring(1, parsed.length() - 1)
						.replace("\\\"", "\"");
				}
				if (parsed.charAt(0) == '\'' && parsed.charAt(parsed.length() - 1) == '\'') {
					return parsed.substring(1, parsed.length() - 1)
						.replace("\\'", "'");
				}
				return parsed;
			}

			@Override
			public @NotNull ArgumentType<String> getNativeType() {
				try {
					Class<?> patternArgumentClass = Class.forName("net.minecraft.commands.arguments.PatternStringArgument");
					Object nmsPatternArgument = patternArgumentClass.getConstructor(java.util.regex.Pattern.class, Optional.class)
						.newInstance(ARGUMENT_PATTERN, Optional.empty());
					//noinspection unchecked
					ArgumentType<?> nativeType = (ArgumentType<String>) patternArgumentClass.getMethod("toBrigadier")
						.invoke(nmsPatternArgument);
					var apMethod = Class.forName("io.papermc.paper.command.brigadier.argument.VanillaArgumentProvider")
						.getMethod("provider");
					apMethod.setAccessible(true);
					Object ap = apMethod.invoke(null);
					var wrapMethod = ap.getClass().getDeclaredMethod("wrap", ArgumentType.class);
					wrapMethod.setAccessible(true);
					//noinspection unchecked
					return (ArgumentType<String>) wrapMethod.invoke(ap, nativeType);
				} catch (Exception e) {
					throw new RuntimeException(e);
				}
			}

		}

		private static final class Legacy extends ScriptStringArgument {

			@Override
			public @NotNull String parse(@NotNull StringReader reader) throws CommandSyntaxException {
				if (!reader.canRead()) {
					return "";
				}
				final char next = reader.peek();
				if (StringReader.isQuotedStringStart(next)) {
					reader.skip();
					return reader.readStringUntil(next);
				}
				final int start = reader.getCursor();
				while (reader.canRead() && !Character.isWhitespace(reader.peek())) {
					reader.skip();
				}
				return reader.getString().substring(start, reader.getCursor());
			}

			@Override
			public @NotNull ArgumentType<String> getNativeType() {
				return StringArgumentType.greedyString();
			}

		}

	}

	private static ArgumentType<String> getNativeStringType(ArgumentType<String> stringType) {
		if (stringType instanceof ScriptStringArgument scriptStringType) {
			return scriptStringType.getNativeType();
		}
		return stringType;
	}

	/**
	 * By returning an argument resolver, full resolution of a value can be delayed until it is actually needed.
	 * This is valuable for arguments that involve complex lookups (or whose values may not be known until execution actually occurs).
	 * @param <T> Result type of value being resolved.
	 */
	public interface ScriptArgumentResolver<T> {

		/**
		 * Resolves the input this resolver represents.
		 * @return One or more resolved values.
		 */
		T[] resolve(CommandSourceStack source) throws CommandSyntaxException;

	}

	/**
	 * A custom argument type for OfflinePlayer that also supports selectors.
	 * May return an {@link OfflinePlayer} or
	 *  {@link io.papermc.paper.command.brigadier.argument.resolvers.selector.PlayerSelectorArgumentResolver}.
	 */
	public static abstract sealed class OfflinePlayerArgument implements CustomArgumentType<Object, Object>
		permits OfflinePlayerArgument.Single, OfflinePlayerArgument.Plural {

		public static OfflinePlayerArgument create(ArgumentData<OfflinePlayer> argument, ArgumentType<String> stringType) {
			return argument.isSingle() ? new Single(stringType) : new Plural(stringType);
		}

		protected final ArgumentType<String> stringType;

		private OfflinePlayerArgument(ArgumentType<String> stringType) {
			this.stringType = stringType;
		}

		@Override
		public @NotNull Object parse(@NotNull StringReader reader) throws CommandSyntaxException {
			throw new UnsupportedOperationException("This should never be called. Source is required.");
		}

		@Override
		public <S> @NotNull Object parse(StringReader reader, @NotNull S source) throws CommandSyntaxException {
			int cursor = reader.getCursor();
			try {
				var resolver = parseOfflinePlayer(stringType.parse(reader, source));
				if (resolver != null) {
					return resolver;
				}
			} catch (CommandSyntaxException ignored) { }
			reader.setCursor(cursor);
			return getPlayerType().parse(reader, source);
		}

		protected abstract @Nullable ScriptArgumentResolver<OfflinePlayer> parseOfflinePlayer(String input);

		protected abstract ArgumentType<?> getPlayerType();

		private static final class Single extends OfflinePlayerArgument {

			private Single(ArgumentType<String> stringType) {
				super(stringType);
			}

			@Override
			protected @Nullable ScriptArgumentResolver<OfflinePlayer> parseOfflinePlayer(String input) {
				if (OfflinePlayerClassInfo.isValidInput(input)) {
					return ignored -> new OfflinePlayer[]{OfflinePlayerClassInfo.parseValidated(input)};
				}
				return null;
			}

			@Override
			protected ArgumentType<?> getPlayerType() {
				return ArgumentTypes.player();
			}

			@Override
			public @NotNull ArgumentType<Object> getNativeType() {
				//noinspection unchecked
				return (ArgumentType<Object>) getPlayerType();
			}

		}

		private static final class Plural extends OfflinePlayerArgument implements SuggestionsProviderMarker {

			Plural(ArgumentType<String> stringType) {
				super(stringType);
			}

			@Override
			protected @Nullable ScriptArgumentResolver<OfflinePlayer> parseOfflinePlayer(String fullInput) {
				String[] inputs;
				try (ParseLogHandler logHandler = new ParseLogHandler().start()) {
					//noinspection unchecked
					Literal<String> literal = (Literal<String>) new SkriptParser(fullInput, SkriptParser.PARSE_LITERALS, ParseContext.COMMAND)
						.parseExpressionList(logHandler, String.class);
					if (literal == null) {
						return null;
					}
					inputs = literal.getArray();
				}
				for (String input : inputs) {
					if (!OfflinePlayerClassInfo.isValidInput(input)) {
						return null;
					}
				}
				return ignored -> Arrays.stream(inputs)
					.map(OfflinePlayerClassInfo::parseValidated)
					.toArray(OfflinePlayer[]::new);
			}

			@Override
			protected ArgumentType<?> getPlayerType() {
				return ArgumentTypes.players();
			}

			@Override
			public <S> @NotNull CompletableFuture<Suggestions> listSuggestions(@NotNull CommandContext<S> context,
																			   @NotNull SuggestionsBuilder builder) {
				return getPlayerType().listSuggestions(context, builder);
			}

			@Override
			public @NotNull ArgumentType<Object> getNativeType() {
				//noinspection rawtypes, unchecked
				return (ArgumentType) getNativeStringType(stringType);
			}

		}

	}

	/**
	 * An argument mapping {@link ArgumentTypes#finePosition()} to {@link Location}.
	 */
	public static final class LocationArgument implements CustomArgumentType.Converted<ScriptArgumentResolver<Location>, FinePositionResolver> {

		@Override
		public @NotNull ScriptArgumentResolver<Location> convert(@NotNull FinePositionResolver nativeType) throws CommandSyntaxException {
			return source -> new Location[]{nativeType.resolve(source).toLocation(source.getLocation().getWorld())};
		}

		@Override
		public @NotNull ArgumentType<FinePositionResolver> getNativeType() {
			return ArgumentTypes.finePosition();
		}

	}

}
