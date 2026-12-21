package org.skriptlang.skript.variables.storage;

import ch.njol.skript.config.Config;
import ch.njol.skript.config.SectionNode;
import ch.njol.skript.log.LogEntry;
import ch.njol.skript.log.RetainingLogHandler;
import org.jetbrains.annotations.Nullable;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.logging.Level;

import static org.junit.Assert.*;

/**
 * Tests reading a {@link VariableStorage}'s {@code loading} option: {@code startup} or {@code on demand}.
 */
public class VariableStorageLoadingTest {

	/**
	 * What configuring a storage did: the storage, if its config was accepted, and what was logged.
	 */
	private record Configured(@Nullable RecordingStorage storage, List<LogEntry> log) {

		RecordingStorage accepted() {
			assertNotNull("the config should be accepted, but logged " + log, storage);
			return storage;
		}

		List<LogEntry> at(Level level) {
			return log.stream().filter(entry -> entry.getLevel() == level).toList();
		}

	}

	/**
	 * Configures a storage from a database section with the given entries, one per line.
	 *
	 * @param supported whether the storage can load on demand
	 */
	private static Configured configure(boolean supported, String... entries) throws IOException {
		StringBuilder text = new StringBuilder("test:\n");
		for (String entry : entries)
			text.append('\t').append(entry).append('\n');
		Config config = new Config(new ByteArrayInputStream(text.toString().getBytes(StandardCharsets.UTF_8)),
			"test.sk", false, false, ":");
		RecordingStorage storage = new RecordingStorage();
		storage.onDemandSupported = supported;
		try (RetainingLogHandler log = new RetainingLogHandler().start()) { // keeps expected messages out of the log
			boolean loaded = storage.loadConfig((SectionNode) config.getMainNode().get("test"));
			return new Configured(loaded ? storage : null, List.copyOf(log.getLog()));
		}
	}

	@Test
	public void loadsAtStartupByDefault() throws IOException {
		Configured configured = configure(true);
		assertFalse(configured.accepted().loadsOnDemand());
		assertEquals(List.of(), configured.log());
	}

	@Test
	public void startupCanBeWrittenOut() throws IOException {
		assertFalse(configure(true, "loading: startup").accepted().loadsOnDemand());
	}

	@Test
	public void onDemandOnAStorageThatSupportsIt() throws IOException {
		Configured configured = configure(true, "loading: on demand");
		assertTrue(configured.accepted().loadsOnDemand());
		assertEquals(List.of(), configured.log());
	}

	@Test
	public void caseAndSurroundingSpacesDontMatter() throws IOException {
		assertTrue(configure(true, "loading: On Demand ").accepted().loadsOnDemand());
		assertFalse(configure(true, "loading: STARTUP").accepted().loadsOnDemand());
	}

	@Test
	public void configureAlreadyKnowsHowItLoads() throws IOException {
		assertEquals(Boolean.TRUE, configure(true, "loading: on demand").accepted().onDemandInConfigure);
		assertEquals(Boolean.FALSE, configure(true).accepted().onDemandInConfigure);
	}

	@Test
	public void anUnknownValueIsAnError() throws IOException {
		Configured configured = configure(true, "loading: lazily");
		assertNull("the config should be rejected", configured.storage());
		List<LogEntry> errors = configured.at(Level.SEVERE);
		assertEquals(1, errors.size());
		assertTrue(errors.get(0).getMessage(), errors.get(0).getMessage().contains("'lazily'"));
	}

	@Test
	public void onDemandWithoutSupportWarnsAndLoadsAtStartup() throws IOException {
		Configured configured = configure(false, "loading: on demand");
		assertFalse("it should fall back to loading at startup", configured.accepted().loadsOnDemand());
		assertEquals(Boolean.FALSE, configured.accepted().onDemandInConfigure);
		List<LogEntry> warnings = configured.at(Level.WARNING);
		assertEquals(1, warnings.size());
		assertTrue(warnings.get(0).getMessage(), warnings.get(0).getMessage().contains("can't load its variables on demand"));
		assertEquals(List.of(), configured.at(Level.SEVERE));
	}

	@Test
	public void startupWithoutSupportIsFine() throws IOException {
		Configured configured = configure(false, "loading: startup");
		assertFalse(configured.accepted().loadsOnDemand());
		assertEquals(List.of(), configured.log());
	}

}
