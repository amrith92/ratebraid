package io.ratebraid.exposure;

import io.ratebraid.exposure.ExposureLedger.Charge;
import io.ratebraid.exposure.ExposureLedger.Fence;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;
import javax.sql.DataSource;

import static io.ratebraid.exposure.Transactions.change;
import static io.ratebraid.exposure.Transactions.fenced;
import static io.ratebraid.exposure.Transactions.id;
import static io.ratebraid.exposure.Transactions.lock;
import static io.ratebraid.exposure.Transactions.query;

/** Control plane only. Use a separate privileged database role, never the worker credential. */
public final class ExposureAuthority {
    public enum Mode {
        FIXED, RENEWABLE
    }

    private final Transactions.Store source;

    public ExposureAuthority(DataSource source) {
        this(new Transactions.Postgres(Objects.requireNonNull(source)));
    }

    ExposureAuthority(Transactions.Store source) {
        this.source = source;
    }

    /** Create once. Duplicate identifiers fail closed, even after a handoff. */
    public Fence create(String book, String owner) throws SQLException {
        Fence first = new Fence(book, owner, 1);
        return source.transaction(c -> {
            change(c, "INSERT INTO rb_book(book_id, owner_id, generation) VALUES (?,?,1)", book, owner);
            return first;
        });
    }

    public void provision(Fence fence, String budget, String unit, Mode mode, long initial) throws SQLException {
        Objects.requireNonNull(mode);
        if (initial < 0) {
            throw new IllegalArgumentException("negative initial capacity");
        }
        fenced(source, fence, c -> {
            change(c, "INSERT INTO rb_budget(book_id, budget_id, unit, renewable, authorized) VALUES (?,?,?,?,?)",
                    fence.book(), id(budget), id(unit), mode == Mode.RENEWABLE, initial);
            return null;
        });
    }

    /** Consume an independently approved increment once per book. Returns false for an exact replay. */
    public boolean renew(Fence fence, String grant, Charge increment) throws SQLException {
        return fenced(source, fence, c -> renew(c, fence, grant, increment));
    }

    static boolean renew(Connection c, Fence fence, String grant, Charge increment) throws SQLException {
        String book = fence.book();
        var rows = query(c, "SELECT budget_id, unit, amount FROM rb_grant WHERE book_id=? AND grant_id=?",
                r -> new Charge(r.getString(1), r.getString(2), r.getLong(3)), book, id(grant));
        if (!rows.isEmpty()) {
            if (!rows.get(0).equals(increment)) {
                throw new IllegalArgumentException("grant ID bound to another increment");
            }
            return false;
        }
        var balance = ExposureLedger.balance(c, book, increment.budget());
        if (!balance.renewable() || !balance.unit().equals(increment.unit())) {
            throw new IllegalArgumentException("increment forbidden for this budget or unit");
        }
        long authorized = Math.addExact(balance.authorized(), increment.amount());
        change(c, "INSERT INTO rb_grant(book_id, grant_id, budget_id, unit, amount) VALUES (?,?,?,?,?)",
                book, grant, increment.budget(), increment.unit(), increment.amount());
        change(c, "UPDATE rb_budget SET authorized=? WHERE book_id=? AND budget_id=?",
                authorized, book, increment.budget());
        return true;
    }

    /** Compare and swap the owner of all balances and open holds without copying capacity. */
    public Fence transfer(Fence expected, String successor) throws SQLException {
        Fence next = new Fence(expected.book(), successor, Math.incrementExact(expected.generation()));
        return source.transaction(c -> {
            Fence current = lock(source, c, expected.book());
            if (current.equals(next)) {
                return current;
            }
            if (!current.equals(expected)) {
                throw new IllegalStateException("stale ownership transfer");
            }
            change(c, "UPDATE rb_book SET owner_id=?, generation=? WHERE book_id=?",
                    successor, next.generation(), expected.book());
            return next;
        });
    }
}
