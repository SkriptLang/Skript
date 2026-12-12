package org.skriptlang.skript.bukkit.metrics;

import ch.njol.skript.SkriptConfig;
import ch.njol.skript.config.Option;
import ch.njol.skript.localization.Language;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;
import org.skriptlang.skript.bukkit.text.TextComponentParser;
import org.skriptlang.skript.metrics.Metric;
import org.skriptlang.skript.metrics.Metric.GroupedChoice;
import org.skriptlang.skript.metrics.MetricSource;

import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * The values of Skript's config options.
 */
@ApiStatus.Internal
public final class ConfigMetrics implements MetricSource {

	@Override
	public String category() {
		return "config";
	}

	@Override
	public List<Metric<?>> metrics() {
		return List.of(
			new GroupedChoice("language", defaultOrOther(Language::getName,
				SkriptConfig.language.defaultValue(), SkriptConfig.language.defaultValue(), Function.identity())),
			new GroupedChoice("update_checker", () -> new GroupedChoice.Value(
				SkriptConfig.checkForNewVersion.value().toString(),
				SkriptConfig.updateCheckInterval.value().toString())),
			new Metric.Choice("release_channel", SkriptConfig.releaseChannel::value),

			new GroupedChoice("effect_commands", () -> new GroupedChoice.Value(
				SkriptConfig.enableEffectCommands.value().toString(),
				SkriptConfig.effectCommandToken.value())),
			new Metric.Flag("effect_commands_ops", SkriptConfig.allowOpsToUseEffectCommands::value),
			new Metric.Flag("log_effect_commands", SkriptConfig.logEffectCommands::value),

			new Metric.Flag("load_default_aliases", SkriptConfig.loadDefaultAliases::value),
			new Metric.Flag("player_variable_fix", SkriptConfig.enablePlayerVariableFix::value),
			new Metric.Flag("uuids_with_players", SkriptConfig.usePlayerUUIDsInVariableNames::value),

			new GroupedChoice("date_format", defaultOrOther(() -> pattern(SkriptConfig.dateFormat.value()),
				pattern(SkriptConfig.dateFormat.defaultValue()), "default", Function.identity())),
			new GroupedChoice("log_verbosity", defaultOrOther(SkriptConfig.verbosity, ConfigMetrics::enumName)),
			new GroupedChoice("event_priority", defaultOrOther(SkriptConfig.defaultEventPriority, ConfigMetrics::enumName)),
			new Metric.Flag("cancelled_by_default", SkriptConfig.listenCancelledByDefault::value),

			new GroupedChoice("number_accuracy", defaultOrOther(SkriptConfig.numberAccuracy, String::valueOf)),
			new GroupedChoice("max_target_distance", defaultOrOther(SkriptConfig.maxTargetBlockDistance, String::valueOf)),

			new Metric.Flag("case_sensitive_functions", SkriptConfig.caseSensitive::value),
			new Metric.Flag("case_sensitive_variables", () -> !SkriptConfig.caseInsensitiveVariables.value()),

			new Metric.Flag("disable_save_warnings", SkriptConfig.disableObjectCannotBeSavedWarnings::value),
			new Metric.Flag("disable_and_or_warnings", SkriptConfig.disableMissingAndOrWarnings::value),
			new Metric.Flag("disable_starts_with_warnings",
				SkriptConfig.disableVariableStartingWithExpressionWarnings::value),
			new Metric.Flag("soft_api_exceptions", SkriptConfig.apiSoftExceptions::value),

			new Metric.Choice("parse_links",
				() -> TextComponentParser.instance().linkParseMode().name().toLowerCase(Locale.ENGLISH)),
			new Metric.Flag("color_reset_codes", SkriptConfig.colorResetCodes::value),
			new GroupedChoice("parse_time_warning_threshold", defaultOrOther(
				SkriptConfig.longParseTimeWarningThreshold::value,
				SkriptConfig.longParseTimeWarningThreshold.defaultValue(), "disabled", String::valueOf))
		);
	}

	/**
	 * An option's value grouped by whether it is the default: the group is the default's own label,
	 * or {@code "other"}, and the value is the option's current value.
	 */
	private static <T> Supplier<GroupedChoice.Value> defaultOrOther(Option<T> option, Function<T, String> format) {
		return defaultOrOther(option::value, option.defaultValue(), format.apply(option.defaultValue()), format);
	}

	/**
	 * @param value the current value
	 * @param defaultValue the default value
	 * @param defaultLabel the group for the default value
	 * @param format turns a value into the label sent for it
	 */
	private static <T> Supplier<GroupedChoice.Value> defaultOrOther(Supplier<@Nullable T> value, @Nullable T defaultValue,
																	String defaultLabel, Function<@Nullable T, String> format) {
		return () -> {
			T current = value.get();
			String group = Objects.equals(current, defaultValue) ? defaultLabel : "other";
			return new GroupedChoice.Value(group, String.valueOf(format.apply(current)));
		};
	}

	private static String enumName(Enum<?> value) {
		return value.name().toLowerCase(Locale.ENGLISH).replace('_', ' ');
	}

	private static String pattern(DateFormat format) {
		return ((SimpleDateFormat) format).toPattern();
	}

}
