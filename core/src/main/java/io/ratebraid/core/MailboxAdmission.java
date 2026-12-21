package io.ratebraid.core;

import java.util.Objects;
import java.util.function.LongPredicate;

/**
 * Owner-only dispatch for a pre-routed share. No callbacks on a successful
 * ledger debit. Consume the results before the next drain. Issue only for
 * server-selected candidates and still require the guard's eligibility check.
 */
public final class MailboxAdmission {
    public static final byte EXPIRED = 7;
    private final OwnerMailbox mailbox;
    private final SurvivalAdmission guard;
    private final LongPredicate candidate;
    private final OwnerMailbox.Batch batch;
    private final long[] keys;
    private final int[] positions;
    private final SurvivalAdmission.Ticket[] tickets;
    private final byte[] status, scratch;
    private int count;
    private boolean active;

    public MailboxAdmission(OwnerMailbox mailbox, SurvivalAdmission guard, int width, LongPredicate candidate) {
        this(mailbox, guard, width, candidate, false);
    }

    /**
     * Issue and consume credentials during one drain without allocating a Ticket per issue.
     * The predicate runs inside the guard and must not reenter it. A refused credential
     * cannot be retried. Its slot stays occupied until expiry, just as with the constructor.
     */
    public static MailboxAdmission synchronous(OwnerMailbox mailbox, SurvivalAdmission guard, int width,
                                               LongPredicate candidate) {
        return new MailboxAdmission(mailbox, guard, width, candidate, true);
    }

    private MailboxAdmission(OwnerMailbox mailbox, SurvivalAdmission guard, int width,
                             LongPredicate candidate, boolean synchronous) {
        this.mailbox = Objects.requireNonNull(mailbox);
        this.guard = Objects.requireNonNull(guard);
        this.candidate = Objects.requireNonNull(candidate);
        guard.checkWidth(width);
        if (mailbox.controlled()) {
            mailbox.bind(guard);
        }
        batch = new OwnerMailbox.Batch(width);
        keys = new long[width];
        positions = new int[width];
        tickets = synchronous ? null : new SurvivalAdmission.Ticket[width];
        status = new byte[width];
        scratch = new byte[width];
    }

    /**
     * Drain up to one available batch. Return the number of decisions, including
     * expiry refusals. Use a common monotonic clock. On a dependency failure
     * inspect size() and the result prefix before propagating the error.
     */
    public int drain(long now) {
        if (active) {
            throw new IllegalStateException("recursive drain");
        }
        long start = mailbox.controlled() ? System.nanoTime() : 0;
        int n = mailbox.drain(batch, now);
        count = n;
        if (n == 0) {
            return 0;
        }
        active = true;
        int fresh = 0;
        try {
            for (int i = 0; i < n; i++) {
                status[i] = batch.expired(i) ? EXPIRED : ReadyAdmission.SERVICE_LIMIT;
            }
            for (int i = 0; i < n; i++) {
                if (!batch.expired(i)) {
                    long key = batch.keys[i];
                    positions[fresh] = i;
                    keys[fresh] = key;
                    if (tickets != null) {
                        tickets[fresh] = candidate.test(key) ? guard.issue(key, now) : null;
                    }
                    scratch[fresh++] = ReadyAdmission.SERVICE_LIMIT;
                }
            }
            if (fresh > 0) {
                if (tickets == null) {
                    guard.admitCandidates(keys, candidate, scratch, fresh, now);
                } else {
                    guard.admit(keys, tickets, scratch, fresh, now);
                }
            }
            if (mailbox.controlled()) {
                mailbox.completed(now, System.nanoTime() - start, n);
            }
            return n;
        } finally {
            for (int i = 0; i < fresh; i++) {
                status[positions[i]] = scratch[i];
                if (tickets != null) {
                    tickets[i] = null;
                }
            }
            active = false;
        }
    }

    public int size() {
        return count;
    }

    public long requestId(int index) {
        return batch.ids[Objects.checkIndex(index, count)];
    }

    public byte decision(int index) {
        return status[Objects.checkIndex(index, count)];
    }
}
