package org.skriptlang.skript.metrics;

import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * A group of related metrics, added to a {@link MetricsHub} together.
 */
@ApiStatus.Internal
public interface MetricSource {

	/**
	 * @return the category whose switch controls these metrics, such as {@code "config"},
	 * or {@code null} if they are always sent
	 */
	@Nullable String category();

	/**
	 * Called once, when the source is added to a hub.
	 *
	 * @return the metrics of this source
	 */
	List<Metric<?>> metrics();

}
