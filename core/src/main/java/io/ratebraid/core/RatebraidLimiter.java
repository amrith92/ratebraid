package io.ratebraid.core;

import io.ratebraid.core.adaptive.EwmaTrafficEstimator;
import io.ratebraid.core.adaptive.LimitScaler;
import io.ratebraid.core.adaptive.QuotaAllocation;
import io.ratebraid.core.adaptive.StaticQuotaPlan;
import io.ratebraid.core.observability.RatebraidMetrics;
import io.ratebraid.core.observability.RatebraidStats;
import io.ratebraid.core.policy.CompiledPolicySet;
import io.ratebraid.core.policy.LimitPolicy;
import io.ratebraid.core.policy.PolicyCompiler;

import java.time.Duration;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.locks.LockSupport;
import java.util.function.LongSupplier;

/**
 * Local rate limiter. Admission is atomic across all bindings of a request.
 * Policy-local locks protect the exact cache and conservative debt sketch.
 */
public final class RatebraidLimiter {
    private final int maxPolicies;
    private final Map<String, LimitPolicy> policies = new ConcurrentHashMap<>();
    private final Map<String, PolicyLedger> ledgers = new ConcurrentHashMap<>();
    private final RatebraidMetrics metrics;
    private final RatebraidStats stats;
    private final EwmaTrafficEstimator estimator;
    private final LimitScaler limitScaler;
    private final QuotaAllocation allocation;
    private final int capacity;
    private final int depth;
    private final int width;
    private final int pinnedWaitSpins;
    private final Duration observationWindow;
    private final boolean emptyOnStart;
    private final boolean conservationLedger;
    private final boolean lifecycleAwareLedger;
    private final boolean rotatingOverflow;
    private final SpillQueue.Pool fineArena;
    private final boolean staged;
    private final boolean constrained;
    private final boolean leasedQuota;
    private final SharedExactMemory sharedExact;
    private final int reservedExactSlots;
    private final AtomicReferenceArray<PoolOwner> poolOwners;
    private final AtomicInteger poolMaintenanceCursor = new AtomicInteger();
    // An elided parent is a virtual envelope, not an independently spendable
    // budget. Reserve its ID under the registry lock before exposing the lanes.
    private final HashSet<String> virtualParents = new HashSet<>();
    private final Map<String, Long> closedChildren = new HashMap<>();
    private final LocalPermitEscrow escrow;
    private final long minimumEscrowBurst;
    private final AtomicReference<Long> emptyStartEpoch = new AtomicReference<>();

    public RatebraidLimiter(Builder builder) {
        maxPolicies = builder.maxPolicies;
        capacity = builder.shardCapacity;
        depth = builder.sketchDepth;
        width = builder.sketchWidth;
        pinnedWaitSpins = builder.pinnedWaitSpins;
        observationWindow = builder.sliceWindow == null ? builder.rotationPeriod : builder.sliceWindow;
        if (maxPolicies <= 0 || capacity <= 0 || depth <= 0 || width <= 0
                || observationWindow.toNanos() <= 0 || builder.rotationPeriod.toNanos() <= 0) {
            throw new IllegalArgumentException("capacity, sketch dimensions and windows must be positive");
        }
        metrics = Objects.requireNonNull(builder.metrics);
        stats = builder.stats == null ? new RatebraidStats() : builder.stats;
        estimator = builder.estimator == null ? new EwmaTrafficEstimator() : builder.estimator;
        limitScaler = Objects.requireNonNull(builder.limitScaler);
        allocation = new QuotaAllocation(builder.quotaShare, builder.leasedQuota);
        emptyOnStart = builder.emptyOnStart;
        conservationLedger = builder.conservationLedger;
        leasedQuota = builder.leasedQuota;
        lifecycleAwareLedger = builder.lifecycleAwareLedger;
        rotatingOverflow = builder.rotatingOverflow;
        if (rotatingOverflow && !builder.segmented) {
            throw new IllegalArgumentException("rotating overflow requires segmented exact memory");
        }
        if (lifecycleAwareLedger && (!conservationLedger || leasedQuota)) {
            throw new IllegalArgumentException("lifecycle-aware ledger requires static fixed-point allocation");
        }
        staged = builder.staged;
        constrained = builder.constrained;
        if (staged && (!builder.segmented || builder.escrowWorkers != 0)) {
            throw new IllegalArgumentException("staging requires static segmented storage without escrow");
        }
        if (builder.indexed && builder.compactingTags && !staged) {
            throw new IllegalArgumentException("compacting tags require staged admission");
        }
        int poolStripes = Integer.highestOneBit(Math.min(64, Math.min(width, Math.max(1, capacity / 16))));
        int slices = builder.overflowSlices;
        if (slices != 0 && !(builder.indexed && builder.compactingTags)) {
            throw new IllegalArgumentException("sized overflow requires a compacting tag index");
        }
        if (slices != 0 && builder.optimizedRetry && !builder.direct) {
            throw new IllegalArgumentException("shared retry requires the standard directory geometry");
        }
        int stripes = slices == 0 ? 0 : poolStripes;
        fineArena = builder.indexed && builder.collisionSlots > 0
                ? builder.optimizedRetry
                    ? new IndexedOverflow.LocalArena(builder.fineSlots, builder.collisionSlots,
                            stripes, slices, builder.direct)
                    : new IndexedOverflow.RetryArena(builder.fineSlots, builder.collisionSlots, stripes, slices)
                : builder.indexed ? new IndexedOverflow.Arena(builder.fineSlots, builder.direct,
                        builder.compactingTags, stripes, slices)
                : builder.compact ? new CompactOverflow.Arena(builder.fineSlots)
                : builder.fineSlots == 0 ? null : builder.blocked
                ? new BlockOverflow.Arena(builder.fineSlots)
                : new FineOverflow.Arena(builder.fineSlots, builder.grouped);
        reservedExactSlots = builder.reservedExactSlots;
        if (builder.sharedExactSlots != 0 && (reservedExactSlots < poolStripes * 4 || capacity / poolStripes < 4
                || reservedExactSlots % (poolStripes * 4) != 0 || builder.escrowWorkers != 0)) {
            throw new IllegalArgumentException("shared exact reserve must align with stripes; escrow unsupported");
        }
        if (builder.segmented && capacity > Character.MAX_VALUE * poolStripes) {
            throw new IllegalArgumentException("segmented capacity exceeds 65535 per stripe");
        }
        sharedExact = builder.sharedExactSlots == 0 ? null
                : new SharedExactMemory(builder.sharedExactSlots, builder.sharedExactPageSlots,
                        builder.segmented);
        poolOwners = sharedExact == null ? null
                : new AtomicReferenceArray<>(Math.multiplyExact(maxPolicies, poolStripes));
        minimumEscrowBurst = builder.escrowWorkers * builder.minimumBurstPerWorker;
        escrow = builder.escrowWorkers == 0 ? null : new LocalPermitEscrow(builder.escrowWorkers,
                builder.escrowReclaim, builder.adaptiveEscrow, builder.conservationEscrow,
                builder.coalescedEscrow, builder.gatedEscrow, builder.incrementalEscrow, maxPolicies,
                builder.escrowClock,
                observationWindow.toNanos());
        builder.policies.forEach(this::registerPolicy);
    }

    private record PoolOwner(PermitLedger ledger, FixedPointQuota.Grant grant) {
    }

    /**
     * Bounded maintenance for inactive owners. Use the same monotonic clock
     * domain as checkNanos; all calls must respect that clock. At most checks
     * registry positions, never wait for an owner, and at most one page per
     * successful lock (plus any existing clock rebase). Returns pages released.
     */
    public int reclaimSharedExactMemory(long nowNanos, int checks) {
        if (checks < 0) {
            throw new IllegalArgumentException("negative maintenance budget");
        }
        if (sharedExact == null) {
            return 0;
        }
        int released = 0;
        int length = poolOwners.length();
        for (int i = 0; i < checks; i++) {
            int index = Math.floorMod(poolMaintenanceCursor.getAndIncrement(), length);
            PoolOwner owner = poolOwners.get(index);
            if (owner == null || !owner.ledger.lock.tryLock()) {
                continue;
            }
            try {
                if (owner.ledger.reclaimSharedPage(nowNanos, owner.grant)) {
                    released++;
                }
            } finally {
                owner.ledger.lock.unlock();
            }
        }
        return released;
    }

    /**
     * Diagnostic scan at each owner's last observed virtual clock. Acquires one
     * owner lock at a time. Use on a quiescent limiter for a consistent count.
     */
    public int liveSharedExactSlots() {
        int live = 0;
        if (sharedExact != null) {
            for (int i = 0; i < poolOwners.length(); i++) {
                PoolOwner owner = poolOwners.get(i);
                if (owner != null) {
                    owner.ledger.lock.lock();
                    try {
                        live += owner.ledger.liveSharedSlots();
                    } finally {
                        owner.ledger.lock.unlock();
                    }
                }
            }
        }
        return live;
    }

    /** Diagnostic snapshot; free arena pages exclude nonborrowable reserves. */
    public int availableSharedExactPages() {
        return sharedExact == null ? 0 : sharedExact.availablePages();
    }

    public RateLimitOutcome check(long keyHash, LimitPolicy policy, long nowNanos) {
        return outcome(checkNanos(keyHash, policy, nowNanos));
    }

    /** Zero means admitted; a positive value is the retry delay in nanoseconds. */
    public long checkNanos(long keyHash, LimitPolicy policy, long nowNanos) {
        return policy == null ? 0L : checkNanos(keyHash, ledgerFor(policy), nowNanos);
    }

    private long checkNanos(long keyHash, PolicyLedger policyLedger, long nowNanos) {
        policyLedger.validateKey(keyHash);
        if (policyLedger.isEscrowKey(keyHash)) {
            return checkEscrowSingle(policyLedger, escrow.currentWorker());
        }
        PermitLedger ledger = policyLedger.forKey(keyHash);
        ledger.acquire();
        long retry;
        long effectiveNow;
        try {
            effectiveNow = ledger.effectiveNow(escrow == null ? nowNanos : escrow.now());
            var grant = allocation.snapshot(effectiveNow);
            double rate = grant.generation() == -1L ? policyLedger.staticRate
                    : limitScaler.scale(policyLedger.policy.limitPerSecond(), grant.share());
            double burst = grant.generation() == -1L ? policyLedger.staticBurst
                    : allocatedBurst(policyLedger.policy, grant.share());
            advanceLedger(ledger, policyLedger, grant, effectiveNow, rate);
            ledger.singleProbe.resetCells();
            retry = ledger.prepare(keyHash, rate, burst, ledger.singleProbe);
            if (retry == 0L) {
                ledger.commit(keyHash, ledger.singleProbe);
            }
        } finally {
            ledger.lock.unlock();
        }
        record(retry, estimator.recordLocalPermits(1L, effectiveNow));
        return retry;
    }

    private long checkEscrowSingle(PolicyLedger policy, int worker) {
        long retry;
        long now;
        escrow.lockWorker(worker);
        try {
            now = escrow.now();
            var grant = allocation.snapshot(now);
            retry = escrow.current(policy.escrowIndex, grant.generation())
                    ? escrow.prepareLocal(worker, policy.escrowIndex, now) : LocalPermitEscrow.NEED_GLOBAL;
            if (retry == 0) {
                escrow.commitLocal(worker, policy.escrowIndex, now);
            }
            if (retry != LocalPermitEscrow.NEED_GLOBAL) {
                escrow.record(worker, false, retry, retry > 0);
            }
        } finally {
            escrow.unlockWorker(worker);
        }
        if (retry == LocalPermitEscrow.NEED_GLOBAL) {
            escrow.enterReclaim(worker);
            try {
                now = escrow.now();
                var grant = allocation.snapshot(now);
                ensureEscrowGrant(policy, grant, now);
                retry = escrow.prepareGlobal(policy.escrowIndex, now, false);
                if (retry == 0) {
                    escrow.commitGlobal(worker, policy.escrowIndex, now);
                }
                escrow.record(worker, true, retry, false);
            } finally {
                escrow.leaveReclaim();
            }
        }
        record(retry, estimator.recordLocalPermits(1L, now));
        return retry;
    }

    /** Under global escrow exclusion. Exact conservative fixed-point regional allocation. */
    private void ensureEscrowGrant(PolicyLedger policy, QuotaAllocation.Snapshot grant, long now) {
        if (escrow.current(policy.escrowIndex, grant.generation())) {
            return;
        }
        var fixed = FixedPointQuota.escrowGrant(policy.policy, grant.share(), grant.generation());
        escrow.configure(policy.escrowIndex, fixed.rate(), fixed.cap(), fixed.generation(), now);
    }

    private static long escrowBurst(LimitPolicy policy, double share) {
        return FixedPointQuota.escrowGrant(policy, share, -1L).cap() / FixedPointQuota.ONE;
    }

    /** Opt-in diagnostics, not a request-path operation. */
    public LocalPermitEscrow.Stats escrowStats() {
        if (escrow == null) {
            throw new IllegalStateException("local escrow is not enabled");
        }
        return escrow.stats();
    }

    long escrowWorkerVisits() {
        return escrow.workerVisits();
    }

    int escrowExclusiveCount() {
        return escrow.exclusiveCount();
    }

    LocalPermitEscrow.Balance[] escrowBalances() {
        return escrow.balances();
    }

    public boolean localEscrowEnabled() {
        return escrow != null;
    }

    private static RateLimitOutcome outcome(long retry) {
        return retry == 0L ? RateLimitOutcome.allow() : RateLimitOutcome.blocked(retry);
    }

    /**
     * Bind a configured policy once for trusted code that already resolved its budget
     * and canonical key. The handle is tied to this limiter and its immutable policy.
     */
    public Budget bind(LimitPolicy policy) {
        return new Budget(ledgerFor(policy));
    }

    /**
     * Bind a new static, full-start, burst-one exact policy. Zero gridNanos
     * keeps arbitrary nanosecond timestamps using an additional int per slot.
     * A positive grid admits writes only at grid instants in the monotonic
     * clock domain. Off-grid callers receive a positive retry. The grid must
     * divide the refill interval into at most 16000 ticks. No live eviction.
     * Capacity is divided across stripes and rounded down to a prime per
     * stripe. Placement failure refuses the entire transaction.
     */
    public Budget bindQuotient(LimitPolicy policy, int slots, int gridNanos) {
        if (!staged || leasedQuota || emptyOnStart || !conservationLedger || gridNanos < 0) {
            throw new IllegalArgumentException("quotient storage requires static full-start staging");
        }
        synchronized (policies) {
            if (ledgers.containsKey(policy.id()) || closedChildren.containsKey(policy.id())
                    || virtualParents.contains(policy.id())) {
                throw new IllegalArgumentException("quotient policy must be bound before use");
            }
            var grant = FixedPointQuota.grant(policy, allocation.ceiling(), -1L);
            if (grant.cap() != FixedPointQuota.ONE || grant.rate() <= 0) {
                throw new IllegalArgumentException("quotient storage needs one allocated burst permit");
            }
            long period = (FixedPointQuota.MAX - 1) / grant.rate() + 1;
            int stripes = Integer.highestOneBit(Math.min(64, Math.min(width, Math.max(1, capacity / 16))));
            int size = QuotientLedger.capacity(slots, stripes);
            PermitLedger[] prepared = new PermitLedger[stripes];
            for (int i = 0; i < stripes; i++) {
                prepared[i] = new QuotientLedger(observationWindow, stripes, size, period, gridNanos);
            }
            registerPolicy(policy);
            var ledger = new PolicyLedger(this, policy, ledgers.size(), null, false, prepared);
            ledgers.put(policy.id(), ledger);
            return new Budget(ledger);
        }
    }

    /**
     * Construction-time optimization for one known canonical aggregate key per policy.
     * If the policy already has an active ledger (or another pinned key), reuse it unchanged.
     * Both bound and generic paths always resolve to the same authoritative state.
     */
    public Budget bindPinned(LimitPolicy policy, long canonicalKeyHash) {
        return new Budget(ledgerFor(policy, canonicalKeyHash));
    }

    public final class Budget {
        private final PolicyLedger ledger;

        private Budget(PolicyLedger ledger) {
            this.ledger = ledger;
        }

        public long checkNanos(long keyHash, long nowNanos) {
            return RatebraidLimiter.this.checkNanos(keyHash, ledger, nowNanos);
        }

        public boolean canReclaim(LimitPolicy expected, long keyHash) {
            return supportsBudgetElimination() && ledger.policy == expected && isPinned(keyHash)
                    && ledger.fixedStatic.cap() >= FixedPointQuota.ONE && ledger.fixedStatic.rate() > 0
                    && ledger.fixedStatic.rate() % FixedPointQuota.ONE == 0;
        }

        public boolean isPinned(long keyHash) {
            return ledger.stripe(keyHash) == -1;
        }

        public boolean isEscrowed(long keyHash) {
            return ledger.isEscrowKey(keyHash);
        }
    }

    /** The committed alternative, if any, in a successful batch. */
    public enum AdmissionChoice { NONE, PREFERRED, OVERFLOW }

    /** Caller-owned reusable transaction; not safe for concurrent use. */
    public AdmissionBatch newBatch() {
        return new AdmissionBatch(-1);
    }

    /** Optional explicit worker affinity for an exclusively owned reusable batch. */
    public AdmissionBatch newBatch(int worker) {
        if (escrow == null || worker < 0 || worker >= escrow.workerCount()) {
            throw new IllegalArgumentException("invalid local escrow worker");
        }
        return new AdmissionBatch(worker);
    }

    public final class AdmissionBatch {
        private final Workspace workspace;
        private AdmissionChoice lastChoice = AdmissionChoice.NONE;

        private AdmissionBatch(int worker) {
            workspace = new Workspace(worker);
        }

        /**
         * Optional wait for a scheduled worker, outside admission and all locks.
         * Use System.nanoTime deadlines. Returns false on interruption and leaves
         * the interrupt flag and batch intact. Ordinary arrivals need no wait.
         */
        public boolean awaitArrival(long dueNanos) {
            long left;
            while ((left = dueNanos - System.nanoTime()) > 0) {
                if (Thread.currentThread().isInterrupted()) {
                    return false;
                }
                if (constrained || left > 50_000L) {
                    LockSupport.parkNanos(left);
                } else {
                    Thread.onSpinWait();
                }
            }
            return !Thread.currentThread().isInterrupted();
        }

        public void add(Budget budget, long keyHash) {
            if (workspace.inUse) {
                throw new IllegalStateException("batch is executing");
            }
            if (budget.ledger.owner != RatebraidLimiter.this) {
                throw new IllegalArgumentException("budget belongs to a different limiter");
            }
            workspace.add(budget.ledger, keyHash, 0);
        }

        /**
         * Add one preferred/overflow alternative to the mandatory targets in this transaction.
         * Exactly one alternative is debited on success, preferring the primary. Neither is
         * charged on a failed transaction. A target cannot be both mandatory and alternative.
         */
        public void addAlternative(Budget preferred, long preferredKey, Budget overflow, long overflowKey) {
            if (workspace.inUse || workspace.alternative) {
                throw new IllegalStateException("one alternative per inactive batch");
            }
            if (preferred.ledger.owner != RatebraidLimiter.this || overflow.ledger.owner != RatebraidLimiter.this) {
                throw new IllegalArgumentException("budget belongs to a different limiter");
            }
            if (preferred.ledger == overflow.ledger && preferredKey == overflowKey) {
                throw new IllegalArgumentException("alternative budgets must be distinct");
            }
            // Validate both before mutating the reusable transaction.
            preferred.ledger.validateKey(preferredKey);
            overflow.ledger.validateKey(overflowKey);
            workspace.addValidated(preferred.ledger, preferredKey, 1);
            workspace.addValidated(overflow.ledger, overflowKey, 2);
            workspace.alternative = true;
        }

        /** Finish a compiler-certified partition and its mandatory targets. */
        public long checkReclaiming(CompiledPolicySet.RefillPair pair, long nowNanos) {
            if (workspace.inUse || workspace.alternative || workspace.hasEscrow
                    || pair.selected.ledger.owner != RatebraidLimiter.this
                    || pair.sibling.ledger.owner != RatebraidLimiter.this) {
                throw new IllegalArgumentException("invalid reclaiming pair");
            }
            workspace.inUse = true;
            lastChoice = AdmissionChoice.NONE;
            try {
                workspace.add(pair.selected.ledger, pair.key, 0);
                return reclaimBatch(workspace.targets, workspace.count, pair.selected.ledger,
                        pair.sibling.ledger, nowNanos);
            } finally {
                workspace.clear();
                workspace.inUse = false;
            }
        }

        /** Consumes and clears all targets, even on rejection or exception. */
        public long checkNanos(long nowNanos) {
            if (workspace.inUse) {
                throw new IllegalStateException("batch is executing");
            }
            workspace.inUse = true;
            lastChoice = AdmissionChoice.NONE;
            try {
                long retry = checkWorkspace(workspace, nowNanos);
                lastChoice = workspace.choice;
                return retry;
            } finally {
                workspace.clear();
                workspace.inUse = false;
            }
        }

        /** Read after a check, before clearing or executing the next batch. */
        public AdmissionChoice lastChoice() {
            return lastChoice;
        }

        public void clear() {
            if (workspace.inUse) {
                throw new IllegalStateException("batch is executing");
            }
            workspace.clear();
            lastChoice = AdmissionChoice.NONE;
        }
    }

    // Only transient targets are retained by this bounded scratch; no limiter/secret
    // references are kept after a request. Rare large batches use ephemeral storage.
    private static final ThreadLocal<Workspace> WORKSPACES = ThreadLocal.withInitial(Workspace::new);

    public RateLimitOutcome checkBindings(List<CompiledPolicySet.PolicyBinding> bindings, long nowNanos) {
        if (bindings.isEmpty()) {
            return RateLimitOutcome.allow();
        }
        if (bindings.size() == 1 && bindings.get(0).keys().size() == 1) {
            var binding = bindings.get(0);
            return check(binding.keys().get(0), binding.policy(), nowNanos);
        }
        Workspace workspace = WORKSPACES.get();
        if (workspace.inUse) {
            workspace = new Workspace();
        }
        workspace.inUse = true;
        try {
            for (var binding : bindings) {
                PolicyLedger ledger = ledgerFor(binding.policy());
                for (long key : binding.keys()) {
                    workspace.add(ledger, key, 0);
                }
            }
            return outcome(checkWorkspace(workspace, nowNanos));
        } finally {
            workspace.clear();
            workspace.inUse = false;
        }
    }

    private static void sortTargets(Target[] targets, int count) {
        // Sort only active entries: insertion sort for common small compositions,
        // library sort for unusually broad requests. Repeated targets debit once.
        if (count <= 16) {
            for (int i = 1; i < count; i++) {
                Target target = targets[i];
                int j = i;
                while (j > 0 && TARGET_ORDER.compare(target, targets[j - 1]) < 0) {
                    targets[j] = targets[j - 1];
                    j--;
                }
                targets[j] = target;
            }
        } else {
            Arrays.sort(targets, 0, count, TARGET_ORDER);
        }
    }

    // Merge a refill-only pinned lock into the same immutable order as
    // compareTargets. It never needs a probe or an extra workspace slot.
    private long reclaimBatch(Target[] targets, int count, PolicyLedger lane, PolicyLedger peer, long now) {
        sortTargets(targets, count);
        int insert = count;
        for (int i = 0; i < count; i++) {
            Target t = targets[i];
            if (t.policyLedger == peer) {
                throw new IllegalArgumentException("refill-only class cannot be charged");
            }
            if (insert == count && (t.stripe < 0 ? peer.order < t.policyLedger.order : !staged)) {
                insert = i;
            }
            if (i == 0 || !t.sameKey(targets[i - 1])) {
                t.probe.resetCells();
                t.ledger.precompute(t.key, t.probe);
            }
        }
        for (int i = 0; i <= count; i++) {
            if (i == insert) {
                acquireStage(peer.pinned);
            }
            if (i < count && (i == 0 || targets[i].ledger != targets[i - 1].ledger)) {
                acquireStage(targets[i].ledger);
            }
        }
        long retry = 0;
        try {
            now = peer.pinned.effectiveNow(now);
            for (int i = 0; i < count; i++) {
                now = targets[i].ledger.effectiveNow(now);
            }
            var grant = allocation.snapshot(now);
            // Snapshot both surpluses before advancing either clock. A denial
            // can publish elapsed refill but cannot consume a permit.
            long fromLane = lane.pinned.clipped(now, peer.pinned);
            long fromPeer = peer.pinned.clipped(now, lane.pinned);
            advanceLedger(lane.pinned, lane, grant, now, lane.staticRate);
            advanceLedger(peer.pinned, peer, grant, now, peer.staticRate);
            lane.pinned.absorb(fromPeer);
            peer.pinned.absorb(fromLane);
            for (int i = 0; i < count; i++) {
                Target t = targets[i];
                if (i > 0 && t.sameKey(targets[i - 1])) {
                    continue;
                }
                PolicyLedger policy = t.policyLedger;
                if (t.ledger != lane.pinned && (i == 0 || t.ledger != targets[i - 1].ledger)) {
                    advanceLedger(t.ledger, policy, grant, now, policy.staticRate);
                }
                long wait = prepareTarget(targets, i, policy.staticRate, policy.staticBurst);
                retry = Math.max(retry, t.ledger == lane.pinned ? lane.pinned.jointRetry(wait, peer.pinned) : wait);
            }
            if (retry == 0) {
                for (int i = 0; i < count; i++) {
                    Target t = targets[i];
                    if (i == 0 || !t.sameKey(targets[i - 1])) {
                        t.ledger.commit(t.key, t.probe);
                    }
                }
            }
        } finally {
            releaseTargets(targets, count);
            peer.pinned.lock.unlock();
        }
        record(retry, estimator.recordLocalPermits(1L, now));
        return retry;
    }

    private long checkWorkspace(Workspace workspace, long nowNanos) {
        int count = workspace.count;
        if (count == 0) {
            return 0L;
        }
        Target[] targets = workspace.targets;
        if (count == 1) {
            Target target = targets[0];
            if (target.escrowIndex >= 0) {
                return checkEscrowSingle(target.policyLedger, workerFor(workspace));
            }
            return checkNanos(target.key, target.policyLedger, nowNanos);
        }
        sortTargets(targets, count);
        // Validate role conflicts before taking any locks. Duplicates in the mandatory
        // list remain idempotent; a shared logical key cannot be an alternative too.
        if (workspace.alternative) {
            for (int i = 1; i < count; i++) {
                if (targets[i].sameKey(targets[i - 1]) && targets[i].role != targets[i - 1].role) {
                    throw new IllegalArgumentException("target is both mandatory and alternative");
                }
            }
        }
        // Immutable sketch addressing does not require a ledger lock. Move hashing
        // out of the shared aggregate's critical section and reuse the addresses at commit.
        for (int i = 0; i < count; i++) {
            Target target = targets[i];
            if (target.ledger != null && (i == 0 || !target.sameKey(targets[i - 1]))) {
                target.probe.resetCells();
                target.ledger.precompute(target.key, target.probe);
            }
        }
        if (workspace.hasEscrow) {
            return checkEscrowWorkspace(workspace);
        }
        if (staged && !workspace.alternative && targets[count - 1].stripe < 0
                && targets[count - 2].stripe >= 0) {
            return stagedBatch(targets, count - 1, nowNanos);
        }
        acquireTargets(targets, count);
        PermitLedger previous;
        long effectiveNow = escrow == null ? nowNanos : escrow.now();
        long retry = 0L;
        long preferredRetry = 0L;
        long overflowRetry = 0L;
        try {
            for (int i = 0; i < count; i++) {
                effectiveNow = targets[i].ledger.effectiveNow(effectiveNow);
            }
            var grant = allocation.snapshot(effectiveNow);
            previous = null;
            double rate = 0d;
            double burst = 0d;
            for (int i = 0; i < count; i++) {
                Target target = targets[i];
                if (i > 0 && target.sameKey(targets[i - 1])) {
                    continue;
                }
                if (target.ledger != previous) {
                    LimitPolicy policy = target.policyLedger.policy;
                    rate = grant.generation() == -1L ? target.policyLedger.staticRate
                            : limitScaler.scale(policy.limitPerSecond(), grant.share());
                    burst = grant.generation() == -1L ? target.policyLedger.staticBurst
                            : allocatedBurst(policy, grant.share());
                    advanceLedger(target.ledger, target.policyLedger, grant, effectiveNow, rate);
                    previous = target.ledger;
                }
                long targetRetry = prepareTarget(targets, i, rate, burst);
                if (target.role == 0) {
                    retry = Math.max(retry, targetRetry);
                } else if (target.role == 1) {
                    preferredRetry = targetRetry;
                } else {
                    overflowRetry = targetRetry;
                }
            }
            if (workspace.alternative) {
                retry = Math.max(retry, Math.min(preferredRetry, overflowRetry));
            }
            int selected = preferredRetry == 0L ? 1 : 2;
            if (retry == 0L) {
                for (int i = 0; i < count; i++) {
                    Target target = targets[i];
                    if ((target.role == 0 || target.role == selected)
                            && (i == 0 || !target.sameKey(targets[i - 1]))) {
                        target.ledger.commit(target.key, target.probe);
                    }
                }
                if (workspace.alternative) {
                    workspace.choice = selected == 1 ? AdmissionChoice.PREFERRED : AdmissionChoice.OVERFLOW;
                }
            }
        } finally {
            releaseTargets(targets, count);
        }
        record(retry, estimator.recordLocalPermits(1L, effectiveNow));
        return retry;
    }

    // All keyed locks precede every pinned lock in this limiter, including on
    // the generic path. No request can enter a keyed owner before publication.
    private long stagedBatch(Target[] targets, int n, long now) {
        Target root = targets[n];
        acquireTargets(targets, n);
        long retry;
        try {
            for (int i = 0; i < n; i++) {
                now = targets[i].ledger.effectiveNow(now);
            }
            var grant = allocation.snapshot(now);
            retry = prepareKeys(targets, n, now, grant);
            acquireStage(root.ledger);
            try {
                long joined = root.ledger.effectiveNow(now);
                if (joined != now) {
                    // The root may have advanced after the keyed probes. Rebuild
                    // every candidate at the common timestamp, including residues.
                    now = joined;
                    retry = prepareKeys(targets, n, now, grant);
                }
                PolicyLedger policy = root.policyLedger;
                advanceLedger(root.ledger, policy, grant, now, policy.staticRate);
                retry = Math.max(retry, root.ledger.prepare(root.key, policy.staticRate,
                        policy.staticBurst, root.probe));
                if (retry == 0) {
                    // Linearization point. Every pending key is still exclusive.
                    root.ledger.commit(root.key, root.probe);
                }
            } finally {
                root.ledger.lock.unlock();
            }
            if (retry == 0) {
                for (int i = 0; i < n; i++) {
                    Target t = targets[i];
                    if (i == 0 || !t.sameKey(targets[i - 1])) {
                        t.ledger.commit(t.key, t.probe);
                    }
                }
            }
        } finally {
            releaseTargets(targets, n);
        }
        record(retry, estimator.recordLocalPermits(1L, now));
        return retry;
    }

    // A second write to one physical location must be caught before
    // publishing the root. Targets are sorted by policy, stripe and key.
    private static long prepareTarget(Target[] targets, int i, double rate, double burst) {
        Target t = targets[i];
        if (i > 0 && targets[i - 1].ledger == t.ledger && t.ledger instanceof QuotientLedger q) {
            return q.prepareDistinct(t.key, t.probe, targets, i);
        }
        return t.ledger.prepare(t.key, rate, burst, t.probe);
    }

    // A displaced key may skip a virgin cell only if its earlier writer
    // is mandatory. A non-selected alternative would leave a search hole.
    static int reservation(Target[] targets, int i, int slot) {
        for (int j = i - 1; j >= 0 && targets[j].ledger == targets[i].ledger; j--) {
            Target prev = targets[j];
            if (j > 0 && prev.sameKey(targets[j - 1])) {
                continue;
            }
            if (prev.probe.slot == slot) {
                return prev.role == 0 ? 1 : 2;
            }
        }
        return 0;
    }

    private long prepareKeys(Target[] targets, int n, long now, QuotaAllocation.Snapshot grant) {
        long retry = 0L;
        for (int i = 0; i < n; i++) {
            Target t = targets[i];
            if (i > 0 && t.sameKey(targets[i - 1])) {
                continue;
            }
            PolicyLedger policy = t.policyLedger;
            if (i == 0 || t.ledger != targets[i - 1].ledger) {
                advanceLedger(t.ledger, policy, grant, now, policy.staticRate);
            }
            retry = Math.max(retry, prepareTarget(targets, i, policy.staticRate, policy.staticBurst));
        }
        return retry;
    }

    private void acquireStage(PermitLedger ledger) {
        if (constrained) {
            ledger.lock.lock();
        } else {
            ledger.acquireComposite();
        }
    }

    private int workerFor(Workspace workspace) {
        return workspace.worker < 0 ? escrow.currentWorker() : workspace.worker;
    }

    private long checkEscrowWorkspace(Workspace workspace) {
        int worker = workerFor(workspace);
        Target[] targets = workspace.targets;
        int count = workspace.count;
        // Incremental mixed transactions rank conventional locks first. Other
        // pools rank escrow first. Never upgrade a worker lock in place.
        if (workspace.hasConventional) {
            acquireMixed(targets, count, worker, false);
        } else {
            escrow.lockWorker(worker);
        }
        long retry;
        try {
            retry = attemptEscrowWorkspace(workspace, worker, false);
            if (retry != LocalPermitEscrow.NEED_GLOBAL) {
                escrow.record(worker, false, retry, workspace.cachedDenial);
            }
        } finally {
            if (workspace.hasConventional) {
                releaseTargets(targets, count);
            }
            escrow.unlockWorker(worker);
        }
        if (retry == LocalPermitEscrow.NEED_GLOBAL) {
            if (workspace.hasConventional) {
                acquireMixed(targets, count, worker, true);
            } else {
                escrow.enterReclaim(worker);
            }
            try {
                retry = attemptEscrowWorkspace(workspace, worker, true);
                escrow.record(worker, true, retry, false);
            } finally {
                if (workspace.hasConventional) {
                    releaseTargets(targets, count);
                }
                escrow.leaveReclaim();
            }
        }
        record(retry, estimator.recordLocalPermits(1L, workspace.effectiveNow));
        return retry;
    }

    private void acquireMixed(Target[] targets, int count, int worker, boolean global) {
        // Incremental visits can occur after keyed preparation. All mixed
        // operations in this pool take keyed stripes first, so no worker
        // waits for a stripe while a writer waits for that worker.
        if (escrow.incremental()) {
            acquireTargets(targets, count);
            if (global) {
                escrow.enterReclaim(worker);
            } else {
                escrow.lockWorker(worker);
            }
            return;
        }
        // Avoid convoying a worker or the entire pool while a keyed stripe is
        // occupied. Bound retries; blocking in total rank order is the fallback.
        for (int attempt = 0; attempt < 2; attempt++) {
            if (global) {
                escrow.enterGlobal();
            } else {
                escrow.lockWorker(worker);
            }
            PermitLedger previous = null;
            int i = 0;
            for (; i < count; i++) {
                PermitLedger ledger = targets[i].ledger;
                if (ledger == null || ledger == previous) {
                    continue;
                }
                if (!ledger.lock.tryLock()) {
                    break;
                }
                previous = ledger;
            }
            if (i == count) {
                return;
            }
            releaseTargets(targets, i);
            if (global) {
                escrow.leaveGlobal();
            } else {
                escrow.unlockWorker(worker);
            }
            Thread.onSpinWait();
        }
        if (global) {
            escrow.enterGlobal();
        } else {
            escrow.lockWorker(worker);
        }
        acquireTargets(targets, count);
    }

    private long attemptEscrowWorkspace(Workspace workspace, int worker, boolean global) {
        Target[] targets = workspace.targets;
        int count = workspace.count;
        long now = escrow.now();
        if (workspace.hasConventional) {
            for (int i = 0; i < count; i++) {
                if (targets[i].ledger != null) {
                    now = targets[i].ledger.effectiveNow(now);
                }
            }
        }
        workspace.effectiveNow = now;
        workspace.cachedDenial = false;
        var grant = allocation.snapshot(now);
        long mandatory = 0;
        long preferred = 0;
        long overflow = 0;
        boolean unresolved = false;
        boolean preferredCached = false;
        boolean overflowCached = false;
        PermitLedger previous = null;
        double rate = 0;
        double burst = 0;
        for (int i = 0; i < count; i++) {
            Target target = targets[i];
            if (i > 0 && target.sameKey(targets[i - 1])) {
                continue;
            }
            long retry;
            if (target.escrowIndex >= 0) {
                if (global) {
                    ensureEscrowGrant(target.policyLedger, grant, now);
                    retry = escrow.prepareGlobal(target.escrowIndex, now, count > 1);
                } else if (escrow.current(target.escrowIndex, grant.generation())) {
                    retry = escrow.prepareLocal(worker, target.escrowIndex, now);
                } else {
                    retry = LocalPermitEscrow.NEED_GLOBAL;
                }
            } else {
                if (previous != target.ledger) {
                    LimitPolicy policy = target.policyLedger.policy;
                    rate = grant.generation() == -1L ? target.policyLedger.staticRate
                            : limitScaler.scale(policy.limitPerSecond(), grant.share());
                    burst = grant.generation() == -1L ? target.policyLedger.staticBurst
                            : allocatedBurst(policy, grant.share());
                    advanceLedger(target.ledger, target.policyLedger, grant, now, rate);
                    previous = target.ledger;
                }
                retry = target.ledger.prepare(target.key, rate, burst, target.probe);
            }
            if (target.role == 0) {
                if (retry == LocalPermitEscrow.NEED_GLOBAL) {
                    unresolved = true;
                } else {
                    mandatory = Math.max(mandatory, retry);
                    workspace.cachedDenial |= !global && target.escrowIndex >= 0 && retry > 0;
                }
            } else if (target.role == 1) {
                preferred = retry;
                preferredCached = !global && target.escrowIndex >= 0 && retry > 0;
            } else {
                overflow = retry;
                overflowCached = !global && target.escrowIndex >= 0 && retry > 0;
            }
        }
        // A positive mandatory result already proves rejection. Otherwise
        // resolve every mandatory miss and preserve global preferred precedence.
        if (mandatory > 0) {
            if (workspace.alternative && preferred >= 0 && overflow >= 0) {
                mandatory = Math.max(mandatory, Math.min(preferred, overflow));
            }
            return mandatory;
        }
        if (unresolved || (workspace.alternative && (preferred == LocalPermitEscrow.NEED_GLOBAL
                || (preferred > 0 && overflow == LocalPermitEscrow.NEED_GLOBAL)))) {
            return LocalPermitEscrow.NEED_GLOBAL;
        }
        if (workspace.alternative && preferred > 0 && overflow > 0) {
            workspace.cachedDenial = preferredCached || overflowCached;
            return Math.min(preferred, overflow);
        }
        int selected = preferred == 0 ? 1 : 2;
        for (int i = 0; i < count; i++) {
            Target target = targets[i];
            if ((target.role == 0 || target.role == selected)
                    && (i == 0 || !target.sameKey(targets[i - 1]))) {
                if (target.escrowIndex >= 0) {
                    if (global) {
                        escrow.commitGlobal(worker, target.escrowIndex, now);
                    } else {
                        escrow.commitLocal(worker, target.escrowIndex, now);
                    }
                } else {
                    target.ledger.commit(target.key, target.probe);
                }
            }
        }
        if (workspace.alternative) {
            workspace.choice = selected == 1 ? AdmissionChoice.PREFERRED : AdmissionChoice.OVERFLOW;
        }
        return 0;
    }

    private static void acquireTargets(Target[] targets, int count) {
        RatebraidLimiter owner = targets[0].policyLedger.owner;
        if (owner.staged) {
            for (int i = 0; i < count; i++) {
                if (i == 0 || targets[i].ledger != targets[i - 1].ledger) {
                    owner.acquireStage(targets[i].ledger);
                }
            }
            return;
        }
        // The first lock may wait without holding anything. If a later stripe is
        // busy, release the acquired prefix instead of convoying a shared root.
        // Two retries at most; ordered blocking guarantees progress without a
        // contention-based denial or an unbounded spin.
        for (int attempt = 0; attempt < 2; attempt++) {
            PermitLedger previous = null;
            int i = 0;
            for (; i < count; i++) {
                PermitLedger ledger = targets[i].ledger;
                if (ledger == null || ledger == previous) {
                    continue;
                }
                if (previous == null) {
                    ledger.acquireComposite();
                } else if (!ledger.lock.tryLock()) {
                    break;
                }
                previous = ledger;
            }
            if (i == count) {
                return;
            }
            releaseTargets(targets, i);
            Thread.onSpinWait();
        }
        PermitLedger previous = null;
        for (int i = 0; i < count; i++) {
            PermitLedger ledger = targets[i].ledger;
            if (ledger != null && ledger != previous) {
                ledger.acquireComposite();
                previous = ledger;
            }
        }
    }

    private static void releaseTargets(Target[] targets, int count) {
        PermitLedger previous = null;
        for (int i = count - 1; i >= 0; i--) {
            PermitLedger ledger = targets[i].ledger;
            if (ledger != null && ledger != previous) {
                ledger.lock.unlock();
                previous = ledger;
            }
        }
    }

    // One immutable rank order per limiter. Staged transactions take their
    // pinned root last. The generic path must follow the same order.
    private static final Comparator<Target> TARGET_ORDER = RatebraidLimiter::compareTargets;

    private static int compareTargets(Target left, Target right) {
        int result = Boolean.compare(left.stripe >= 0, right.stripe >= 0);
        if (result != 0 && left.policyLedger.owner.staged) {
            return -result;
        }
        if (result == 0) {
            result = Integer.compare(left.policyLedger.order, right.policyLedger.order);
        }
        if (result == 0) {
            result = Integer.compare(left.stripe, right.stripe);
        }
        return result == 0 ? Long.compare(left.key, right.key) : result;
    }

    private static final class Workspace {
        private Target[] targets = createTargets(8);
        private final int worker;
        private int count;
        private boolean hasEscrow;
        private boolean hasConventional;
        private long effectiveNow;
        private boolean cachedDenial;
        private boolean inUse;
        private boolean alternative;
        private AdmissionChoice choice = AdmissionChoice.NONE;

        Workspace() {
            this(-1);
        }

        Workspace(int worker) {
            this.worker = worker;
        }

        private static Target[] createTargets(int capacity) {
            Target[] result = new Target[capacity];
            for (int i = 0; i < capacity; i++) {
                result[i] = new Target();
            }
            return result;
        }

        void add(PolicyLedger policyLedger, long key, int role) {
            policyLedger.validateKey(key);
            addValidated(policyLedger, key, role);
        }

        private void addValidated(PolicyLedger policyLedger, long key, int role) {
            if (count == targets.length) {
                int length = targets.length;
                targets = Arrays.copyOf(targets, length * 2);
                for (int i = length; i < targets.length; i++) {
                    targets[i] = new Target();
                }
            }
            Target target = targets[count++];
            target.policyLedger = policyLedger;
            target.stripe = policyLedger.stripe(key);
            target.key = key;
            target.escrowIndex = target.stripe == -1 ? policyLedger.escrowIndex : -1;
            hasEscrow |= target.escrowIndex >= 0;
            hasConventional |= target.escrowIndex < 0;
            target.ledger = target.escrowIndex >= 0 ? null : policyLedger.forStripe(target.stripe);
            target.role = role;
        }

        void clear() {
            for (int i = 0; i < count; i++) {
                targets[i].policyLedger = null;
                targets[i].ledger = null;
            }
            count = 0;
            hasEscrow = false;
            hasConventional = false;
            effectiveNow = 0;
            cachedDenial = false;
            alternative = false;
            choice = AdmissionChoice.NONE;
            if (targets.length > 64) {
                targets = createTargets(8);
            }
        }
    }

    static final class Target {
        private PolicyLedger policyLedger;
        private int stripe;
        private int escrowIndex;
        private int role;
        private long key;
        private PermitLedger ledger;
        private final PermitLedger.Probe probe = new PermitLedger.Probe();

        boolean sameKey(Target other) {
            return policyLedger == other.policyLedger && key == other.key;
        }
    }

    private PolicyLedger ledgerFor(LimitPolicy policy) {
        return ledgerFor(policy, null);
    }

    private PolicyLedger ledgerFor(LimitPolicy policy, Long pinnedKey) {
        PolicyLedger existing = ledgers.get(policy.id());
        if (existing != null) {
            if (existing.policy != policy && !sameBudget(existing.policy, policy)) {
                throw new IllegalArgumentException("cannot change active budget without a new limiter");
            }
            if (pinnedKey != null) {
                existing.validateKey(pinnedKey);
            }
            return existing;
        }
        synchronized (policies) {
            registerPolicy(policy);
            Long exclusiveKey = closedChildren.get(policy.id());
            if (exclusiveKey != null && pinnedKey != null && !exclusiveKey.equals(pinnedKey)) {
                throw new IllegalArgumentException("closed child key must be canonical: " + policy.id());
            }
            return ledgers.computeIfAbsent(policy.id(),
                    id -> new PolicyLedger(this, policy, ledgers.size(),
                            exclusiveKey != null ? exclusiveKey : pinnedKey, exclusiveKey != null));
        }
    }

    private static final class PolicyLedger {

        private volatile PermitLedger[] shards;
        private final int stripeCount;
        private final RatebraidLimiter owner;
        private final LimitPolicy policy;
        private final int order;
        private final long pinnedKey;
        private final boolean hasPinned;
        private final boolean closedChild;
        private final int escrowIndex;
        private final PermitLedger pinned;
        private final double staticRate;
        private final double staticBurst;
        private final FixedPointQuota.Grant fixedStatic;
        private volatile FixedPointQuota.Grant fixedRecent;

        PolicyLedger(RatebraidLimiter owner, LimitPolicy policy, int order, Long pinnedKey, boolean closedChild) {
            this(owner, policy, order, pinnedKey, closedChild, null);
        }

        PolicyLedger(RatebraidLimiter owner, LimitPolicy policy, int order, Long pinnedKey,
                     boolean closedChild, PermitLedger[] prepared) {
            this.owner = owner;
            this.policy = policy;
            this.order = order;
            this.pinnedKey = pinnedKey == null ? 0L : pinnedKey;
            hasPinned = pinnedKey != null;
            this.closedChild = closedChild;
            // Small burst pools lose meaningful goodput when their capacity is
            // split; keep the existing exact shared scalar for them. Selection is
            // immutable for the budget's lifetime (including lease changes).
            escrowIndex = hasPinned && owner.escrow != null
                    && escrowBurst(policy, owner.allocation.ceiling()) >= owner.minimumEscrowBurst ? order : -1;
            pinned = hasPinned && escrowIndex < 0
                    ? new PermitLedger(owner.observationWindow, owner.pinnedWaitSpins,
                            owner.conservationLedger, closedChild) : null;
            staticRate = owner.limitScaler.scale(policy.limitPerSecond(), owner.allocation.ceiling());
            staticBurst = allocatedBurst(policy, owner.allocation.ceiling());
            fixedStatic = owner.conservationLedger
                    ? FixedPointQuota.grant(policy, owner.allocation.ceiling(), -1L) : null;
            stripeCount = Integer.highestOneBit(Math.min(64, Math.min(owner.width, Math.max(1, owner.capacity / 16))));
            // A pure aggregate never allocates sketch arrays. If a caller later
            // uses another key in this policy, create the ordinary stripes once.
            if (!hasPinned) {
                shards = prepared != null ? prepared : createShards();
            } else if (escrowIndex >= 0) {
                owner.escrow.enterGlobal();
                try {
                    long now = owner.escrow.now();
                    owner.ensureEscrowGrant(this, owner.allocation.snapshot(now), now);
                } finally {
                    owner.escrow.leaveGlobal();
                }
            }
        }

        FixedPointQuota.Grant fixedGrant(QuotaAllocation.Snapshot snapshot) {
            if (snapshot.generation() == -1L) {
                return fixedStatic;
            }
            FixedPointQuota.Grant current = fixedRecent;
            if (current == null || current.generation() != snapshot.generation()) {
                current = FixedPointQuota.grant(policy, snapshot.share(), snapshot.generation());
                fixedRecent = current;
            }
            return current;
        }

        void validateKey(long key) {
            if (closedChild && key != pinnedKey) {
                throw new IllegalArgumentException("closed child key must be canonical: " + policy.id());
            }
        }

        boolean isEscrowKey(long key) {
            return escrowIndex >= 0 && key == pinnedKey;
        }

        private PermitLedger[] createShards() {
            PermitLedger[] result = new PermitLedger[stripeCount];
            for (int i = 0; i < stripeCount; i++) {
                int shardCapacity = owner.capacity / stripeCount + (i < owner.capacity % stripeCount ? 1 : 0);
                int shardWidth = owner.width / stripeCount + (i < owner.width % stripeCount ? 1 : 0);
                result[i] = new PermitLedger(shardCapacity, owner.depth, shardWidth,
                        owner.observationWindow, owner.conservationLedger,
                        fixedStatic != null && (owner.leasedQuota || fixedStatic.rate() % FixedPointQuota.ONE != 0),
                        owner.lifecycleAwareLedger, owner.sharedExact,
                        owner.sharedExact == null ? shardCapacity : owner.reservedExactSlots / stripeCount,
                        owner.rotatingOverflow && fixedStatic.cap() == FixedPointQuota.ONE, owner.fineArena,
                        owner.fineArena instanceof IndexedOverflow.Arena indexed && indexed.direct
                                && fixedStatic.cap() == FixedPointQuota.ONE
                                && fixedStatic.rate() % IndexedOverflow.QUANTUM == 0);
                if (owner.sharedExact != null) {
                    owner.poolOwners.set(order * stripeCount + i, new PoolOwner(result[i], fixedStatic));
                }
            }
            return result;
        }

        int stripe(long key) {
            if (hasPinned && pinnedKey == key) {
                return -1;
            }
            long h = (key ^ (key >>> 33)) * 0xff51afd7ed558ccdL;
            h = (h ^ (h >>> 33)) * 0xc4ceb9fe1a85ec53L;
            return (int) (h ^ (h >>> 33)) & (stripeCount - 1);
        }

        PermitLedger forStripe(int stripe) {
            if (stripe == -1) {
                return pinned;
            }
            PermitLedger[] current = shards;
            if (current == null) {
                synchronized (this) {
                    current = shards;
                    if (current == null) {
                        current = createShards();
                        shards = current;
                    }
                }
            }
            return current[stripe];
        }

        PermitLedger forKey(long key) {
            return forStripe(stripe(key));
        }

        PermitLedger existingForKey(long key) {
            int stripe = stripe(key);
            PermitLedger[] current = shards;
            return stripe == -1 ? pinned : current == null ? null : current[stripe];
        }
    }

    public void registerPolicy(LimitPolicy policy) {
        Objects.requireNonNull(policy);
        synchronized (policies) {
            if (virtualParents.contains(policy.id())) {
                throw new IllegalArgumentException("virtual aggregate cannot be independently spent: " + policy.id());
            }
            if (!policies.containsKey(policy.id()) && policies.size() + virtualParents.size() >= maxPolicies) {
                throw new IllegalArgumentException("maximum number of policies exceeded");
            }
            LimitPolicy existing = policies.putIfAbsent(policy.id(), policy);
            if (existing != null && !sameBudget(existing, policy)) {
                throw new IllegalArgumentException("conflicting policy budget: " + policy.id());
            }
        }
    }

    /** Only a common, static grant on exact ledgers supports the dominance proof. */
    public boolean supportsBudgetElimination() {
        return conservationLedger && !leasedQuota && escrow == null;
    }

    /** Install the entire physical plan and its fences as one registry operation. */
    public void installCompiledPolicies(CompiledPolicySet.Certificate certificate) {
        installPolicies(certificate.groups(), certificate.physical());
    }

    void reserveVirtualParents(Map<LimitPolicy, List<AdmissionLanes.Lane>> groups) {
        installPolicies(groups, List.of());
    }

    /**
     * Reserve fresh aggregate IDs and fence their mandatory children to one key each.
     * The compiler or partition factory must establish traffic coverage. This method
     * independently checks capacity and identity before changing the registry.
     */
    private void installPolicies(Map<LimitPolicy, List<AdmissionLanes.Lane>> groups, List<LimitPolicy> physical) {
        if (!groups.isEmpty() && !supportsBudgetElimination()) {
            throw new IllegalStateException("parent elimination requires static fixed-point allocation without escrow");
        }
        var parents = new HashSet<String>();
        var children = new HashMap<String, AdmissionLanes.Lane>();
        for (var group : groups.entrySet()) {
            var parent = group.getKey();
            var witnesses = List.copyOf(group.getValue());
            if (!parents.add(parent.id()) || witnesses.isEmpty()) {
                throw new IllegalArgumentException("expected unique parents with mandatory children");
            }
            AdmissionLanes.validateEnvelope(parent, witnesses);
            for (var child : witnesses) {
                var prior = children.putIfAbsent(child.policy().id(), child);
                if (prior != null && !prior.equals(child)) {
                    throw new IllegalArgumentException("conflicting child definition: " + child.policy().id());
                }
            }
        }
        synchronized (policies) {
            var ids = new HashSet<>(children.keySet());
            physical.forEach(policy -> ids.add(policy.id()));
            int count = ids.size() + parents.size();
            ids.addAll(parents);
            if (ids.size() != count
                    || ids.stream().anyMatch(id -> policies.containsKey(id) || virtualParents.contains(id))) {
                throw new IllegalArgumentException("aggregate and child IDs must be new and disjoint");
            }
            if (ids.size() > maxPolicies - policies.size() - virtualParents.size()) {
                throw new IllegalArgumentException("maximum number of policies exceeded");
            }
            virtualParents.addAll(parents);
            physical.forEach(policy -> policies.put(policy.id(), policy));
            children.forEach((id, child) -> {
                policies.put(id, child.policy());
                closedChildren.put(id, child.canonicalKeyHash());
            });
        }
    }

    private static boolean sameBudget(LimitPolicy left, LimitPolicy right) {
        return left.limitPerSecond() == right.limitPerSecond()
                && left.burstTokens() == right.burstTokens() && left.windowSeconds() == right.windowSeconds();
    }

    public Collection<LimitPolicy> policies() {
        return List.copyOf(policies.values());
    }

    public RatebraidMetrics metrics() {
        return metrics;
    }

    public RatebraidStats stats() {
        return stats;
    }

    private void advanceLedger(PermitLedger ledger, PolicyLedger policy, QuotaAllocation.Snapshot grant,
                               long now, double legacyRate) {
        if (!conservationLedger) {
            ledger.advance(now, legacyRate, grant.generation(),
                    initialDebt(ledger, policy.policy, grant, now, legacyRate));
            return;
        }
        FixedPointQuota.Grant fixed = policy.fixedGrant(grant);
        long debt = 0;
        if (!ledger.initialized()) {
            if (grant.generation() != -1L) {
                // Initial leased observation, like renewal, begins empty.
                debt = fixed.cap();
            } else if (emptyOnStart) {
                Long origin = emptyStartEpoch.get();
                if (origin == null) {
                    emptyStartEpoch.compareAndSet(null, now);
                    origin = emptyStartEpoch.get();
                }
                long elapsed = Math.max(0L, now - origin);
                debt = fixed.cap();
                if (elapsed > 0) {
                    // Advance from the common origin so lazy stripes retain fractional refill.
                    ledger.advanceFixed(origin, fixed, debt);
                }
            }
        }
        ledger.advanceFixed(now, fixed, debt);
    }

    private double initialDebt(PermitLedger ledger, LimitPolicy policy, QuotaAllocation.Snapshot grant,
                               long now, double rate) {
        if (!emptyOnStart || ledger.initialized()) {
            return 0d;
        }
        double debt = allocatedBurst(policy, allocation.ceiling());
        if (grant.generation() != -1L) {
            // For leases, a lazy stripe has no evidence of continuous ownership.
            return debt;
        }
        Long origin = emptyStartEpoch.get();
        if (origin == null) {
            emptyStartEpoch.compareAndSet(null, now);
            origin = emptyStartEpoch.get();
        }
        // A static allocation is continuously owned from the first observed request.
        // Lazy stripes get exactly the refill they would have had if initialized then.
        long elapsed = Math.max(0L, now - origin);
        return Math.max(0d, debt - elapsed / 1_000_000_000d * rate);
    }

    private static double allocatedBurst(LimitPolicy policy, double share) {
        // Preserve the configured global integer burst envelope across allocations.
        return Math.floor(Math.max(1d, Math.floor(policy.burstTokens())) * share);
    }

    /** A demand-independent grant from a trusted allocator, not a traffic estimate. */
    public void installQuotaLease(double share, long generation, Duration ttl, long nowNanos) {
        allocation.install(share, generation, ttl, nowNanos);
    }

    public double quotaShare(long nowNanos) {
        return allocation.share(nowNanos);
    }

    public void ingestClusterQps(double clusterQps, long nowNanos) {
        publishAdaptiveState(estimator.ingestClusterEstimate(clusterQps, nowNanos));
    }

    public EwmaTrafficEstimator.AdaptiveState adaptiveState(long nowNanos) {
        return estimator.observe(nowNanos);
    }

    private void record(long retry, EwmaTrafficEstimator.AdaptiveState state) {
        // The observer must not change an already committed admission decision.
        if (retry == 0L) {
            stats.onAllowed();
        } else {
            stats.onBlocked();
        }
        try {
            if (retry == 0L) {
                metrics.recordAllowed();
            } else {
                metrics.recordBlocked();
            }
        } catch (RuntimeException ignored) {
            // User-defined telemetry is best effort.
        }
        publishAdaptiveState(state);
    }

    private void publishAdaptiveState(EwmaTrafficEstimator.AdaptiveState state) {
        if (!stats.updateAdaptiveIfNewer(state)) {
            return;
        }
        try {
            metrics.recordAdaptiveState(state);
        } catch (RuntimeException ignored) {
            // User-defined telemetry is best effort.
        }
    }

    public boolean isHot(long keyHash) {
        for (PolicyLedger policyLedger : ledgers.values()) {
            if (policyLedger.isEscrowKey(keyHash) && escrow.isHot(policyLedger.escrowIndex)) {
                return true;
            }
            PermitLedger ledger = policyLedger.existingForKey(keyHash);
            if (ledger == null) {
                continue;
            }
            ledger.lock.lock();
            try {
                if (ledger.isHot(keyHash)) {
                    return true;
                }
            } finally {
                ledger.lock.unlock();
            }
        }
        return false;
    }

    public long sketchEstimate(long keyHash) {
        long estimate = 0;
        for (PolicyLedger policyLedger : ledgers.values()) {
            if (policyLedger.isEscrowKey(keyHash)) {
                estimate = Math.max(estimate, escrow.observations(policyLedger.escrowIndex));
            }
            PermitLedger ledger = policyLedger.existingForKey(keyHash);
            if (ledger == null) {
                continue;
            }
            ledger.lock.lock();
            try {
                estimate = Math.max(estimate, ledger.observations(keyHash));
            } finally {
                ledger.lock.unlock();
            }
        }
        return estimate;
    }

    public record RateLimitOutcome(boolean allowed, long retryAfterNanos) {
        private static final RateLimitOutcome ALLOWED = new RateLimitOutcome(true, 0);

        public static RateLimitOutcome allow() {
            return ALLOWED;
        }

        public static RateLimitOutcome blocked(long retryAfterNanos) {
            return new RateLimitOutcome(false, retryAfterNanos);
        }
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private int shardCapacity = 65_536;
        private int maxPolicies = 32;
        private int sketchDepth = 4;
        private int sketchWidth = 1 << 16;
        private int pinnedWaitSpins = -1; // No explicit wait policy.
        private int escrowWorkers;
        private long escrowReclaim;
        private boolean adaptiveEscrow;
        private boolean conservationEscrow;
        private boolean coalescedEscrow;
        private boolean gatedEscrow;
        private boolean incrementalEscrow;
        private boolean conservationLedger;
        private boolean lifecycleAwareLedger;
        private boolean segmented;
        private boolean rotatingOverflow;
        private int fineSlots;
        private boolean grouped;
        private boolean blocked;
        private boolean compact;
        private boolean indexed;
        private boolean compactingTags;
        private int overflowSlices;
        private int collisionSlots;
        private boolean optimizedRetry;
        private boolean direct;
        private boolean staged;
        private boolean constrained;
        private int sharedExactSlots;
        private int reservedExactSlots;
        private int sharedExactPageSlots = SharedExactMemory.DEFAULT_PAGE;
        private long minimumBurstPerWorker = 8;
        private LongSupplier escrowClock = System::nanoTime;
        private Duration rotationPeriod = Duration.ofSeconds(1);
        private Duration sliceWindow;
        private RatebraidMetrics metrics = RatebraidMetrics.noop();
        private RatebraidStats stats;
        private EwmaTrafficEstimator estimator;
        private LimitScaler limitScaler = new LimitScaler();
        private double quotaShare = 1d;
        private boolean leasedQuota;
        private boolean emptyOnStart;
        private Collection<LimitPolicy> policies = PolicyCompiler.defaults().policies();

        /**
         * Optional bounded spin before blocking on a pinned single-budget check.
         * Ordinary single checks default to blocking. A fenced child left by
         * parent elimination retains the composite wait policy. An explicit
         * value (including zero) overrides either default on single checks.
         * No spin can cause denial, and single-core JVMs skip it.
         */
        public Builder withPinnedWaitSpins(int spins) {
            if (spins < 0 || spins > 1024) {
                throw new IllegalArgumentException("pinned wait spins must be between 0 and 1024");
            }
            pinnedWaitSpins = spins;
            return this;
        }

        /** Opt in to integer nano-permit accounting. Leased generations start empty. */
        public Builder withConservationLedger() {
            conservationLedger = true;
            return this;
        }

        /**
         * Experimental fixed-capacity exact-first keyed ledger. Recovered exact
         * slots are reusable; live victims are conservatively published to a
         * bounded overflow sketch before reuse. Static fixed-point grants only.
         * The shard capacity now specifies exact slots per keyed policy, not
         * an observation-selected hot-cache capacity.
         */
        public Builder withLifecycleAwareLedger() {
            lifecycleAwareLedger = true;
            return withConservationLedger();
        }

        /**
         * Share exact-state pages across keyed policy stripes. The arena is
         * preallocated; reserved slots per policy are never lent. Shard capacity
         * defines the virtual shared address space per policy. Policy sketches
         * remain separate. Static fixed-point mode only, no local escrow.
         */
        public Builder withSharedExactMemory(int sharedSlots, int reservePerPolicy) {
            return withSharedExactMemory(sharedSlots, reservePerPolicy, SharedExactMemory.DEFAULT_PAGE);
        }

        /** Set the page size (power of two between 4 and 64 exact slots). */
        public Builder withSharedExactMemory(int sharedSlots, int reservePerPolicy, int pageSlots) {
            if (sharedSlots <= 0 || reservePerPolicy <= 0) {
                throw new IllegalArgumentException("shared and reserved slots must be positive");
            }
            segmented = false;
            sharedExactSlots = sharedSlots;
            reservedExactSlots = reservePerPolicy;
            sharedExactPageSlots = pageSlots;
            return withLifecycleAwareLedger();
        }

        /**
         * Pack borrowed pages incrementally. Each stripe may address at most 65535
         * shared slots. The private reserve and overflow remain policy-local.
         */
        public Builder withSegmentedExactMemory(int sharedSlots, int reservePerPolicy, int pageSlots) {
            withSharedExactMemory(sharedSlots, reservePerPolicy, pageSlots);
            segmented = true;
            return this;
        }

        /**
         * Experimental. Use two rotating Bloom filters for static keyed policies
         * with one allocated burst permit and segmented exact memory. False
         * positives can extend denials. Other burst sizes retain the debt sketch.
         */
        public Builder withRotatingOverflow() {
            rotatingOverflow = true;
            return this;
        }

        /**
         * Experimental per-tag deadlines before rotating fallback. Requires
         * segmented storage. Slots are shared across single-permit policies.
         * Observation counters reset by stripe on each new observation window.
         * Size the arena against the actual number of bound policies.
         */
        public Builder withFineGrainedOverflow(int slots) {
            if (slots < 1 || slots > Character.MAX_VALUE) {
                throw new IllegalArgumentException("fine overflow needs 1..65535 slots");
            }
            grouped = false;
            blocked = false;
            indexed = false;
            compact = false;
            fineSlots = slots;
            return withRotatingOverflow();
        }

        /**
         * Experimental grouped FIFO. Slots must be a multiple of three.
         * Lanes expire independently but a node is reusable only when all lanes expire.
         */
        public Builder withGroupedOverflow(int slots) {
            if (slots % 3 != 0) {
                throw new IllegalArgumentException("grouped overflow needs whole triples");
            }
            withFineGrainedOverflow(slots);
            grouped = true;
            return this;
        }

        /** Experimental direct block directory for static single-permit overflow. */
        public Builder withBlockOverflow(int slots) {
            if (slots % 16 != 0) {
                throw new IllegalArgumentException("block overflow needs whole groups of 16");
            }
            withFineGrainedOverflow(slots);
            blocked = true;
            return this;
        }

        /**
         * Experimental single-permit spill. One word per slot, in blocks of 32.
         * Exact for static rates divisible by 1/256 permit per second. Off-grid
         * deadlines fall back to the conservative rotating bank.
         */
        public Builder withCompactOverflow(int slots) {
            CompactOverflow.Arena.validate(slots);
            indexed = false;
            compact = true;
            grouped = false;
            blocked = false;
            fineSlots = slots;
            return withRotatingOverflow();
        }

        /**
         * Experimental indexed single-permit spill with packed tags. Slots
         * must align to 16. Deadlines on the compact grid are exact. Others
         * round forward by less than 1/256 nano-permit, which can delay a grant.
         * With direct enabled, static single-permit policies whose allocated
         * rate lies on the grid use private exact slots then the indexed FIFO.
         * Other policies retain access to the shared exact pool.
         */
        public Builder withIndexedOverflow(int slots, boolean direct) {
            return indexedOverflow(slots, direct, false);
        }

        /**
         * Use shared exact placement before compacting tags for static burst-one budgets.
         * Each key can use its policy's private reserve, then borrow shared exact pages.
         * Requires segmented exact memory and staged admission. The argument counts tag
         * slots (a multiple of 16), separate from both exact allocations. Once exact
         * storage fills, conservative overflow can delay eligible requests.
         *
         * @see #withCompactingTagIndex(int, boolean)
         * @see #withSegmentedExactMemory(int, int, int)
         * @see #withStagedAdmission(int, int)
         */
        public Builder withCompactingTagIndex(int slots) {
            return withCompactingTagIndex(slots, false);
        }

        /**
         * Opt in to compacting 16-bit tags for static burst-one spill. Requires
         * staged admission and segmented exact memory. The arena is shared, but
         * each eligible policy pays for its own stripe directories. Allocate
         * 16..536870912 slots in multiples of 16. A tag collision can postpone
         * admission. The configured slot count is not a guarantee of service.
         * Prefer {@link #withCompactingTagIndex(int)} for shared exact placement.
         * Passing true bypasses shared pages for rates eligible under withIndexedOverflow.
         */
        public Builder withCompactingTagIndex(int slots, boolean direct) {
            return indexedOverflow(slots, direct, true);
        }

        /**
         * One-policy, 64-stripe preset. Trade three 8-byte arena positions
         * per owner plus a fixed allowance for headers. The argument is a
         * slot budget, not a cap on the entire JVM or multiple policies.
         */
        public Builder withOptimizedRetryAwareTagIndex(int slotBudget) {
            IndexedOverflow.Arena.validate(slotBudget, true);
            int owners = 8;
            while ((long) owners * 32768 < slotBudget) {
                owners <<= 1;
            }
            return withOptimizedRetryAwareTagIndex(slotBudget - 3 * 64 * owners - 2048, owners);
        }

        /**
         * Opt into bucket-local clocks, filtered owner probes and rotating
         * collision witnesses. Same sizing and staging rules as the original
         * two-argument retry-aware index. Conservative refusals remain possible.
         */
        public Builder withOptimizedRetryAwareTagIndex(int slots, int reservePerStripe) {
            withRetryAwareTagIndex(slots, reservePerStripe);
            optimizedRetry = true;
            return this;
        }

        /**
         * Experimental shared exact placement with a retry reserve paid for
         * by narrower block IDs. Keeps all tag slots. Requires standard
         * directories, segmented exact memory and staged admission. The
         * sizing allowance is a layout estimate, not a JVM heap guarantee.
         */
        public Builder withSharedRetryAwareTagIndex(int slots) {
            IndexedOverflow.Arena.validate(slots, true);
            if (slots / 16 > 0xffffff) {
                throw new IllegalArgumentException("shared retry requires block IDs of at most 24 bits");
            }
            int saving = (slots / 16 <= 65535 ? 16 : 8) * IndexedOverflow.directorySize(slots, 0);
            int owners = Integer.highestOneBit((saving - 192) / 24);
            withOptimizedRetryAwareTagIndex(slots, owners);
            direct = false;
            return this;
        }

        /**
         * Experimental direct compacting backend with exact collision owners.
         * Each eligible stripe adds 24 payload bytes per reserve position plus
         * headers. Reduce the main arena accordingly. The reserve must be a
         * power of two in [8, 1048576]. Static staged burst-one policies only.
         */
        public Builder withRetryAwareTagIndex(int slots, int reservePerStripe) {
            if (reservePerStripe < 8 || reservePerStripe > (1 << 20)
                    || Integer.bitCount(reservePerStripe) != 1) {
                throw new IllegalArgumentException("invalid collision reserve per stripe");
            }
            indexedOverflow(slots, true, true);
            collisionSlots = reservePerStripe;
            return this;
        }

        /**
         * Size small compacting directories by available blocks. A value of 1
         * retains two-bank expiry. Values 2, 4 and 8 partition the same bit
         * budget (rounded to whole words) across slices + 1 banks. More banks
         * reduce expiry lag but can increase false positives and lookup cost.
         * Only static staged compacting indexes support this opt-in.
         */
        public Builder withSizedOverflow(int slices) {
            if (slices < 1 || slices > 8 || Integer.bitCount(slices) != 1) {
                throw new IllegalArgumentException("overflow slices must be 1, 2, 4 or 8");
            }
            overflowSlices = slices;
            return this;
        }

        private Builder indexedOverflow(int slots, boolean direct, boolean compacting) {
            IndexedOverflow.Arena.validate(slots, compacting);
            indexed = true;
            compactingTags = compacting;
            collisionSlots = 0;
            optimizedRetry = false;
            this.direct = direct;
            compact = false;
            grouped = false;
            blocked = false;
            fineSlots = slots;
            return withRotatingOverflow();
        }

        /**
         * Experimental keyed-first composition for static segmented ledgers.
         * Supply the runnable admission worker count and the available CPU budget
         * in millicores. Below one CPU per worker, avoid speculative lock spins
         * and park between scheduled offers. This does not set an OS quota.
         */
        public Builder withStagedAdmission(int workers, int cpuMillis) {
            if (workers < 1 || cpuMillis < 1) {
                throw new IllegalArgumentException("positive worker count and CPU budget required");
            }
            staged = true;
            constrained = cpuMillis < workers * 1000L;
            return this;
        }

        /** Experimental adaptive-16 with one selected donor at a time. */
        public Builder withIncrementalEscrow(int workers) {
            withLocalEscrow(workers, 16, true, 8);
            incrementalEscrow = true;
            return this;
        }

        /** Experimental adaptive-16 with one writer gate instead of locking every worker. */
        public Builder withGatedEscrow(int workers) {
            withLocalEscrow(workers, 16, true, 8);
            gatedEscrow = true;
            return this;
        }

        /** Experimental adaptive-16 with sibling transfers. Preserves the configured scalar ledger. */
        public Builder withCoalescedEscrow(int workers) {
            withLocalEscrow(workers, 16, true, 8);
            coalescedEscrow = true;
            return this;
        }

        /** Experimental count-triggered, one-permit-reserve local escrow.
         * Retains the existing scalar fallback guard and implies the exact ledger. */
        public Builder withConservationEscrow(int workers) {
            withLocalEscrow(workers, 0, true, 8);
            conservationEscrow = true;
            return withConservationLedger();
        }

        /**
         * Opt in to escrow for pinned aggregate keys, with atomic mixed keyed
         * compositions. Uses the limiter's monotonic clock at admission (not
         * caller-supplied timestamps); grants and aggregates start empty.
         */
        public Builder withLocalEscrow(int workers, long reclaimTokens, boolean adaptive) {
            return withLocalEscrow(workers, reclaimTokens, adaptive, 8);
        }

        /** A zero minimum explicitly opts tiny bursts into conservative split escrow. */
        public Builder withLocalEscrow(int workers, long reclaimTokens, boolean adaptive,
                                       long minimumBurstPerWorker) {
            if (workers < 1 || workers > LocalPermitEscrow.MAX_SHARDS
                    || reclaimTokens < 0 || reclaimTokens > LocalPermitEscrow.ONE
                    || minimumBurstPerWorker < 0 || minimumBurstPerWorker > LocalPermitEscrow.ONE) {
                throw new IllegalArgumentException("invalid local escrow configuration");
            }
            escrowWorkers = workers;
            escrowReclaim = reclaimTokens;
            adaptiveEscrow = adaptive;
            conservationEscrow = false;
            coalescedEscrow = false;
            gatedEscrow = false;
            incrementalEscrow = false;
            this.minimumBurstPerWorker = minimumBurstPerWorker;
            return this;
        }

        Builder withEscrowClock(LongSupplier clock) {
            escrowClock = Objects.requireNonNull(clock);
            return this;
        }

        public Builder withShardCapacity(int shardCapacity) {
            this.shardCapacity = shardCapacity;
            return this;
        }

        public Builder withSketch(int depth, int width) {
            this.sketchDepth = depth;
            this.sketchWidth = width;
            return this;
        }

        public Builder withRotationPeriod(Duration rotationPeriod) {
            this.rotationPeriod = rotationPeriod;
            return this;
        }

        public Builder withSliceWindow(Duration sliceWindow) {
            this.sliceWindow = sliceWindow;
            return this;
        }

        public Builder withPolicies(Collection<LimitPolicy> policies) {
            this.policies = policies;
            return this;
        }

        public Builder withPolicySet(CompiledPolicySet policySet) {
            this.policies = policySet.policies();
            return this;
        }

        public Builder withMetrics(RatebraidMetrics metrics) {
            this.metrics = metrics;
            return this;
        }

        public Builder withStats(RatebraidStats stats) {
            this.stats = stats;
            return this;
        }

        public Builder withEstimator(EwmaTrafficEstimator estimator) {
            this.estimator = estimator;
            return this;
        }

        public Builder withLimitScaler(LimitScaler limitScaler) {
            this.limitScaler = limitScaler;
            return this;
        }

        /** Static hard share; the sum across all instances must not exceed one. */
        public Builder withQuotaShare(double share) {
            this.quotaShare = share;
            this.leasedQuota = false;
            return this;
        }

        /** Requires a current trusted lease; no lease or expiry means deny. */
        public Builder withLeasedQuotaShare(double ceiling) {
            this.quotaShare = ceiling;
            this.leasedQuota = true;
            return this;
        }

        /** Applies a deployment-time plan; no runtime coordinator is involved. */
        public Builder withStaticQuotaPlan(StaticQuotaPlan plan, String memberId) {
            this.emptyOnStart = true;
            return withQuotaShare(Objects.requireNonNull(plan).shareFor(memberId));
        }

        /** Start every budget empty, including lazy cold keys, to bound restart bursts. */
        public Builder withEmptyStart(boolean empty) {
            this.emptyOnStart = empty;
            return this;
        }

        public Builder withMaxPolicies(int count) {
            this.maxPolicies = count;
            return this;
        }

        public RatebraidLimiter build() {
            return new RatebraidLimiter(this);
        }
    }
}
