package org.skriptlang.skript.common.variables.elements.effects;

import ch.njol.skript.Skript;
import ch.njol.skript.doc.Description;
import ch.njol.skript.doc.Example;
import ch.njol.skript.doc.Name;
import ch.njol.skript.doc.Since;
import ch.njol.skript.effects.Delay;
import ch.njol.skript.lang.Effect;
import ch.njol.skript.lang.Expression;
import ch.njol.skript.lang.SkriptParser.ParseResult;
import ch.njol.skript.lang.TriggerItem;
import ch.njol.skript.lang.Variable;
import ch.njol.skript.variables.Variables;
import ch.njol.util.Kleenean;
import org.bukkit.event.Event;
import org.jetbrains.annotations.Nullable;
import org.skriptlang.skript.common.variables.VariablesModule;
import org.skriptlang.skript.registration.SyntaxInfo;
import org.skriptlang.skript.registration.SyntaxRegistry;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

@Name("Load Variables")
@Description("""
	Loads/unloads global variables from a database that has on-demand loading enabled.

	Variables in such a database can't be read or changed until they're loaded. Loading waits until the variables \
	are in memory, so the code after it runs later, usually a tick or two. If time permits, the load may often take less \
	than one tick and the code can resume later in the same tick. This is still delayed, though. If they're loaded already, \
	the code carries on right away.

	Every load must be matched by an unload, once the variables aren't needed anymore. They stay loaded while \
	anything still holds them, so loading the same variables in two places keeps them loaded until both unload \
	them. Variables that are never unloaded stay in memory until the server stops.

	Variables in databases that load everything at startup are always loaded, so this does nothing for them. Local \
	variables can't be loaded or unloaded.
	""")
@Example("""
	on join:
		load variables {player::%player's uuid%::*}
		send "You have %{player::%player's uuid%::coins}% coins" to player

	on quit:
		unload variables {player::%player's uuid%::*}
	""")
@Since("INSERT VERSION")
public class EffLoadVariables extends Effect {

	public static void register(SyntaxRegistry registry) {
		registry.register(
			SyntaxRegistry.EFFECT,
			SyntaxInfo.builder(EffLoadVariables.class)
				.addPatterns(
					"load variable[s] %~objects%",
					"unload variable[s] %~objects%"
				)
				.supplier(EffLoadVariables::new)
				.build()
		);
	}

	private Expression<?> expression;
	private Variable<?>[] variables;
	private boolean load;

	@Override
	public boolean init(Expression<?>[] expressions, int matchedPattern, Kleenean isDelayed, ParseResult parseResult) {
		Variable<?>[] variables = VariablesModule.parseGlobalVariables(expressions[0]);
		if (variables == null)
			return false;
		this.expression = expressions[0];
		this.variables = variables;
		load = matchedPattern == 0;
		if (load)
			getParser().setHasDelayBefore(Kleenean.TRUE);
		return true;
	}

	@Override
	protected void execute(Event event) {
		throw new UnsupportedOperationException();
	}

	@Override
	protected @Nullable TriggerItem walk(Event event) {
		debug(event, true);
		List<String> roots = VariablesModule.getLoadRoots(variables, event);
		if (!load) {
			Variables.release(roots);
			return getNext();
		}
		if (!Skript.getInstance().isEnabled()) {
			error("Can't load variables while the server is shutting down.");
			return getNext();
		}

		CompletableFuture<Void> loading = Variables.hold(roots);
		if (loading.isDone()) {
			reportFailure(loading);
			return getNext();
		}

		TriggerItem next = getNext();
		Object locals = Variables.removeLocalVariables(event);
		loading.whenComplete((ignored, failure) -> {
			if (failure != null)
				reportFailure(failure);
			if (next == null || !Skript.getInstance().isEnabled())
				return;
			Delay.addDelayedEvent(event);
			if (locals != null)
				Variables.setLocalVariables(event, locals);
			TriggerItem.walk(next, event);
			Variables.removeLocalVariables(event);
		});
		return null;
	}

	private void reportFailure(CompletableFuture<Void> loading) {
		if (loading.isCompletedExceptionally())
			reportFailure(loading.handle((ignored, failure) -> failure).join());
	}

	private void reportFailure(Throwable failure) {
		Throwable cause = failure instanceof CompletionException && failure.getCause() != null ? failure.getCause() : failure;
		error("The variables " + expression.toString(null, false) + " couldn't be loaded: " + cause.getMessage()
			+ ". They can't be read or changed until a later load succeeds.");
	}

	@Override
	public String toString(@Nullable Event event, boolean debug) {
		return (load ? "load" : "unload") + " variables " + expression.toString(event, debug);
	}

}
