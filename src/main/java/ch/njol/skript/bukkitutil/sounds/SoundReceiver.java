package ch.njol.skript.bukkitutil.sounds;

import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

import java.util.OptionalLong;

/**
 * Adapter pattern to unify {@link World} and {@link Player} playSound methods.
 */
public interface SoundReceiver {

	void playSound(Location location, NamespacedKey sound, SoundCategory category, float volume, float pitch, OptionalLong seed);
	void playSound(Entity entity, NamespacedKey sound, SoundCategory category, float volume, float pitch, OptionalLong seed);

	static SoundReceiver of(Player player) { return new PlayerSoundReceiver(player); }
	static SoundReceiver of(World world) { return new WorldSoundReceiver(world); }

	// Player adapter pattern
	class PlayerSoundReceiver implements SoundReceiver {

		private final Player player;

		protected PlayerSoundReceiver(Player player) {
			this.player = player;
		}

		@Override
		public void playSound(Location location, NamespacedKey sound, SoundCategory category, float volume, float pitch, OptionalLong seed) {
			AdventureSoundUtils.playSound(player, location, sound, category, volume, pitch, seed);
		}

		@Override
		public void playSound(Entity entity, NamespacedKey sound, SoundCategory category, float volume, float pitch, OptionalLong seed) {
			AdventureSoundUtils.playSound(player, entity, sound, category, volume, pitch, seed);
		}
	}

	// World adapter pattern
	class WorldSoundReceiver implements SoundReceiver {

		private final World world;

		protected WorldSoundReceiver(World world) {
			this.world = world;
		}

		@Override
		public void playSound(Location location, NamespacedKey sound, SoundCategory category, float volume, float pitch, OptionalLong seed) {
			AdventureSoundUtils.playSound(world, location, sound, category, volume, pitch, seed);
		}

		@Override
		public void playSound(Entity entity, NamespacedKey sound, SoundCategory category, float volume, float pitch, OptionalLong seed) {
			AdventureSoundUtils.playSound(world, entity, sound, category, volume, pitch, seed);
		}
	}
}
