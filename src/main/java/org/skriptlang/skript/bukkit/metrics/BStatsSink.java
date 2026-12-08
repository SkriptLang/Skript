package org.skriptlang.skript.bukkit.metrics;

import com.google.common.base.Preconditions;
import com.google.common.primitives.Ints;
import org.bstats.charts.AdvancedPie;
import org.bstats.charts.CustomChart;
import org.bstats.charts.DrilldownPie;
import org.bstats.charts.MultiLineChart;
import org.bstats.charts.SimplePie;
import org.bstats.charts.SingleLineChart;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;
import org.skriptlang.skript.metrics.Metric;
import org.skriptlang.skript.metrics.MetricSink;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.LongFunction;

/**
 * Sends metrics to bStats, as one custom chart per metric.
 * <p>
 * A metric's chart id is its id in camelCase ({@code experiments_used} becomes {@code experimentsUsed}),
 * unless the id table given to the constructor names another one.
 */
@ApiStatus.Internal
public final class BStatsSink implements MetricSink {

	private final Consumer<CustomChart> addChart;
	private final Map<String, String> chartIds;
	private final Set<String> usedChartIds = new HashSet<>();

	/**
	 * @param addChart adds a chart to bStats, normally {@code metrics::addCustomChart}
	 * @param chartIds bStats chart ids for neutral ids that don't follow the camelCase rule
	 */
	public BStatsSink(Consumer<CustomChart> addChart, Map<String, String> chartIds) {
		this.addChart = Preconditions.checkNotNull(addChart, "addChart cannot be null");
		this.chartIds = Map.copyOf(Preconditions.checkNotNull(chartIds, "chartIds cannot be null"));
	}

	/**
	 * @throws IllegalArgumentException if another metric already uses the same bStats chart id
	 */
	@Override
	public void register(Metric<?> metric) {
		String chartId = chartIds.getOrDefault(metric.id(), camelCase(metric.id()));
		if (!usedChartIds.add(chartId))
			throw new IllegalArgumentException("Duplicate bStats chart id '" + chartId + "' for metric '" + metric.id() + "'");
		addChart.accept(switch (metric) {
			case Metric.Choice m -> new SimplePie(chartId, () -> m.value().get());
			case Metric.GroupedChoice m -> new DrilldownPie(chartId, () -> groupedChoice(m.value().get()));
			case Metric.Flag m -> new SimplePie(chartId, () -> flag(m.value().get()));
			case Metric.NameSet m -> new AdvancedPie(chartId, () -> nameSet(m.value().get()));
			case Metric.NamedCounts m -> new AdvancedPie(chartId, () -> counts(m.value().get()));
			case Metric.ValueOverTime m -> new SingleLineChart(chartId, () -> valueOverTime(m.value().get()));
			case Metric.ValuesOverTime m -> new MultiLineChart(chartId, () -> counts(m.value().get()));
			case Metric.Distribution m -> new AdvancedPie(chartId, () -> distribution(m.value().get(), m.bucket()));
		});
	}

	/**
	 * @return {@code id} in camelCase: {@code experiments_used} becomes {@code experimentsUsed}
	 */
	static String camelCase(String id) {
		StringBuilder builder = new StringBuilder(id.length());
		boolean upper = false;
		for (int i = 0; i < id.length(); i++) {
			char c = id.charAt(i);
			if (c == '_') {
				upper = true;
			} else {
				builder.append(upper ? Character.toUpperCase(c) : c);
				upper = false;
			}
		}
		return builder.toString();
	}

	static @Nullable Map<String, Map<String, Integer>> groupedChoice(Metric.GroupedChoice.@Nullable Value value) {
		if (value == null)
			return null;
		return Map.of(value.group(), Map.of(value.value(), 1));
	}

	static @Nullable String flag(@Nullable Boolean value) {
		return value == null ? null : value.toString();
	}

	/**
	 * @return each name with a count of 1, skipping {@code null} names
	 */
	static @Nullable Map<String, Integer> nameSet(@Nullable Set<String> names) {
		if (names == null)
			return null;
		Map<String, Integer> result = new HashMap<>();
		for (String name : names) {
			if (name != null)
				result.put(name, 1);
		}
		return result;
	}

	/**
	 * @return the counts, clamped to int range, skipping {@code null} names and counts
	 */
	static @Nullable Map<String, Integer> counts(@Nullable Map<String, Long> counts) {
		if (counts == null)
			return null;
		Map<String, Integer> result = new HashMap<>();
		for (Map.Entry<String, Long> entry : counts.entrySet()) {
			if (entry.getKey() != null && entry.getValue() != null)
				result.put(entry.getKey(), Ints.saturatedCast(entry.getValue()));
		}
		return result;
	}

	/**
	 * @return the value clamped to int range, or 0 for {@code null}, which bStats skips
	 * (its line chart can't take {@code null})
	 */
	static int valueOverTime(@Nullable Long value) {
		return value == null ? 0 : Ints.saturatedCast(value);
	}

	/**
	 * @return how many values fall in each bucket
	 */
	static @Nullable Map<String, Integer> distribution(long @Nullable [] values, LongFunction<String> bucket) {
		if (values == null)
			return null;
		Map<String, Integer> result = new HashMap<>();
		for (long value : values)
			result.merge(bucket.apply(value), 1, Integer::sum);
		return result;
	}

}
