package org.skriptlang.skript.bukkit.metrics;

import ch.njol.skript.Skript;
import ch.njol.skript.SkriptConfig;
import org.bstats.bukkit.Metrics;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;
import org.skriptlang.skript.metrics.MetricsHub;

import java.util.Map;
import java.util.Set;

/**
 * Sets up Skript's metrics
 */
@ApiStatus.Internal
public final class BukkitMetrics {

	/**
	 * bStats chart ids for the charts Skript sent before its metrics used snake_case ids.
	 * <p>
	 * New metrics don't need an entry since their chart id is the metric's id.
	 * When renaming one of these metrics, change its key here so that it keeps its chart.
	 */
	static final Map<String, String> CHART_IDS = Map.ofEntries(
		// versions
		Map.entry("skript_version", "drilldownPluginVersion"),
		Map.entry("minecraft_version", "drilldownMinecraftVersion"),
		Map.entry("build_flavor", "buildFlavor"),
		// config
		Map.entry("language", "drilldownPluginLanguage"),
		Map.entry("update_checker", "drilldownUpdateChecker"),
		Map.entry("release_channel", "releaseChannel"),
		Map.entry("effect_commands", "drilldownEffectCommands"),
		Map.entry("effect_commands_ops", "effectCommandsOps"),
		Map.entry("log_effect_commands", "logEffectCommands"),
		Map.entry("load_default_aliases", "loadDefaultAliases"),
		Map.entry("player_variable_fix", "playerVariableFix"),
		Map.entry("uuids_with_players", "uuidsWithPlayers"),
		Map.entry("date_format", "drilldownDateFormat"),
		Map.entry("log_verbosity", "drilldownLogVerbosity"),
		Map.entry("event_priority", "drilldownPluginPriority"),
		Map.entry("cancelled_by_default", "cancelledByDefault"),
		Map.entry("number_accuracy", "drilldownNumberAccuracy"),
		Map.entry("max_target_distance", "drilldownMaxTargetDistance"),
		Map.entry("case_sensitive_functions", "caseSensitiveFunctions"),
		Map.entry("case_sensitive_variables", "caseSensitiveVariables"),
		Map.entry("disable_save_warnings", "disableSaveWarnings"),
		Map.entry("disable_and_or_warnings", "disableAndOrWarnings"),
		Map.entry("disable_starts_with_warnings", "disableStartsWithWarnings"),
		Map.entry("soft_api_exceptions", "softApiExceptions"),
		Map.entry("parse_links", "parseLinks"),
		Map.entry("color_reset_codes", "colorResetCodes"),
		Map.entry("parse_time_warning_threshold", "drilldownParsetimeWarningThreshold")
	);

	/**
	 * FastStats data source ids for metrics whose id FastStats doesn't allow as a data source id.
	 */
	static final Map<String, String> FASTSTATS_IDS = Map.of(
		"language", "skript_language"
	);

	/**
	 * Metrics not sent to FastStats, because FastStats already collects them itself.
	 */
	static final Set<String> FASTSTATS_SKIPPED = Set.of(
		"minecraft_version" // FastStats's game_version
	);

	private static final int BSTATS_ID = 722;
	private static final String FASTSTATS_TOKEN = "dd1e3a6675d3499992234cdca995946d";

	private static volatile @Nullable MetricsHub hub;
	private static volatile @Nullable FastStatsSink fastStats;
	private static @Nullable Metrics bstats;

	private BukkitMetrics() {}

	/**
	 * Creates the hub, adds Skript's sources to it, and sends them to bStats and FastStats.
	 * Call once, after Skript has enabled and before scripts load.
	 *
	 * @param plugin Skript's plugin instance
	 * @return the hub, which sources can still be added to later
	 */
	public static MetricsHub setup(Plugin plugin) {
		MetricsHub hub = new MetricsHub(BukkitMetrics::isEnabled);
		hub.addSource(new VersionMetrics());
		hub.addSource(new ConfigMetrics());
		hub.addSource(new ScriptUsageMetrics());
		hub.addSource(new AddonMetrics());

		bstats = new Metrics(plugin, BSTATS_ID);
		hub.addSink(new BStatsSink(bstats::addCustomChart, CHART_IDS));

		try {
			FastStatsSink fastStats = new FastStatsSink(FASTSTATS_IDS, FASTSTATS_SKIPPED);
			hub.addSink(fastStats);
			fastStats.start(plugin, FASTSTATS_TOKEN);
			BukkitMetrics.fastStats = fastStats;
		} catch (Exception e) {
			Skript.exception(e, "Failed to initialize fast-stats. No metrics will be sent.");
		}
		BukkitMetrics.hub = hub;
		return hub;
	}

	/**
	 * Stops sending metrics to FastStats. Call when Skript disables.
	 */
	public static void shutdown() {
		FastStatsSink fastStats = BukkitMetrics.fastStats;
		if (fastStats != null)
			fastStats.shutdown();
		if (bstats != null)
			bstats.shutdown();
	}

	/**
	 * @return the hub, or {@code null} before {@link #setup(Plugin)}
	 */
	public static @Nullable MetricsHub hub() {
		return hub;
	}

	/**
	 * @param category a source's category, or {{@code null} for metrics that are always sent
	 * @return whether metrics of that category are sent
	 */
	private static boolean isEnabled(@Nullable String category) {
		if (!SkriptConfig.metricsEnabled.value())
			return false;
		if (category == null)
			return true;
		return switch (category) {
			case "config" -> SkriptConfig.metricsConfig.value();
			case "scripts" -> SkriptConfig.metricsScripts.value();
			case "addons" -> SkriptConfig.metricsAddons.value();
			default -> false;
		};
	}

}
