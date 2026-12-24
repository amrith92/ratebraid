package io.ratebraid.exposure;

import io.ratebraid.exposure.ExposureLedger.Balance;
import io.ratebraid.exposure.ExposureLedger.Charge;
import io.ratebraid.exposure.ExposureLedger.Fence;
import io.ratebraid.exposure.ExposureLedger.Intent;
import io.ratebraid.exposure.ExposureLedger.Outcome;
import io.ratebraid.exposure.ExposureLedger.Usage;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.security.Signature;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;

import static io.ratebraid.exposure.Transactions.change;
import static io.ratebraid.exposure.Transactions.fenced;
import static io.ratebraid.exposure.Transactions.id;
import static io.ratebraid.exposure.Transactions.query;

/**
 * Durable escrow for arbitrary integer units. Admission and settlement touch only the
 * request's immutable home. Control operations require a trusted service boundary.
 */
public final class WeightedEscrow implements AutoCloseable {
    public record Transfer(int from, int to, String transferId, List<Charge> charges) {
        public Transfer {
            if (from < 0 || to < 0 || from == to) {
                throw new IllegalArgumentException("distinct shards required");
            }
            charges = new Intent(transferId, "transfer", charges).charges();
        }
    }

    public record Ticket(Transfer transfer, String signature) {
    }

    public record Grant(String grantId, Charge increment, String signature) {
    }

    private final LocalStore store;
    private final EscrowPlan plan;
    private final int shard;
    private final Fence fence;
    private final ExposureLedger ledger;

    private WeightedEscrow(LocalStore store, EscrowPlan plan, int shard, Fence fence) {
        this.store = store;
        this.plan = plan;
        this.shard = shard;
        this.fence = fence;
        ledger = new ExposureLedger(store, fence);
    }

    /** Provision exactly once per deployment and shard. Never bootstrap a replacement after storage loss. */
    public static Fence initialize(Path file, EscrowPlan plan, int shard, String owner)
            throws IOException, SQLException {
        Fence first = new Fence(plan.book(shard), owner, 1);
        String schema = LocalStore.schema();
        Files.createFile(file);
        try (var local = new LocalStore(file)) {
            return local.transaction(c -> {
                try (var s = c.createStatement()) {
                    for (String sql : schema.split(";")) {
                        if (!sql.isBlank()) {
                            s.execute(sql);
                        }
                    }
                    s.execute("CREATE TABLE rb_issued (budget TEXT PRIMARY KEY, total INTEGER NOT NULL)");
                    s.execute("CREATE TABLE rb_mail (direction TEXT, sender INTEGER, transfer_id TEXT,"
                            + " receiver INTEGER, costs TEXT, PRIMARY KEY(direction, sender, transfer_id))");
                }
                change(c, "INSERT INTO rb_book(book_id, owner_id, generation) VALUES (?,?,1)", first.book(), owner);
                for (var b : plan.budgets()) {
                    change(c, "INSERT INTO rb_budget(book_id,budget_id,unit,renewable,authorized) VALUES(?,?,?,?,?)",
                            first.book(), b.name(), b.unit(), b.mode() == ExposureAuthority.Mode.RENEWABLE,
                            plan.share(b, shard));
                    if (shard == 0) {
                        change(c, "INSERT INTO rb_issued VALUES(?,?)", b.name(), b.initial());
                    }
                }
                return first;
            });
        }
    }

    public static WeightedEscrow open(Path file, EscrowPlan plan, int shard, Fence fence)
            throws IOException, SQLException {
        if (!plan.book(shard).equals(fence.book())) {
            throw new IllegalArgumentException("incorrect plan or shard");
        }
        var local = new LocalStore(file);
        try {
            fenced(local, fence, c -> null);
            return new WeightedEscrow(local, plan, shard, fence);
        } catch (SQLException | RuntimeException failure) {
            local.close();
            throw failure;
        }
    }

    private Intent home(Intent intent) {
        if (plan.home(intent.request()) != shard) {
            throw new IllegalArgumentException("request belongs to another shard");
        }
        return intent;
    }

    public Outcome reserve(Intent intent) throws SQLException {
        return ledger.reserve(home(intent));
    }

    public Outcome commit(Intent intent) throws SQLException {
        return ledger.commit(home(intent));
    }

    public Outcome settle(Intent intent, List<Usage> actual) throws SQLException {
        return ledger.settle(home(intent), actual);
    }

    public Optional<List<Usage>> settled(Intent intent) throws SQLException {
        return ledger.settled(home(intent));
    }

    /** Sample unique local demand since the preceding sample, without contacting peers. */
    public DemandBalancer.Sample sample(long round, DemandBalancer.Sample prior) throws SQLException {
        return fenced(store, fence, c -> DemandBalancer.read(c, plan, shard, fence, round, prior));
    }

    public Outcome release(Intent intent) throws SQLException {
        return ledger.release(home(intent));
    }

    public Optional<Outcome> status(Intent intent) throws SQLException {
        return ledger.status(home(intent));
    }

    public Balance balance(String budget) throws SQLException {
        return ledger.balance(budget);
    }

    private static byte[] approval(EscrowPlan plan, String grant, Charge cost) {
        return ("ratebraid.grant.v1|" + plan.book(0) + "|" + id(grant) + EscrowPlan.vector(List.of(cost)))
                .getBytes(StandardCharsets.US_ASCII);
    }

    /** Run only in the independent control plane. */
    public static Grant approve(EscrowPlan plan, String grant, Charge increment, PrivateKey key)
            throws GeneralSecurityException {
        Signature signer = Signature.getInstance("Ed25519");
        signer.initSign(key);
        signer.update(approval(plan, grant, increment));
        return new Grant(grant, increment, Base64.getEncoder().encodeToString(signer.sign()));
    }

    /** Only shard zero may import an independently approved increment. */
    public boolean renew(Grant approval) throws SQLException, GeneralSecurityException {
        String grant = approval.grantId();
        Charge increment = approval.increment();
        if (shard != 0) {
            throw new IllegalStateException("renewals belong to shard zero");
        }
        Signature verifier = Signature.getInstance("Ed25519");
        verifier.initVerify(plan.issuer());
        verifier.update(approval(plan, grant, increment));
        if (!verifier.verify(Base64.getDecoder().decode(approval.signature()))) {
            throw new GeneralSecurityException("invalid approval");
        }
        return fenced(store, fence, c -> {
            if (!ExposureAuthority.renew(c, fence, grant, increment)) {
                return false;
            }
            long issued = query(c, "SELECT total FROM rb_issued WHERE budget=?",
                    row -> row.getLong(1), increment.budget()).get(0);
            change(c, "UPDATE rb_issued SET total=? WHERE budget=?",
                    Math.addExact(issued, increment.amount()), increment.budget());
            return true;
        });
    }

    /** Move leadership on the same durable history, retaining all receipts and mail. */
    public Fence handoff(String successor) throws SQLException {
        return new ExposureAuthority(store).transfer(fence, successor);
    }

    private byte[] payload(Transfer t) {
        String text = "ratebraid.move.v1|" + plan.book(t.from()) + "|" + plan.book(t.to())
                + "|" + t.transferId() + EscrowPlan.vector(t.charges());
        return text.getBytes(StandardCharsets.US_ASCII);
    }

    private void verify(Ticket ticket) throws GeneralSecurityException {
        Signature verifier = Signature.getInstance("Ed25519");
        verifier.initVerify(plan.key(ticket.transfer().from()));
        verifier.update(payload(ticket.transfer()));
        if (!verifier.verify(Base64.getDecoder().decode(ticket.signature()))) {
            throw new GeneralSecurityException("invalid transfer signature");
        }
    }

    /** Debit the complete vector and persist the outbox before signing. Retry with the identical transfer. */
    public Ticket send(Transfer t, PrivateKey key) throws SQLException, GeneralSecurityException {
        return export(t, key, null, null, false).orElseThrow();
    }

    /** Background only. The transport delivers returned tickets asynchronously. */
    public Optional<Ticket> redistribute(DemandBalancer.Sample own, DemandBalancer.Sample peer, PrivateKey key)
            throws SQLException, GeneralSecurityException {
        return redistribute(own, peer, key, null);
    }

    /** Opt into a maximum-weight and delay-aware placement policy. Admission remains entirely local. */
    public Optional<Ticket> redistribute(DemandBalancer.Sample own, DemandBalancer.Sample peer, PrivateKey key,
                                         DelayBound policy) throws SQLException, GeneralSecurityException {
        validateSamples(own, peer);
        Optional<Transfer> proposed = DemandBalancer.propose(own, peer, policy);
        return proposed.isEmpty() ? Optional.empty() : export(proposed.get(), key, own, policy, false);
    }

    /** Recheck the entire sampled donor vector before committing a joint placement. */
    public Optional<Ticket> redistributeJoint(DemandBalancer.Sample own, DemandBalancer.Sample peer, PrivateKey key,
                                              JointCover policy) throws SQLException, GeneralSecurityException {
        validateSamples(own, peer);
        Optional<Transfer> proposed = policy.propose(own, peer);
        return proposed.isEmpty() ? Optional.empty() : export(proposed.get(), key, own, null, true);
    }

    /** Recompute the decision from the supplied pair. Only the elected donor can send. */
    public Optional<Ticket> redistributeMinimax(DemandBalancer.Sample own, DemandBalancer.Sample peer,
                                                PrivateKey key, RegretBalancer policy,
                                                RegretBalancer.Limits local, RegretBalancer.Limits remote)
            throws SQLException, GeneralSecurityException {
        validateSamples(own, peer);
        return applyDecision(own, key, policy.decide(own, peer, local, remote).transfer());
    }

    /** Uses inferred caps. Skips unstable intervals. */
    public Optional<Ticket> redistributeEstimated(DemandBalancer.Sample own, DemandBalancer.Sample peer,
                                                  PrivateKey key, RegretBalancer policy)
            throws SQLException, GeneralSecurityException {
        validateSamples(own, peer);
        return applyDecision(own, key, policy.estimate(own, peer).flatMap(RegretBalancer.Decision::transfer));
    }

    private Optional<Ticket> applyDecision(DemandBalancer.Sample own, PrivateKey key, Optional<Transfer> t)
            throws SQLException, GeneralSecurityException {
        if (t.isEmpty() || t.get().from() != shard) {
            return Optional.empty();
        }
        return export(t.get(), key, own, null, true);
    }

    private void validateSamples(DemandBalancer.Sample own, DemandBalancer.Sample peer) {
        if (!own.fence().equals(fence) || own.shard() != shard || !plan.book(0).equals(own.deployment())
                || !plan.book(peer.shard()).equals(peer.fence().book())) {
            throw new IllegalArgumentException("wrong sample owner");
        }
    }

    private Optional<Ticket> export(Transfer t, PrivateKey key, DemandBalancer.Sample sample,
                                    DelayBound policy, boolean strict)
            throws SQLException, GeneralSecurityException {
        if (shard != t.from()) {
            throw new IllegalArgumentException("wrong sender");
        }
        byte[] bytes = payload(t);
        Signature signer = Signature.getInstance("Ed25519");
        signer.initSign(key);
        boolean ready = fenced(store, fence, c -> {
            if (sample != null) {
                var previous = query(c, "SELECT last_round FROM rb_donation WHERE destination=?",
                        row -> row.getLong(1), t.to());
                if (!previous.isEmpty() && previous.get(0) >= sample.round()) {
                    return false;
                }
                if (strict) {
                    for (var entry : sample.meters().entrySet()) {
                        long free = ExposureLedger.balance(c, fence.book(), entry.getKey()).available();
                        if (free != entry.getValue().free()) {
                            return false;
                        }
                    }
                }
                for (Charge charge : t.charges()) {
                    long free = ExposureLedger.balance(c, fence.book(), charge.budget()).available();
                    var meter = sample.meters().get(charge.budget());
                    long floor = policy == null ? meter.peak() : policy.floor(charge.budget(), meter);
                    if (free - charge.amount() < floor) {
                        return false;
                    }
                }
                change(c, "INSERT INTO rb_donation(destination,last_round) VALUES(?,?) "
                        + "ON CONFLICT(destination) DO UPDATE SET last_round=excluded.last_round",
                        t.to(), sample.round());
            }
            move(c, t, false);
            return true;
        });
        if (!ready) {
            return Optional.empty();
        }
        signer.update(bytes);
        Ticket ticket = new Ticket(t, Base64.getEncoder().encodeToString(signer.sign()));
        verify(ticket);
        return Optional.of(ticket);
    }

    /** Signed transfers stay valid across handoffs. A duplicate never returns additional credit. */
    public boolean receive(Ticket ticket) throws GeneralSecurityException, SQLException {
        if (ticket.transfer().to() != shard) {
            throw new IllegalArgumentException("wrong destination");
        }
        verify(ticket);
        return fenced(store, fence, c -> move(c, ticket.transfer(), true));
    }

    private boolean move(Connection c, Transfer t, boolean incoming) throws SQLException {
        String side = incoming ? "in" : "out";
        String costs = EscrowPlan.vector(t.charges());
        var found = query(c, "SELECT receiver,costs FROM rb_mail WHERE direction=? AND sender=? AND transfer_id=?",
                r -> r.getInt(1) == t.to() && costs.equals(r.getString(2)), side, t.from(), t.transferId());
        if (!found.isEmpty()) {
            if (!found.get(0)) {
                throw new IllegalArgumentException("transfer ID conflict");
            }
            return false;
        }
        for (Charge cost : t.charges()) {
            Balance balance = ExposureLedger.balance(c, fence.book(), cost.budget());
            if (!balance.unit().equals(cost.unit()) || (!incoming && balance.available() < cost.amount())) {
                throw new IllegalArgumentException("insufficient free rights or incompatible unit");
            }
            long next = Math.addExact(balance.authorized(), incoming ? cost.amount() : -cost.amount());
            change(c, "UPDATE rb_budget SET authorized=? WHERE book_id=? AND budget_id=?",
                    next, fence.book(), cost.budget());
        }
        change(c, "INSERT INTO rb_mail VALUES(?,?,?,?,?)", side, t.from(), t.transferId(), t.to(), costs);
        return true;
    }

    /** Recover a page of immutable sends after a lost response. Null starts at the beginning. */
    public List<Transfer> outbox(String after, int limit) throws SQLException {
        if (limit < 1 || limit > 1000) {
            throw new IllegalArgumentException("invalid page size");
        }
        return fenced(store, fence, c -> query(c,
                "SELECT receiver,transfer_id,costs FROM rb_mail WHERE direction='out' AND transfer_id>?"
                        + " ORDER BY transfer_id LIMIT ?", r -> {
                    List<Charge> charges = new ArrayList<>();
                    for (String item : r.getString(3).substring(1).split("[|]")) {
                        String[] parts = item.split(",");
                        charges.add(new Charge(parts[0], parts[1], Long.parseLong(parts[2])));
                    }
                    return new Transfer(shard, r.getInt(1), r.getString(2), charges);
                }, after == null ? "" : id(after), limit));
    }

    @Override
    public void close() throws SQLException {
        store.close();
    }
}
