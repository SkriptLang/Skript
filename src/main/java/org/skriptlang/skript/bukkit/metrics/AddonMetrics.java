package org.skriptlang.skript.bukkit.metrics;

import ch.njol.skript.Skript;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.ApiStatus;
import org.skriptlang.skript.addon.SkriptAddon;
import org.skriptlang.skript.metrics.Metric;
import org.skriptlang.skript.metrics.MetricSource;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The addons installed and their versions.
 * <p>
 * Only addons that allow it through {@link SkriptAddon#shareInMetrics()} are named.
 * The others are counted together as {@code "other"}, without their names or versions.
 */
@ApiStatus.Internal
public final class AddonMetrics implements MetricSource {

	@Override
	public String category() {
		return "addons";
	}

	@Override
	public List<Metric<?>> metrics() {
		return List.of(
			new Metric.NamedChoices("addon_versions", () -> {
				Map<String, String> versions = new HashMap<>();
				for (SkriptAddon addon : Skript.instance().addons()) {
					if (addon.sharesInMetrics()) {
						versions.put(addon.name(), version(addon));
					} else {
						versions.put("other", "unlisted");
					}
				}
				return versions;
			})
		);
	}

	/**
	 * @return the version of the plugin that registered {@code addon},
	 * or {@code "unknown"} if it wasn't registered from a plugin
	 */
	private static String version(SkriptAddon addon) {
		try {
			return JavaPlugin.getProvidingPlugin(addon.source()).getPluginMeta().getVersion();
		} catch (IllegalArgumentException e) {
			return "unknown";
		}
	}

}
