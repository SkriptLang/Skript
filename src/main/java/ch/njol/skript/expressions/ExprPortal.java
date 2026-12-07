package ch.njol.skript.expressions;

import ch.njol.skript.Skript;
import ch.njol.skript.doc.*;
import ch.njol.skript.lang.EventRestrictedSyntax;
import ch.njol.skript.lang.Expression;
import ch.njol.skript.lang.ExpressionType;
import ch.njol.skript.lang.SkriptParser.ParseResult;
import ch.njol.skript.lang.util.SimpleExpression;
import ch.njol.util.Kleenean;
import ch.njol.util.coll.CollectionUtils;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.event.Event;
import org.bukkit.event.world.PortalCreateEvent;
import org.jetbrains.annotations.Nullable;

import java.util.Iterator;
import java.util.List;

@Name("Portal")
@Description("The blocks associated with a portal in the portal creation event.")
@Example("""
	on portal creation:
		loop portal blocks:
			broadcast "%loop-block% is part of a portal!"
	""")
@Since("2.4")
@Events("portal_create")
public class ExprPortal extends SimpleExpression<Block> implements EventRestrictedSyntax {
	
	static {
		Skript.registerExpression(ExprPortal.class, Block.class, ExpressionType.SIMPLE, 
				"[the] portal['s] blocks",
				"[the] blocks of [the] portal");
	}

	@Override
	public boolean init(Expression<?>[] exprs, int matchedPattern, Kleenean isDelayed, ParseResult parser) {
		return true;
	}

	@Override
	public Class<? extends Event>[] supportedEvents() {
		return CollectionUtils.array(PortalCreateEvent.class);
	}

	@Nullable
	@Override
	protected Block[] get(Event e) {
		if (!(e instanceof PortalCreateEvent portalCreateEvent))
			return null;

		List<?> blocks = portalCreateEvent.getBlocks();
		return blocks.stream()
			.map(block -> ((BlockState) block).getBlock())
				.toArray(Block[]::new);
	}

	@Nullable
	@Override
	public Iterator<Block> iterator(Event e) {
		if (!(e instanceof PortalCreateEvent portalCreateEvent))
			return null;

		List<?> blocks = portalCreateEvent.getBlocks();
		return blocks.stream()
			.map(block -> ((BlockState) block).getBlock())
			.iterator();
	}

	@Override
	public boolean isSingle() {
		return false;
	}

	@Override
	public boolean isDefault() {
		return true;
	}

	@Override
	public Class<Block> getReturnType() {
		return Block.class;
	}

	@Override
	public String toString(@Nullable Event e, boolean debug) {
		return "the portal blocks";
	}

}
