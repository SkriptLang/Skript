package ch.njol.skript.expressions;

import ch.njol.skript.Skript;
import ch.njol.skript.aliases.ItemType;
import ch.njol.skript.bukkitutil.SoundUtils;
import ch.njol.skript.doc.Description;
import ch.njol.skript.doc.Example;
import ch.njol.skript.doc.Name;
import ch.njol.skript.doc.Since;
import ch.njol.skript.expressions.base.SimplePropertyExpression;
import ch.njol.skript.lang.Expression;
import ch.njol.skript.lang.SkriptParser.ParseResult;
import ch.njol.skript.lang.util.SimpleExpression;
import ch.njol.util.Kleenean;
import org.bukkit.Sound;
import org.bukkit.SoundGroup;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.event.Event;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

@Name("Block Sound")
@Description({
	"Gets the sound that a given block, blockdata, or itemtype will use in a specific scenario.",
	"This will return a string in the form of \"SOUND_EXAMPLE\", which can be used in the play sound syntax.",
	"",
	"Check out <a href=\"https://minecraft.wiki/w/Sounds.json\">this website</a> for a list of sounds in Minecraft, " +
		"or <a href=\"https://minecraft.wiki/w/Sound\">this one</a> to go to the Sounds wiki page."
})
@Example("play sound (break sound of dirt) at all players")
@Example("set {_sounds::*} to place sounds of dirt, grass block, blue wool and stone")
@Since("2.10")
public class ExprBlockSound extends SimpleExpression<String> {

	private static final boolean HAS_NULLABLE_SOUND_GROUPS = Skript.methodExists(SoundGroup.class, "breakSound");

	public enum SoundType {
		BREAK {
			@Override
			public Sound getSound(SoundGroup group) {
				if (HAS_NULLABLE_SOUND_GROUPS) {
					return group.breakSound();
				}
				return group.getBreakSound();
			}
		},

		FALL {
			@Override
			public Sound getSound(SoundGroup group) {
				if (HAS_NULLABLE_SOUND_GROUPS) {
					return group.fallSound();
				}
				return group.getFallSound();
			}
		},

		HIT {
			@Override
			public Sound getSound(SoundGroup group) {
				if (HAS_NULLABLE_SOUND_GROUPS) {
					return group.hitSound();
				}
				return group.getHitSound();
			}
		},

		PLACE {
			@Override
			public Sound getSound(SoundGroup group) {
				if (HAS_NULLABLE_SOUND_GROUPS) {
					return group.placeSound();
				}
				return group.getPlaceSound();
			}
		},

		STEP {
			@Override
			public Sound getSound(SoundGroup group) {
				if (HAS_NULLABLE_SOUND_GROUPS) {
					return group.stepSound();
				}
				return group.getStepSound();
			}
		};

		public abstract @Nullable Sound getSound(SoundGroup group);
	}

	static {
		SimplePropertyExpression.register(ExprBlockSound.class, String.class, "(1:break|2:fall|3:hit|4:place|5:step) sound[s]", "blocks/blockdatas/itemtypes");
	}

	private SoundType soundType;
	private Expression<?> objects;

	@Override
	public boolean init(Expression<?>[] exprs, int matchedPattern, Kleenean isDelayed, ParseResult parseResult) {
		soundType = SoundType.values()[parseResult.mark - 1];
		objects = exprs[0];
		return true;
	}

	@Override
	protected String @Nullable [] get(Event event) {
		return objects.stream(event)
			.map(this::convertAndGetSound)
			.filter(Objects::nonNull)
			.distinct()
			.map(sound -> SoundUtils.getKey(sound).getKey())
			.toArray(String[]::new);
	}

	private @Nullable SoundGroup getSoundGroup(Object object) {
		if (object instanceof Block block) {
			return block.getBlockData().getSoundGroup();
		} else if (object instanceof BlockData data) {
			return data.getSoundGroup();
		} else if (object instanceof ItemType item) {
			if (item.hasBlock())
				return item.getMaterial().createBlockData().getSoundGroup();
		}
		return null;
	}

	private @Nullable Sound convertAndGetSound(Object object) {
		SoundGroup group = getSoundGroup(object);
		if (group == null)
			return null;
		return this.soundType.getSound(group);
	}

	@Override
	public boolean isSingle() {
		return objects.isSingle();
	}

	@Override
	public @NotNull Class<? extends String> getReturnType() {
		return String.class;
	}

	@Override
	public @NotNull String toString(@Nullable Event event, boolean debug) {
		return this.soundType.name().toLowerCase() + " sound of " + objects.toString(event, debug);
	}

}
