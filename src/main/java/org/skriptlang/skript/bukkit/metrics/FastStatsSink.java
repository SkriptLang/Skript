package org.skriptlang.skript.bukkit.metrics;

import ch.njol.skript.log.SkriptLogger;
import com.google.common.base.Preconditions;
import dev.faststats.FastStatsContext;
import dev.faststats.bukkit.FastStatsBukkit;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;
import org.skriptlang.skript.metrics.Metric;
import org.skriptlang.skript.metrics.MetricSink;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Sends metrics to FastStats, as one data source per metric.
 * A metric's data source id is its id, unless the id table given to the constructor names another one.
 * <p>
 */
@ApiStatus.Internal
public final class FastStatsSink implements MetricSink {

	private final Map<String, String> sourceIds;
	private final Set<String> skipped;

	// synchronize on 'this' to access these
	private final List<dev.faststats.data.Metric<?>> metrics = new ArrayList<>();
	private @Nullable FastStatsContext context;
	private boolean started;

	/**
	 * @param sourceIds FastStats data source ids for metrics whose data source id isn't their own id
	 * @param skipped ids of metrics not to send to FastStats
	 */
	public FastStatsSink(Map<String, String> sourceIds, Set<String> skipped) {
		this.sourceIds = Map.copyOf(Preconditions.checkNotNull(sourceIds, "sourceIds cannot be null"));
		this.skipped = Set.copyOf(Preconditions.checkNotNull(skipped, "skipped cannot be null"));
	}

	@Override
	public synchronized void register(Metric<?> metric) {
		if (started) {
			SkriptLogger.LOGGER.warning("[Skript] Metric '" + metric.id() + "' was added after FastStats started, "
				+ "so it is not sent to FastStats.");
			return;
		}
		if (skipped.contains(metric.id()))
			return;
		String id = sourceIds.getOrDefault(metric.id(), metric.id());
		metrics.add(switch (metric) {
			case Metric.Choice m -> dev.faststats.data.Metric.string(id, () -> m.value().get());
			case Metric.GroupedChoice m -> dev.faststats.data.Metric.string(id, () -> groupedChoice(m.value().get()));
			case Metric.NamedChoices m -> dev.faststats.data.Metric.stringMap(id, () -> namedChoices(m.value().get()));
			case Metric.Flag m -> dev.faststats.data.Metric.bool(id, () -> m.value().get());
			case Metric.NameSet m -> dev.faststats.data.Metric.stringArray(id, () -> nameSet(m.value().get()));
			case Metric.NamedCounts m -> dev.faststats.data.Metric.numberMap(id, () -> counts(m.value().get()));
			case Metric.ValueOverTime m -> dev.faststats.data.Metric.number(id, () -> m.value().get());
			case Metric.ValuesOverTime m -> dev.faststats.data.Metric.numberMap(id, () -> counts(m.value().get()));
			case Metric.Distribution m -> dev.faststats.data.Metric.numberArray(id, () -> distribution(m.value().get()));
		});
	}

	/**
	 * Starts sending every metric registered so far to FastStats.
	 * Call once, after the plugin has enabled.
	 *
	 * @param plugin the plugin sending the metrics
	 * @param token the FastStats project's token
	 * @throws IllegalStateException if FastStats was already started
	 */
	public synchronized void start(Plugin plugin, String token) {
		Preconditions.checkNotNull(plugin, "plugin cannot be null");
		Preconditions.checkNotNull(token, "token cannot be null");
		Preconditions.checkState(!started, "FastStats was already started");
		started = true;
		FastStatsContext context = FastStatsBukkit.builder(plugin)
			.token(token)
			.metrics(factory -> {
				for (dev.faststats.data.Metric<?> metric : metrics)
					factory.addMetric(metric);
				return factory.create();
			})
			.build();
		context.ready();
		this.context = context;
	}

	/**
	 * Stops sending metrics to FastStats. Does nothing if it wasn't started.
	 */
	public synchronized void shutdown() {
		if (context != null) {
			context.shutdown();
			context = null;
		}
	}

	/**
	 * @return the group and the value, split by {@code " » "} so the dashboard can show the value inside its group
	 */
	static @Nullable String groupedChoice(Metric.GroupedChoice.@Nullable Value value) {
		if (value == null)
			return null;
		return value.group() + " » " + value.value();
	}

	/**
	 * @return the choices, skipping {@code null} names and values
	 */
	static @Nullable Map<String, String> namedChoices(@Nullable Map<String, String> choices) {
		if (choices == null)
			return null;
		Map<String, String> result = new HashMap<>();
		for (Map.Entry<String, String> entry : choices.entrySet()) {
			if (entry.getKey() != null && entry.getValue() != null)
				result.put(entry.getKey(), entry.getValue());
		}
		return result;
	}

	/**
	 * @return the names, skipping {@code null} names
	 */
	static String @Nullable [] nameSet(@Nullable Set<String> names) {
		if (names == null)
			return null;
		return names.stream()
			.filter(name -> name != null)
			.toArray(String[]::new);
	}

	/**
	 * @return the counts, skipping {@code null} names and counts
	 */
	static @Nullable Map<String, Long> counts(@Nullable Map<String, Long> counts) {
		if (counts == null)
			return null;
		Map<String, Long> result = new HashMap<>();
		for (Map.Entry<String, Long> entry : counts.entrySet()) {
			if (entry.getKey() != null && entry.getValue() != null)
				result.put(entry.getKey(), entry.getValue());
		}
		return result;
	}

	/**
	 * @return the values themselves: charts sort them into ranges with filters, so the ranges can change without a release
	 */
	static Number @Nullable [] distribution(long @Nullable [] values) {
		if (values == null)
			return null;
		Number[] result = new Number[values.length];
		for (int i = 0; i < values.length; i++)
			result[i] = values[i];
		return result;
	}

}
