package io.ratebraid.exposure;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import javax.sql.DataSource;

import static io.ratebraid.exposure.Transactions.change;
import static io.ratebraid.exposure.Transactions.fenced;
import static io.ratebraid.exposure.Transactions.id;
import static io.ratebraid.exposure.Transactions.query;

/**
 * Exact weighted admission for a trusted execution service. Every operation serializes
 * on the same PostgreSQL book as its ownership changes. A receipt describes ledger
 * state only. It never grants permission to repeat an external side effect.
 */
public final class ExposureLedger implements WeightedAdmission {
    public enum Outcome {
        HELD, DECLINED, COMMITTED, RELEASED
    }

    public record Fence(String book, String owner, long generation) {
        public Fence {
            id(book);
            id(owner);
            if (generation <= 0) {
                throw new IllegalArgumentException("positive generation required");
            }
        }
    }

    public record Charge(String budget, String unit, long amount) {
        public Charge {
            id(budget);
            id(unit);
            if (amount <= 0) {
                throw new IllegalArgumentException("positive cost required");
            }
        }
    }

    /** Bind a stable request ID to the full canonical instruction and its distinct budgets. */
    public record Intent(String request, String binding, List<Charge> charges) {
        public Intent {
            id(request);
            id(binding);
            charges = charges.stream().sorted(Comparator.comparing(Charge::budget)).toList();
            if (charges.isEmpty() || charges.stream().map(Charge::budget).distinct().count() != charges.size()) {
                throw new IllegalArgumentException("provide one charge per distinct budget");
            }
        }
    }

    /** Final metered use. Every reserved coordinate must be supplied, including explicit zeros. */
    public record Usage(String budget, String unit, long amount) {
        public Usage {
            id(budget);
            id(unit);
            if (amount < 0) {
                throw new IllegalArgumentException("negative usage");
            }
        }
    }

    public record Balance(String unit, boolean renewable, long authorized, long held, long spent) {
        public long available() {
            return authorized - spent - held;
        }
    }

    private final Transactions.Store source;
    private final Fence fence;

    public ExposureLedger(DataSource source, Fence fence) {
        this(new Transactions.Postgres(Objects.requireNonNull(source)), fence);
    }

    ExposureLedger(Transactions.Store source, Fence fence) {
        this.source = source;
        this.fence = Objects.requireNonNull(fence);
    }

    public Balance balance(String budget) throws SQLException {
        return fenced(source, fence, c -> balance(c, fence.book(), id(budget)));
    }

    static Balance balance(Connection c, String book, String budget) throws SQLException {
        var rows = query(c, "SELECT unit, renewable, authorized, held, spent FROM rb_budget "
                        + "WHERE book_id=? AND budget_id=?",
                r -> new Balance(r.getString(1), r.getBoolean(2), r.getLong(3), r.getLong(4), r.getLong(5)),
                book, budget);
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("unprovisioned budget");
        }
        return rows.get(0);
    }

    @Override
    public Optional<Outcome> status(Intent intent) throws SQLException {
        return fenced(source, fence, c -> status(c, intent));
    }

    private Optional<Outcome> status(Connection c, Intent intent) throws SQLException {
        var rows = query(c, "SELECT binding, outcome FROM rb_request WHERE book_id=? AND request_id=?", r -> {
            if (!intent.binding().equals(r.getString(1))) {
                throw new IllegalArgumentException("request ID bound to another instruction");
            }
            return Outcome.valueOf(r.getString(2));
        }, fence.book(), intent.request());
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        var charges = query(c, "SELECT budget_id, unit, amount FROM rb_charge WHERE book_id=? AND request_id=?",
                r -> new Charge(r.getString(1), r.getString(2), r.getLong(3)), fence.book(), intent.request());
        if (!new Intent(intent.request(), intent.binding(), charges).equals(intent)) {
            throw new IllegalArgumentException("request ID bound to other charges");
        }
        return Optional.of(rows.get(0));
    }

    /** Persist the decision, including a decline. Replays return the current outcome. */
    @Override
    public Outcome reserve(Intent intent) throws SQLException {
        return fenced(source, fence, c -> reserve(c, intent, null));
    }

    // A supplied collector defers only a fresh decline. Existing outcomes remain final.
    Outcome reserve(Connection c, Intent intent, List<Charge> missing) throws SQLException {
        var previous = status(c, intent);
        if (previous.isPresent()) {
            return previous.get();
        }
        String book = fence.book();
        Outcome decision = Outcome.HELD;
        for (Charge charge : intent.charges()) {
            Balance balance = balance(c, book, charge.budget());
            if (!balance.unit().equals(charge.unit())) {
                throw new IllegalArgumentException("incorrect budget unit");
            }
            if (charge.amount() > balance.available()) {
                decision = Outcome.DECLINED;
                if (missing != null) {
                    missing.add(new Charge(charge.budget(), charge.unit(), charge.amount() - balance.available()));
                }
            }
        }
        if (missing != null && decision == Outcome.DECLINED) {
            return decision;
        }
        change(c, "INSERT INTO rb_request(book_id, request_id, binding, outcome) VALUES (?,?,?,?)",
                book, intent.request(), intent.binding(), decision.name());
        for (Charge charge : intent.charges()) {
            change(c, "INSERT INTO rb_charge(book_id, request_id, budget_id, unit, amount) VALUES (?,?,?,?,?)",
                    book, intent.request(), charge.budget(), charge.unit(), charge.amount());
            if (decision == Outcome.HELD) {
                change(c, "UPDATE rb_budget SET held=held+? WHERE book_id=? AND budget_id=?",
                        charge.amount(), book, charge.budget());
            }
        }
        return decision;
    }

    /** Irreversibly consume the hold. A repeat commit succeeds without a new debit. */
    @Override
    public Outcome commit(Intent intent) throws SQLException {
        return settle(intent, intent.charges().stream()
                .map(c -> new Usage(c.budget(), c.unit(), c.amount())).toList());
    }

    /** Commit measured costs exactly once and free the unused portion of each hold. */
    @Override
    public Outcome settle(Intent intent, List<Usage> actual) throws SQLException {
        var usage = actual.stream().sorted(Comparator.comparing(Usage::budget)).toList();
        if (intent.charges().size() != usage.size()) {
            throw new IllegalArgumentException("incomplete settlement");
        }
        for (int i = 0; i < usage.size(); i++) {
            Charge limit = intent.charges().get(i);
            Usage cost = usage.get(i);
            if (!limit.budget().equals(cost.budget()) || !limit.unit().equals(cost.unit())
                    || cost.amount() > limit.amount()) {
                throw new IllegalArgumentException("settlement outside reserved vector");
            }
        }
        return finish(intent, Outcome.COMMITTED, usage);
    }

    /** Recover the exact committed vector following an ambiguous acknowledgement. */
    @Override
    public Optional<List<Usage>> settled(Intent intent) throws SQLException {
        return fenced(source, fence, c -> status(c, intent).orElse(null) == Outcome.COMMITTED
                ? Optional.of(receipt(c, intent)) : Optional.empty());
    }

    private List<Usage> receipt(Connection c, Intent intent) throws SQLException {
        var rows = query(c, "SELECT budget_id,unit,actual FROM rb_charge WHERE book_id=? AND request_id=?", r -> {
            long amount = r.getLong(3);
            if (r.wasNull()) {
                throw new SQLException("missing settlement receipt");
            }
            return new Usage(r.getString(1), r.getString(2), amount);
        }, fence.book(), intent.request());
        rows.sort(Comparator.comparing(Usage::budget));
        return List.copyOf(rows);
    }

    /** Only after independently confirming that the instruction cannot execute. */
    @Override
    public Outcome release(Intent intent) throws SQLException {
        return finish(intent, Outcome.RELEASED, List.of());
    }

    private Outcome finish(Intent intent, Outcome target, List<Usage> usage) throws SQLException {
        return fenced(source, fence, c -> {
            Outcome current = status(c, intent).orElseThrow(() -> new IllegalStateException("unknown request"));
            if (current == target) {
                if (target == Outcome.COMMITTED && !receipt(c, intent).equals(usage)) {
                    throw new IllegalArgumentException("conflicting settlement replay");
                }
                return current;
            }
            if (current != Outcome.HELD) {
                throw new IllegalStateException("cannot change terminal outcome");
            }
            for (int i = 0; i < intent.charges().size(); i++) {
                Charge charge = intent.charges().get(i);
                long spent = target == Outcome.COMMITTED ? usage.get(i).amount() : 0L;
                if (target == Outcome.COMMITTED) {
                    change(c, "UPDATE rb_charge SET actual=? WHERE book_id=? AND request_id=? AND budget_id=?",
                            spent, fence.book(), intent.request(), charge.budget());
                }
                change(c, "UPDATE rb_budget SET held=held-?, spent=spent+? WHERE book_id=? AND budget_id=?",
                        charge.amount(), spent, fence.book(), charge.budget());
            }
            change(c, "UPDATE rb_request SET outcome=? WHERE book_id=? AND request_id=?",
                    target.name(), fence.book(), intent.request());
            return target;
        });
    }
}
