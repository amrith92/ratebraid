package io.ratebraid.exposure;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;

/** One durable local shard. BEGIN IMMEDIATE precedes every fence read, including across JVMs. */
final class LocalStore implements Transactions.Store, AutoCloseable {
    private final Connection db;
    private boolean poisoned;

    LocalStore(Path path) throws SQLException, IOException {
        if (!Files.isRegularFile(path) || path.toString().contains("?")) {
            throw new IOException("expected an existing private local database file");
        }
        db = DriverManager.getConnection("jdbc:sqlite:" + path.toRealPath());
        try (Statement s = db.createStatement()) {
            s.execute("PRAGMA busy_timeout=5000");
            try (var result = s.executeQuery("PRAGMA journal_mode=WAL")) {
                if (!result.next() || !"wal".equalsIgnoreCase(result.getString(1))) {
                    throw new SQLException("WAL unavailable");
                }
            }
            s.execute("PRAGMA synchronous=FULL");
            s.execute("PRAGMA foreign_keys=ON");
        } catch (SQLException failure) {
            db.close();
            throw failure;
        }
    }

    static String schema() throws IOException {
        try (var input = LocalStore.class.getResourceAsStream("/exposure.sql")) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Override
    public synchronized <T> T transaction(Transactions.Work<T> work) throws SQLException {
        if (poisoned) {
            throw new SQLException("ambiguous local transaction, reopen the shard");
        }
        try (Statement s = db.createStatement()) {
            s.execute("BEGIN IMMEDIATE");
            try {
                T result = work.run(db);
                s.execute("COMMIT");
                return result;
            } catch (SQLException | RuntimeException | Error failure) {
                try {
                    s.execute("ROLLBACK");
                } catch (SQLException rollback) {
                    poisoned = true;
                    failure.addSuppressed(rollback);
                }
                throw failure;
            }
        }
    }

    @Override
    public synchronized void close() throws SQLException {
        db.close();
    }
}
