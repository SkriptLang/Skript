package org.skriptlang.skript.variables.storage.jdbc;

import ch.njol.skript.config.Config;
import ch.njol.skript.config.SectionNode;
import ch.njol.skript.log.BlockingLogHandler;
import ch.njol.skript.log.LogEntry;
import ch.njol.skript.log.RetainingLogHandler;
import ch.njol.skript.variables.SerializedVariable;
import org.jetbrains.annotations.Nullable;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.skriptlang.skript.addon.SkriptAddon;
import org.skriptlang.skript.variables.VariableMap;
import org.skriptlang.skript.variables.storage.CsvFormat;
import org.skriptlang.skript.variables.storage.LoadListener;
import org.skriptlang.skript.variables.storage.LoadRequest;
import org.skriptlang.skript.variables.storage.VariableStorage;
import org.skriptlang.skript.variables.storage.VariableStorageManager;
import org.skriptlang.skript.variables.storage.flatfile.FlatFileStorage;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.stream.Stream;

import static org.junit.Assert.*;

/**
 * Tests loading from {@link SQLiteStorage} through a {@link VariableStorageManager}, with rows written to the file
 * directly over JDBC, saving to it, and backing it up. Needs a server, since it logs through Skript
 * and the SQLite driver comes with Paper.
 */
public class SQLiteStorageTest {

	private static final String TEXT = "text";
	private static final String TABLE = JdbcStorage.DEFAULT_TABLE;

	private Path folder;
	private Path file;
	private final List<VariableStorageManager> managers = new ArrayList<>();

	/**
	 * An SQLite storage that says every table is the same one, so the same-table check can be tested.
	 * The real key includes the file, and the base class already refuses two storages on one file.
	 */
	static final class SameTableStorage extends SQLiteStorage {

		SameTableStorage(SkriptAddon registeringAddon, String type) {
			super(registeringAddon, type);
		}

		@Override
		protected String tableKey(String table) {
			return "the same table";
		}

	}

	/**
	 * An SQLite storage that can only save names up to 10 characters, like MySQL can only save up to 768.
	 */
	static final class ShortNameStorage extends SQLiteStorage {

		ShortNameStorage(SkriptAddon registeringAddon, String type) {
			super(registeringAddon, type);
		}

		@Override
		protected int maxNameLength() {
			return 10;
		}

	}

	/**
	 * An SQLite storage that can only save values up to 10 bytes, like MySQL can only save values that fit in a packet.
	 */
	static final class SmallValueStorage extends SQLiteStorage {

		SmallValueStorage(SkriptAddon registeringAddon, String type) {
			super(registeringAddon, type);
		}

		@Override
		protected long maxValueLength() {
			return 10;
		}

	}

	/**
	 * An SQLite storage that sends upserts as statements of up to 3 rows and 400 bytes, the way MySQL does with 1000 rows
	 * and its packet size, so that path is tested without a MySQL server.
	 * A short row, such as {@code r1 = x}, counts as 138 bytes.
	 */
	static final class MultiRowStorage extends SQLiteStorage {

		/**
		 * The row count of every upsert prepared, in order. A full statement is only prepared once per save.
		 */
		final List<Integer> prepared = new ArrayList<>();

		MultiRowStorage(SkriptAddon registeringAddon, String type) {
			super(registeringAddon, type);
		}

		@Override
		int rowsPerStatement() {
			return 3;
		}

		@Override
		protected long maxStatementBytes() {
			return 400;
		}

		@Override
		protected String upsertSql(String table, List<String> columns, int rows) {
			prepared.add(rows);
			return super.upsertSql(table, columns, rows);
		}

	}

	@Before
	public void setUp() throws IOException {
		folder = Files.createTempDirectory("skript-sqlite-test");
		file = folder.resolve("variables.sqlite");
	}

	@After
	public void tearDown() throws IOException {
		managers.forEach(this::close);
		try (Stream<Path> paths = Files.walk(folder)) {
			for (Path path : paths.sorted(Comparator.reverseOrder()).toList())
				Files.delete(path);
		}
	}

	// ---- helpers ----

	/**
	 * Loads the given databases into a new manager, with values stored as UTF-8 text.
	 *
	 * @param globals    Where the variables go
	 * @param successful Whether loading should work
	 * @param databases  The sections inside {@code databases:}, already indented by one tab
	 */
	private VariableStorageManager loadExpecting(VariableMap globals, boolean successful, String databases) {
		VariableStorageManager manager = new VariableStorageManager(globals,
			value -> value == null ? null : value(String.valueOf(value)),
			(type, data) -> type.equals(TEXT) ? new String(data, StandardCharsets.UTF_8) : null,
			Runnable::run);
		// a subclass of a registered type can't be registered too, so only register the one the config uses
		if (databases.contains("type: sametable")) {
			manager.register(null, SameTableStorage.class, SameTableStorage::new, "sametable");
		} else if (databases.contains("type: shortnames")) {
			manager.register(null, ShortNameStorage.class, ShortNameStorage::new, "shortnames");
		} else if (databases.contains("type: smallvalues")) {
			manager.register(null, SmallValueStorage.class, SmallValueStorage::new, "smallvalues");
		} else if (databases.contains("type: multirow")) {
			manager.register(null, MultiRowStorage.class, MultiRowStorage::new, "multirow");
		} else if (databases.contains("type: csv")) {
			manager.register(null, FlatFileStorage.class, FlatFileStorage::new, "csv");
		} else {
			manager.register(null, SQLiteStorage.class, SQLiteStorage::new, "sqlite");
		}
		String config = "databases:\n" + databases;
		SectionNode node;
		try {
			node = (SectionNode) new Config(new ByteArrayInputStream(config.getBytes(StandardCharsets.UTF_8)),
				"test.sk", false, true, ":").getMainNode().get("databases");
		} catch (IOException e) {
			throw new UncheckedIOException(e); // can't happen when reading from memory
		}
		managers.add(manager);
		try (BlockingLogHandler ignored = new BlockingLogHandler().start()) {
			assertEquals(successful, manager.load(node));
		}
		return manager;
	}

	/**
	 * Loads {@link #file} with the default table into a new manager, and checks it worked.
	 */
	private VariableStorageManager load(VariableMap globals) {
		return loadExpecting(globals, true, database("default", "sqlite", file));
	}

	/**
	 * @return A database section for the config, with any extra lines after the file
	 */
	private static String database(String name, String type, Path file, String... extra) {
		StringBuilder section = new StringBuilder("\t" + name + ":\n\t\ttype: " + type
			+ "\n\t\tfile: " + file.toString().replace('\\', '/') + "\n");
		for (String line : extra)
			section.append("\t\t").append(line).append("\n");
		return section.toString();
	}

	private void close(VariableStorageManager manager) {
		try (BlockingLogHandler ignored = new BlockingLogHandler().start()) {
			manager.close();
		}
	}

	/**
	 * Loads the file once and closes it again, so the tables exist and rows can be put in directly.
	 */
	private void createTables() {
		close(load(VariableMap.concurrent()));
	}

	/**
	 * Loads the file into a new manager, and returns what it holds.
	 */
	private Map<String, Object> loaded() {
		VariableMap globals = VariableMap.concurrent();
		load(globals);
		return globals.getAll();
	}

	private static SerializedVariable.Value value(String text) {
		return new SerializedVariable.Value(TEXT, text.getBytes(StandardCharsets.UTF_8));
	}

	private Connection open() throws SQLException {
		return DriverManager.getConnection("jdbc:sqlite:" + file.toAbsolutePath());
	}

	/**
	 * Runs statements on the file directly.
	 */
	private void sql(String... statements) throws SQLException {
		try (Connection connection = open(); Statement statement = connection.createStatement()) {
			for (String sql : statements)
				statement.execute(sql);
		}
	}

	/**
	 * Puts a row into the table directly, as if a save wrote it.
	 */
	private void insert(String name, String type, byte[] data) throws SQLException {
		try (Connection connection = open(); PreparedStatement statement = connection.prepareStatement(
				"INSERT INTO " + TABLE + " (name, type, value) VALUES (?, ?, ?)")) {
			statement.setString(1, name);
			statement.setString(2, type);
			statement.setBytes(3, data);
			statement.executeUpdate();
		}
	}

	private void insert(String name, String text) throws SQLException {
		insert(name, TEXT, text.getBytes(StandardCharsets.UTF_8));
	}

	/**
	 * @return The first column of the first row the query gives, or null if it gives none
	 */
	private Object query(String sql) throws SQLException {
		try (Connection connection = open(); Statement statement = connection.createStatement();
			 ResultSet result = statement.executeQuery(sql)) {
			return result.next() ? result.getObject(1) : null;
		}
	}

	private List<String> names() throws SQLException {
		List<String> names = new ArrayList<>();
		try (Connection connection = open(); Statement statement = connection.createStatement();
			 ResultSet result = statement.executeQuery("SELECT name FROM " + TABLE + " ORDER BY name")) {
			while (result.next())
				names.add(result.getString(1));
		}
		return names;
	}

	private static JdbcStorage storage(VariableStorageManager manager) {
		return (JdbcStorage) manager.storages().get(0);
	}

	/**
	 * Loads the file and returns its storage, for saving batches to it directly.
	 */
	private JdbcStorage loadedStorage() {
		return storage(load(VariableMap.concurrent()));
	}

	/**
	 * Saves a batch straight to the storage, like its saving thread does.
	 */
	private static void save(JdbcStorage storage, List<String> clears, SerializedVariable... changes) throws IOException {
		try (BlockingLogHandler ignored = new BlockingLogHandler().start()) {
			storage.save(new VariableStorage.Batch(clears, List.of(changes)));
		}
	}

	private static SerializedVariable change(String name, String text) {
		return new SerializedVariable(name, value(text));
	}

	private static SerializedVariable deletion(String name) {
		return new SerializedVariable(name, null);
	}

	/**
	 * A row as it is in the table.
	 *
	 * @param text The value as text
	 */
	private record Row(String type, String text) {}

	/**
	 * @return The row with the given name, or null if there is none
	 */
	private @Nullable Row row(String name) throws SQLException {
		try (Connection connection = open(); PreparedStatement statement = connection.prepareStatement(
				"SELECT type, value FROM " + TABLE + " WHERE name = ?")) {
			statement.setString(1, name);
			try (ResultSet result = statement.executeQuery()) {
				if (!result.next())
					return null;
				return new Row(result.getString(1), new String(result.getBytes(2), StandardCharsets.UTF_8));
			}
		}
	}

	/**
	 * Writes a backup of the storage, like its saving thread does, and returns it as text.
	 */
	private static String backup(JdbcStorage storage) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		storage.writeBackup(out);
		return out.toString(StandardCharsets.UTF_8);
	}

	/**
	 * @return The rows of a CSV file's text, without its header and blank lines
	 */
	private static List<String> csvRows(String text) {
		return text.lines().filter(line -> !line.isBlank() && !line.startsWith("#")).map(String::strip).toList();
	}

	private static String csvRow(String name, String text) {
		StringBuilder row = new StringBuilder();
		CsvFormat.appendRow(row, name, value(text));
		return row.toString().strip();
	}

	private long counter() throws SQLException {
		return ((Number) query("SELECT version FROM " + TABLE + "_meta WHERE id = 0")).longValue();
	}

	@Test
	public void loadingAnEmptyFileCreatesTheTables() throws SQLException {
		VariableStorageManager manager = load(VariableMap.concurrent());
		assertEquals(0, storage(manager).loadedVersion());
		close(manager);

		assertEquals(0L, ((Number) query("SELECT COUNT(*) FROM " + TABLE)).longValue());
		assertEquals(0L, ((Number) query("SELECT version FROM " + TABLE + "_meta WHERE id = 0")).longValue());
	}

	@Test
	public void manyDeletionsAreSentInMultiRowStatements() throws Exception {
		JdbcStorage storage = loadedMultiRowStorage();
		SerializedVariable[] changes = new SerializedVariable[10];
		SerializedVariable[] deletions = new SerializedVariable[9];
		for (int i = 0; i < changes.length; i++)
			changes[i] = change("r" + i, "x");
		for (int i = 0; i < deletions.length; i++)
			deletions[i] = deletion("r" + i); // 3 to a statement, by count: each name is only 22 bytes
		deletions[8] = deletion("r8" + "y".repeat(100)); // a name that doesn't exist, over the limit alone
		save(storage, List.of(), changes);
		save(storage, List.of(), deletions);

		assertEquals(List.of("r8", "r9"), names());
	}

	@Test
	public void anotherServerSavingToTheTableIsWarnedAboutOnce() throws Exception {
		JdbcStorage storage = storage(load(VariableMap.concurrent()));
		assertEquals(List.of(), saveWarnings(storage, change("a", "1")));

		sql("UPDATE " + TABLE + "_meta SET version = version + 1 WHERE id = 0"); // as another server's save would
		List<String> warnings = saveWarnings(storage, change("b", "2"));
		assertEquals(warnings.toString(), 1, warnings.size());
		assertTrue(warnings.get(0), warnings.get(0).contains("isn't supported"));

		sql("UPDATE " + TABLE + "_meta SET version = version + 1 WHERE id = 0");
		assertEquals(List.of(), saveWarnings(storage, change("c", "3"))); // once is enough
	}

	@Test
	public void anotherServerSavingBeforeTheFirstSaveIsNoticed() throws Exception {
		JdbcStorage storage = storage(load(VariableMap.concurrent()));
		sql("UPDATE " + TABLE + "_meta SET version = version + 1 WHERE id = 0");

		assertEquals(1, saveWarnings(storage, change("a", "1")).size());
	}

	/**
	 * Saves a batch of changes, and returns the warnings that printed.
	 */
	private static List<String> saveWarnings(JdbcStorage storage, SerializedVariable... changes) throws IOException {
		try (RetainingLogHandler log = new RetainingLogHandler().start()) {
			storage.save(new VariableStorage.Batch(List.of(), List.of(changes)));
			return log.getLog().stream()
				.filter(entry -> entry.getLevel().intValue() >= Level.WARNING.intValue())
				.map(LogEntry::getMessage)
				.toList();
		}
	}

	@Test
	public void walModeIsOn() throws SQLException {
		createTables(); // WAL is kept in the file, so a new connection sees it
		assertEquals("wal", query("PRAGMA journal_mode"));
	}

	@Test
	public void loadingReadsTheVersionCounter() throws SQLException {
		createTables();
		sql("UPDATE " + TABLE + "_meta SET version = 7 WHERE id = 0");
		assertEquals(7, storage(load(VariableMap.concurrent())).loadedVersion());
	}

	@Test
	public void loadingAgainKeepsTheTables() throws SQLException {
		createTables();
		insert("a", "1");
		createTables(); // CREATE ... IF NOT EXISTS, and the meta row isn't inserted twice
		assertEquals(List.of("a"), names());
		assertEquals(1L, ((Number) query("SELECT COUNT(*) FROM " + TABLE + "_meta")).longValue());
	}

	// ---- loading rows ----

	@Test
	public void rowsAreLoaded() throws SQLException {
		createTables();
		String big = "x".repeat(100_000);
		insert("a", "1");
		insert("list::1", "one");
		insert("list::sub::2", "two");
		insert("unicode::ä::名前", "wert");
		insert("time::11:04 am", "narrow no-break space");
		insert("big", big);

		assertEquals(Map.of("a", "1", "list::1", "one", "list::sub::2", "two", "unicode::ä::名前", "wert",
			"time::11:04 am", "narrow no-break space", "big", big), loaded());
	}

	@Test
	public void badRowsAreSkippedAndKept() throws SQLException {
		createTables();
		insert("a", "1");
		insert("list::*", "a list can't hold a value");

		assertEquals(Map.of("a", "1"), loaded());
		// nothing is rewritten, so a later fix can still read it
		assertEquals(List.of("a", "list::*"), names());
	}

	// ---- loading on demand ----

	/**
	 * Loads {@link #file} with {@code loading: on demand} into a new manager, and checks it worked.
	 */
	private VariableStorageManager loadOnDemand(VariableMap globals) {
		return loadExpecting(globals, true, database("default", "sqlite", file, "loading: on demand"));
	}

	/**
	 * Passes on the names an on-demand load reports, and fails the test if it reports a value.
	 */
	private static final class NameCollector implements LoadListener {

		final List<String> names = new ArrayList<>();

		@Override
		public void loaded(String name, SerializedVariable.Value value) {
			fail("an on-demand storage shouldn't pass the value of '" + name + "'");
		}

		@Override
		public void stored(String name) {
			names.add(name);
		}

	}

	@Test
	public void loadingOnDemandPutsNoValuesInMemory() throws SQLException {
		createTables();
		insert("a", "1");
		insert("list::1", "one");
		insert("list::sub::2", "two");

		VariableMap globals = VariableMap.concurrent();
		close(loadOnDemand(globals)); // frees the file for the next load
		assertEquals("no values are put in memory, and SQLite didn't fall back to startup", Map.of(), globals.getAll());
		// the same file, loaded at startup, still has everything, since closing saves nothing over it
		assertEquals(Map.of("a", "1", "list::1", "one", "list::sub::2", "two"), loaded());
	}

	@Test
	public void loadingOnDemandReportsEveryNameWithoutItsValue() throws Exception {
		createTables();
		insert("a", "1");
		insert("list::1", "one");
		insert("unicode::ä::名前", "wert");
		insert("big", "x".repeat(100_000));
		insert("list::*", "a list can't hold a value");
		JdbcStorage storage = storage(loadOnDemand(VariableMap.concurrent()));

		NameCollector collector = new NameCollector();
		try (BlockingLogHandler ignored = new BlockingLogHandler().start()) { // the skipped list row is logged
			storage.load(collector);
		}
		assertEquals(List.of("a", "big", "list::1", "unicode::ä::名前"), collector.names.stream().sorted().toList());
		assertEquals("the broken row is still in the table", List.of("a", "big", "list::*", "list::1", "unicode::ä::名前"), names());
	}

	@Test
	public void loadingOnDemandStillReadsTheVersionCounter() throws SQLException {
		createTables();
		sql("UPDATE " + TABLE + "_meta SET version = 7 WHERE id = 0");
		assertEquals(7, storage(loadOnDemand(VariableMap.concurrent())).loadedVersion());
	}

	@Test
	public void loadingOnDemandRejectsEveryChangeToUnloadedData() throws SQLException {
		createTables();
		insert("old", "kept");
		insert("list::1", "x");
		VariableMap globals = VariableMap.concurrent();
		VariableStorageManager manager = loadOnDemand(globals);
		assertFalse("nothing is loaded, so a value could overwrite what's stored", manager.set("old", "new"));
		assertFalse(manager.setList("list", new String[]{"2"}, new Object[]{"two"}));
		assertFalse("deletes too", manager.set("old", null));
		assertFalse(manager.set("list::*", null));
		assertNull(globals.getVariable("old"));
		close(manager); // saves what's left

		assertEquals("rejected changes aren't saved", new Row(TEXT, "kept"), row("old"));
		assertEquals(new Row(TEXT, "x"), row("list::1"));
		assertNull(row("list::2"));
	}

	// ---- reading a load request ----

	/**
	 * Collects the values a request's read passes on, as text, and fails the test if a name is passed twice.
	 */
	static final class ValueCollector implements LoadListener {

		final Map<String, String> values = new HashMap<>();

		@Override
		public void loaded(String name, SerializedVariable.Value value) {
			String old = values.put(name, new String(value.data, StandardCharsets.UTF_8));
			assertNull("'" + name + "' was read twice", old);
		}

		@Override
		public void stored(String name) {
			fail("a request's read shouldn't pass names without values, but passed '" + name + "'");
		}

	}

	/**
	 * Reads a request from an on-demand storage of {@link #file}, and returns what it read.
	 */
	private Map<String, String> read(LoadRequest request) throws IOException {
		return read(storage(loadOnDemand(VariableMap.concurrent())), request);
	}

	private static Map<String, String> read(JdbcStorage storage, LoadRequest request) throws IOException {
		ValueCollector collector = new ValueCollector();
		try (BlockingLogHandler ignored = new BlockingLogHandler().start()) { // skipped rows are logged
			storage.load(request, collector);
		}
		return collector.values;
	}

	@Test
	public void aPrefixReadsItsWholeListAndNothingElse() throws Exception {
		createTables();
		insert("a", "parent");
		insert("a::1", "one");
		insert("a::b::2", "two");
		insert("a::b::c::3", "three");
		insert("a:x", "single colon");
		insert("a:;x", "at the upper bound");
		insert("ab::1", "sibling");
		insert("b::a::1", "elsewhere");

		assertEquals(Map.of("a::1", "one", "a::b::2", "two", "a::b::c::3", "three"),
			read(LoadRequest.of(List.of("a::"), List.of())));
	}

	@Test
	public void aUnicodePrefixReadsItsList() throws Exception {
		createTables();
		insert("ä::名前", "wert");
		insert("ä::b::x", "tiefer");
		insert("ä", "parent");
		insert("äb::x", "sibling");
		insert("a::x", "ascii");

		assertEquals(Map.of("ä::名前", "wert", "ä::b::x", "tiefer"), read(LoadRequest.of(List.of("ä::"), List.of())));
	}

	@Test
	public void severalPrefixesAreEachRead() throws Exception {
		createTables();
		insert("a::1", "one");
		insert("b::1", "two");
		insert("c::1", "not asked for");

		assertEquals(Map.of("a::1", "one", "b::1", "two"), read(LoadRequest.of(List.of("b::", "a::"), List.of())));
	}

	@Test
	public void exactNamesReadOnlyThemselves() throws Exception {
		createTables();
		insert("money", "5");
		insert("money::1", "in the list");
		insert("other", "not asked for");

		assertEquals(Map.of("money", "5"), read(LoadRequest.names(List.of("money", "missing"))));
	}

	@Test
	public void manyNamesAreReadInChunks() throws Exception {
		createTables();
		int count = 1_234; // two full chunks of 500 and a shorter last one
		Map<String, String> expected = new HashMap<>();
		List<String> asked = new ArrayList<>();
		try (Connection connection = open(); PreparedStatement statement = connection.prepareStatement(
				"INSERT INTO " + TABLE + " (name, type, value) VALUES (?, ?, ?)")) {
			connection.setAutoCommit(false);
			for (int i = 0; i < count; i++) {
				statement.setString(1, "n" + i);
				statement.setString(2, TEXT);
				statement.setBytes(3, String.valueOf(i).getBytes(StandardCharsets.UTF_8));
				statement.addBatch();
				expected.put("n" + i, String.valueOf(i));
				asked.add("n" + i);
			}
			statement.executeBatch();
			connection.commit();
		}
		asked.add("missing");

		assertEquals(expected, read(LoadRequest.names(asked)));
	}

	@Test
	public void aNameAndThePrefixCoveringItAreReadOnce() throws Exception {
		createTables();
		insert("a::1", "one");
		insert("a::2", "two");

		// the collector fails on a second read of a name
		assertEquals(Map.of("a::1", "one", "a::2", "two"), read(LoadRequest.of(List.of("a::"), List.of("a::1"))));
	}

	@Test
	public void badRowsUnderAPrefixAreSkippedAndKept() throws Exception {
		createTables();
		insert("list::1", "one");
		insert("list::*", "a list can't hold a value");

		assertEquals(Map.of("list::1", "one"), read(LoadRequest.of(List.of("list::"), List.of("list::*"))));
		assertEquals(List.of("list::*", "list::1"), names());
	}

	@Test
	public void anEmptyRequestReadsNothing() throws Exception {
		createTables();
		insert("a", "1");

		assertEquals(Map.of(), read(LoadRequest.of(List.of(), List.of())));
	}

	@Test
	public void aReadReturnsTheCounterItSaw() throws Exception {
		createTables();
		insert("a", "1");
		JdbcStorage storage = storage(loadOnDemand(VariableMap.concurrent()));
		sql("UPDATE " + TABLE + "_meta SET version = 7 WHERE id = 0");

		ValueCollector collector = new ValueCollector();
		assertEquals(7, storage.load(LoadRequest.names(List.of("a")), collector));
		assertEquals("the read doesn't move where polling starts", 0, storage.loadedVersion());
	}

	@Test
	public void aReadSeesWhatThisServerSaved() throws Exception {
		createTables();
		JdbcStorage storage = storage(loadOnDemand(VariableMap.concurrent()));
		save(storage, List.of(), change("a::1", "saved"), change("b", "too"));

		assertEquals(Map.of("a::1", "saved", "b", "too"), read(storage, LoadRequest.of(List.of("a::"), List.of("b"))));
	}

	@Test
	public void aListenerThatThrowsLeavesTheStorageUsable() throws Exception {
		createTables();
		insert("a", "1");
		JdbcStorage storage = storage(loadOnDemand(VariableMap.concurrent()));

		LoadListener throwing = new LoadListener() {
			@Override
			public void loaded(String name, SerializedVariable.Value value) {
				throw new IllegalStateException("thrown on purpose");
			}
		};
		assertThrows(IllegalStateException.class, () -> storage.load(LoadRequest.names(List.of("a")), throwing));
		// the transaction was rolled back, so the next read and save work
		assertEquals(Map.of("a", "1"), read(storage, LoadRequest.names(List.of("a"))));
		save(storage, List.of(), change("a", "2"));
		assertEquals(new Row(TEXT, "2"), row("a"));
	}

	@Test
	public void aTableWithOtherColumnsFailsTheLoad() throws SQLException {
		sql("CREATE TABLE " + TABLE + " (x INTEGER)", "INSERT INTO " + TABLE + " VALUES (1)");
		loadExpecting(VariableMap.concurrent(), false, database("default", "sqlite", file));
		// the foreign table is left alone
		assertEquals(1L, ((Number) query("SELECT x FROM " + TABLE)).longValue());
	}

	@Test
	public void aTableWithMissingColumnsFailsTheLoad() throws SQLException {
		// the counter can be made, but the column check fails
		sql("CREATE TABLE " + TABLE + " (name TEXT PRIMARY KEY, version INTEGER)");
		loadExpecting(VariableMap.concurrent(), false, database("default", "sqlite", file));
	}

	// ---- configuring ----

	@Test
	public void anInvalidTableNameFailsConfiguring() {
		loadExpecting(VariableMap.concurrent(), false, database("default", "sqlite", file, "table: 1abc"));
		loadExpecting(VariableMap.concurrent(), false, database("default", "sqlite", file, "table: no-dashes"));
		loadExpecting(VariableMap.concurrent(), false, database("default", "sqlite", file, "table: " + "a".repeat(59)));
	}

	@Test
	public void aLongTableNameWorks() throws SQLException {
		String table = "a".repeat(58);
		close(loadExpecting(VariableMap.concurrent(), true, database("default", "sqlite", file, "table: " + table)));
		assertEquals(0L, ((Number) query("SELECT version FROM " + table + "_meta WHERE id = 0")).longValue());
	}

	@Test
	public void twoDatabasesCantUseTheSameTable() throws Exception {
		VariableStorageManager manager = loadExpecting(VariableMap.concurrent(), false,
			database("first", "sametable", file) + database("second", "sametable", folder.resolve("other.sqlite")));
		// the second one failed, but the first one claimed the table first and still saves to it
		save(storage(manager), List.of(), change("a", "1"));
		assertEquals("1", row("a").text());
	}

	@Test
	public void aTableIsFreedWhenItsStorageCloses() {
		close(loadExpecting(VariableMap.concurrent(), true, database("first", "sametable", file)));
		loadExpecting(VariableMap.concurrent(), true, database("second", "sametable", folder.resolve("other.sqlite")));
	}

	@Test
	public void aTableIsFreedWhenLoadingFails() throws SQLException {
		sql("CREATE TABLE " + TABLE + " (x INTEGER)");
		loadExpecting(VariableMap.concurrent(), false, database("first", "sametable", file));
		loadExpecting(VariableMap.concurrent(), true, database("second", "sametable", folder.resolve("other.sqlite")));
	}

	@Test
	public void differentFilesCanUseTheSameTableName() {
		loadExpecting(VariableMap.concurrent(), true,
			database("first", "sqlite", file) + database("second", "sqlite", folder.resolve("other.sqlite")));
	}

	// ---- saving ----

	@Test
	public void variablesSetThroughTheManagerLoadBack() {
		VariableStorageManager manager = load(VariableMap.concurrent());
		manager.set("a", "1");
		manager.set("list::1", "one");
		manager.set("list::2", "two");
		manager.set("list::2", null);
		manager.set("gone::1", "x");
		manager.set("gone::*", null);
		close(manager); // saves what's left

		assertEquals(Map.of("a", "1", "list::1", "one"), loaded());
	}

	@Test
	public void anOverwriteKeepsTheNewValue() throws Exception {
		JdbcStorage storage = loadedStorage();
		save(storage, List.of(), change("a", "old"));
		save(storage, List.of(), change("a", "new"));

		Row row = row("a");
		assertEquals("new", row.text());
		assertEquals(TEXT, row.type());
	}

	@Test
	public void aDeletionRemovesTheRow() throws Exception {
		JdbcStorage storage = loadedStorage();
		save(storage, List.of(), change("a", "1"), change("b", "2"));
		save(storage, List.of(), deletion("a"));

		assertNull(row("a"));
		assertEquals("2", row("b").text());
	}

	@Test
	public void deletionsAndSetsInOneBatchBothApply() throws Exception {
		JdbcStorage storage = loadedStorage();
		save(storage, List.of(), change("a", "1"), change("b", "2"));
		save(storage, List.of(), deletion("a"), change("b", "new"), change("c", "3"), deletion("never set"));

		assertEquals(List.of("b", "c"), names());
		assertEquals("new", row("b").text());
	}

	@Test
	public void aClearOnlyRemovesItsList() throws Exception {
		JdbcStorage storage = loadedStorage();
		save(storage, List.of(), change("a", "own value"), change("a::b", "1"), change("a::b::c", "2"),
			change("ab::x", "3"), change("a:x", "4"));
		save(storage, List.of("a::"));

		assertNull(row("a::b"));
		assertNull(row("a::b::c"));
		assertEquals("own value", row("a").text());
		assertEquals("3", row("ab::x").text());
		assertEquals("4", row("a:x").text());
	}

	@Test
	public void underscoresInAClearedListArentWildcards() throws Exception {
		// LIKE 'my_list::%' would match myXlist too, since _ matches any character there
		JdbcStorage storage = loadedStorage();
		save(storage, List.of(), change("my_list::1", "1"), change("myXlist::1", "2"), change("MY_LIST::1", "3"));
		save(storage, List.of("my_list::"));

		assertNull(row("my_list::1"));
		assertEquals("2", row("myXlist::1").text());
		assertEquals("3", row("MY_LIST::1").text()); // and names are compared exactly, not ignoring case
	}

	@Test
	public void aSetAfterAClearInTheSameBatchSurvives() throws Exception {
		JdbcStorage storage = loadedStorage();
		save(storage, List.of(), change("a::1", "1"), change("a::2", "2"));
		save(storage, List.of("a::"), change("a::2", "new"));

		assertNull(row("a::1"));
		assertEquals("new", row("a::2").text());
	}

	@Test
	public void clearsApplyInOrder() throws Exception {
		JdbcStorage storage = loadedStorage();
		save(storage, List.of(), change("a::b::1", "1"), change("a::c", "2"));
		save(storage, List.of("a::b::", "a::"));

		assertNull(row("a::b::1"));
		assertNull(row("a::c"));
	}

	@Test
	public void savingTheSameBatchTwiceIsHarmless() throws Exception {
		JdbcStorage storage = loadedStorage();
		save(storage, List.of(), change("a::1", "1"), change("b", "2"));
		List<String> clears = List.of("a::");
		SerializedVariable[] changes = {change("a::2", "two"), deletion("b"), change("c", "3")};
		save(storage, clears, changes);
		long version = counter();
		save(storage, clears, changes);

		assertEquals(version + 1, counter());
		assertEquals("two", row("a::2").text());
		assertEquals("3", row("c").text());
		assertEquals(List.of("a::2", "c"), names());
	}

	@Test
	public void eachSaveBumpsTheCounter() throws Exception {
		JdbcStorage storage = loadedStorage();
		long before = counter();
		save(storage, List.of(), change("a", "1"));
		save(storage, List.of(), change("b", "2"));
		save(storage, List.of("c::"));

		assertEquals(before + 3, counter());
	}

	@Test
	public void aBigBatchIsSavedInChunks() throws Exception {
		JdbcStorage storage = loadedStorage();
		int count = 2_500; // over two chunks of 1000
		SerializedVariable[] changes = new SerializedVariable[count];
		Map<String, Object> expected = new HashMap<>();
		for (int i = 0; i < count; i++) {
			changes[i] = change("big::" + i, String.valueOf(i));
			expected.put("big::" + i, String.valueOf(i));
		}
		save(storage, List.of(), changes);

		assertEquals((long) count, ((Number) query("SELECT COUNT(*) FROM " + TABLE)).longValue());
		close(managers.get(0));
		assertEquals(expected, loaded());
	}

	@Test
	public void aNameThatCantBeSavedIsSkipped() throws Exception {
		VariableStorageManager manager = loadExpecting(VariableMap.concurrent(), true, database("default", "shortnames", file));
		JdbcStorage storage = storage(manager);
		save(storage, List.of(), change("short", "1"), change("far too long a name", "2"));
		save(storage, List.of(), change("later", "3")); // saving still works afterwards

		assertEquals("1", row("short").text());
		assertNull(row("far too long a name"));
		assertEquals("3", row("later").text());
	}

	// ---- multi-row upserts ----

	private MultiRowStorage loadedMultiRowStorage() {
		return (MultiRowStorage) storage(loadExpecting(VariableMap.concurrent(), true, database("default", "multirow", file)));
	}

	@Test
	public void rowsAreCutShortBySize() throws Exception {
		MultiRowStorage storage = loadedMultiRowStorage();
		SerializedVariable[] changes = new SerializedVariable[10];
		for (int i = 0; i < changes.length; i++)
			changes[i] = change("r" + i, "x"); // 138 bytes each: 2 fit in 400, 3 don't
		storage.prepared.clear();
		save(storage, List.of(), changes);

		assertEquals(List.of(2, 2, 2, 2, 2), storage.prepared); // none full, so each is prepared when sent
		for (int i = 0; i < changes.length; i++)
			assertEquals("x", row("r" + i).text());
	}

	@Test
	public void aFullStatementIsPreparedOncePerSave() throws Exception {
		MultiRowStorage storage = loadedMultiRowStorage();
		SerializedVariable[] changes = new SerializedVariable[7];
		for (int i = 0; i < changes.length; i++)
			changes[i] = new SerializedVariable("r" + i, new SerializedVariable.Value("t", new byte[0])); // 118 bytes each
		storage.prepared.clear();
		save(storage, List.of(), changes);

		assertEquals(List.of(3, 1), storage.prepared); // the full one is reused for both full statements, then the rest
		assertEquals(7, names().size());
	}

	@Test
	public void aRowOverTheLimitIsSentAlone() throws Exception {
		MultiRowStorage storage = loadedMultiRowStorage();
		String big = "y".repeat(200); // 542 bytes, more than the whole limit
		storage.prepared.clear();
		save(storage, List.of(), change("a", "x"), change("big", big), change("b", "x"));

		assertEquals(List.of(1, 1, 1), storage.prepared);
		assertEquals("x", row("a").text());
		assertEquals(big, row("big").text());
		assertEquals("x", row("b").text());
	}

	@Test
	public void aSaveWithoutRowsPreparesNoUpsert() throws Exception {
		MultiRowStorage storage = loadedMultiRowStorage();
		save(storage, List.of(), change("list::1", "1"));
		storage.prepared.clear();
		save(storage, List.of("list::"));

		assertTrue(storage.prepared.isEmpty());
		assertNull(row("list::1"));
	}

	@Test
	public void aValueThatCantBeSavedIsSkipped() throws Exception {
		VariableStorageManager manager = loadExpecting(VariableMap.concurrent(), true, database("default", "smallvalues", file));
		JdbcStorage storage = storage(manager);
		save(storage, List.of(), change("small", "0123456789"), change("big", "0123456789a"));
		save(storage, List.of(), change("later", "3")); // saving still works afterwards

		assertEquals("0123456789", row("small").text()); // exactly the limit is fine
		assertNull(row("big"));
		assertEquals("3", row("later").text());
	}

	@Test
	public void aValueThatGrowsTooBigKeepsItsLastSavedValue() throws Exception {
		VariableStorageManager manager = loadExpecting(VariableMap.concurrent(), true, database("default", "smallvalues", file));
		JdbcStorage storage = storage(manager);
		save(storage, List.of(), change("a", "small"));
		save(storage, List.of(), change("a", "far too big a value"));

		assertEquals("small", row("a").text());
	}

	@Test
	public void aDeletionIsntLimitedByValueLength() throws Exception {
		VariableStorageManager manager = loadExpecting(VariableMap.concurrent(), true, database("default", "smallvalues", file));
		JdbcStorage storage = storage(manager);
		save(storage, List.of(), change("a", "1"));
		save(storage, List.of(), deletion("a"));

		assertNull(row("a"));
	}

	@Test
	public void aFailedSaveSavesNothingAndCanBeTriedAgain() throws Exception {
		JdbcStorage storage = loadedStorage();
		save(storage, List.of(), change("a", "1"));
		long version = counter();
		sql("ALTER TABLE " + TABLE + " RENAME TO hidden"); // the storage can't find its table any more

		assertThrows(IOException.class, () -> save(storage, List.of(), change("a", "2")));
		assertEquals(version, counter()); // the counter's bump was rolled back with the rest

		sql("ALTER TABLE hidden RENAME TO " + TABLE);
		save(storage, List.of(), change("a", "2")); // a new connection, as after any failure
		assertEquals("2", row("a").text());
		assertEquals(version + 1, counter());
	}

	// ---- backups ----

	@Test
	public void aBackupHoldsOnlyTheVariablesALoadWouldLoad() throws Exception {
		createTables();
		insert("a", "1");
		insert("list::1", "one");
		insert("list::*", "a list can't hold a value");
		JdbcStorage storage = loadedStorage();

		String text = backup(storage);
		assertTrue(text.contains(CsvFormat.VERSION_HEADER));
		assertFalse("a backup is read whole", text.contains(CsvFormat.COMPACTED_HEADER));
		assertEquals(List.of(csvRow("a", "1"), csvRow("list::1", "one")),
			csvRows(text).stream().sorted().toList());
		assertEquals("the broken row is still in the table", List.of("a", "list::*", "list::1"), names());
	}

	@Test
	public void aBackupOfAnEmptyTableIsJustTheHeader() throws IOException {
		String text = backup(loadedStorage());
		assertTrue(text.contains(CsvFormat.VERSION_HEADER));
		assertEquals(List.of(), csvRows(text));
	}

	@Test
	public void aBackupLoadsAsACsvDatabase() throws IOException {
		JdbcStorage storage = loadedStorage();
		String big = "x".repeat(100_000); // over one chunk of the writer on its own
		save(storage, List.of(), change("a", "1"), change("list::1", "one"), change("list::2", "two"),
			change("gone", "x"), change("unicode::ä::名前", "wert"), change("big", big));
		save(storage, List.of(), deletion("gone"), deletion("list::2"));

		Path backup = folder.resolve("backup.csv");
		Files.writeString(backup, backup(storage));
		VariableMap globals = VariableMap.concurrent();
		loadExpecting(globals, true, database("restored", "csv", backup));
		assertEquals(Map.of("a", "1", "list::1", "one", "unicode::ä::名前", "wert", "big", big), globals.getAll());
	}

	@Test
	public void aBackupEndsItsReadTransaction() throws Exception {
		JdbcStorage storage = loadedStorage();
		save(storage, List.of(), change("a", "1"));
		backup(storage);

		// a read transaction left open would keep the WAL in use, so it couldn't be emptied
		assertEquals(0, ((Number) query("PRAGMA wal_checkpoint(TRUNCATE)")).intValue()); // 0: not blocked
		assertEquals(0, Files.size(folder.resolve(file.getFileName() + "-wal")));
		save(storage, List.of(), change("b", "2")); // and the storage still saves after
		assertEquals("2", row("b").text());
	}

	// ---- the connection for loads on demand ----

	@Test
	public void aStartupStorageNeverOpensALoadConnection() {
		JdbcStorage storage = loadedStorage();
		assertNotNull(JdbcConnections.mainConnection(storage));
		assertNull(JdbcConnections.loadConnection(storage));
	}

	@Test
	public void loadsUseTheirOwnConnectionOpenedOnFirstUse() throws Exception {
		createTables();
		insert("a", "one");
		JdbcStorage storage = storage(loadOnDemand(VariableMap.concurrent()));
		assertNull("not opened until the first load", JdbcConnections.loadConnection(storage));

		assertEquals(Map.of("a", "one"), read(storage, LoadRequest.names(List.of("a"))));
		Connection loads = JdbcConnections.loadConnection(storage);
		assertNotNull(loads);
		assertNotSame(JdbcConnections.mainConnection(storage), loads);

		read(storage, LoadRequest.names(List.of("a")));
		assertSame("kept open for the next load", loads, JdbcConnections.loadConnection(storage));
	}

	@Test
	public void aLoadDoesntWaitBehindASave() throws Exception {
		createTables();
		insert("a", "one");
		JdbcStorage storage = storage(loadOnDemand(VariableMap.concurrent()));
		List<Map<String, String>> read = new ArrayList<>();
		long took = JdbcConnections.whileMainLockIsHeld(storage,
			() -> read.add(read(storage, LoadRequest.names(List.of("a")))));
		assertEquals(List.of(Map.of("a", "one")), read);
		assertTrue("the load waited for the main connection's lock: " + took + " ms", took < 5_000);
	}

	@Test
	public void aFailedLoadDropsItsConnectionAndTheNextOneReconnects() throws Exception {
		createTables();
		insert("a", "one");
		JdbcStorage storage = storage(loadOnDemand(VariableMap.concurrent()));
		read(storage, LoadRequest.names(List.of("a")));
		Connection before = JdbcConnections.loadConnection(storage);

		sql("ALTER TABLE " + TABLE + "_meta RENAME TO hidden_meta");
		assertThrows(IOException.class, () -> read(storage, LoadRequest.names(List.of("a"))));
		assertNull("dropped after the failure", JdbcConnections.loadConnection(storage));
		assertTrue(before.isClosed());

		sql("ALTER TABLE hidden_meta RENAME TO " + TABLE + "_meta");
		assertEquals(Map.of("a", "one"), read(storage, LoadRequest.names(List.of("a"))));
		assertNotNull(JdbcConnections.loadConnection(storage));
	}

	@Test
	public void closingClosesBothConnections() throws Exception {
		createTables();
		insert("a", "one");
		VariableStorageManager manager = loadOnDemand(VariableMap.concurrent());
		JdbcStorage storage = storage(manager);
		read(storage, LoadRequest.names(List.of("a")));
		Connection main = JdbcConnections.mainConnection(storage), loads = JdbcConnections.loadConnection(storage);
		assertNotNull(main);
		assertNotNull(loads);

		close(manager);
		managers.remove(manager);
		assertTrue(main.isClosed());
		assertTrue(loads.isClosed());
		assertNull(JdbcConnections.mainConnection(storage));
		assertNull(JdbcConnections.loadConnection(storage));
	}

}
