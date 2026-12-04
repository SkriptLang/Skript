package org.skriptlang.skript.common.variables.elements.effects;

import ch.njol.skript.Skript;
import ch.njol.skript.doc.Description;
import ch.njol.skript.doc.Example;
import ch.njol.skript.doc.Name;
import ch.njol.skript.doc.Since;
import ch.njol.skript.lang.Effect;
import ch.njol.skript.lang.Expression;
import ch.njol.skript.lang.Literal;
import ch.njol.skript.lang.SkriptParser.ParseResult;
import ch.njol.skript.lang.Variable;
import ch.njol.skript.util.Timespan;
import ch.njol.skript.util.Timespan.TimePeriod;
import ch.njol.skript.variables.Variables;
import ch.njol.util.Kleenean;
import org.bukkit.event.Event;
import org.jetbrains.annotations.Nullable;
import org.skriptlang.skript.common.variables.VariablesModule;
import org.skriptlang.skript.registration.SyntaxInfo;
import org.skriptlang.skript.registration.SyntaxRegistry;

import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

@Name("Force Load Variables")
@Description("""
	Immediately loads/unloads global variables from a database that has on-demand loading enabled, freezing the \
	server until they're loaded.

	Force loading waits at most the given time, 250 milliseconds by default and 5 seconds at most. The whole \
	server is frozen while it waits, so use the load effect instead wherever the code can wait. No ticks pass \
	during the wait, so a tick is just 50 milliseconds here. If the variables \
	aren't loaded in time, an error is shown and they keep loading in the background.

	Like a load, a force load must be matched by an unload.

	Force unloading drops every hold on the variables at once, including those of other scripts, so they're \
	unloaded even if something else still uses them.
	""")
@Example("""
	command /balance <offline player>:
		trigger:
			force load variables {player::%uuid of arg-1%::*} within 1 second
			send "%arg-1% has %{player::%uuid of arg-1%::coins}% coins"
			unload variables {player::%uuid of arg-1%::*}
	""")
@Example("force unload variables {arena::*}")
@Since("INSERT VERSION")
public class EffForceLoadVariables extends Effect {

	private static final long DEFAULT_TIMEOUT_MILLIS = 250;
	private static final long MAX_TIMEOUT_MILLIS = 5_000;
	private static final Pattern TICKS = Pattern.compile("\\bticks?\\b");

	public static void register(SyntaxRegistry registry) {
		registry.register(
			SyntaxRegistry.EFFECT,
			SyntaxInfo.builder(EffForceLoadVariables.class)
				.addPatterns(
					"force load variable[s] %~objects% [within %-timespan%]",
					"force unload variable[s] %~objects%"
				)
				.supplier(EffForceLoadVariables::new)
				.build()
		);
	}

	private Expression<?> expression;
	private Variable<?>[] variables;
	private @Nullable Expression<Timespan> timeout;
	private boolean load;

	@Override
	@SuppressWarnings("unchecked")
	public boolean init(Expression<?>[] expressions, int matchedPattern, Kleenean isDelayed, ParseResult parseResult) {
		Variable<?>[] variables = VariablesModule.parseGlobalVariables(expressions[0]);
		if (variables == null)
			return false;
		this.expression = expressions[0];
		this.variables = variables;
		load = matchedPattern == 0;
		if (!load)
			return true;

		timeout = (Expression<Timespan>) expressions[1];
		if (timeout instanceof Literal<Timespan> literal) {
			Timespan timespan = literal.getSingle();
			if (timespan.isInfinite() || timespan.getAs(TimePeriod.MILLISECOND) > MAX_TIMEOUT_MILLIS) {
				Skript.error("A force load can't wait longer than 5 seconds, since the whole server is frozen while it waits.");
				return false;
			}
		}
		return true;
	}

	@Override
	protected void execute(Event event) {
		var roots = VariablesModule.getLoadRoots(variables, event);
		if (!load) {
			Variables.forceRelease(roots);
			return;
		}

		long millis = DEFAULT_TIMEOUT_MILLIS;
		if (timeout != null) {
			Timespan timespan = timeout.getSingle(event);
			if (timespan != null)
				millis = timespan.isInfinite() ? Long.MAX_VALUE : timespan.getAs(TimePeriod.MILLISECOND);
		}
		if (millis > MAX_TIMEOUT_MILLIS) {
			error("A force load can't wait longer than 5 seconds, since the whole server is frozen while it waits. "
				+ "Waiting 5 seconds instead.");
			millis = MAX_TIMEOUT_MILLIS;
		}

		if (!Variables.forceLoad(roots, TimeUnit.MILLISECONDS.toNanos(millis))) {
			error("The variables " + expression.toString(event, false) + " couldn't be loaded within " + millis
				+ " milliseconds. A load that's still running carries on in the background, and they can't be read"
				+ " or changed until they're loaded.");
		}
	}

	@Override
	public String toString(@Nullable Event event, boolean debug) {
		if (!load)
			return "force unload variables " + expression.toString(event, debug);
		return "force load variables " + expression.toString(event, debug)
			+ (timeout != null ? " within " + timeout.toString(event, debug) : "");
	}

}
