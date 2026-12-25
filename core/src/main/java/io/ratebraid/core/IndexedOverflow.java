package io.ratebraid.core;

import java.util.concurrent.ThreadLocalRandom;

import static io.ratebraid.core.LifecycleExactTier.less;

/**
 * Single-permit FIFO or compacting index with four packed tag words per 16-slot block.
 * Each lookup scans at most 32 tag words. The 48-bit lane payload uses two unsigned parts
 * in parallel arrays. Retry stripes keep six witness bits and a 42-bit deadline.
 * Round only toward a later deadline. The maximum excess is strictly
 * below 1/256 nano-permit. Aligned rates retain exact timestamps.
 * All owner operations run under the stripe lock.
 */
class IndexedOverflow extends SpillQueue {
    private static final int LANES = 16;
    private static final int FLOOR_SHIFT = 19;
    private static final int MIN_BUCKETS = 32;
    // A fingerprint has 16 routing bits and a 16-bit nonzero tag.
    private static final int MAX_BUCKETS = 1 << 16;
    private static final int MAX_STRIPES = 64;
    private static final int MAX_SLOTS = MAX_STRIPES * MAX_BUCKETS * 8 * LANES;
    static final int QUANTUM = 3_906_250;
    private final Arena arena;
    // One header (head << 8 | size) then eight IDs per bucket, headers first.
    // Each eligible policy owns its directories. Only the arena is shared.
    // A single reference keeps the original FIFO stripe footprint. Its directory
    // is char[32 * 9]. Compacting stripes use int[] with full or packed IDs.
    private final Object directory;
    private final long salt = ThreadLocalRandom.current().nextLong();
    private long origin;
    private int cursor;

    static class Arena extends Pool {
        private final long[] tags;
        private final int[] high;
        private final char[] low;
        final boolean direct;
        private final boolean compacting;
        private volatile int first = 1;
        final int slices;
        private final int stripes;

        Arena(int slots, boolean direct) {
            this(slots, direct, false);
        }

        Arena(int slots, boolean direct, boolean compacting) {
            this(slots, direct, compacting, 0, 0);
        }

        Arena(int slots, boolean direct, boolean compacting, int stripes, int slices) {
            validate(slots, compacting);
            this.stripes = stripes;
            this.slices = slices;
            this.compacting = compacting;
            this.direct = direct;
            tags = new long[slots / 4];
            high = new int[slots];
            low = new char[slots];
            for (int i = 1; i < slots / LANES; i++) {
                high[(i - 1) * LANES] = i + 1;
            }
        }

        static void validate(int slots) {
            validate(slots, false);
        }

        static void validate(int slots, boolean compacting) {
            int max = compacting ? MAX_SLOTS : Character.MAX_VALUE * LANES;
            if (slots < LANES || slots % LANES != 0 || slots > max) {
                throw new IllegalArgumentException("indexed overflow needs 1.." + max / LANES
                        + " whole blocks of 16");
            }
        }

        @Override
        IndexedOverflow stripe() {
            return new IndexedOverflow(this);
        }

        private synchronized int borrow() {
            int id = first;
            if (id != 0) {
                first = high[(id - 1) * LANES];
            }
            return id;
        }

        private synchronized void release(IndexedOverflow dir, int bucket, int head, int count) {
            for (int j = 0; j < count; j++) {
                int at = dir.address(bucket, head + j);
                int id = dir.read(at);
                dir.write(at, 0);
                high[(id - 1) * LANES] = first;
                first = id;
            }
        }
    }

    // Keep the original arena and stripe layouts when the reserve is off.
    static class RetryArena extends Arena {
        private final int slotsPerStripe;

        RetryArena(int slots, int slotsPerStripe) {
            this(slots, slotsPerStripe, 0, 0);
        }

        RetryArena(int slots, int slotsPerStripe, int stripes, int slices) {
            this(slots, slotsPerStripe, stripes, slices, true);
        }

        RetryArena(int slots, int slotsPerStripe, int stripes, int slices, boolean direct) {
            super(slots, direct, true, stripes, slices);
            this.slotsPerStripe = slotsPerStripe;
        }

        @Override
        IndexedOverflow stripe() {
            return new RetryStripe(this);
        }
    }

    static final class LocalArena extends RetryArena {
        LocalArena(int slots, int slotsPerStripe) {
            super(slots, slotsPerStripe);
        }

        LocalArena(int slots, int slotsPerStripe, int stripes, int slices) {
            this(slots, slotsPerStripe, stripes, slices, true);
        }

        LocalArena(int slots, int slotsPerStripe, int stripes, int slices, boolean direct) {
            super(slots, slotsPerStripe, stripes, slices, direct);
        }
    }

    private boolean local() {
        return arena instanceof LocalArena;
    }

    private static final class RetryStripe extends IndexedOverflow {
        private final CollisionReserve side;

        RetryStripe(RetryArena arena) {
            super(arena);
            side = new CollisionReserve(arena.slotsPerStripe, super.buckets());
        }

        @Override
        CollisionReserve reserve() {
            return side;
        }

        @Override
        int timeBits() {
            return 34;
        }
    }

    CollisionReserve reserve() {
        return null;
    }

    int timeBits() {
        return 40;
    }

    private IndexedOverflow(Arena arena) {
        this.arena = arena;
        if (!arena.compacting) {
            directory = new char[MIN_BUCKETS * 9];
            return;
        }
        directory = new int[directorySize(arena.high.length, arena.stripes) * directoryWords()];
    }

    // Two blocks per destination on average for one active policy. Other
    // policies may compete for the same arena. Unavailable blocks still spill.
    static int directorySize(int slots, int stripes) {
        int count = stripes == 0 ? MIN_BUCKETS : Math.min(MIN_BUCKETS,
                Integer.highestOneBit(Math.max(1, slots / stripes / (2 * LANES))));
        // Keep the old large-arena growth rule and the eight-block limit.
        while (count < MAX_BUCKETS && slots > MAX_STRIPES * 112 * count) {
            count *= 2;
        }
        return count;
    }

    // Only the shared retry variant packs IDs. The first B words are still
    // full-width headers. The following 4B words hold two low halves each.
    // Large arenas add 2B words with four upper bytes per word.
    private int directoryWords() {
        if (!local() || arena.direct) {
            return 9;
        }
        return arena.high.length / LANES <= 65535 ? 5 : 7;
    }

    private int buckets() {
        // The number of buckets is a power of two. Every layout uses
        // an odd number of words per bucket (5, 7 or 9).
        return directory instanceof int[] wide ? Integer.lowestOneBit(wide.length) : MIN_BUCKETS;
    }

    private int header(int b) {
        return directory instanceof int[] wide ? wide[b] : ((char[]) directory)[b];
    }

    private int read(int at) {
        if (!(directory instanceof int[] wide)) {
            return ((char[]) directory)[at];
        }
        int words = directoryWords();
        int b = Integer.lowestOneBit(wide.length);
        if (words == 9 || at < b) {
            return wide[at];
        }
        return readId(wide, b, at - b, words == 7);
    }

    static int readId(int[] data, int b, int i, boolean upper) {
        int lo = (data[b + (i >>> 1)] >>> ((i & 1) * 16)) & 0xffff;
        if (!upper) {
            return lo;
        }
        int hi = (data[5 * b + (i >>> 2)] >>> ((i & 3) * 8)) & 255;
        return lo | (hi << 16);
    }

    static void writeId(int[] data, int b, int i, boolean upper, int value) {
        int at = b + (i >>> 1);
        int shift = (i & 1) * 16;
        data[at] = (data[at] & ~(0xffff << shift)) | ((value & 0xffff) << shift);
        if (upper) {
            at = 5 * b + (i >>> 2);
            shift = (i & 3) * 8;
            data[at] = (data[at] & ~(255 << shift)) | ((value >>> 16) << shift);
        }
    }

    private void write(int at, int value) {
        if (directory instanceof int[] wide) {
            // Replacing a header must preserve owner hints, clocks or expiry floors.
            int words = directoryWords();
            int b = Integer.lowestOneBit(wide.length);
            if (at < b) {
                wide[at] = (wide[at] & ~2047) | value;
            } else if (words == 9) {
                wide[at] = value;
            } else {
                writeId(wide, b, at - b, words == 7, value);
            }
        } else {
            ((char[]) directory)[at] = (char) value;
        }
    }

    private int address(int bucket, int block) {
        return buckets() + 8 * bucket + (block & 7);
    }

    private int base(int bucket, int block) {
        return (read(address(bucket, block)) - 1) * LANES;
    }

    @Override
    int fingerprint(long key) {
        long hash = PrimitiveHotCache.mix(key ^ salt);
        // Zero marks a vacant lane. Merging two tags only delays admission.
        int code = (int) hash;
        return (char) code == 0 ? code | 1 : code;
    }

    @Override
    int lookup(int code) {
        int b = (code >>> 16) & (buckets() - 1);
        int header = header(b);
        int head = (header >>> 8) & 7;
        int n = header & 255;
        long pattern = (char) code * 0x0001000100010001L;
        long[] tags = arena.tags;
        for (int block = (n - 1) >> 4; block >= 0; block--) {
            int at = base(b, head + block) >>> 2;
            long w0 = BlockOverflow.matches(tags[at] ^ pattern);
            long w1 = BlockOverflow.matches(tags[at + 1] ^ pattern);
            long w2 = BlockOverflow.matches(tags[at + 2] ^ pattern);
            long w3 = BlockOverflow.matches(tags[at + 3] ^ pattern);
            if ((w0 | w1 | w2 | w3) != 0) {
                int word = w3 != 0 ? 3 : w2 != 0 ? 2 : w1 != 0 ? 1 : 0;
                long mask = word == 3 ? w3 : word == 2 ? w2 : word == 1 ? w1 : w0;
                return (at + word + 1) * 4 - (Long.numberOfLeadingZeros(mask) >>> 4);
            }
        }
        return 0;
    }

    // Retry only. Direct retry retains the eight-way interest filter.
    // Shared retry uses a sticky sign bit. Bit 30 selects between
    // a short or full bucket epoch and the corresponding expiry bound.
    private static final int EPOCH_MASK = 8191;
    private static final int SHIFT = 33;

    private int bucket(int code) {
        return (code >>> 16) & (buckets() - 1);
    }

    private boolean sharedRetry() {
        return local() && !arena.direct;
    }

    private int interest(int code) {
        return sharedRetry() ? Integer.MIN_VALUE : 1 << (24 + (code & 7));
    }

    boolean interested(int code) {
        return reserve() != null && (!local() || (header(bucket(code)) & interest(code)) != 0);
    }

    private long offset(int b) {
        int h = header(b);
        return sharedRetry() ? retryOffset(h) : (long) ((h >>> 11) & EPOCH_MASK) << SHIFT;
    }

    long deadlineFor(int code, int index) {
        return localDeadline(bucket(code), index);
    }

    private long localDeadline(int b, int index) {
        return deadline(index) + (local() ? offset(b) : 0L);
    }

    // The stored deadline selects the window for BOTH sides of a comparison.
    // A full clock rebase may invalidate a witness. This produces at worst
    // a redundant hint. No witness ever authorises a permit.
    private long witness(long key, long due) {
        if (!local() || due < 2_000_000_000L) {
            return PrimitiveHotCache.mix(key ^ salt) >>> 58;
        }
        int window = (int) ((due / 1_000_000_000L - 1) % 11);
        return Long.rotateLeft(PrimitiveHotCache.mix(key ^ salt), window * 6) >>> 58;
    }

    void observe(int index, int code, long key, long now, long part) {
        observe(index, code, key, now, part, deadlineFor(code, index));
    }

    void observe(int index, int code, long key, long now, long part, long due) {
        if (reserve() == null || (packed(index - 1) >>> 42) == witness(key, due)) {
            return;
        }
        if (local()) {
            ((int[]) directory)[bucket(code)] |= interest(code);
            reserve().markPending(code, now, part, now + FixedPointQuota.ONE);
        } else {
            reserve().mark(code, now, part);
        }
    }

    private long timeMask() {
        return (1L << (timeBits() + 8)) - 1;
    }

    private long ticks(int slot) {
        return packed(slot) & timeMask();
    }

    private long packed(int slot) {
        return (Integer.toUnsignedLong(arena.high[slot]) << 16) | arena.low[slot];
    }

    private void store(int slot, long ticks) {
        arena.high[slot] = (int) (ticks >>> 16);
        arena.low[slot] = (char) ticks;
    }

    @Override
    long deadline(int index) {
        return origin + (ticks(index - 1) >>> 8);
    }

    @Override
    int residue(int index) {
        return (arena.low[index - 1] & 255) * QUANTUM;
    }

    // Only compacting stripes without a retry reserve have 21 unused header bits.
    // Round the earliest whole deadline DOWN relative to origin. A stale lower
    // bound costs a scan. Equality, including fractional ties, always scans.
    private boolean tracksFloor() {
        return arena.compacting && reserve() == null;
    }

    private static long floorOf(int header) {
        return (long) (header >>> 11) << FLOOR_SHIFT;
    }

    private static int withFloor(int header, long relative) {
        return (header & 2047) | ((int) (relative >>> FLOOR_SHIFT) << 11);
    }

    // The first eight epochs need only three bits. Spend the remaining
    // space on a finer lower bound. Keep the full clock horizon on long
    // traces, where falling back to the coarser bound only costs scans.
    private static final int LONG_EPOCH = 1 << 30;

    static int retryEpoch(int h, int epoch) {
        return (h & 0x800007ff) | (epoch << 11) | (epoch < 8 ? 0 : LONG_EPOCH);
    }

    static long retryOffset(int h) {
        return (long) ((h >>> 11) & ((h & LONG_EPOCH) == 0 ? 7 : EPOCH_MASK)) << SHIFT;
    }

    static int retryFloor(int h, long relative) {
        return (h & LONG_EPOCH) == 0
                ? (h & 0x80003fff) | ((int) (relative >>> 18) << 14)
                : (h & 0xc0ffffff) | ((int) (relative >>> 28) << 24);
    }

    static long retryBound(int h) {
        return (h & LONG_EPOCH) == 0
                ? ((long) (h >>> 14) & 65535) << 18
                : ((long) (h >>> 24) & 63) << 28;
    }

    private boolean allLive(int h, long now) {
        if (sharedRetry()) {
            return now - origin - retryOffset(h) < retryBound(h);
        }
        return tracksFloor() && now - origin < floorOf(h);
    }

    private void setFloor(int b, long relative) {
        int[] headers = (int[]) directory;
        headers[b] = withFloor(headers[b], relative);
    }

    private boolean expired(int b, int first, int n, long now, long part) {
        // first is zero based, deadline/residue take one-based handles.
        int last = first + Math.min(n, LANES);
        if (arena.compacting) {
            // Renewal can break deadline order within a block. The last
            // lane alone is no longer a certificate for the whole block.
            for (int index = first + 1; index < last; index++) {
                if (less(now, part, localDeadline(b, index), residue(index))) {
                    return false;
                }
            }
        }
        return !less(now, part, localDeadline(b, last), residue(last));
    }

    private int lane(int b, int head, int j) {
        return base(b, head + j / LANES) + j % LANES;
    }

    private void replaceTag(int to, long tag) {
        int shift = (to & 3) * 16;
        int word = to >>> 2;
        arena.tags[word] = (arena.tags[word] & ~(65535L << shift)) | ((tag & 65535L) << shift);
    }

    // The stripe lock protects the input, packed prefix and directory.
    // A retained lane moves only left. Clear unused tags in the partial
    // block before releasing any complete trailing blocks.
    private int compact(int b, long now, long part) {
        int header = header(b);
        int head = (header >>> 8) & 7;
        int n = header & 255;
        if (n == 0 || allLive(header, now)) {
            return n;
        }
        long earliest = Long.MAX_VALUE;
        int live = 0;
        // Under the owner lock the directory and clock are stable. Decode
        // each source block once. Copy complete payloads, including witnesses.
        long start = origin + (local() ? offset(b) : 0L);
        long mask = timeMask();
        for (int j = 0; j < n; j += LANES) {
            int first = base(b, head + j / LANES);
            int end = Math.min(n - j, LANES);
            for (int k = 0; k < end; k++) {
                int from = first + k;
                long word = packed(from);
                long due = start + ((word & mask) >>> 8);
                if (less(now, part, due, (word & 255) * QUANTUM)) {
                    earliest = Math.min(earliest, due);
                    if (live != j + k) {
                        int to = lane(b, head, live);
                        replaceTag(to, arena.tags[from >>> 2] >>> ((from & 3) * 16));
                        store(to, word);
                    }
                    live++;
                }
            }
        }
        if (sharedRetry() && live > 0) {
            ((int[]) directory)[b] = retryFloor(header, earliest - start);
        }
        if (tracksFloor() && live > 0) {
            setFloor(b, earliest - origin);
        }
        if (live < n) {
            int keep = (live + LANES - 1) / LANES;
            for (int i = live; i < keep * LANES; i++) {
                replaceTag(lane(b, head, i), 0L);
            }
            write(b, (head << 8) | live);
            int release = (n + LANES - 1) / LANES - keep;
            if (release > 0) {
                arena.release(this, b, head + keep, release);
            }
        }
        return live;
    }

    @Override
    boolean append(int code, long deadline, int residue, long now, long part) {
        return appendKey(0, code, deadline, residue, now, part);
    }

    boolean appendKey(long key, int code, long deadline, int residue, long now, long part) {
        // Preserve the sub-permit resolution. The shorter horizon slides
        // more often. The witness never participates in time comparisons.
        int fraction = (residue + QUANTUM - 1) / QUANTUM;
        deadline += fraction >>> 8;
        if (deadline < now || deadline - now >= (1L << timeBits())) {
            return false;
        }
        int b = bucket(code);
        long start = origin + (local() ? offset(b) : 0L);
        if (deadline - start >= (1L << timeBits())) {
            long epoch = (now - origin) >>> SHIFT;
            if (local() && epoch <= EPOCH_MASK) {
                long next = origin + (epoch << SHIFT);
                translateBucket(b, next - start);
                int[] headers = (int[]) directory;
                headers[b] = sharedRetry() ? retryEpoch(headers[b], (int) epoch)
                        : (headers[b] & ~(EPOCH_MASK << 11)) | ((int) epoch << 11);
                start = next;
            } else {
                translate(now);
                origin = start = now;
            }
            if (deadline - start >= (1L << timeBits())) {
                return false;
            }
        }
        long value = ((deadline - start) << 8) | (fraction & 255);
        long mark = reserve() == null ? 0L : witness(key, deadline) << 42;
        if (arena.compacting) {
            // A second probe under the owner lock handles other commits in
            // this batch. A live alias must cover the later of both debts.
            int hit = lookup(code);
            if (hit != 0) {
                if (value >= ticks(hit - 1)) {
                    store(hit - 1, mark | value);
                }
                return true;
            }
        }
        int head = (header(b) >>> 8) & 7;
        int n = header(b) & 255;
        if (arena.compacting && n % LANES == 0 && (arena.first == 0 || n == 8 * LANES)) {
            // Only on block pressure. The target keeps its circular head.
            // Other buckets are in this stripe, never another owner's directory.
            n = compact(b, now, part);
            if (n % LANES == 0 && n < 8 * LANES) {
                for (int j = 0; j < 16 && arena.first == 0; j++) {
                    int other = cursor++ & (buckets() - 1);
                    if (other != b) {
                        compact(other, now, part);
                    }
                }
            }
        }
        if (n % LANES == 0) {
            int id;
            if (n > 0 && !allLive(header(b), now) && expired(b, base(b, head), n, now, part)) {
                int old = address(b, head);
                id = read(old);
                write(old, 0);
                head = (head + 1) & 7;
                n -= LANES;
            } else {
                if (n == 8 * LANES || arena.first == 0) {
                    return false;
                }
                id = arena.borrow();
                if (id == 0) {
                    return false;
                }
            }
            int tags = (id - 1) * 4;
            java.util.Arrays.fill(arena.tags, tags, tags + 4, 0L);
            write(address(b, head + n / LANES), id);
        }
        int at = base(b, head + n / LANES) + n % LANES;
        store(at, mark | value);
        arena.tags[at >>> 2] |= (long) (char) code << ((at & 3) * 16);
        // Renewals only extend deadlines. New lanes can lower the bound.
        if (tracksFloor()) {
            long previous = floorOf(header(b));
            setFloor(b, n == 0 ? deadline - origin : Math.min(previous, deadline - origin));
        }
        if (sharedRetry()) {
            int h = header(b);
            long relative = deadline - start;
            ((int[]) directory)[b] = retryFloor(h, n == 0 ? relative : Math.min(retryBound(h), relative));
        }
        write(b, (head << 8) | (n + 1));
        return true;
    }

    @Override
    void sweep(long now, long part) {
        int b = cursor++ & (buckets() - 1);
        int head = (header(b) >>> 8) & 7;
        int n = header(b) & 255;
        if (allLive(header(b), now)) {
            return;
        }
        int count = 0;
        while (n > 0 && expired(b, base(b, head + count), n, now, part)) {
            count++;
            n = Math.max(0, n - LANES);
        }
        if (count > 0) {
            write(b, (((head + count) & 7) << 8) | n);
            arena.release(this, b, head, count);
        }
    }

    private void translate(long now) {
        for (int b = 0; b < buckets(); b++) {
            // Only local retry stripes encode a clock offset. Other wide
            // headers can hold an expiry bound in those same bits.
            translateBucket(b, now - origin - (local() ? offset(b) : 0L));
            if (tracksFloor()) {
                setFloor(b, 0);
            } else if (reserve() != null) {
                int[] headers = (int[]) directory;
                headers[b] = sharedRetry() ? retryEpoch(headers[b], 0) : headers[b] & ~(EPOCH_MASK << 11);
            }
        }
    }

    private void translateBucket(int b, long delta) {
        long shift = Math.min(delta, 1L << timeBits()) << 8;
        int head = (header(b) >>> 8) & 7;
        int n = header(b) & 255;
        for (int j = 0; j < n; j += LANES) {
            int at = base(b, head + j / LANES);
            int end = at + Math.min(n - j, LANES);
            for (int i = at; i < end; i++) {
                long word = packed(i);
                store(i, (word & ~timeMask()) | Math.max(0L, (word & timeMask()) - shift));
            }
        }
    }

    @Override
    void rebase(long now) {
        translate(now);
        origin = 0;
        if (reserve() != null) {
            reserve().rebase(now);
        }
    }
}
