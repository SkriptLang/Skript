package org.skriptlang.skript.variables.storage.jdbc;

import ch.njol.skript.config.SectionNode;
import org.skriptlang.skript.addon.SkriptAddon;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Locale;
import java.util.StringJoiner;

/**
 * Saves variables to an SQLite database: a single file on this server, plus the {@code -wal} and {@code -shm} files
 * SQLite keeps next to it. The driver comes with Paper, so nothing has to be downloaded.
 * <p>
 * Each storage needs its own file. SQLite only lets one connection write to a file at a time, so two storages
 * sharing one would just take turns saving, and a damaged file would take both with it.
 * <p>
 * We turn on WAL mode, so saves append to a log instead of rewriting the file in place, and readers never block the
 * writer. With {@code synchronous=NORMAL}, a save survives the server process crashing, though maybe not a power cut,
 * which is the same promise the CSV storage makes. The busy timeout makes us wait a bit for anything else that has the
 * file open, like a database browser, instead of failing the save right away.
 */
public class SQLiteStorage extends JdbcStorage {

	/**
	 * @param registeringAddon the addon that registered this storage's type
	 * @param type             the type name the config picked this storage with, such as {@code sqlite}
	 */
	public SQLiteStorage(SkriptAddon registeringAddon, String type) {
		super(registeringAddon, type);
	}

	@Override
	protected boolean configureConnection(SectionNode node) {
		return true;
	}

	@Override
	protected Connection connect() throws SQLException {
		File file = getStorageFile();
		assert file != null;
		return DriverManager.getConnection("jdbc:sqlite:" + file.getAbsolutePath());
	}

	@Override
	protected void setUp(Connection connection) throws SQLException {
		try (Statement statement = connection.createStatement()) {
			statement.execute("PRAGMA journal_mode=WAL");
			statement.execute("PRAGMA synchronous=NORMAL");
			statement.execute("PRAGMA busy_timeout=5000");
		}
	}

	@Override
	protected List<String> schemaSql(String table, String metaTable) {
		return List.of(
			// make the main table (name, type, value)
			"""
				CREATE TABLE IF NOT EXISTS %s (\
				name TEXT NOT NULL PRIMARY KEY, \
				type TEXT NOT NULL, \
				value BLOB NOT NULL\
				) WITHOUT ROWID""".formatted(table),
			// the meta table holds the version counter with id 0
			"CREATE TABLE IF NOT EXISTS %s (id INTEGER NOT NULL PRIMARY KEY, version INTEGER NOT NULL)".formatted(metaTable),
			"INSERT OR IGNORE INTO %s (id, version) VALUES (0, 0)".formatted(metaTable));
	}

	@Override
	protected String upsertSql(String table, List<String> columns, int rows) {
		StringJoiner updates = new StringJoiner(", ");
		for (String column : columns.subList(1, columns.size()))
			updates.add(column + " = excluded." + column);
		return """
			INSERT INTO %s (%s) VALUES %s \
			ON CONFLICT(%s) DO UPDATE SET %s""".formatted(
				table, String.join(", ", columns), upsertValues(columns.size(), rows),
				columns.get(0), updates);
	}

	@Override
	protected String tableKey(String table) {
		File file = getStorageFile();
		assert file != null;
		return file.getPath() + "#" + table.toLowerCase(Locale.ROOT);
	}

	@Override
	protected boolean requiresFile() {
		return true;
	}

}
