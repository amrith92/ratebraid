package io.ratebraid.exposure;

import io.ratebraid.exposure.ExposureLedger.Charge;
import io.ratebraid.exposure.ExposureLedger.Intent;
import io.ratebraid.exposure.ExposureLedger.Outcome;
import io.ratebraid.exposure.ExposureLedger.Usage;

import java.security.GeneralSecurityException;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.LongSupplier;

/**
 * One bounded, volatile refusal hint per long-lived home/peer adapter.
 * A skipped miss is a durable decline, even if the donor has just recovered.
 * Keep ordinary hybrid admission when such false declines are unacceptable.
 */
public final class MissSuppression implements WeightedAdmission {
    private final HybridEscrow route;
    private final Window window;

    public MissSuppression(HybridEscrow route, int maxSkips, Duration maxAge) {
        this(route, maxSkips, maxAge, System::nanoTime);
    }

    MissSuppression(HybridEscrow route, int maxSkips, Duration maxAge, LongSupplier clock) {
        this.route = Objects.requireNonNull(route);
        window = new Window(maxSkips, maxAge, clock);
    }

    record Attempt(long started, List<Charge> missing) {
        // Both vectors are canonical and sorted by budget. The donor may have
        // failed on any one coordinate, so all old deficits must be covered.
        boolean covers(List<Charge> next) {
            int j = 0;
            for (Charge old : missing) {
                while (j < next.size() && next.get(j).budget().compareTo(old.budget()) < 0) {
                    j++;
                }
                if (j == next.size() || !next.get(j).budget().equals(old.budget())
                        || !next.get(j).unit().equals(old.unit()) || next.get(j).amount() < old.amount()) {
                    return false;
                }
                j++;
            }
            return true;
        }
    }

    static final class Window {
        private final int maxSkips;
        private final long maxAge;
        private final LongSupplier clock;
        private Attempt latest;
        private int remaining;
        private long skipped;

        Window(int maxSkips, Duration maxAge, LongSupplier clock) {
            this.clock = Objects.requireNonNull(clock);
            this.maxAge = maxAge.toNanos();
            this.maxSkips = maxSkips;
            if (maxSkips <= 0 || this.maxAge <= 0) {
                throw new IllegalArgumentException("positive skip and age bounds required");
            }
        }

        // Called inside the local transaction only for a fresh miss. A null return
        // consumes one skip. Rollback can waste a skip but cannot extend a window.
        synchronized Attempt begin(List<Charge> missing) {
            long now = clock.getAsLong();
            if (remaining > 0 && now - latest.started() < maxAge && latest.covers(missing)) {
                remaining--;
                skipped++;
                return null;
            }
            remaining = 0;
            latest = new Attempt(now, List.copyOf(missing));
            return latest;
        }

        // Compare by identity. Late refusals and recovery RPCs cannot restart a window.
        synchronized void completed(Attempt attempt, boolean refused) {
            if (!refused) {
                remaining = 0;
                latest = null;
            } else if (attempt != null && attempt == latest) {
                remaining = maxSkips;
            }
        }

        /** Suppression decisions, including attempts whose local commit subsequently failed. */
        public synchronized long suppressed() {
            return skipped;
        }
    }

    Window window() {
        return window;
    }

    Attempt begin(List<Charge> missing) {
        return window.begin(missing);
    }

    void completed(Attempt attempt, boolean refused) {
        window.completed(attempt, refused);
    }

    /** Suppression decisions, including attempts whose local commit subsequently failed. */
    public long suppressed() {
        return window.suppressed();
    }

    @Override
    public Outcome reserve(Intent intent) throws SQLException, GeneralSecurityException {
        return route.home().reserveHybrid(intent, route.donor(), route.peer(), this);
    }

    @Override
    public Optional<Outcome> status(Intent intent) throws SQLException {
        return route.status(intent);
    }

    @Override
    public Outcome commit(Intent intent) throws SQLException {
        return route.commit(intent);
    }

    @Override
    public Outcome settle(Intent intent, List<Usage> actual) throws SQLException {
        return route.settle(intent, actual);
    }

    @Override
    public Optional<List<Usage>> settled(Intent intent) throws SQLException {
        return route.settled(intent);
    }

    @Override
    public Outcome release(Intent intent) throws SQLException {
        return route.release(intent);
    }
}
