package org.skriptlang.skript.bukkit.command.elements.expressions;

import ch.njol.skript.Skript;
import ch.njol.skript.classes.Changer.ChangeMode;
import ch.njol.skript.doc.Description;
import ch.njol.skript.doc.Events;
import ch.njol.skript.doc.Example;
import ch.njol.skript.doc.Name;
import ch.njol.skript.doc.Since;
import ch.njol.skript.lang.EventRestrictedSyntax;
import org.skriptlang.skript.bukkit.command.elements.events.EvtPlayerCommandSend;
import ch.njol.skript.lang.Expression;
import ch.njol.skript.lang.SkriptParser.ParseResult;
import ch.njol.skript.lang.util.SimpleExpression;
import ch.njol.util.Kleenean;
import org.bukkit.event.Event;
import org.bukkit.event.player.PlayerCommandSendEvent;
import org.jetbrains.annotations.Nullable;
import org.skriptlang.skript.lang.structure.Structure;
import org.skriptlang.skript.registration.SyntaxInfo;
import org.skriptlang.skript.registration.SyntaxRegistry;

import java.util.Arrays;
import java.util.Collection;
import java.util.List;

@Name("Sent Command List")
@Description("""
	The commands that will be sent to the player in a <a href='#send_command_list'>send commands to player event</a>. \
	Modifications will affect what commands show up for the player to tab complete. \
	They will not affect what commands the player can actually execute. \
	Adding new commands to the list is illegal behavior and will be ignored.\
	""")
@Example("""
	on send command list:
		set command list to command list where [input does not contain ":"]
		remove "help" from command list
	""")
@Since("2.8.0")
@Events("send command list")
public class ExprSentCommands extends SimpleExpression<String> implements EventRestrictedSyntax {

	public static void register(SyntaxRegistry syntaxRegistry) {
		syntaxRegistry.register(SyntaxRegistry.EXPRESSION,
			SyntaxInfo.Expression.simple(ExprSentCommands.class, ExprSentCommands::new, String.class,
				"[the] [sent] [server] command[s] list"));
	}

	private EvtPlayerCommandSend parent;

	@Override
	public boolean init(Expression<?>[] expressions, int matchedPattern, Kleenean isDelayed, ParseResult parseResult) {
		Structure structure = getParser().getCurrentStructure();
		if (!(structure instanceof EvtPlayerCommandSend playerCommandSend)) {
			Skript.error("The 'command list' expression can only be used in a 'send command list' event");
			return false;
		}
		if (isDelayed.isTrue()) {
			Skript.error("The 'command list' can't be changed after the event has already passed");
			return false;
		}
		parent = playerCommandSend;
		return true;
	}

	@Override
	public Class<? extends Event>[] supportedEvents() {
		//noinspection unchecked
		return new Class[]{PlayerCommandSendEvent.class};
	}

	@Override
	@Nullable
	protected String[] get(Event event) {
		// no instanceof check needed because we restrict to EvtPlayerCommandSend
		return ((PlayerCommandSendEvent) event).getCommands().toArray(new String[0]);
	}

	@Override
	@Nullable
	public Class<?>[] acceptChange(ChangeMode mode) {
		return switch (mode) {
			case SET, REMOVE, DELETE, RESET -> new Class[]{String[].class};
			// note that ADD is not supported, as adding new commands to the commands collection is illegal behavior
			default -> null;
		};
	}

	@Override
	public void change(Event event, @Nullable Object[] delta, ChangeMode mode) {
		Collection<String> commands = ((PlayerCommandSendEvent) event).getCommands();

		switch (mode) {
			case SET:
				commands.clear();
				//noinspection unchecked
				commands.addAll((List<String>) (List<?>) Arrays.asList(delta));
				// remove all completely new commands, as adding new commands to the commands collection is illegal behavior
				commands.removeIf(command -> !parent.getOriginalCommands().contains(command));
				break;
			case REMOVE:
				assert delta != null;
				//noinspection unchecked
				commands.removeAll((List<String>) (List<?>) Arrays.asList(delta));
				break;
			case DELETE:
				commands.clear();
				break;
			case RESET:
				commands.clear();
				commands.addAll(parent.getOriginalCommands());
				break;
		}
	}

	@Override
	public boolean isSingle() {
		return false;
	}

	@Override
	public Class<? extends String> getReturnType() {
		return String.class;
	}

	@Override
	public String toString(@Nullable Event event, boolean debug) {
		return "the sent server command list";
	}

}
