package org.skriptlang.skript.bukkit.metrics;

import org.bstats.bukkit.Metrics;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;
import org.skriptlang.skript.metrics.MetricsHub;

import java.util.Map;

/**
 * Sets up Skript's metrics
 */
@ApiStatus.Internal
public final class BukkitMetrics {

	/**
	 * bStats chart ids for metrics whose existing chart id isn't the camelCase form of the metric's id.
	 * <p>
	 * New metrics should use their id converted to camelCase for the chart name.
	 * If that differs, or when renaming a metric, add an entry to keep its existing chart.
	 */
	static final Map<String, String> CHART_IDS = Map.ofEntries(
		// versions
		Map.entry("skript_version", "drilldownPluginVersion"),
		Map.entry("minecraft_version", "drilldownMinecraftVersion"),
		// config
		Map.entry("language", "drilldownPluginLanguage"),
		Map.entry("update_checker", "drilldownUpdateChecker"),
		Map.entry("effect_commands", "drilldownEffectCommands"),
		Map.entry("date_format", "drilldownDateFormat"),
		Map.entry("log_verbosity", "drilldownLogVerbosity"),
		Map.entry("event_priority", "drilldownPluginPriority"),
		Map.entry("number_accuracy", "drilldownNumberAccuracy"),
		Map.entry("max_target_distance", "drilldownMaxTargetDistance"),
		Map.entry("parse_time_warning_threshold", "drilldownParsetimeWarningThreshold")
	);

	private static volatile @Nullable MetricsHub hub;

	private BukkitMetrics() {}

	/**
	 * Creates the hub, adds Skript's sources to it, and sends them to bStats.
	 * Call once before scripts load.
	 *
	 * @param bstats Skript's bStats instance
	 * @return the hub, which sources can still be added to later
	 */
	public static MetricsHub setup(Metrics bstats) {
		MetricsHub hub = new MetricsHub(BukkitMetrics::isEnabled);
		hub.addSource(new VersionMetrics());
		hub.addSource(new ConfigMetrics());
		// TODO add ScriptUsageMetrics and AddonMetrics here once written
		hub.addSink(new BStatsSink(bstats::addCustomChart, CHART_IDS));
		BukkitMetrics.hub = hub;
		return hub;
	}

	/**
	 * @return the hub, or @code null} before {@link #setup(Metrics)}
	 */
	public static @Nullable MetricsHub hub() {
		return hub;
	}

	/**
	 * @param category a source's category, or {@code null} for metrics that are always sent
	 * @return whether metrics of that category are sent
	 */
	private static boolean isEnabled(@Nullable String category) {
		// TODO read the metrics.* config options (step 6); everything is on until they exist
		return true;
	}

}
