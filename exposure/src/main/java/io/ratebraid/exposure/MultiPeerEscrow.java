package io.ratebraid.exposure;

import io.ratebraid.exposure.ExposureLedger.Charge;
import io.ratebraid.exposure.ExposureLedger.Intent;
import io.ratebraid.exposure.ExposureLedger.Outcome;
import io.ratebraid.exposure.ExposureLedger.Usage;
import io.ratebraid.exposure.WeightedEscrow.Ticket;

import java.security.GeneralSecurityException;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.LongSupplier;

/**
 * Local first. A fresh miss selects one durable round-robin group of at most
 * maxPeers distinct donors. Use WeightedEscrow.contribute at each donor.
 * The transport authenticates endpoints, bounds RPC time and throws on ambiguity.
 * Retries can repeat RPCs but cannot expand the group for an unresolved request.
 */
public final class MultiPeerEscrow implements WeightedAdmission {
    private final WeightedEscrow home;
    private final HybridEscrow.Peer peer;
    private final String route;
    private final List<List<Integer>> groups;
    private final List<MissSuppression.Window> windows;

    /** Probe a group on every fresh miss, without negative caching. */
    public MultiPeerEscrow(WeightedEscrow home, List<Integer> donors, int maxPeers, HybridEscrow.Peer peer) {
        this(home, donors, maxPeers, peer, 0, Duration.ZERO, System::nanoTime);
    }

    /** Each group has its own refusal hint and both limits must be positive. */
    public MultiPeerEscrow(WeightedEscrow home, List<Integer> donors, int maxPeers, HybridEscrow.Peer peer,
                           int maxSkips, Duration maxAge) {
        this(home, donors, maxPeers, peer, maxSkips, maxAge, System::nanoTime);
        if (maxSkips == 0) {
            throw new IllegalArgumentException("positive skip bound required");
        }
    }

    MultiPeerEscrow(WeightedEscrow home, List<Integer> donors, int maxPeers, HybridEscrow.Peer peer,
                    int maxSkips, Duration maxAge, LongSupplier clock) {
        this.home = Objects.requireNonNull(home);
        this.peer = Objects.requireNonNull(peer);
        var ordered = List.copyOf(donors);
        if (maxPeers <= 0 || maxPeers > ordered.size() || ordered.stream().distinct().count() != ordered.size()) {
            throw new IllegalArgumentException("unique donors and a valid peer limit required");
        }
        ordered.forEach(home::checkDonor);
        route = HexFormat.of().formatHex(EscrowPlan.digest("groups.v1." + maxPeers + "." + ordered));
        groups = new ArrayList<>();
        windows = new ArrayList<>();
        for (int i = 0; i < ordered.size();) {
            int end = i + Math.min(maxPeers, ordered.size() - i);
            groups.add(ordered.subList(i, end));
            if (maxSkips != 0) {
                windows.add(new MissSuppression.Window(maxSkips, maxAge, clock));
            }
            i = end;
        }
    }

    String route() {
        return route;
    }

    int groupCount() {
        return groups.size();
    }

    MissSuppression.Window window(int group) {
        return windows.isEmpty() ? null : windows.get(group);
    }

    public long suppressed() {
        return windows.stream().mapToLong(MissSuppression.Window::suppressed).sum();
    }

    private static List<Charge> residual(List<Charge> missing, Ticket ticket) {
        var result = new ArrayList<Charge>();
        var paid = ticket.transfer().charges();
        int j = 0;
        for (Charge gap : missing) {
            while (j < paid.size() && paid.get(j).budget().compareTo(gap.budget()) < 0) {
                j++;
            }
            long amount = gap.amount();
            if (j < paid.size() && paid.get(j).budget().equals(gap.budget())) {
                if (!paid.get(j).unit().equals(gap.unit())) {
                    throw new IllegalArgumentException("wrong contribution unit");
                }
                amount -= paid.get(j).amount();
            }
            if (amount > 0) {
                result.add(new Charge(gap.budget(), gap.unit(), amount));
            }
        }
        return result;
    }

    List<Ticket> collect(int group, String deployment, int shard, Intent intent, List<Charge> missing)
            throws SQLException, GeneralSecurityException {
        List<Ticket> tickets = new ArrayList<>();
        for (int donor : groups.get(group)) {
            var miss = new HybridEscrow.Miss(deployment, shard, donor, intent, missing);
            var response = peer.request(miss);
            if (response.isPresent()) {
                Ticket ticket = response.get();
                home.verifyPull(miss, ticket);
                tickets.add(ticket);
                missing = residual(missing, ticket);
                if (missing.isEmpty()) {
                    break;
                }
            }
        }
        return tickets;
    }

    @Override
    public Outcome reserve(Intent intent) throws SQLException, GeneralSecurityException {
        return home.reserveGroup(intent, this);
    }

    @Override
    public Optional<Outcome> status(Intent intent) throws SQLException {
        return home.status(intent);
    }

    @Override
    public Outcome commit(Intent intent) throws SQLException {
        return home.commit(intent);
    }

    @Override
    public Outcome settle(Intent intent, List<Usage> actual) throws SQLException {
        return home.settle(intent, actual);
    }

    @Override
    public Optional<List<Usage>> settled(Intent intent) throws SQLException {
        return home.settled(intent);
    }

    @Override
    public Outcome release(Intent intent) throws SQLException {
        return home.release(intent);
    }
}
