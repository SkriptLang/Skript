package org.skriptlang.skript.metrics;

import com.google.common.base.Preconditions;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Contract;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.Set;
import java.util.function.LongFunction;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * A common interface to supply metrics to an arbitrary consumer (bstats, faststats, etc)
 * <p>
 * These metrics represent common types of metric, but their actual display on the consumer may
 * vary and will have different implementations.
 * <p>
 * The value is read each time a consumer sends its data, which may happen on any thread, so suppliers must be
 * thread-safe and cheap. If a supplier returns null, that's interpreted as 'don't send anything'. Suppliers of collections
 * and arrays should always return a new object or a copy.
 *
 * @param <T> the type of the value
 */
@ApiStatus.Internal
public sealed interface Metric<T> permits Metric.Choice, Metric.GroupedChoice, Metric.NamedChoices, Metric.Flag,
	Metric.NameSet, Metric.NamedCounts, Metric.ValueOverTime, Metric.ValuesOverTime, Metric.Distribution {

	/**
	 * @return the id of this metric in lowercase snake case
	 */
	String id();

	/**
	 * @return the supplier of this metric's current value, which can return {@code null} to send nothing
	 */
	Supplier<@Nullable T> value();

	/**
	 * @param valueSupplier the supplier the copy reads its value from
	 * @return a copy of this metric with the same id and settings, but reading its value from {@code valueSupplier}
	 */
	@Contract("_ -> new")
	Metric<T> withValue(Supplier<@Nullable T> valueSupplier);

	Pattern ID_PATTERN = Pattern.compile("[a-z][a-z0-9_]*");

	private static void checkId(String id) {
		Preconditions.checkNotNull(id, "id cannot be null");
		if (!ID_PATTERN.matcher(id).matches())
			throw new IllegalArgumentException("Metric id must be lowercase snake_case: '" + id + "'");
	}

	/**
	 * One value out of several possible ones, such as the release channel.
	 * Shows how servers split between the values.
	 */
	record Choice(String id, Supplier<@Nullable String> value) implements Metric<String> {

		public Choice {
			Metric.checkId(id);
			Preconditions.checkNotNull(value, "value cannot be null");
		}

		@Override
		@Contract("_ -> new")
		public Choice withValue(Supplier<@Nullable String> valueSupplier) {
			return new Choice(id, valueSupplier);
		}
	}

	/**
	 * A {@link Choice} with two levels: a broad group, and the exact value within it.
	 * For example, the Skript version grouped by major and minor version,
	 * or an option's value grouped by whether it is the default.
	 * The group doesn't have to be derived from the value, it can be a related setting.
	 */
	record GroupedChoice(String id, Supplier<@Nullable Value> value) implements Metric<GroupedChoice.Value> {

		/**
		 * @param group the broad group, such as {@code "2.18"}
		 * @param value the exact value within the group, such as {@code "2.18.0"}
		 */
		public record Value(String group, String value) {

			public Value {
				Preconditions.checkNotNull(group, "group cannot be null");
				Preconditions.checkNotNull(value, "value cannot be null");
			}

		}

		public GroupedChoice {
			Metric.checkId(id);
			Preconditions.checkNotNull(value, "value cannot be null");
		}

		@Override
		@Contract("_ -> new")
		public GroupedChoice withValue(Supplier<@Nullable Value> valueSupplier) {
			return new GroupedChoice(id, valueSupplier);
		}
	}

	/**
	 * A value for each name, such as the version of each addon installed.
	 * Each server counts once for each name it reports, and the values show how servers split within each name.
	 */
	record NamedChoices(String id, Supplier<@Nullable Map<String, String>> value) implements Metric<Map<String, String>> {

		public NamedChoices {
			Metric.checkId(id);
			Preconditions.checkNotNull(value, "value cannot be null");
		}

		@Override
		@Contract("_ -> new")
		public NamedChoices withValue(Supplier<@Nullable Map<String, String>> valueSupplier) {
			return new NamedChoices(id, valueSupplier);
		}
	}

	/**
	 * A setting or state that is either on or off, such as whether variable names are case-sensitive.
	 * Shows how servers split between the two.
	 */
	record Flag(String id, Supplier<@Nullable Boolean> value) implements Metric<Boolean> {

		public Flag {
			Metric.checkId(id);
			Preconditions.checkNotNull(value, "value cannot be null");
		}

		@Override
		@Contract("_ -> new")
		public Flag withValue(Supplier<@Nullable Boolean> valueSupplier) {
			return new Flag(id, valueSupplier);
		}
	}

	/**
	 * A set of names, such as the addons installed or the experiments in use.
	 * Each server counts once for each name it reports, so this shows how many servers use each name.
	 */
	record NameSet(String id, Supplier<@Nullable Set<String>> value) implements Metric<Set<String>> {

		public NameSet {
			Metric.checkId(id);
			Preconditions.checkNotNull(value, "value cannot be null");
		}

		@Override
		@Contract("_ -> new")
		public NameSet withValue(Supplier<@Nullable Set<String>> valueSupplier) {
			return new NameSet(id, valueSupplier);
		}
	}

	/**
	 * A count for each name, such as the number of scripts using each experiment.
	 * The counts are added up across servers, so servers with larger counts weigh more.
	 * Use {@link NameSet} instead to count each server once.
	 */
	record NamedCounts(String id, Supplier<@Nullable Map<String, Long>> value) implements Metric<Map<String, Long>> {

		public NamedCounts {
			Metric.checkId(id);
			Preconditions.checkNotNull(value, "value cannot be null");
		}

		@Override
		@Contract("_ -> new")
		public NamedCounts withValue(Supplier<@Nullable Map<String, Long>> valueSupplier) {
			return new NamedCounts(id, valueSupplier);
		}
	}

	/**
	 * One number, such as the number of variables loaded.
	 * The numbers are added up across servers and charted over time.
	 * To show how servers split between ranges of a number instead, use a {@link GroupedChoice} of buckets.
	 */
	record ValueOverTime(String id, Supplier<@Nullable Long> value) implements Metric<Long> {

		public ValueOverTime {
			Metric.checkId(id);
			Preconditions.checkNotNull(value, "value cannot be null");
		}

		@Override
		@Contract("_ -> new")
		public ValueOverTime withValue(Supplier<@Nullable Long> valueSupplier) {
			return new ValueOverTime(id, valueSupplier);
		}
	}

	/**
	 * Several named numbers, such as the number of variables in each storage type.
	 * Each number is added up across servers and charted over time as its own line.
	 */
	record ValuesOverTime(String id, Supplier<@Nullable Map<String, Long>> value) implements Metric<Map<String, Long>> {

		public ValuesOverTime {
			Metric.checkId(id);
			Preconditions.checkNotNull(value, "value cannot be null");
		}

		@Override
		@Contract("_ -> new")
		public ValuesOverTime withValue(Supplier<@Nullable Map<String, Long>> valueSupplier) {
			return new ValuesOverTime(id, valueSupplier);
		}
	}

	/**
	 * Many numbers from one server, such as the line count of each loaded script.
	 * Sinks that can't send raw numbers count them per {@link #bucket()} instead.
	 * The counts are added up across servers, so servers with more numbers weigh more.
	 *
	 * @param bucket names the bucket a number falls in; must accept any long and never throw
	 */
	record Distribution(String id, Supplier<long @Nullable []> value,
	                    LongFunction<String> bucket) implements Metric<long[]> {

		public Distribution {
			Metric.checkId(id);
			Preconditions.checkNotNull(value, "value cannot be null");
			Preconditions.checkNotNull(bucket, "bucket cannot be null");
		}

		@Override
		@Contract("_ -> new")
		public Distribution withValue(Supplier<long @Nullable []> value) {
			return new Distribution(id, value, bucket);
		}

	}

}
