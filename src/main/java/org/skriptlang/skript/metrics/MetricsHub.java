package org.skriptlang.skript.metrics;

import ch.njol.skript.log.SkriptLogger;
import com.google.common.base.Preconditions;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.logging.Level;

/**
 * Connects {@link MetricSource}s to {@link MetricSink}s.
 * <p>
 * Each metric is wrapped with a category when its source is added. Every time a sink reads the wrapped value, it checks whether
 * the source's category is enabled, so a config reload applies at the next send. If the source's supplier throws,
 * the value is {@code null} and only the first failure of each metric is logged.
 * <p>
 * Sources and sinks can be added in any order, at any time and from any thread: every metric reaches every sink
 * exactly once.
 */
@ApiStatus.Internal
public final class MetricsHub {

	private final Predicate<@Nullable String> enabled;
	private final BiConsumer<String, Exception> log;

	// synchronize on 'this' to access these
	private final List<Metric<?>> metrics = new ArrayList<>();
	private final List<MetricSink> sinks = new ArrayList<>();
	private final Set<String> ids = new HashSet<>();

	// any metrics that failed to evaluate
	private final Set<String> failed = ConcurrentHashMap.newKeySet();

	/**
	 * @param enabled How to check whether the metrics of a category are sent
	 */
	public MetricsHub(Predicate<@Nullable String> enabled) {
		this.enabled = Preconditions.checkNotNull(enabled, "enabled cannot be null");
		this.log = MetricsHub::logFailure;
	}

	/**
	 * For testing, so failures go to {@code log} instead of the server log.
	 *
	 * @param enabled How to check whether the metrics of a category are sent
	 */
	MetricsHub(Predicate<@Nullable String> enabled, Consumer<String> log) {
		this.enabled = Preconditions.checkNotNull(enabled, "enabled cannot be null");
		Preconditions.checkNotNull(log, "log cannot be null");
		this.log = (message, exception) -> log.accept(message);
	}

	/**
	 * Adds the metrics of a source and registers them with every sink added so far.
	 *
	 * @throws IllegalArgumentException if one of the source's ids is already used, if so, none of its metrics are added
	 */
	public synchronized void addSource(MetricSource source) {
		Preconditions.checkNotNull(source, "source cannot be null");
		List<Metric<?>> sourceMetrics = source.metrics();

		Set<String> newIds = new HashSet<>();
		for (Metric<?> metric : sourceMetrics) {
			if (ids.contains(metric.id()) || !newIds.add(metric.id()))
				throw new IllegalArgumentException("Duplicate metric id: '" + metric.id() + "'");
		}
		ids.addAll(newIds);

		String category = source.category();
		for (Metric<?> metric : sourceMetrics) {
			Metric<?> wrapped = wrap(metric, category);
			metrics.add(wrapped);
			for (MetricSink sink : sinks)
				sink.register(wrapped);
		}
	}

	/**
	 * Adds a sink, and registers every metric added so far with it.
	 */
	public synchronized void addSink(MetricSink sink) {
		Preconditions.checkNotNull(sink, "sink cannot be null");
		sinks.add(sink);
		for (Metric<?> metric : metrics)
			sink.register(metric);
	}

	/**
	 * helper to wrap a metric in a check for whether its category is enabled.
	 *
	 * @param metric   The metric to wrap
	 * @param category The category it's in
	 * @param <T>      The metric's return type
	 * @return #MetricWrapped
	 */
	@Contract("_, _ -> new")
	private <T> Metric<T> wrap(Metric<T> metric, @Nullable String category) {
		String id = metric.id();
		Supplier<@Nullable T> original = metric.value();
		return metric.withValue(() -> {
			try {
				if (!enabled.test(category))
					return null;
				return original.get();
			} catch (Exception exception) {
				if (failed.add(id))
					log.accept("Metric '" + id + "' failed to evaluate.", exception);
				return null;
			}
		});
	}

	private static void logFailure(String message, Exception exception) {
		if (SkriptLogger.debug()) {
			SkriptLogger.LOGGER.log(Level.WARNING, "[Skript] " + message, exception);
		} else {
			SkriptLogger.LOGGER.warning("[Skript] " + message + ": " + exception);
		}
	}

}
