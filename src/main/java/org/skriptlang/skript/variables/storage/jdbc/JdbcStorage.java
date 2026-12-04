package org.skriptlang.skript.variables.storage.jdbc;

import ch.njol.skript.Skript;
import ch.njol.skript.config.SectionNode;
import ch.njol.skript.variables.SerializedVariable;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;
import org.skriptlang.skript.addon.SkriptAddon;
import org.skriptlang.skript.variables.storage.*;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.sql.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;

/**
 * Saves variables to a table in an SQL database, through JDBC.
 * <p>
 * Each variable is one row: its name, the codename of its type, and its serialized value. Next to it is a second table,
 * {@code <table>_meta}, with a single row holding a version counter. Every save is one transaction that bumps the
 * counter, so each save has its own version. Deleting a variable or clearing a list removes its rows.
 * <p>
 * The table is only this server's. Several servers saving to one table isn't supported: they would overwrite each
 * other's changes without seeing them. Each save checks the counter, so this is noticed and warned about; see
 * {@link #noticeOtherWriters}.
 * <p>
 * We only keep one connection per storage, since only one thread uses it at a time.
 * It's refreshed after each error encountered.
 * <p>
 * This class does everything that's the same for every database. Subclasses only fill in what differs,
 * like how to connect, the exact SQL for creating the tables, and how to tell whether two storages use the same table.
 * <p>
 * Two storages can't use the same table of the same database, since they'd load and clear each other's rows.
 * The table names passed to the SQL hooks are checked to be plain identifiers (letters, digits and underscores),
 * so they can be put into SQL text directly. Never put any other config value or variable name into SQL text;
 * bind it with a {@code ?} in a prepared statement instead.
 */
public abstract class JdbcStorage extends VariableStorage {

	public static final String DEFAULT_TABLE = "skript_variables";

	// 58 leaves room for "_meta" within MySQL's 64 limit
	private static final Pattern TABLE_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,57}");
	private static final long IDLE_CHECK_NANOS = TimeUnit.SECONDS.toNanos(30);
	private static final int LOAD_QUERY_TIMEOUT_SECONDS = 10;
	private static final int ROWS_PER_STATEMENT = 1000;

	// the tables used by configured storages, as keys from tableKey, so two storages can't save to the same table
	private static final Set<String> claimedTables = ConcurrentHashMap.newKeySet();
	private @Nullable String claimedTable;

	private String table = DEFAULT_TABLE;
	private String metaTable = DEFAULT_TABLE + "_meta";

	private final ConnectionSlot main = new ConnectionSlot(0);
	private final ConnectionSlot loads = new ConnectionSlot(LOAD_QUERY_TIMEOUT_SECONDS);

	private long loadedVersion;    // the counter's value when loading
	private long lastSavedVersion; // the version of this server's last save, or loadedVersion before it saves. Saving thread only
	private boolean warnedOtherWriters;

	/**
	 * @param registeringAddon the addon that registered this storage's type
	 * @param type             the type name the config picked this storage with, such as {@code sqlite}
	 */
	protected JdbcStorage(SkriptAddon registeringAddon, String type) {
		super(registeringAddon, type);
	}

	// -------------- CONFIGURATION -----------------

	@Override
	protected final boolean configure(SectionNode node) {
		String table = node.getValue("table");
		if (table == null)
			table = DEFAULT_TABLE;
		if (!TABLE_NAME.matcher(table).matches()) {
			Skript.error("The table '" + table + "' of the database '" + getName() + "' isn't a valid name: use up to 58 "
				+ "letters, digits and underscores, not starting with a digit");
			return false;
		}
		this.table = table;
		this.metaTable = table + "_meta";

		// configure connection with type-specific stuff
		if (!configureConnection(node))
			return false;

		// only claim once everything else is valid
		String key = tableKey(table);
		if (!claimedTables.add(key)) {
			Skript.error("The table '" + table + "' of the database '" + getName() + "' is already used by another database. "
				+ "Give each database its own 'table'");
			return false;
		}
		claimedTable = key;
		return true;
	}

	/**
	 * Reads the connection specific config options, like host and port.
	 *
	 * @param node The config node for this database.
	 * @return Whether everything was parsed correctly.
	 */
	protected abstract boolean configureConnection(SectionNode node);

	/**
	 * Identifies a table of this storage's database, so that two storages can't save to the same table.
	 * Two storages get the same key exactly when they would use the same table,
	 * so the key must include where the database is, such as its file or its host, port and database name.
	 * Called once, after {@link #configureConnection(SectionNode)} succeeds.
	 *
	 * @param table The table's name, already checked to be valid
	 * @return A key that is equal for two storages only if they use the same table of the same database
	 */
	protected abstract String tableKey(String table);

	@Override
	protected final boolean supportsOnDemandLoading() {
		return true;
	}

	// ------------ CONNECTION ----------------

	/**
	 * Helper class representing a single connection to the database, which gets re-opened when needed.
	 * Handles setup automatically. Has a lock callers should hold before using.
	 */
	private final class ConnectionSlot {

		final ReentrantLock lock = new ReentrantLock();
		final int queryTimeoutSeconds;
		private @Nullable Connection connection;
		private long lastUsedNanos;

		ConnectionSlot(int queryTimeoutSeconds) {
			this.queryTimeoutSeconds = queryTimeoutSeconds;
		}

		/**
		 * Handles creating, setting up and closing the connection to the database. The caller must hold {@link #lock}.
		 *
		 * @return the open connection, opened or reopened if needed, with autocommit off
		 */
		Connection get() throws SQLException {
			assert lock.isHeldByCurrentThread();
			long now = System.nanoTime();
			Connection connection = this.connection;
			if (connection != null && now - lastUsedNanos > IDLE_CHECK_NANOS && !connection.isValid(2)) {
				drop();
				connection = null;
			}
			if (connection == null) {
				connection = connect();
				try {
					setUp(connection);              // autocommit still on: SQLite can't switch to WAL inside a transaction
					connection.setAutoCommit(false);
				} catch (SQLException e) {
					closeQuietly(connection);
					throw e;
				}
				this.connection = connection;
			}
			lastUsedNanos = now;
			return connection;
		}

		/**
		 * Closes the connection quietly if it's open, so the next use opens a new one. The caller must hold {@link #lock}.
		 * Called after any SQLException, since the connection may be broken.
		 */
		void drop() {
			assert lock.isHeldByCurrentThread();
			Connection connection = this.connection;
			this.connection = null;
			if (connection != null)
				closeQuietly(connection);
		}

		/**
		 * Drops the connection under the lock. For closing.
		 */
		void close() {
			lock.lock();
			try {
				drop();
			} finally {
				lock.unlock();
			}
		}

	}

	/**
	 * Opens a new connection to the database, initially with autocommit on.
	 * The caller will set it up and disable autocommit later.
	 *
	 * @return A new connection to the database.
	 * @throws SQLException If the connection could not be established.
	 */
	protected abstract Connection connect() throws SQLException;

	/**
	 * Sets up a new connection, with autocommit initially on. This defaults to doing nothing.
	 *
	 * @param connection The connection to set up.
	 * @throws SQLException If the setup failed or the connection dropped.
	 */
	protected void setUp(Connection connection) throws SQLException {
	}

	// -------------- SCHEMA / TABLE SETUP -----------------

	/**
	 * Generates the statements that create Skript's tables if they don't already exist.
	 * This must create a main table named {@code table} with a name, type and value column,
	 * and a meta table with an id and a version column, if and only if they do not already exist. The meta table needs
	 * a row with id 0 holding the counter, starting at version 0.
	 *
	 * @param table     The name of the table to create for variables
	 * @param metaTable The name of the table to create for metadata
	 * @return The list of statements to execute.
	 */
	protected abstract List<String> schemaSql(String table, String metaTable);

	/**
	 * Executes {@link #schemaSql} statements and checks if the required columns exist.
	 *
	 * @param connection The connection to use to send the statements.
	 * @throws SQLException If anything goes wrong with the schema statements
	 * @throws IOException  If the resulting tables do not have the required columns, or otherwise have issues.
	 */
	private void createSchema(Connection connection) throws SQLException, IOException {
		try (Statement statement = connection.createStatement()) {
			for (String sql : schemaSql(table, metaTable))
				statement.execute(sql);
			checkColumns(statement, table, "name, type, value");
		}
		connection.commit();
	}

	/**
	 * @throws IOException If the table can't be read with those columns
	 */
	private void checkColumns(Statement statement, String table, String columns) throws IOException {
		try {
			statement.executeQuery("SELECT " + columns + " FROM " + table + " WHERE 1 = 0").close();
		} catch (SQLException e) {
			throw new IOException("The table '" + table + "' already exists but can't be read by this version of Skript. "
				+ "Pick another 'table' for the database '" + getName() + "'", e);
		}
	}

	/**
	 * Gets the current version of the table.
	 *
	 * @param connection The connection to use.
	 * @return The version from the metadata for this storage.
	 * @throws SQLException If the row is not present.
	 */
	private long readVersion(Connection connection) throws SQLException {
		return readVersion(connection, 0);
	}

	/**
	 * @param queryTimeoutSeconds how long the query may take, or 0 for no limit
	 */
	private long readVersion(Connection connection, int queryTimeoutSeconds) throws SQLException {
		try (Statement statement = connection.createStatement()) {
			statement.setQueryTimeout(queryTimeoutSeconds);
			try (ResultSet result = statement.executeQuery("SELECT version FROM " + metaTable + " WHERE id = 0")) {
				if (!result.next())
					throw new SQLException("The counter row of '" + metaTable + "' is missing");
				return result.getLong(1);
			}
		}
	}

	// ---------------- LOADING -------------------

	/**
	 * Helper to de-deuplicate setting up connections and catching issues.
	 *
	 * @param <T> The type returned from a read action.
	 */
	@FunctionalInterface
	private interface ReadAction<T> {
		T read(Connection connection, LoadProblems problems) throws SQLException, IOException;
	}

	@Override
	protected final void load(LoadListener listener) throws IOException {
		readConnection(main, (connection, problems) -> {
			createSchema(connection);
			loadedVersion = readVersion(connection);
			lastSavedVersion = loadedVersion;
			if (loadsOnDemand()) {
				readStoredNames(connection, listener, problems); // don't read values until they're asked for
			} else {
				readRows(connection, listener, problems);
			}
			return null;
		});
	}

	@Override
	protected final long load(LoadRequest request, LoadListener listener) throws IOException {
		int timeout = loads.queryTimeoutSeconds;
		return readConnection(loads, (connection, problems) -> {
			long version = readVersion(connection, timeout);
			readPrefixes(connection, request.prefixes(), listener, problems, timeout);
			readExactNames(connection, request.names(), listener, problems, timeout);
			return version;
		});
	}

	private <T> T readConnection(ConnectionSlot slot, ReadAction<T> action) throws IOException {
		slot.lock.lock();
		try {
			Connection connection = slot.get();
			try {
				LoadProblems problems = new LoadProblems();
				T result = action.read(connection, problems);
				connection.commit(); // ends the read transaction, so SQLite's WAL can be checkpointed
				problems.print("the table '" + table + "' of the database '" + getName() + "'",
					"these rows were skipped and left in the table");
				return result;
			} catch (SQLException | IOException | RuntimeException e) {
				rollbackQuietly(connection);
				throw e;
			}
		} catch (SQLException e) {
			slot.drop();
			throw new IOException("Couldn't read the variables from the table '" + table + "': " + e.getMessage(), e);
		} finally {
			slot.lock.unlock();
		}
	}

	/**
	 * Passes each readable row to the listener, and counts the rest as problems.
	 * The result must select name, type and value, in that order.
	 */
	private static void passRows(ResultSet rows, LoadListener listener, LoadProblems problems) throws SQLException {
		while (rows.next()) {
			String name = rows.getString(1);
			String type = rows.getString(2);
			byte[] data = rows.getBytes(3);
			if (name == null || type == null || data == null) {
				problems.add(LoadProblems.INVALID, name);
			} else if (name.endsWith("::*")) {
				problems.add(LoadProblems.LIST_VALUES, name);
			} else {
				listener.loaded(name, new SerializedVariable.Value(type, data));
			}
		}
	}

	/**
	 * Reads every variable's row, and passes each readable one to the listener.
	 */
	private void readRows(Connection connection, LoadListener listener, LoadProblems problems) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement("SELECT name, type, value FROM " + table)) {
			statement.setFetchSize(loadFetchSize());
			try (ResultSet rows = statement.executeQuery()) {
				passRows(rows, listener, problems);
			}
		}
	}

	/**
	 * Reads every variable's name, without its value, for a storage that loads on demand.
	 * Basically the same as {@link #readRows(Connection, LoadListener, LoadProblems)} but no values.
	 */
	private void readStoredNames(Connection connection, LoadListener listener, LoadProblems problems) throws SQLException {
		// the schema makes every column NOT NULL, so only the name needs reading
		try (PreparedStatement statement = connection.prepareStatement("SELECT name FROM " + table)) {
			statement.setFetchSize(loadFetchSize());
			try (ResultSet rows = statement.executeQuery()) {
				while (rows.next()) {
					String name = rows.getString(1);
					if (name == null) {
						problems.add(LoadProblems.INVALID, (String) null);
					} else if (name.endsWith("::*")) {
						problems.add(LoadProblems.LIST_VALUES, name);
					} else {
						listener.stored(name);
					}
				}
			}
		}
	}

	/**
	 * Reads every variable under each prefix.
	 *
	 * @param queryTimeoutSeconds how long each query may take, or 0 for no limit
	 */
	private void readPrefixes(Connection connection, List<String> prefixes, LoadListener listener, LoadProblems problems,
							  int queryTimeoutSeconds) throws SQLException {
		for (int start = 0; start < prefixes.size(); start += PREFIXES_PER_READ) {
			List<String> chunk = prefixes.subList(start, Math.min(start + PREFIXES_PER_READ, prefixes.size()));
			String sql = "SELECT name, type, value FROM " + table + " WHERE "
				+ "(name >= ? AND name < ?) OR ".repeat(chunk.size() - 1) + "(name >= ? AND name < ?)";
			try (PreparedStatement statement = connection.prepareStatement(sql)) {
				statement.setFetchSize(loadFetchSize()); // a list can be big, so MySQL must stream it
				statement.setQueryTimeout(queryTimeoutSeconds);
				for (int i = 0; i < chunk.size(); i++) {
					String prefix = chunk.get(i);
					statement.setString(2 * i + 1, prefix);
					statement.setString(2 * i + 2, prefix.substring(0, prefix.length() - 1) + ';');
				}
				try (ResultSet rows = statement.executeQuery()) {
					passRows(rows, listener, problems);
				}
			}
		}
	}

	// how many prefixes one read asks for, two parameters each
	private static final int PREFIXES_PER_READ = 64;

	// how many names one read asks for. Old SQLite builds allow at most 999 parameters
	private static final int NAMES_PER_READ = 500;

	/**
	 * Reads the variables with the given names. Names that aren't stored are just not returned.
	 *
	 * @param queryTimeoutSeconds how long each query may take, or 0 for no limit
	 */
	private void readExactNames(Connection connection, Set<String> names, LoadListener listener, LoadProblems problems,
								int queryTimeoutSeconds) throws SQLException {
		List<String> all = new ArrayList<>(names);
		// for each chunk
		for (int start = 0; start < all.size(); start += NAMES_PER_READ) {
			// set up sql statement
			List<String> chunk = all.subList(start, Math.min(start + NAMES_PER_READ, all.size()));
			String sql = "SELECT name, type, value FROM " + table
				+ " WHERE name IN (" + "?, ".repeat(chunk.size() - 1) + "?)";
			try (PreparedStatement statement = connection.prepareStatement(sql)) {
				// fill in statement arguments and execute
				statement.setFetchSize(loadFetchSize());
				statement.setQueryTimeout(queryTimeoutSeconds);
				for (int i = 0; i < chunk.size(); i++)
					statement.setString(i + 1, chunk.get(i));
				try (ResultSet rows = statement.executeQuery()) {
					passRows(rows, listener, problems);
				}
			}
		}
	}

	/**
	 * @return The fetch size for reading every row; MySQL needs a streaming value.
	 */
	protected int loadFetchSize() {
		return 1000;
	}

	// ---------------- SAVING --------------------

	@Override
	protected final void save(Batch batch) throws IOException {
		main.lock.lock();
		try {
			Connection connection = main.get();
			long version;
			try {
				// each save gets its own version, which also shows if another server saved in between
				version = nextVersion(connection);
				// make the changes, clears first
				try (RowWriter rows = new RowWriter(connection, table, count -> upsertSql(table, VALUE_COLUMNS, count),
					rowsPerStatement(), maxStatementBytes())) {
					clear(connection, batch.clears());
					write(rows, batch.changes());
				}
				// a whole batch is committed at once to prevent data fracturing.
				// if it fails, we can just try it again next time.
				connection.commit();
				noticeOtherWriters(version);
			} catch (SQLException | RuntimeException e) {
				rollbackQuietly(connection);
				throw e;
			}
		} catch (SQLException e) {
			main.drop();
			throw new IOException("Couldn't save to the table '" + table + "': " + e.getMessage(), e);
		} finally {
			main.lock.unlock();
		}
	}

	/**
	 * Warns, once, if another server saved to this table since this server's last save. Each save bumps the counter by
	 * one, so a jump means someone else saved in between. Sharing a table isn't supported: neither server sees the
	 * other's changes, and they overwrite each other's.
	 * Costs nothing: the version is read by every save anyway.
	 */
	private void noticeOtherWriters(long version) {
		long previous = lastSavedVersion;
		lastSavedVersion = version;
		if (warnedOtherWriters || version == previous + 1)
			return;
		warnedOtherWriters = true;
		Skript.warning("Another server is also saving variables to the table '" + table + "' of the database '" + getName()
			+ "'. Sharing a table between servers isn't supported yet, and they will overwrite each other's changes. "
			+ "Give each server its own 'table'");
	}

	/**
	 * Bumps the counter in the meta table, which locks its row until this transaction ends.
	 *
	 * @param connection The connection to use
	 * @return The incremented version value
	 * @throws SQLException If accessing or updating the meta table failed.
	 */
	private long nextVersion(Connection connection) throws SQLException {
		try (Statement statement = connection.createStatement()) {
			if (statement.executeUpdate("UPDATE " + metaTable + " SET version = version + 1 WHERE id = 0") != 1)
				throw new SQLException("The counter row of '" + metaTable + "' is missing");
			try (ResultSet result = statement.executeQuery("SELECT version FROM " + metaTable + " WHERE id = 0")) {
				result.next();
				return result.getLong(1);
			}
		}
	}

	/**
	 * Deletes the rows of the cleared lists.
	 * We use name >= and < to clear a full subset, e.g. anything between "a::" and "a:;" covers the entire "a::*" list.
	 *
	 * @param connection The connection to use.
	 * @param prefixes   The prefixes to clear, e.g. `"a::"` for a clear meant to hit `{a::*}`.
	 * @throws SQLException If the delete fails.
	 */
	private void clear(Connection connection, List<String> prefixes) throws SQLException {
		if (prefixes.isEmpty())
			return;
		try (PreparedStatement statement = connection.prepareStatement(
			"DELETE FROM " + table + " WHERE name >= ? AND name < ?")) {
			for (String prefix : prefixes) { // in order
				statement.setString(1, prefix);
				statement.setString(2, CsvFormat.prefixEnd(prefix));
				statement.addBatch();
			}
			statement.executeBatch();
		}
	}

	/**
	 * Write new variable changes to the database. Deleted variables have their rows removed.
	 * A batch has one change per name, so the deletions and the other changes can be sent separately.
	 *
	 * @param rows    Where to write the changes.
	 * @param changes The variables to update.
	 * @throws SQLException If any of the statements fail.
	 */
	private void write(RowWriter rows, Collection<SerializedVariable> changes) throws SQLException {
		for (SerializedVariable change : changes) {
			// name check
			if (change.name.length() > maxNameLength()) {
				skipUnsavable(change.name, "its name is longer than " + maxNameLength() + " characters");
				continue;
			}
			// value length check
			if (change.value != null && change.value.data.length > maxValueLength()) {
				skipUnsavable(change.name, "its value is " + change.value.data.length + " bytes, and it only accepts up to "
					+ maxValueLength());
				continue;
			}
			if (change.value == null) {
				rows.delete(change.name);
			} else {
				rows.upsert(change.name, change.value);
			}
		}
	}

	private static final List<String> VALUE_COLUMNS = List.of("name", "type", "value");

	/**
	 * Makes the statement that saves rows to a table, such as the main table as {@code name, type, value}.
	 * The first column is the key, {@code name}.
	 *
	 * @param table   The table to update
	 * @param columns The columns, in the order each row binds them, the key first
	 * @param rows    How many rows the statement inserts
	 * @return An insert of that many rows that, for a name that already has a row, sets that row's other columns instead
	 */
	protected abstract String upsertSql(String table, List<String> columns, int rows);

	/**
	 * @return {@code rows} groups of {@code columns} parameters, such as {@code (?, ?, ?), (?, ?, ?)}
	 */
	protected static String upsertValues(int columns, int rows) {
		String group = "(" + "?, ".repeat(columns - 1) + "?)";
		StringBuilder values = new StringBuilder(rows * (group.length() + 2));
		for (int i = 0; i < rows; i++)
			values.append(i == 0 ? "" : ", ").append(group);
		return values.toString();
	}

	/**
	 * @return How many rows one upsert or delete by name may cover: {@value #ROWS_PER_STATEMENT}, which keeps
	 * SQLite well under its parameter limit. Package-private, so tests can make statements split sooner
	 */
	@VisibleForTesting
	int rowsPerStatement() {
		return ROWS_PER_STATEMENT;
	}

	/**
	 * @return The most bytes one statement of several rows may take, as the driver sends it. A row's size is estimated
	 * generously, from its name, type and value. Defaults to no limit
	 */
	protected long maxStatementBytes() {
		return Long.MAX_VALUE;
	}

	private final Set<String> reportedUnsavable = new HashSet<>();

	private void skipUnsavable(String name, String reason) {
		if (reportedUnsavable.add(name))
			Skript.error("The variable '" + name + "' can't be saved to the database '" + getName() + "', since " + reason
				+ ". It's kept until the server stops");
	}

	// ---------------- BACKUPS -------------------

	@Override
	protected final boolean supportsBackups() {
		return true;
	}

	@Override
	protected final void writeBackup(OutputStream out) throws IOException {
		main.lock.lock();
		try {
			Connection connection = main.get();
			try {
				CsvFormat.Writer writer = CsvFormat.Writer.backup(out);
				// copy each row to the csv file
				readRows(connection, (name, value) -> {
					try {
						writer.row(name, value);
					} catch (IOException e) {
						throw new UncheckedIOException(e);
					}
				}, new LoadProblems());
				writer.finish();
				connection.commit();
			} catch (SQLException | RuntimeException e) {
				rollbackQuietly(connection);
				throw e;
			}
		} catch (SQLException e) {
			main.drop();
			throw new IOException("Couldn't back up the table '" + table + "': " + e.getMessage(), e);
		} catch (UncheckedIOException e) {
			throw e.getCause();
		} finally {
			main.lock.unlock();
		}
	}


	// ---------------- CLOSING -------------------

	/**
	 * Closes the connection and frees this storage's table, so that another storage can use it.
	 * Called by Skript on shutdown and after a failed load, once saving has stopped.
	 */
	@Override
	public final void close() {
		main.close();
		loads.close();
		if (claimedTable != null) {
			claimedTables.remove(claimedTable);
			claimedTable = null;
		}
	}

	/**
	 * Closes a connection while ignoring any exceptions.
	 *
	 * @param connection The connection to close.
	 */
	private static void closeQuietly(@NotNull Connection connection) {
		try {
			connection.close();
		} catch (SQLException ignored) {
			// it's being thrown away anyway
		}
	}

	/**
	 * Rolls back the open transaction while ignoring any exceptions.
	 *
	 * @param connection The connection to roll back.
	 */
	private static void rollbackQuietly(Connection connection) {
		try {
			connection.rollback();
		} catch (SQLException ignored) {
			// it's being thrown away anyway
		}
	}

	// ---------------- MISC -----------------------

	/**
	 * @return The counter's value when loading started
	 */
	@VisibleForTesting
	long loadedVersion() {
		return loadedVersion;
	}

	/**
	 * @return the table name
	 */
	protected final String table() {
		return table;
	}

	/**
	 * @return The longest name that can be stored. Defaults to int max.
	 */
	protected int maxNameLength() {
		return Integer.MAX_VALUE;
	}

	/**
	 * @return The longest value, in bytes, that can be saved in one row. Defaults to no limit.
	 */
	protected long maxValueLength() {
		return Long.MAX_VALUE;
	}

}
