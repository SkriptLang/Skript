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
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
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
	@SuppressWarnings("removal") // case-insensitive commands is reported until it is removed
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
				SkriptConfig.longParseTimeWarningThreshold.defaultValue(), "disabled", String::valueOf)),

			new Metric.Flag("disable_colon_warnings", SkriptConfig.disableColonInVariableWarnings::value),
			new Metric.Flag("disable_unreachable_warnings", SkriptConfig.disableUnreachableCodeWarnings::value),

			new Metric.Flag("compress_backups", SkriptConfig.compressBackups::value),
			new GroupedChoice("changes_until_save", defaultOrOther(SkriptConfig.variableChangesUntilSave, String::valueOf)),

			new Metric.Flag("timings", SkriptConfig.enableTimings::value),
			new Metric.Flag("lenient_text_arguments", SkriptConfig.enableLenientStringArguments::value),
			new Metric.Flag("legacy_tab_completion", SkriptConfig.enableLegacyTabCompletion::value),
			new Metric.Flag("type_properties", SkriptConfig.useTypeProperties::value),
			new Metric.Flag("functions_before_definitions", SkriptConfig.allowFunctionsBeforeDefs::value),
			new Metric.Flag("functions_missing_parameters", SkriptConfig.executeFunctionsWithMissingParams::value),
			new Metric.Flag("case_insensitive_commands", SkriptConfig.caseInsensitiveCommands::value),
			new Metric.Flag("simplify_syntax", SkriptConfig.simplifySyntaxesOnParse::value),
			new Metric.Choice("script_loader_threads", SkriptConfig.scriptLoaderThreadSize::value),

			new Metric.Flag("keep_configs_loaded", SkriptConfig.keepConfigsLoaded::value),
			new Metric.Flag("addon_safety_checks", SkriptConfig.addonSafetyChecks::value),
			new Metric.Flag("unsafe_platforms", SkriptConfig.allowUnsafePlatforms::value),
			new Metric.NameSet("disabled_hooks", ConfigMetrics::disabledHooks),

			new Metric.NameSet("safe_tags", () -> new TreeSet<>(Arrays.asList(SkriptConfig.safeTags.value()))),
			new GroupedChoice("player_name_pattern", defaultOrOther(() -> SkriptConfig.playerNameRegexPattern.value().pattern(),
				SkriptConfig.playerNameRegexPattern.defaultValue().pattern(), "default", Function.identity())),

			new Metric.Flag("script_metrics_enabled", SkriptConfig.metricsScripts::value),
			new Metric.Flag("addon_metrics_enabled", SkriptConfig.metricsAddons::value),

			new GroupedChoice("runtime_errors_frame_duration",
				defaultOrOther(SkriptConfig.runtimeErrorFrameDuration, String::valueOf)),
			new GroupedChoice("runtime_errors_total_errors",
				defaultOrOther(SkriptConfig.runtimeErrorLimitTotal, String::valueOf)),
			new GroupedChoice("runtime_errors_total_warnings",
				defaultOrOther(SkriptConfig.runtimeWarningLimitTotal, String::valueOf)),
			new GroupedChoice("runtime_errors_line_errors",
				defaultOrOther(SkriptConfig.runtimeErrorLimitLine, String::valueOf)),
			new GroupedChoice("runtime_errors_line_warnings",
				defaultOrOther(SkriptConfig.runtimeWarningLimitLine, String::valueOf)),
			new GroupedChoice("runtime_errors_error_spam_limit",
				defaultOrOther(SkriptConfig.runtimeErrorLimitLineTimeout, String::valueOf)),
			new GroupedChoice("runtime_errors_warning_spam_limit",
				defaultOrOther(SkriptConfig.runtimeWarningLimitLineTimeout, String::valueOf)),
			new GroupedChoice("runtime_errors_error_timeout",
				defaultOrOther(SkriptConfig.runtimeErrorTimeoutDuration, String::valueOf)),
			new GroupedChoice("runtime_errors_warning_timeout",
				defaultOrOther(SkriptConfig.runtimeWarningTimeoutDuration, String::valueOf))
		);
	}

	/**
	 * @return the plugins whose hooks are disabled in the config
	 */
	private static Set<String> disabledHooks() {
		Set<String> disabled = new TreeSet<>();
		if (SkriptConfig.disableHookVault.value())
			disabled.add("vault");
		if (SkriptConfig.disableHookGriefPrevention.value())
			disabled.add("grief prevention");
		if (SkriptConfig.disableHookPreciousStones.value())
			disabled.add("precious stones");
		if (SkriptConfig.disableHookResidence.value())
			disabled.add("residence");
		if (SkriptConfig.disableHookWorldGuard.value())
			disabled.add("worldguard");
		return disabled;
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
