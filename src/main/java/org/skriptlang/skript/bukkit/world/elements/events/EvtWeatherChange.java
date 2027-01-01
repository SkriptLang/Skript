package org.skriptlang.skript.bukkit.world.elements.events;

import ch.njol.skript.lang.Literal;
import ch.njol.skript.lang.LiteralList;
import ch.njol.skript.lang.SkriptEvent;
import ch.njol.skript.lang.SkriptParser.ParseResult;
import ch.njol.skript.lang.SyntaxStringBuilder;
import ch.njol.skript.util.WeatherType;
import ch.njol.util.coll.CollectionUtils;
import org.bukkit.World;
import org.bukkit.event.Event;
import org.bukkit.event.weather.ThunderChangeEvent;
import org.bukkit.event.weather.WeatherChangeEvent;
import org.bukkit.event.weather.WeatherEvent;
import org.jetbrains.annotations.Nullable;
import org.skriptlang.skript.bukkit.lang.eventvalue.EventValue;
import org.skriptlang.skript.bukkit.lang.eventvalue.EventValueRegistry;
import org.skriptlang.skript.bukkit.registration.BukkitSyntaxInfos;
import org.skriptlang.skript.registration.SyntaxRegistry;

public class EvtWeatherChange extends SkriptEvent {

	public static void register(SyntaxRegistry syntaxRegistry, EventValueRegistry eventValueRegistry) {
		syntaxRegistry.register(BukkitSyntaxInfos.Event.KEY, BukkitSyntaxInfos.Event.builder(EvtWeatherChange.class, "Weather Change")
			.supplier(EvtWeatherChange::new)
			.addEvents(CollectionUtils.array(WeatherChangeEvent.class, ThunderChangeEvent.class))
			.addPatterns("weather change[[d] to %-weathertypes%] [in %-strings%]")
			.addDescription("Called when a world's weather changes.")
			.addExample("""
				on weather change to rain:
					broadcast "It's now raining!"
				""")
			.addExample("""
				on weather change to storm:
					broadcast "A storm is coming!"
				""")
			.addExample("""
				on weather change to rain in world "no_rain":
				    cancel event
				""")
			.addSince("1.0")
			.build());

		// Not a world event for some reason
		eventValueRegistry.register(EventValue.builder(WeatherEvent.class, World.class)
			.getter(WeatherEvent::getWorld)
			.build());
	}

	private @Nullable Literal<WeatherType> weatherType;
	private @Nullable Literal<String> worldName;

	@Override
	@SuppressWarnings("unchecked")
	public boolean init(Literal<?>[] args, int matchedPattern, ParseResult parseResult) {
		if (args[0] != null) {
			weatherType = (Literal<WeatherType>) args[0];
			if (weatherType.getAnd() && weatherType instanceof LiteralList<WeatherType> list)
				list.invertAnd();
		}

		if (args[1] != null) {
			worldName = (Literal<String>) args[1];
			if (worldName.getAnd() && worldName instanceof LiteralList<String> list)
				list.invertAnd();
		}

		return true;
	}

	@Override
	public boolean check(Event event) {
		boolean weatherMatched = true;
		boolean worldMatched = true;

		boolean rain;
		boolean thunder;
		World world = switch (event) {
			case WeatherChangeEvent weatherEvent ->  {
				World eventWorld = weatherEvent.getWorld();
				rain = weatherEvent.toWeatherState();
				thunder = eventWorld.isThundering();
				yield eventWorld;
			}
			case ThunderChangeEvent thunderEvent ->  {
				World eventWorld = thunderEvent.getWorld();
				rain = eventWorld.hasStorm();
				thunder = thunderEvent.toThunderState();
				yield eventWorld;
			}
			default -> throw new IllegalArgumentException("Event is not valid.");
		};

		if (weatherType != null)
			weatherMatched = weatherType.check(event, weather -> weather.isWeather(rain, thunder));

		if (worldName != null)
			worldMatched = worldName.check(event, worldName -> worldName.equals(world.getName()));

		return weatherMatched && worldMatched;
	}

	@Override
	public String toString(@Nullable Event event, boolean debug) {
		return new SyntaxStringBuilder(event, debug)
			.append("weather change")
			.appendIf(weatherType != null,"to", weatherType)
			.appendIf(worldName != null, "in", worldName)
			.toString();
	}

}
