package ch.njol.skript.effects;

import ch.njol.skript.Skript;
import ch.njol.skript.bukkitutil.SoundUtils;
import ch.njol.skript.bukkitutil.sounds.SoundReceiver;
import ch.njol.skript.doc.*;
import ch.njol.skript.lang.Effect;
import ch.njol.skript.lang.Expression;
import ch.njol.skript.lang.SkriptParser.ParseResult;
import ch.njol.util.Kleenean;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.SoundCategory;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalLong;

@Name("Play Sound")
@Description({
	"Plays a sound at given location for everyone or just for given players, or plays a sound to specified players. " +
	"Both Minecraft sound names and " +
	"<a href=\"https://hub.spigotmc.org/javadocs/spigot/org/bukkit/Sound.html\">Spigot sound names</a> " +
	"are supported. Playing resource pack sounds are supported too. The sound category is 'master' by default. ",
	"",
	"When running 1.19+, playing a sound from an entity directly will result in the sound coming from said entity, even while moving.",
	"If the sound is custom, a location emitter will follow the entity. Do note that pitch and volume ",
	"are reflected based on the entity, and Minecraft may not use the values from this syntax.",
	"",
	"Minecraft sometimes has a set of sounds under one sound ID that will randomly play. " +
	"To counter this, you can directly state which seed to use.",
	"",
	"Please note that sound names can get changed in any Minecraft or Spigot version, or even removed from Minecraft itself.",
})
@Example("play sound \"block.note_block.pling\"")
@Example("play sound \"entity.experience_orb.pickup\" with volume 0.5 to the player")
@Example("play sound \"custom.music.1\" in jukebox category at {speakerBlock}")
@Example("play sound \"BLOCK_AMETHYST_BLOCK_RESONATE\" with seed 1 on target entity for the player")
@Since("2.2-dev28, 2.4 (sound categories), 2.9 (sound seed & entity emitter)")
public class EffPlaySound extends Effect {

	static {
		Skript.registerEffect(EffPlaySound.class,
				"play sound[s] %strings% [[with] seed %-number%] [(in|from) %-soundcategory%] " +
						"[(at|with) volume %-number%] [(and|at|with) pitch %-number%] (at|on|from) %locations/entities% [(to|for) %-players%]",
				"play sound[s] %strings% [[with] seed %-number%] [(in|from) %-soundcategory%] " +
						"[(at|with) volume %-number%] [(and|at|with) pitch %-number%] [(to|for) %players%] [(at|on|from) %-locations/entities%]"
		);
	}

	private Expression<String> sounds;


	private @Nullable Expression<SoundCategory> category;

	private @Nullable Expression<Player> players;

	private @Nullable Expression<Number> volume;

	private @Nullable Expression<Number> pitch;

	private @Nullable Expression<Number> seed;

	private @Nullable Expression<?> emitters;

	@Override
	@SuppressWarnings("unchecked")
	public boolean init(Expression<?>[] exprs, int matchedPattern, Kleenean isDelayed, ParseResult parseResult) {
		sounds = (Expression<String>) exprs[0];
		seed = (Expression<Number>) exprs[1];
		category = (Expression<SoundCategory>) exprs[2];
		volume = (Expression<Number>) exprs[3];
		pitch = (Expression<Number>) exprs[4];
		if (matchedPattern == 0) {
			emitters = exprs[5];
			players = (Expression<Player>) exprs[6];
		} else {
			players = (Expression<Player>) exprs[5];
			emitters = exprs[6];
		}
		return true;
	}

	@Override
	protected void execute(Event event) {
		OptionalLong seed = OptionalLong.empty();
		if (this.seed != null) {
			Number number = this.seed.getSingle(event);
			if (number != null)
				seed = OptionalLong.of(number.longValue());
		}
		SoundCategory category = this.category == null ? SoundCategory.MASTER : this.category.getOptionalSingle(event)
				.orElse(SoundCategory.MASTER);
		float volume = this.volume == null ? 1 : this.volume.getOptionalSingle(event)
				.orElse(1)
				.floatValue();
		float pitch = this.pitch == null ? 1 : this.pitch.getOptionalSingle(event)
				.orElse(1)
				.floatValue();

		// validate strings
		List<NamespacedKey> validSounds = new ArrayList<>();
		for (String sound : sounds.getArray(event)) {
			NamespacedKey key = SoundUtils.getKey(sound);
			if (key == null)
				continue;
			validSounds.add(key);
		}

		if (validSounds.isEmpty())
			return;

		// play sounds
		if (players != null) {
			if (emitters == null) {
				for (Player player : players.getArray(event)) {
					SoundReceiver receiver = SoundReceiver.of(player);
					Location emitter = player.getLocation();
					for (NamespacedKey sound : validSounds)
						receiver.playSound(emitter, sound, category, volume, pitch, seed);
				}
			} else {
				for (Player player : players.getArray(event)) {
					SoundReceiver receiver = SoundReceiver.of(player);
					for (Object emitter : emitters.getArray(event)) {
						if (emitter instanceof Location location) {
							for (NamespacedKey sound : validSounds)
								receiver.playSound(location, sound, category, volume, pitch, seed);
						} else if (emitter instanceof Entity entity) {
							for (NamespacedKey sound : validSounds)
								receiver.playSound(entity, sound, category, volume, pitch, seed);
						}
					}
				}
			}
		} else if (emitters != null) {
			for (Object emitter : emitters.getArray(event)) {
				if (emitter instanceof Entity entity) {
					SoundReceiver receiver = SoundReceiver.of(entity.getWorld());
					for (NamespacedKey sound : validSounds)
						receiver.playSound(entity, sound, category, volume, pitch, seed);
				} else if (emitter instanceof Location location) {
					SoundReceiver receiver = SoundReceiver.of(location.getWorld());
					for (NamespacedKey sound : validSounds)
						receiver.playSound(location, sound, category, volume, pitch, seed);
				}
			}
		}
	}

	@Override
	public String toString(@Nullable Event event, boolean debug) {
		StringBuilder builder = new StringBuilder()
				.append("play sound ")
				.append(sounds.toString(event, debug));

		if (seed != null)
			builder.append(" with seed ").append(seed.toString(event, debug));
		if (category != null)
			builder.append(" in ").append(category.toString(event, debug));
		if (volume != null)
			builder.append(" with volume ").append(volume.toString(event, debug));
		if (pitch != null)
			builder.append(" with pitch ").append(pitch.toString(event, debug));
		if (emitters != null)
			builder.append(" from ").append(emitters.toString(event, debug));
		if (players != null)
			builder.append(" to ").append(players.toString(event, debug));
		
		return builder.toString();
	}

}
