package io.ratebraid.api;

import io.ratebraid.core.adaptive.StaticQuotaPlan;
import io.ratebraid.core.policy.CompiledPolicySet;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.LongSupplier;

/**
 * Single-host, fixed-share admission with a durable generation fence. Keep the same private
 * state directory on a local filesystem supporting file locks, atomic creation and fsync.
 * Never delete or restore it while the entitlement exists. Cross-host exclusion is external.
 * No raw limiter or reusable session escapes the fence. Close drains decisions, not downstream work.
 */
public final class ConservedOwner implements AutoCloseable {
    // Some systems release ALL process locks on the file when a second descriptor closes.
    // Reject overlapping use before opening a second descriptor in this class loader.
    private static final Set<Path> OPEN = ConcurrentHashMap.newKeySet();
    private final ReentrantReadWriteLock lifecycle = new ReentrantReadWriteLock(true);
    private final Path file;
    private final FileLock lock;
    private final Ratebraid gate;
    private final LongSupplier clock;
    private final long issued;
    private final long lifetime;
    private volatile boolean retired;
    private volatile boolean expired;

    private ConservedOwner(Path file, FileLock lock, Ratebraid gate, LongSupplier clock, long issued, long lifetime) {
        this.file = file;
        this.lock = lock;
        this.gate = gate;
        this.clock = clock;
        this.issued = issued;
        this.lifetime = lifetime;
    }

    /** Open one static deployment generation. A successor must use a strictly larger generation. */
    public static ConservedOwner open(Path directory, String member, long generation,
                                      StaticQuotaPlan plan, CompiledPolicySet policies) throws IOException {
        return acquire(directory, member, generation, plan, policies, System::nanoTime, 0, 0);
    }

    /**
     * The allocator authenticates the fixed-share claim externally. issuedNanos is the local
     * nanoTime observation for the remaining validity, including time spent activating the owner.
     */
    public static ConservedOwner leased(Path directory, String member, long generation, StaticQuotaPlan plan,
                                        CompiledPolicySet policies, long issuedNanos, Duration ttl) throws IOException {
        if (ttl.isNegative() || ttl.isZero() || ttl.compareTo(Duration.ofMinutes(5)) > 0) {
            throw new IllegalArgumentException("invalid lifetime");
        }
        return acquire(directory, member, generation, plan, policies, System::nanoTime, issuedNanos, ttl.toNanos());
    }

    static ConservedOwner acquire(Path directory, String member, long generation, StaticQuotaPlan plan,
                                  CompiledPolicySet policies, LongSupplier clock, long issued, long ttl)
            throws IOException {
        if (generation < 0 || !member.matches("[a-z0-9][a-z0-9_-]{0,63}") || policies.policies().isEmpty()
                || !valid(clock.getAsLong(), issued, ttl)) {
            throw new IllegalArgumentException("invalid owner or expired grant");
        }
        if (policies.policies().stream().anyMatch(policy -> policy.burstTokens() < 1)) {
            throw new IllegalArgumentException("owner requires an explicit positive burst");
        }
        Path file = directory.toRealPath().resolve(member + ".epoch");
        if (!OPEN.add(file)) {
            throw new IllegalStateException("member is already active");
        }
        FileChannel channel = null;
        boolean activated = false;
        try {
            // Build before writing the epoch. Static shares start empty at first observation.
            Ratebraid gate = Ratebraid.builder().withPolicySet(policies).withBudgetElimination()
                    .withStaticQuotaPlan(plan, member).build();
            boolean fresh = Files.notExists(file, LinkOption.NOFOLLOW_LINKS);
            channel = fresh
                    ? FileChannel.open(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.READ,
                            StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)
                    : FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE,
                            LinkOption.NOFOLLOW_LINKS);
            FileLock lock = channel.tryLock();
            if (lock == null) {
                throw new IllegalStateException("member is already active in another process");
            }
            ByteBuffer record = ByteBuffer.allocate(16);
            if (!fresh) {
                if (channel.size() != 16 || channel.read(record, 0) != 16) {
                    throw new IOException("invalid epoch record");
                }
                long previous = record.getLong(0);
                if (previous < 0 || previous != ~record.getLong(8)) {
                    throw new IOException("corrupt epoch record");
                }
                if (generation <= previous) {
                    throw new IllegalArgumentException("stale generation");
                }
            }
            record.clear().putLong(generation).putLong(~generation).flip();
            if (channel.write(record, 0) != 16) {
                throw new IOException("short epoch write");
            }
            channel.force(true);
            try (FileChannel parent = FileChannel.open(file.getParent(), StandardOpenOption.READ)) {
                parent.force(true);
            }
            if (!valid(clock.getAsLong(), issued, ttl)) {
                throw new IllegalStateException("lease expired during acquisition");
            }
            var owner = new ConservedOwner(file, lock, gate, clock, issued, ttl);
            activated = true;
            return owner;
        } finally {
            if (!activated) {
                try {
                    if (channel != null) {
                        channel.close();
                    }
                } finally {
                    OPEN.remove(file);
                }
            }
        }
    }

    private static boolean valid(long now, long issued, long ttl) {
        return ttl == 0 || (now - issued >= 0 && now - issued < ttl);
    }

    public boolean active() {
        if (lifetime != 0 && !valid(clock.getAsLong(), issued, lifetime)) {
            expired = true;
        }
        return !retired && !expired && lock.isValid();
    }

    /** Expiry during evaluation conservatively burns any committed debit. Never replay that request. */
    public long checkNanos(Ratebraid.RequestContext request) {
        lifecycle.readLock().lock();
        try {
            if (!active()) {
                return Long.MAX_VALUE;
            }
            long retry = gate.checkNanos(request);
            return active() ? retry : Long.MAX_VALUE;
        } finally {
            lifecycle.readLock().unlock();
        }
    }

    @Override
    public void close() throws IOException {
        if (lifecycle.getReadHoldCount() != 0) {
            throw new IllegalStateException("cannot retire an owner from its admission callback");
        }
        lifecycle.writeLock().lock();
        try {
            if (!retired) {
                retired = true;
                lock.channel().close();
                OPEN.remove(file);
            }
        } finally {
            lifecycle.writeLock().unlock();
        }
    }
}
