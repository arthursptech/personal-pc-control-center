package com.pc.collector.buffer;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

/** All access is serialized on this connection; sending happens outside the queue lock. */
public final class DiskQueue implements AutoCloseable {
    private static final System.Logger LOG = System.getLogger(DiskQueue.class.getName());
    private final Connection connection;

    public record Entry(long sequence, byte[] gzip) {}

    public DiskQueue(Path path, long maxBytes) throws SQLException {
        connection = DriverManager.getConnection("jdbc:sqlite:" + path.toAbsolutePath());
        try (var statement = connection.createStatement()) {
            statement.execute("PRAGMA journal_mode=DELETE");
            statement.execute("PRAGMA synchronous=FULL");
            int pageSize;
            try (var result = statement.executeQuery("PRAGMA page_size")) {
                pageSize = result.getInt(1);
            }
            statement.execute("PRAGMA max_page_count=" + maxBytes / pageSize);
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS batches (
                        seq INTEGER PRIMARY KEY AUTOINCREMENT,
                        gzip BLOB NOT NULL
                    )
                    """);
        } catch (SQLException failure) {
            connection.close();
            throw failure;
        }
    }

    public synchronized void append(byte[] gzip) throws SQLException {
        // An INSERT is atomic. On SQLITE_FULL, reclaim the oldest stored batch and retry.
        try (var trim = connection.prepareStatement("DELETE FROM batches WHERE seq = (SELECT min(seq) FROM batches)")) {
            while (true) {
                // SQLite JDBC closes the prepared INSERT on SQLITE_FULL.
                try (var insert = connection.prepareStatement("INSERT INTO batches(gzip) VALUES (?)")) {
                    insert.setBytes(1, gzip);
                    insert.executeUpdate();
                    return;
                } catch (SQLException failure) {
                    if (failure.getErrorCode() != 13 || trim.executeUpdate() == 0) {
                        throw failure;
                    }
                    LOG.log(System.Logger.Level.WARNING, "Queue reached its disk limit; evicted its oldest batch");
                }
            }
        }
    }

    public synchronized Entry head() throws SQLException {
        try (var statement = connection.createStatement();
             var result = statement.executeQuery("SELECT seq, gzip FROM batches ORDER BY seq LIMIT 1")) {
            return result.next() ? new Entry(result.getLong(1), result.getBytes(2)) : null;
        }
    }

    public synchronized void acknowledge(long sequence) throws SQLException {
        try (var statement = connection.prepareStatement("DELETE FROM batches WHERE seq = ?")) {
            statement.setLong(1, sequence);
            statement.executeUpdate();
        }
    }

    @Override
    public synchronized void close() throws SQLException {
        connection.close();
    }
}
