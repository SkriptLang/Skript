package org.skriptlang.skript.metrics;

import com.google.common.base.Preconditions;
import org.jetbrains.annotations.ApiStatus;

import java.util.Arrays;
import java.util.function.LongFunction;

/**
 * Represents different ranges that a number falls in, so numbers can be shown as a few ranges instead of every exact value.
 * For example, {@code Buckets.of(1, 10, 50)} names the ranges {@code "<1"}, {@code "1-9"}, {@code "10-49"}
 * and {@code "50+"}.
 * <p>
 * Use it as the {@link Metric.Distribution#bucket() bucket} of a distribution,
 * or as the group of a {@link Metric.GroupedChoice}.
 */
@ApiStatus.Internal
public final class Buckets implements LongFunction<String> {

	private final long[] bounds;
	private final String[] labels;

	/**
	 * @param bounds range boundaries, strictly ascending
	 * @return the ranges between {@code bounds}
	 * @throws IllegalArgumentException if {@code bounds} is empty or not strictly ascending
	 */
	public static Buckets of(long... bounds) {
		Preconditions.checkNotNull(bounds, "bounds cannot be null");
		Preconditions.checkArgument(bounds.length > 0, "at least one bound is required");
		long[] copy = bounds.clone();
		for (int i = 1; i < copy.length; i++) {
			if (copy[i - 1] >= copy[i])
				throw new IllegalArgumentException("bounds must be strictly ascending: " + Arrays.toString(copy));
		}
		return new Buckets(copy);
	}

	private Buckets(long[] bounds) {
		this.bounds = bounds;
		labels = new String[bounds.length + 1];
		labels[0] = "<" + bounds[0];
		for (int i = 1; i < bounds.length; i++) {
			long low = bounds[i - 1];
			long high = bounds[i] - 1;
			labels[i] = low == high ? String.valueOf(low) : low + "-" + high;
		}
		labels[bounds.length] = bounds[bounds.length - 1] + "+";
	}

	/**
	 * @param value the number to place
	 * @return the name of the range {@code value} falls in
	 */
	@Override
	public String apply(long value) {
		int index = Arrays.binarySearch(bounds, value);
		// binarySearch returns -(insertion point) - 1 if it doesn't find the exact match
		// so -index - 1 reverts that to get the insertion point.
		return labels[index >= 0 ? index + 1 : -index - 1];
	}

}
