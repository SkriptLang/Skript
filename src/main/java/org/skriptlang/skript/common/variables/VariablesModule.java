package org.skriptlang.skript.common.variables;

import ch.njol.skript.Skript;
import ch.njol.skript.lang.Expression;
import ch.njol.skript.lang.ExpressionList;
import ch.njol.skript.lang.Variable;
import ch.njol.skript.variables.Variables;
import org.bukkit.event.Event;
import org.jetbrains.annotations.Nullable;
import org.skriptlang.skript.addon.AddonModule;
import org.skriptlang.skript.addon.HierarchicalAddonModule;
import org.skriptlang.skript.addon.SkriptAddon;
import org.skriptlang.skript.common.variables.elements.conditions.CondVariablesLoaded;
import org.skriptlang.skript.common.variables.elements.effects.EffForceLoadVariables;
import org.skriptlang.skript.common.variables.elements.effects.EffLoadVariables;

import java.util.ArrayList;
import java.util.List;

public class VariablesModule extends HierarchicalAddonModule {

	public VariablesModule(AddonModule parentModule) {
		super(parentModule);
	}

	@Override
	protected void loadSelf(SkriptAddon addon) {
		register(addon,
			CondVariablesLoaded::register,
			EffForceLoadVariables::register,
			EffLoadVariables::register
		);
	}

	@Override
	public String name() {
		return "variables";
	}

	/**
	 * Util for syntax that loads and unloads variables: gets the global variables out of an expression,
	 * including each part of an expression list. Prints an error for anything that isn't a global variable.
	 * Parse time only.
	 *
	 * @param expression The expression to check, such as `{a::*}, {b}`.
	 * @return The variables, or null if any part isn't a global variable (an error was printed)
	 */
	public static Variable<?> @Nullable [] parseGlobalVariables(Expression<?> expression) {
		List<Variable<?>> variables = new ArrayList<>();
		if (!collectGlobalVariables(expression, variables))
			return null;
		return variables.toArray(new Variable<?>[0]);
	}

	private static boolean collectGlobalVariables(Expression<?> expression, List<Variable<?>> variables) {
		if (expression instanceof ExpressionList<?> list) {
			for (Expression<?> part : list.getExpressions()) {
				if (!collectGlobalVariables(part, variables))
					return false;
			}
			return true;
		}
		if (!(expression instanceof Variable<?> variable)) {
			Skript.error("Only global variables can be loaded and unloaded, but '" + expression.toString(null, false) + "' isn't a variable");
			return false;
		}
		if (variable.isLocal()) {
			Skript.error("Local variables are always loaded, so '" + variable.toString(null, false) + "' can't be loaded or unloaded");
			return false;
		}
		variables.add(variable);
		return true;
	}

	/**
	 * Util to get the names to load or unload for some variables, as of this event.
	 *
	 * @param variables The variables, from {@link #parseGlobalVariables(Expression)}
	 * @param event     The event to evaluate their names in
	 * @return The variable names: `a`, `b::*`. Not lowercased yet; {@link Variables} does that.
	 */
	public static List<String> getLoadRoots(Variable<?>[] variables, Event event) {
		List<String> roots = new ArrayList<>(variables.length);
		for (Variable<?> variable : variables)
			roots.add(variable.getName().toString(event));
		return roots;
	}

	/**
	 * Util to check whether some variables can be used right now, without reading them.
	 * A list needs the whole list loaded. Always true for variables that don't load on demand.
	 *
	 * @param variables The variables, from {@link #parseGlobalVariables(Expression)}
	 * @param event     The event to evaluate their names in
	 * @return Whether every one of them is loaded
	 */
	public static boolean areVariablesLoaded(Variable<?>[] variables, Event event) {
		for (Variable<?> variable : variables) {
			String name = variable.getName().toString(event);
			if (variable.isList() && name.endsWith(Variable.LIST_SUFFIX))
				name = name.substring(0, name.length() - 1);
			if (!Variables.isAccessible(name, false))
				return false;
		}
		return true;
	}

}
