package org.skriptlang.skript.metrics;

import org.jetbrains.annotations.ApiStatus;

/**
 * Sends metrics to one statistics service, such as bStats.
 * This is what's in charge of the service-specific implementations.
 * @see org.skriptlang.skript.bukkit.metrics.BStatsSink
 */
@ApiStatus.Internal
public interface MetricSink {

	/**
	 * Called once for each metric.
	 * The sink should read {@link Metric#value()} only when it sends its data.
	 *
	 * @param metric the metric to send from now on
	 */
	void register(Metric<?> metric);

}
