package io.ratebraid.exposure;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import javax.sql.DataSource;

/** One locked book, one transaction, no externally visible work before commit. */
final class Transactions {
    private static final Pattern ID = Pattern.compile("[a-zA-Z0-9_.:-]{1,128}");

    private Transactions() {
    }

    static String id(String value) {
        if (value == null || !ID.matcher(value).matches()) {
            throw new IllegalArgumentException("invalid identifier");
        }
        return value;
    }

    interface Work<T> {
        T run(Connection connection) throws SQLException;
    }

    interface Row<T> {
        T read(ResultSet row) throws SQLException;
    }

    interface Store {
        <T> T transaction(Work<T> work) throws SQLException;
    }

    record Postgres(DataSource pool) implements Store {
        @Override
        public <T> T transaction(Work<T> work) throws SQLException {
            return postgres(pool, work);
        }
    }

    private static <T> T postgres(DataSource source, Work<T> work) throws SQLException {
        try (Connection c = source.getConnection()) {
            if (!c.getAutoCommit()) {
                throw new SQLException("provide a fresh auto-commit connection");
            }
            c.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            c.setAutoCommit(false);
            try {
                try (var statement = c.createStatement()) {
                    statement.execute("SET LOCAL synchronous_commit = on");
                }
                T result = work.run(c);
                c.commit();
                return result;
            } catch (SQLException | RuntimeException | Error failure) {
                try {
                    c.rollback();
                } catch (SQLException rollback) {
                    failure.addSuppressed(rollback);
                }
                throw failure;
            }
        }
    }

    static ExposureLedger.Fence lock(Store store, Connection c, String book) throws SQLException {
        // Local stores already hold the SQLite write lock before reading the fence.
        String suffix = store instanceof Postgres ? " FOR UPDATE" : "";
        var owners = query(c, "SELECT owner_id, generation FROM rb_book WHERE book_id=?" + suffix,
                r -> new ExposureLedger.Fence(book, r.getString(1), r.getLong(2)), book);
        if (owners.isEmpty()) {
            throw new IllegalStateException("unknown book");
        }
        return owners.get(0);
    }

    static <T> T fenced(Store source, ExposureLedger.Fence expected, Work<T> work)
            throws SQLException {
        return source.transaction(c -> {
            if (!lock(source, c, expected.book()).equals(expected)) {
                throw new IllegalStateException("stale owner");
            }
            return work.run(c);
        });
    }

    static <T> List<T> query(Connection c, String sql, Row<T> reader, Object... params) throws SQLException {
        try (PreparedStatement statement = c.prepareStatement(sql)) {
            bind(statement, params);
            try (ResultSet rows = statement.executeQuery()) {
                List<T> result = new ArrayList<>();
                while (rows.next()) {
                    result.add(reader.read(rows));
                }
                return result;
            }
        }
    }

    static void change(Connection c, String sql, Object... params) throws SQLException {
        try (PreparedStatement statement = c.prepareStatement(sql)) {
            bind(statement, params);
            if (statement.executeUpdate() != 1) {
                throw new SQLException("expected one changed row");
            }
        }
    }

    private static void bind(PreparedStatement statement, Object[] params) throws SQLException {
        for (int i = 0; i < params.length; i++) {
            statement.setObject(i + 1, params[i]);
        }
    }
}
