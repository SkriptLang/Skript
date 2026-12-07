package ch.njol.skript.expressions;

import ch.njol.skript.classes.Changer.ChangeMode;
import ch.njol.skript.doc.Description;
import ch.njol.skript.doc.Example;
import ch.njol.skript.doc.Name;
import ch.njol.skript.doc.Since;
import ch.njol.skript.expressions.base.SimplePropertyExpression;
import ch.njol.util.Math2;
import ch.njol.util.coll.CollectionUtils;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.jetbrains.annotations.Nullable;

import java.util.function.Consumer;
import java.util.function.Supplier;

@Name("Simulation Distance")
@Description({
	"The simulation distance of a world or a player.",
	"Simulation distance is the minimum distance in chunks for entities to tick.",
	"Simulation distance is capped to the current view distance of the world or player.",
	"The view distance is capped between 2 and 32 chunks."
})
@Example("set simulation distance of player to 10")
@Example("add 50 to the simulation distance of world \"world\"")
@Example("reset the simulation distance of player")
@Example("clear the simulation distance of world \"world\"")
@Since("2.11")
public class ExprSimulationDistance extends SimplePropertyExpression<Object, Integer> {

	static {
		register(ExprSimulationDistance.class, Integer.class, "simulation distance[s]", "worlds/players");
	}

	@Override
	public @Nullable Integer convert(Object object) {
		if (object instanceof World world) {
			return world.getSimulationDistance();
		} else if (object instanceof Player player) {
			return player.getSimulationDistance();
		}
		return null;
	}

	@Override
	public Class<?> @Nullable [] acceptChange(ChangeMode mode) {
		return switch (mode) {
			case SET, DELETE, RESET, ADD, REMOVE -> CollectionUtils.array(Integer.class);
			default -> null;
		};
	}

	@Override
	public void change(Event event, Object @Nullable [] delta, ChangeMode mode) {
		int value = 2;
		if (mode == ChangeMode.RESET) {
			value = Bukkit.getViewDistance();
		} else if (delta != null) {
			value = (int) delta[0];
			if (mode == ChangeMode.REMOVE)
				value = -value;
		}
		for (Object object : getExpr().getArray(event)) {
			if (object instanceof Player player) {
				changeSimulationDistance(mode, value, player::getSimulationDistance, player::setSimulationDistance);
			} else if (object instanceof World world) {
				changeSimulationDistance(mode, value, world::getSimulationDistance, world::setSimulationDistance);
			}
		}
	}

	private void changeSimulationDistance(ChangeMode mode, int value, Supplier<Integer> getter, Consumer<Integer> setter) {
		setter.accept(Math2.fit(2,
				switch (mode) {
					case SET, DELETE, RESET -> value;
					case ADD, REMOVE -> getter.get() + value;
					default -> throw new IllegalArgumentException("Unexpected mode: " + mode);
				},
			32));
	}

	@Override
	public Class<Integer> getReturnType() {
		return Integer.class;
	}

	@Override
	protected String getPropertyName() {
		return "simulation distance";
	}

}
