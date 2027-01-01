package org.skriptlang.skript.bukkit.world.elements.events;

import ch.njol.skript.lang.Literal;
import ch.njol.skript.lang.LiteralList;
import ch.njol.skript.lang.SkriptEvent;
import ch.njol.skript.lang.SkriptParser.ParseResult;
import ch.njol.skript.lang.SyntaxStringBuilder;
import org.bukkit.event.Event;
import org.bukkit.event.world.WorldLoadEvent;
import org.jetbrains.annotations.Nullable;
import org.skriptlang.skript.bukkit.registration.BukkitSyntaxInfos;
import org.skriptlang.skript.registration.SyntaxRegistry;

public class EvtWorldLoad extends SkriptEvent {

	public static void register(SyntaxRegistry syntaxRegistry) {
		syntaxRegistry.register(BukkitSyntaxInfos.Event.KEY, BukkitSyntaxInfos.Event.builder(EvtWorldLoad.class, "World Load")
			.supplier(EvtWorldLoad::new)
			.addEvent(WorldLoadEvent.class)
			.addPatterns("world load[ing] [of %-strings%]")
			.addDescription("""
				Called when a world is loaded.
				As with the world init event, \
				this event will not be called for the server's default world(s).
				""")
			.addExample("""
				on world load:
					broadcast "The world '%event-world%' is being loaded!"
				""")
			.addExample("""
				on world load of "world":
					broadcast "The main world is being loaded!"
				""")
			.addSince("1.0")
			.addSince("2.8.0 (defining worlds)")
			.build());
	}

	private @Nullable Literal<String> worldName;

	@Override
	@SuppressWarnings("unchecked")
	public boolean init(Literal<?>[] args, int matchedPattern, ParseResult parseResult) {
		if (args[0] != null) {
			worldName = (Literal<String>) args[0];
			if (worldName.getAnd() && worldName instanceof LiteralList<String> list)
				list.invertAnd();
		}

		return true;
	}

	@Override
	public boolean check(Event event) {
		if (worldName == null)
			return true;

		WorldLoadEvent worldEvent = (WorldLoadEvent) event;

		return worldName.check(event, worldName -> worldEvent.getWorld().getName().equals(worldName));
	}

	@Override
	public String toString(@Nullable Event event, boolean debug) {
		return new SyntaxStringBuilder(event, debug)
			.append("world load")
			.appendIf(worldName != null,"of", worldName)
			.toString();
	}

}
