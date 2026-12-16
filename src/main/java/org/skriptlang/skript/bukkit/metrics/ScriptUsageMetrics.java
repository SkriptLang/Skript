package org.skriptlang.skript.bukkit.metrics;

import ch.njol.skript.ScriptLoader;
import ch.njol.skript.config.Node;
import ch.njol.skript.config.SectionNode;
import ch.njol.skript.config.SimpleNode;
import ch.njol.skript.config.VoidNode;
import ch.njol.skript.lang.SkriptEvent;
import ch.njol.skript.structures.StructEvent;
import org.jetbrains.annotations.ApiStatus;
import org.skriptlang.skript.lang.experiment.Experiment;
import org.skriptlang.skript.lang.experiment.ExperimentSet;
import org.skriptlang.skript.lang.experiment.LifeCycle;
import org.skriptlang.skript.lang.script.Script;
import org.skriptlang.skript.lang.structure.Structure;
import org.skriptlang.skript.metrics.Buckets;
import org.skriptlang.skript.metrics.Metric;
import org.skriptlang.skript.metrics.Metric.GroupedChoice;
import org.skriptlang.skript.metrics.MetricSource;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * The number, size and shape of the loaded scripts, the experiments and events they use, and how long they took to parse.
 * <p>
 * A line is any line of code, so blank and comment-only lines are not counted.
 * A structure is any top-level entry of a script, such as an event, a function or an options section.
 * Events are named by their documentation id, such as {@code join}, never by what the script wrote.
 */
@ApiStatus.Internal
public final class ScriptUsageMetrics implements MetricSource {

	private static final Buckets SCRIPT_COUNT = Buckets.of(1, 10, 50, 100, 250);
	private static final Buckets SCRIPT_LINES = Buckets.of(1, 10, 50, 100, 250, 500, 1000, 2500, 5000);
	private static final Buckets STRUCTURES_PER_SCRIPT = Buckets.of(1, 2, 5, 10, 25, 50, 100);
	private static final Buckets STRUCTURE_LINES = Buckets.of(1, 5, 10, 25, 50, 100, 250, 500);
	private static final Buckets TOTAL_LINES = Buckets.of(1, 100, 1000, 10000, 50000, 100000);
	private static final Buckets TOTAL_STRUCTURES = Buckets.of(1, 10, 50, 100, 500, 1000, 5000);
	private static final Buckets SCRIPT_PARSE_TIME = Buckets.of(1, 5, 10, 25, 50, 100, 250, 500, 1000);
	private static final Buckets TOTAL_PARSE_TIME = Buckets.of(100, 250, 500, 1000, 2500, 5000, 10000, 30000);
	private static final Buckets PARSE_TIME_PER_LINE = Buckets.of(10, 25, 50, 100, 250, 500, 1000, 2500);

	/**
	 * Scripts with fewer lines of code are left out of the parse time per line, since their fixed costs outweigh their lines.
	 */
	private static final int PER_LINE_MIN_LINES = 10;

	/**
	 * @param lines the lines of code in the script
	 * @param structureLines the lines of code in each structure, including its first line
	 * @param experiments the code names of the registered, non-mainstream experiments the script uses
	 * @param events the number of triggers for each event the script uses, by the event's documentation id
	 * @param parseNanos how long the script took to parse when it loaded, or {@code -1} if unknown
	 */
	private record ScriptShape(int lines, int[] structureLines, Set<String> experiments,
							   Map<String, Long> events, long parseNanos) {}

	private final Map<Script, ScriptShape> scripts = new ConcurrentHashMap<>();

	/**
	 * Starts listening for scripts loading and unloading.
	 * Create it before scripts load, so it sees every script.
	 */
	public ScriptUsageMetrics() {
		ScriptLoader.eventRegistry().register(ScriptLoader.ScriptLoadEvent.class,
			(parser, script) -> scripts.put(script, shape(script)));
		ScriptLoader.eventRegistry().register(ScriptLoader.ScriptUnloadEvent.class,
			(parser, script) -> scripts.remove(script));
	}

	@Override
	public String category() {
		return "scripts";
	}

	@Override
	public List<Metric<?>> metrics() {
		return List.of(
			new GroupedChoice("script_count", () -> {
				int count = scripts.size();
				return new GroupedChoice.Value(SCRIPT_COUNT.apply(count), String.valueOf(count));
			}),
			new Metric.Distribution("script_lines", () -> shapes().stream()
				.mapToLong(ScriptShape::lines)
				.toArray(), SCRIPT_LINES),
			new Metric.Distribution("structures_per_script", () -> shapes().stream()
				.mapToLong(shape -> shape.structureLines().length)
				.toArray(), STRUCTURES_PER_SCRIPT),
			new Metric.Distribution("structure_lines", () -> shapes().stream()
				.flatMapToInt(shape -> Arrays.stream(shape.structureLines()))
				.asLongStream()
				.toArray(), STRUCTURE_LINES),
			new Metric.Choice("total_lines", () -> TOTAL_LINES.apply(shapes().stream()
				.mapToLong(ScriptShape::lines)
				.sum())),
			new Metric.Choice("total_structures", () -> TOTAL_STRUCTURES.apply(shapes().stream()
				.mapToLong(shape -> shape.structureLines().length)
				.sum())),
			new Metric.NameSet("experiments_used", () -> shapes().stream()
				.flatMap(shape -> shape.experiments().stream())
				.collect(Collectors.toSet())),
			new Metric.NameSet("events_used", () -> shapes().stream()
				.flatMap(shape -> shape.events().keySet().stream())
				.collect(Collectors.toSet())),
			new Metric.NamedCounts("event_triggers", () -> shapes().stream()
				.flatMap(shape -> shape.events().entrySet().stream())
				.collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue, Long::sum))),
			new Metric.Distribution("script_parse_time", () -> timed().stream()
				.mapToLong(shape -> shape.parseNanos() / 1_000_000)
				.toArray(), SCRIPT_PARSE_TIME),
			new Metric.Distribution("total_parse_time", () -> {
				List<ScriptShape> timed = timed();
				if (timed.isEmpty())
					return null;
				return new long[] {timed.stream().mapToLong(ScriptShape::parseNanos).sum() / 1_000_000};
			}, TOTAL_PARSE_TIME),
			new Metric.Distribution("parse_time_per_line", () -> timed().stream()
				.filter(shape -> shape.lines() >= PER_LINE_MIN_LINES)
				.mapToLong(shape -> shape.parseNanos() / 1000 / shape.lines())
				.toArray(), PARSE_TIME_PER_LINE)
		);
	}

	/**
	 * @return the shapes of the loaded scripts, copied so each metric reads them once
	 */
	private Collection<ScriptShape> shapes() {
		return new ArrayList<>(scripts.values());
	}

	/**
	 * @return the shapes of the loaded scripts whose parse time is known
	 */
	private List<ScriptShape> timed() {
		return shapes().stream()
			.filter(shape -> shape.parseNanos() >= 0)
			.toList();
	}

	private static ScriptShape shape(Script script) {
		List<Integer> structureLines = new ArrayList<>();

		// structure line counts (derives total lines + total structures from this)
		for (Node node : script.getConfig().getMainNode()) {
			// the same nodes the loader treats as structures
			if (node instanceof SectionNode section) {
				structureLines.add(1 + lines(section));
			} else if (node instanceof SimpleNode) {
				structureLines.add(1);
			}
		}
		int[] lines = structureLines.stream().mapToInt(Integer::intValue).toArray();

		// experiments used
		Set<String> experiments = new HashSet<>();
		ExperimentSet experimentSet = script.getData(ExperimentSet.class);
		if (experimentSet != null) {
			for (Experiment experiment : experimentSet) {
				// unknown experiments are named by whatever the script wrote, which must not be sent,
				// and mainstream ones are on for every script, whether it uses them or not
				LifeCycle phase = experiment.phase();
				if (phase != LifeCycle.UNKNOWN && phase != LifeCycle.MAINSTREAM)
					experiments.add(experiment.codeName());
			}
		}

		// events used, counting each trigger
		Map<String, Long> events = new HashMap<>();
		for (Structure structure : script.getStructures()) {
			SkriptEvent event = switch (structure) {
				case StructEvent struct -> struct.getSkriptEvent();
				case SkriptEvent skriptEvent -> skriptEvent;
				default -> null;
			};
			if (event != null)
				events.merge(event.getEventInfo().getId(), 1L, Long::sum);
		}

		ScriptLoader.ParseTime parseTime = script.getData(ScriptLoader.ParseTime.class);
		long parseNanos = parseTime != null ? parseTime.nanos() : -1;

		return new ScriptShape(Arrays.stream(lines).sum(), lines, Set.copyOf(experiments), Map.copyOf(events), parseNanos);
	}

	/**
	 * @return the lines of code inside {@code section}, not counting its first line
	 */
	private static int lines(SectionNode section) {
		int lines = 0;
		for (Node node : section) {
			if (node instanceof VoidNode)
				continue;
			lines++;
			if (node instanceof SectionNode child)
				lines += lines(child);
		}
		return lines;
	}

}
