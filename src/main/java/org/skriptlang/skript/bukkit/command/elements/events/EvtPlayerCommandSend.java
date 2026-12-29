package org.skriptlang.skript.bukkit.command.elements.events;

import ch.njol.skript.lang.Literal;
import ch.njol.skript.lang.SkriptEvent;
import ch.njol.skript.lang.SkriptParser.ParseResult;
import org.bukkit.event.Event;
import org.bukkit.event.player.PlayerCommandSendEvent;
import org.jetbrains.annotations.Nullable;
import org.skriptlang.skript.bukkit.registration.BukkitSyntaxInfos;
import org.skriptlang.skript.registration.SyntaxRegistry;

import java.util.ArrayList;
import java.util.Collection;

public class EvtPlayerCommandSend extends SkriptEvent {

	public static void register(SyntaxRegistry syntaxRegistry) {
		syntaxRegistry.register(BukkitSyntaxInfos.Event.KEY, BukkitSyntaxInfos.Event.builder(EvtPlayerCommandSend.class, "Send Command List")
			.supplier(EvtPlayerCommandSend::new)
			.addEvent(PlayerCommandSendEvent.class)
			.addPatterns("send[ing] [of [the]] [server] command[s] list",
				"[server] command list send")
			.addDescription("""
				Called when the server sends a list of commands to a player. \
				This usually happens when a player joins the server. \
				The sent commands can be modified via the <a href='#ExprSentCommands'>sent commands expression</a>. \
				Modifications will affect what commands show up for the player to tab complete. \
				This will not affect what commands the player can actually execute. \
				Adding new commands to the list is not permitted behavior and will be ignored.\
				""")
			.addExample("""
				on sending of the command list:
					set the command list to the command list where [input does not contain ":"]
					remove "help" from the command list
				""")
			.addSince("2.8.0")
			.build());
	}

	private final Collection<String> originalCommands = new ArrayList<>();

	@Override
	public boolean init(Literal<?>[] args, int matchedPattern, ParseResult parseResult) {
		return true;
	}

	@Override
	public boolean check(Event event) {
		originalCommands.clear();
		originalCommands.addAll(((PlayerCommandSendEvent) event).getCommands());
		return true;
	}

	@Override
	public String toString(@Nullable Event event, boolean debug) {
		return "sending of the server command list";
	}

	public Collection<String> getOriginalCommands() {
		return originalCommands;
	}

}
