package org.skriptlang.skript.variables.storage.jdbc;

import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Field;
import java.sql.Connection;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import static org.junit.Assert.*;

/**
 * Looks into a {@link JdbcStorage}'s two connections for tests: the main one, which saves, polls and backups use,
 * and the one for loads on demand. By reflection, so the storage needs no test hooks.
 */
final class JdbcConnections {

	private JdbcConnections() {
	}

	/**
	 * Runs code with a throwing body.
	 */
	@FunctionalInterface
	interface Body {
		void run() throws Exception;
	}

	/**
	 * @return the open connection of the slot, or null if it's not open
	 */
	static @Nullable Connection connection(JdbcStorage storage, String slot) {
		return (Connection) field(slot(storage, slot), "connection");
	}

	static @Nullable Connection mainConnection(JdbcStorage storage) {
		return connection(storage, "main");
	}

	static @Nullable Connection loadConnection(JdbcStorage storage) {
		return connection(storage, "loads");
	}

	/**
	 * Holds the main connection's lock on another thread, as a save in progress would, while the body runs.
	 * The body must finish well before the lock is given up on its own, after 10 seconds, so a body that waits
	 * for the lock fails its time check instead of hanging.
	 *
	 * @return how long the body took, in milliseconds
	 */
	static long whileMainLockIsHeld(JdbcStorage storage, Body body) throws Exception {
		ReentrantLock lock = (ReentrantLock) field(slot(storage, "main"), "lock");
		CountDownLatch locked = new CountDownLatch(1), release = new CountDownLatch(1);
		Thread holder = new Thread(() -> {
			lock.lock();
			try {
				locked.countDown();
				release.await(10, TimeUnit.SECONDS);
			} catch (InterruptedException ignored) {
			} finally {
				lock.unlock();
			}
		}, "main lock holder");
		holder.start();
		try {
			assertTrue(locked.await(5, TimeUnit.SECONDS));
			long start = System.nanoTime();
			body.run();
			return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
		} finally {
			release.countDown();
			holder.join(10_000);
		}
	}

	private static Object slot(JdbcStorage storage, String name) {
		return field(storage, JdbcStorage.class, name);
	}

	private static @Nullable Object field(Object owner, String name) {
		return field(owner, owner.getClass(), name);
	}

	private static @Nullable Object field(Object owner, Class<?> type, String name) {
		try {
			Field field = type.getDeclaredField(name);
			field.setAccessible(true);
			return field.get(owner);
		} catch (ReflectiveOperationException e) {
			throw new AssertionError(e);
		}
	}

}
