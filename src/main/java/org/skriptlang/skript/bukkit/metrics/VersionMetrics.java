package org.skriptlang.skript.bukkit.metrics;

import ch.njol.skript.Skript;
import ch.njol.skript.SkriptUpdater;
import ch.njol.skript.util.Version;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;
import org.skriptlang.skript.metrics.Metric;
import org.skriptlang.skript.metrics.MetricSource;

import java.util.List;

/**
 * The Skript and Minecraft versions, and the build flavor. Always sent.
 */
@ApiStatus.Internal
public final class VersionMetrics implements MetricSource {

	@Override
	public @Nullable String category() {
		return null;
	}

	@Override
	public List<Metric<?>> metrics() {
		return List.of(
			new Metric.GroupedChoice("skript_version", () -> majorMinor(Skript.getVersion())),
			new Metric.GroupedChoice("minecraft_version", () -> majorMinor(Skript.getMinecraftVersion())),
			new Metric.Choice("build_flavor", () -> {
				SkriptUpdater updater = Skript.getInstance().getUpdater();
				return updater != null ? updater.getCurrentRelease().flavor : "unknown";
			})
		);
	}

	/**
	 * @return the version grouped by its major and minor version, such as {@code "2.18"} and {@code "2.18.0"}
	 */
	private static Metric.GroupedChoice.Value majorMinor(Version version) {
		return new Metric.GroupedChoice.Value(version.getMajor() + "." + version.getMinor(), version.toString());
	}

}
