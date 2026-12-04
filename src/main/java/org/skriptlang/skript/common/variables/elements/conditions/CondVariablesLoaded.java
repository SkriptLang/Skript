package org.skriptlang.skript.common.variables.elements.conditions;

import ch.njol.skript.doc.Description;
import ch.njol.skript.doc.Example;
import ch.njol.skript.doc.Name;
import ch.njol.skript.doc.Since;
import ch.njol.skript.lang.Condition;
import ch.njol.skript.lang.Expression;
import ch.njol.skript.lang.SkriptParser.ParseResult;
import ch.njol.skript.lang.Variable;
import ch.njol.util.Kleenean;
import org.bukkit.event.Event;
import org.jetbrains.annotations.Nullable;
import org.skriptlang.skript.common.variables.VariablesModule;
import org.skriptlang.skript.registration.SyntaxInfo;
import org.skriptlang.skript.registration.SyntaxRegistry;

@Name("Variables Loaded")
@Description("""
	Checks whether global variables can be read and changed. Variables in a database that has on demand loading enabled \
	must be loaded first, all others are always loaded.

	A list is only loaded if all of it is. Variables that are still loading aren't loaded yet. This never reads \
	the variables themselves.
	""")
@Example("""
	if variables {player::%player's uuid%::*} are not loaded:
		send "Your data is still loading, try again in a moment." to player
		stop
	""")
@Since("INSERT VERSION")
public class CondVariablesLoaded extends Condition {

	public static void register(SyntaxRegistry registry) {
		registry.register(
			SyntaxRegistry.CONDITION,
			SyntaxInfo.builder(CondVariablesLoaded.class)
				.addPattern("variable[s] %~objects% (is|are)[negated:(n't| not)] loaded")
				.supplier(CondVariablesLoaded::new)
				.build()
		);
	}

	private Expression<?> expression;
	private Variable<?>[] variables;

	@Override
	public boolean init(Expression<?>[] expressions, int matchedPattern, Kleenean isDelayed, ParseResult parseResult) {
		Variable<?>[] variables = VariablesModule.parseGlobalVariables(expressions[0]);
		if (variables == null)
			return false;
		this.expression = expressions[0];
		this.variables = variables;
		setNegated(parseResult.hasTag("negated"));
		return true;
	}

	@Override
	public boolean check(Event event) {
		return VariablesModule.areVariablesLoaded(variables, event) ^ isNegated();
	}

	@Override
	public String toString(@Nullable Event event, boolean debug) {
		return "variables " + expression.toString(event, debug) + (isNegated() ? " are not" : " are") + " loaded";
	}

}
