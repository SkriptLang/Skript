package ch.njol.skript.classes;

import ch.njol.yggdrasil.Fields;
import org.bukkit.Bukkit;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.configuration.serialization.ConfigurationSerializable;
import org.jetbrains.annotations.Nullable;

import java.io.NotSerializableException;
import java.io.StreamCorruptedException;

/**
 * Uses strings for serialisation because the whole ConfigurationSerializable interface is badly documented, and especially DelegateDeserialization doesn't work well with
 * Yggdrasil.
 * 
 * @author Peter Güttinger
 */
public class ConfigurationSerializer<T extends ConfigurationSerializable> extends Serializer<T> {
	
	@Override
	public Fields serialize(final T o) throws NotSerializableException {
		final Fields f = new Fields();
		f.putObject("value", serializeCS(o));
		return f;
	}
	
	@Override
	public boolean mustSyncDeserialization() {
		return false;
	}
	
	@Override
	public boolean canBeInstantiated() {
		return false;
	}

	@Override
	protected T deserialize(final Fields fields) throws StreamCorruptedException {
		final String val = fields.getObject("value", String.class);
		if (val == null)
			throw new StreamCorruptedException();
		final ClassInfo<? extends T> info = this.info;
		assert info != null;
		final T t = deserializeCS(val, info.getC());
		if (t == null)
			throw new StreamCorruptedException();
		return t;
	}
	
	// reused on the main thread, since creating a YamlConfiguration creates a whole YAML engine, which costs more than
	// saving most values with it. Off the main thread, and if it's somehow already in use, a new one is created.
	private static @Nullable YamlConfiguration mainThreadYaml;
	private static boolean mainThreadYamlInUse;

	public static String serializeCS(final ConfigurationSerializable o) {
		if (mainThreadYamlInUse || Bukkit.getServer() == null || !Bukkit.isPrimaryThread())
			return saveToString(new YamlConfiguration(), o);
		if (mainThreadYaml == null)
			mainThreadYaml = new YamlConfiguration();
		YamlConfiguration y = mainThreadYaml;
		mainThreadYamlInUse = true;
		try {
			return saveToString(y, o);
		} finally {
			y.set("value", null); // don't keep the value alive
			mainThreadYamlInUse = false;
		}
	}

	private static String saveToString(YamlConfiguration y, ConfigurationSerializable o) {
		y.set("value", o);
		return "" + y.saveToString();
	}
	
	@SuppressWarnings("unchecked")
	@Nullable
	public static <T extends ConfigurationSerializable> T deserializeCS(final String s, final Class<T> c) {
		final YamlConfiguration y = new YamlConfiguration();
		try {
			y.loadFromString(s);
		} catch (final InvalidConfigurationException e) {
			return null;
		}
		final Object o = y.get("value");
		if (!c.isInstance(o))
			return null;
		return (T) o;
	}
	
	@Override
	@Nullable
	public <E extends T> E newInstance(final Class<E> c) {
		assert false;
		return null;
	}
	
	@Override
	public void deserialize(final T o, final Fields fields) throws StreamCorruptedException {
		assert false;
	}
	
	@Override
	@Deprecated(since = "2.3.0", forRemoval = true)
	@Nullable
	public T deserialize(final String s) {
		final ClassInfo<? extends T> info = this.info;
		assert info != null;
		return deserializeCSOld(s, info.getC());
	}
	
	@SuppressWarnings("unchecked")
	@Deprecated(since = "2.3.0", forRemoval = true)
	@Nullable
	public static <T extends ConfigurationSerializable> T deserializeCSOld(final String s, final Class<T> c) {
		final YamlConfiguration y = new YamlConfiguration();
		try {
			y.loadFromString(s.replace("\uFEFF", "\n"));
		} catch (final InvalidConfigurationException e) {
			return null;
		}
		final Object o = y.get("value");
		if (!c.isInstance(o))
			return null;
		return (T) o;
	}
	
}
