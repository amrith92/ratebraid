package io.ratebraid.exposure;

import io.ratebraid.exposure.ExposureLedger.Charge;
import io.ratebraid.exposure.ExposureLedger.Intent;
import io.ratebraid.exposure.ExposureLedger.Outcome;
import io.ratebraid.exposure.WeightedEscrow.Ticket;

import java.security.GeneralSecurityException;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Miss-only admission for a stable home and a designated peer. The application authenticates
 * and bounds the RPC. An ambiguous call throws, leaving a durable pull to resume on retry.
 * A definite empty response allows the home to persist its final decision.
 */
public record HybridEscrow(WeightedEscrow home, int donor, Peer peer) implements WeightedAdmission {
    public HybridEscrow {
        Objects.requireNonNull(home);
        Objects.requireNonNull(peer);
        home.checkDonor(donor);
    }

    @FunctionalInterface
    public interface Peer {
        Optional<Ticket> request(Miss miss) throws SQLException, GeneralSecurityException;
    }

    public record Miss(String deployment, int home, int donor, Intent intent, List<Charge> shortfall) {
        public Miss {
            shortfall = new Intent(intent.request(), intent.binding(), shortfall).charges();
            for (Charge gap : shortfall) {
                if (intent.charges().stream().noneMatch(c -> c.budget().equals(gap.budget())
                        && c.unit().equals(gap.unit()) && c.amount() >= gap.amount())) {
                    throw new IllegalArgumentException("invalid deficit");
                }
            }
        }

        String transferId() {
            return "pull." + HexFormat.of().formatHex(EscrowPlan.digest(intent.request()));
        }

        long missing(String id) {
            return shortfall.stream().filter(c -> id.equals(c.budget())).findFirst().map(Charge::amount).orElse(0L);
        }
    }

    @Override
    public Outcome reserve(Intent intent) throws SQLException, GeneralSecurityException {
        return home.reserveHybrid(intent, donor, peer, null);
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
    public Optional<List<ExposureLedger.Usage>> settled(Intent intent) throws SQLException {
        return home.settled(intent);
    }

    @Override
    public Outcome settle(Intent intent, List<ExposureLedger.Usage> usage) throws SQLException {
        return home.settle(intent, usage);
    }

    @Override
    public Outcome release(Intent intent) throws SQLException {
        return home.release(intent);
    }
}
