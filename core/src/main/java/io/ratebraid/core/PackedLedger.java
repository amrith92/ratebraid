package io.ratebraid.core;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Exact identity quotienting. The standard layout has two primary sets and six alternates. PRIMARY
 * uses one home and three alternates. All choices carry individual deadlines, never a shared
 * estimate. Fail closed if no lawful slot exists. Serialized by a stripe lock or by exclusive
 * thread ownership.
 */
final class PackedLedger {
    private static final long ONE = FixedPointQuota.ONE;
    private static final int WAYS = 32, CHOICES = 8;
    private final int size, shift, burst, groups;
    private final long reciprocal;
    private final Local local;
    private final long[] salts = new long[CHOICES];
    private final long mask, suffixMask;
    private final int suffixBits;
    // Upper six bits count a dense prefix. The low bits count resident
    // overflow entries whose primary home is this group, anywhere in the stripe.
    static final int ROUTES = (1 << 26) - 1, ONE_SLOT = 1 << 26;
    private final History history;
    private final boolean raw, sub, rounded;
    private final long quantum, cost, grace;
    private final boolean wall;
    private long clock;
    private final Bits keys, times, counts;
    // WORDS keeps a private short and long per row. The header owns the remaining key bit.
    private final short[] fragments;
    private final ByteBuffer payload;
    private final boolean independent, overlap, blocked;
    private final long[] lanes;
    private final ByteBuffer lines;
    private final int span;
    private final int[] offsets;
    // Each bit names one reversible (choice, suffix bucket) route.
    private final int[] routes;
    long homeOnly, lookups, probes, repairs, moves, localOnly;
    private final Plan transfer;
    private final Reserve reserve;
    long reserveWrites, reserveReuses, reserveFull;

    private final int[] directTimes;
    private final int[] parts, directory, protectedSlots;
    private final long[] origins;
    // Replacement hints never authorize eviction.
    private final byte[] metadata;
    private static final int CACHED = 32, UNKNOWN = 64;
    private int[] claims = new int[4];
    private int nclaims;
    long writes, reclaims, overflow, refused;

    static final class Plan {
        int slot, residue, count;
        long tag, time, descriptor;
        int nextIndex;
        long nextTime;
        boolean relocate;
        boolean repeat, secondary, replace, insert;
    }

    // Five 64-byte lines hold 32 aligned long/short pairs. The seven-row
    // lines borrow three short slots each from the six-row lines.
    private static final int[] LONG_AT = {
        0, 8, 16, 24, 32, 40,
        64, 72, 80, 88, 96, 104, 112,
        128, 136, 144, 152, 160, 168,
        192, 200, 208, 216, 224, 232, 240,
        256, 264, 272, 280, 288, 296
    };

    private static final int[] SHORT_AT = {
        48, 50, 52, 54, 56, 58,
        60, 62, 120, 122, 124, 126, 176,
        178, 180, 182, 184, 186, 188,
        190, 248, 250, 252, 254, 304, 306,
        308, 310, 312, 314, 316, 318
    };

    static int longAt(int i) {
        return (i & -WAYS) * 10 + LONG_AT[i & 31];
    }

    static int shortAt(int i) {
        return (i & -WAYS) * 10 + SHORT_AT[i & 31];
    }

    // Each of five lines has six aligned longs, six shorts and one spare int.
    // Rows 30 and 31 share no bytes. Each uses two spare ints and a short.
    // Rotate the two split rows so a FIFO advance reads one aligned int.
    static int blockLong(int i) {
        int lane = i & 31;
        return (i & -WAYS) * 10 + (lane << 3) + (lane / 6 << 4);
    }

    static int blockShort(int i) {
        int lane = i & 31;
        if (lane >= 30) {
            return (i & -WAYS) * 10 + 188 + ((lane - 30) << 1);
        }
        return (i & -WAYS) * 10 + 48 + (lane << 1) + (lane / 6) * 52;
    }

    static int blockHigh(int i) {
        return (i & -WAYS) * 10 + 316 - ((i & 1) << 6);
    }

    static int blockLow(int i) {
        return (i & -WAYS) * 10 + 124 - ((i & 1) << 6);
    }

    static long blockRow(ByteBuffer data, int i) {
        if ((i & 31) < 30) {
            return data.getLong(blockLong(i));
        }
        long bits = ((long) data.getInt(blockHigh(i)) << 32)
                | Integer.toUnsignedLong(data.getInt(blockLow(i)));
        return Long.rotateRight(bits, 17);
    }

    static void putBlock(ByteBuffer data, int i, long value) {
        if ((i & 31) < 30) {
            data.putLong(blockLong(i), value);
        } else {
            long bits = Long.rotateLeft(value, 17);
            data.putInt(blockHigh(i), (int) (bits >>> 32));
            data.putInt(blockLow(i), (int) bits);
        }
    }

    private static final class BlockBits extends Bits {
        private final ByteBuffer data;

        BlockBits(ByteBuffer data, int start, int width) {
            super(null, 64, start, width);
            this.data = data;
        }

        @Override
        long get(int slot) {
            return (blockRow(data, slot) >>> start) & mask;
        }

        @Override
        void put(int slot, long value) {
            assert (value & ~mask) == 0;
            long bits = blockRow(data, slot);
            putBlock(data, slot, (bits & ~(mask << start)) | (value << start));
        }
    }

    static class Bits {
        final int width, stride, start;
        final long mask;
        final long[] words;

        Bits(int size, int width) {
            this.width = width;
            stride = width;
            start = 0;
            mask = -1L >>> (64 - width);
            words = new long[Math.toIntExact(((long) size * width + 63) >>> 6)];
        }

        Bits(long[] words, int stride, int start, int width) {
            this.words = words;
            this.stride = stride;
            this.start = start;
            this.width = width;
            mask = -1L >>> (64 - width);
        }

        long get(int slot) {
            long bit = (long) slot * stride + start;
            int index = (int) (bit >>> 6), offset = (int) bit & 63;
            long value = words[index] >>> offset;
            if (offset + width > 64) {
                value |= words[index + 1] << (64 - offset);
            }
            return value & mask;
        }

        void put(int slot, long value) {
            long bit = (long) slot * stride + start;
            int index = (int) (bit >>> 6), offset = (int) bit & 63;
            assert (value & ~mask) == 0;
            words[index] = (words[index] & ~(mask << offset)) | (value << offset);
            if (offset + width > 64) {
                int cut = 64 - offset;
                words[index + 1] = (words[index + 1] & ~(mask >>> cut)) | (value >>> cut);
            }
        }
    }

    // Generic time translation still needs a field view. Preserve the
    // other field of this slot, never any part of a neighbouring slot.
    private static final class LineBits extends Bits {
        private final ByteBuffer data;

        LineBits(ByteBuffer data, int start, int width) {
            super(null, 64, start, width);
            this.data = data;
        }

        @Override
        long get(int slot) {
            return (data.getLong(longAt(slot)) >>> start) & mask;
        }

        @Override
        void put(int slot, long value) {
            assert (value & ~mask) == 0;
            int pos = longAt(slot);
            data.putLong(pos, (data.getLong(pos) & ~(mask << start)) | (value << start));
        }
    }

    private static int bits(long n) {
        return Math.max(1, 64 - Long.numberOfLeadingZeros(n));
    }

    PackedLedger(
            int slots,
            int stripeBits,
            long cap,
            boolean fractional,
            int ticks,
            int gracePercent,
            long staticRate,
            int historyBits) {
        this(
                slots,
                stripeBits,
                cap,
                fractional,
                ticks,
                gracePercent,
                staticRate,
                historyBits,
                false);
    }

    PackedLedger(
            int slots,
            int stripeBits,
            long cap,
            boolean fractional,
            int ticks,
            int gracePercent,
            long staticRate,
            int historyBits,
            boolean aligned) {
        this(
                slots,
                stripeBits,
                cap,
                fractional,
                ticks,
                gracePercent,
                staticRate,
                historyBits,
                aligned,
                false);
    }

    PackedLedger(
            int slots,
            int stripeBits,
            long cap,
            boolean fractional,
            int ticks,
            int gracePercent,
            long staticRate,
            int historyBits,
            boolean aligned,
            boolean single) {
        this(
                slots,
                stripeBits,
                cap,
                fractional,
                ticks,
                gracePercent,
                staticRate,
                historyBits,
                aligned,
                single,
                false);
    }

    PackedLedger(
            int slots,
            int stripeBits,
            long cap,
            boolean fractional,
            int ticks,
            int gracePercent,
            long staticRate,
            int historyBits,
            boolean aligned,
            boolean single,
            boolean fixed) {
        this(
                slots, stripeBits, cap, fractional, ticks, gracePercent, staticRate, historyBits,
                aligned, single, fixed, false);
    }

    PackedLedger(
            int slots,
            int stripeBits,
            long cap,
            boolean fractional,
            int ticks,
            int gracePercent,
            long staticRate,
            int historyBits,
            boolean aligned,
            boolean single,
            boolean fixed,
            boolean independent) {
        this(
                slots, stripeBits, cap, fractional, ticks, gracePercent, staticRate, historyBits,
                aligned, single, fixed, independent, false, false);
    }

    PackedLedger(
            int slots,
            int stripeBits,
            long cap,
            boolean fractional,
            int ticks,
            int gracePercent,
            long staticRate,
            int historyBits,
            boolean aligned,
            boolean single,
            boolean fixed,
            boolean independent,
            boolean colocated,
            boolean overlap) {
        this(
                slots, stripeBits, cap, fractional, ticks, gracePercent, staticRate, historyBits,
                aligned, single, fixed, independent, colocated, overlap, false);
    }

    PackedLedger(
            int slots,
            int stripeBits,
            long cap,
            boolean fractional,
            int ticks,
            int gracePercent,
            long staticRate,
            int historyBits,
            boolean aligned,
            boolean single,
            boolean fixed,
            boolean independent,
            boolean colocated,
            boolean overlap,
            boolean blocked) {
        this(
                slots, stripeBits, cap, fractional, ticks, gracePercent, staticRate, historyBits,
                aligned, single, fixed, independent, colocated, overlap, blocked, false);
    }

    PackedLedger(
            int slots,
            int stripeBits,
            long cap,
            boolean fractional,
            int ticks,
            int gracePercent,
            long staticRate,
            int historyBits,
            boolean aligned,
            boolean single,
            boolean fixed,
            boolean independent,
            boolean colocated,
            boolean overlap,
            boolean blocked,
            boolean routed) {
        if (routed && (!blocked || !fixed || stripeBits != 6)) {
            throw new IllegalArgumentException("ROUTED requires fixed BLOCKED storage and 64 stripes");
        }
        if (blocked && (!colocated || overlap)) {
            throw new IllegalArgumentException("BLOCKED requires ordinary direct payload reads");
        }
        this.blocked = blocked;
        if ((colocated || overlap) && !independent) {
            throw new IllegalArgumentException("requires independent words");
        }
        this.independent = independent;
        this.overlap = overlap;
        if (fixed && (!aligned || single)) {
            throw new IllegalArgumentException("requires two aligned homes");
        }
        // The builder stripes large tables 64 ways, so even Integer.MAX_VALUE
        // total slots puts at most 2^25 entries in any stripe.
        if (slots < 1 || slots > ROUTES) {
            throw new IllegalArgumentException("stripe size");
        }
        size = slots;
        shift = stripeBits;
        mask = -1L >>> shift;
        burst = (int) Math.max(1L, cap / ONE);
        int sets = 1 + (slots - 1) / WAYS;
        int keyBits = bits(Long.divideUnsigned(mask, sets)) + 3;
        raw = keyBits >= 64;
        suffixBits = keyBits - 3;
        suffixMask = -1L >>> (64 - suffixBits);
        // Split off one byte per key, rather than adding fingerprints.
        // Pad just the last group so four lane reads are always legal.
        groups = sets;
        reciprocal = reciprocal(sets);
        for (int i = 0; i < CHOICES; i++) {
            salts[i] = ThreadLocalRandom.current().nextLong();
        }
        rounded = ticks != 0;
        quantum = rounded ? ONE / ticks : 1;
        // Burst one always starts a new busy period. The first legal
        // nanosecond is exactly ceil(10^18 / rate) after its last debit.
        // Use this representation only when it shrinks the timestamp.
        long period = staticRate == 0 ? 0 : 1 + (FixedPointQuota.MAX - 1) / staticRate;
        wall = !rounded && cap == ONE && period > 0 && (fractional || period < ONE);
        cost = wall ? period : ONE;
        sub = !wall && !rounded && fractional && burst <= 6;
        // A set's origin trails the clock by less than two tokens.
        long max = (burst + 2L) * cost;
        int timeBits = bits(sub ? max * ONE : max / quantum + 1);
        // A common one-second policy needs exactly 32 bits per deadline.
        // Preserve unsigned precision without a read/modify/write per pair.
        int highBits = Math.min(64, keyBits) - 8;
        int relativeBits = bits(cost + Local.GRID - 1);
        boolean clustered =
                wall
                        && gracePercent == 0
                        && historyBits == 0
                        && !raw
                        && slots >= 16384
                        && cost >= 2 * Local.GRID
                        && relativeBits < timeBits;
        if (aligned && !clustered) {
            throw new IllegalArgumentException("aligned layout requires regional policy");
        }
        if (single && !aligned) {
            throw new IllegalArgumentException("requires aligned header");
        }
        offsets = single ? routes(groups) : null;
        routes = routed ? rotations(groups) : null;
        reserve = fixed ? new Reserve() : null;
        transfer = single ? new Plan() : null;
        span = aligned ? 8 : clustered ? 6 : 4;
        if (aligned) {
            // The final 16 bytes are either 32 nibbles or, for PRIMARY,
            // 32 two-bit choices, 32 suffix bits and 16 more counters.
            lines =
                    ByteBuffer.allocateDirect(64 * sets + 63)
                            .alignedSlice(64)
                            .order(ByteOrder.nativeOrder());
            lanes = null;
            highBits -= 4;
        } else {
            lines = null;
            lanes = new long[sets * span];
        }
        if (independent && (!fixed || highBits != 34 || relativeBits != 47)) {
            throw new IllegalArgumentException("WORDS requires fixed 43-bit suffix and 47-bit time");
        }
        fragments = independent && !colocated ? new short[slots] : null;
        if (colocated) {
            payload =
                    ByteBuffer.allocateDirect(sets * 320 + 63)
                            .alignedSlice(64)
                            .order(ByteOrder.nativeOrder());
        } else {
            payload = null;
        }
        if (colocated) {
            keys = blocked ? new BlockBits(payload, 47, 17) : new LineBits(payload, 47, 17);
            times = blocked ? new BlockBits(payload, 0, 47) : new LineBits(payload, 0, 47);
            directTimes = null;
            local = new Local();
        } else if (independent) {
            long[] rows = new long[slots];
            keys = new Bits(rows, 64, 47, 17);
            times = new Bits(rows, 64, 0, 47);
            directTimes = null;
            local = new Local();
        } else if (clustered) {
            int stride = highBits + relativeBits;
            long[] rows = new long[Math.toIntExact(((long) slots * stride + 63) >>> 6)];
            keys = new Bits(rows, stride, 0, highBits);
            times = new Bits(rows, stride, highBits, relativeBits);
            directTimes = null;
            local = new Local();
        } else {
            keys = new Bits(slots, highBits);
            directTimes = timeBits == 32 ? new int[slots] : null;
            times = directTimes == null ? new Bits(slots, timeBits) : null;
            local = null;
        }
        parts = !wall && fractional && !sub && !rounded ? new int[slots] : null;
        counts = rounded && burst > 1 ? new Bits(slots, bits(burst - 1L)) : null;
        directory = clustered ? null : new int[sets];
        origins = clustered ? null : new long[sets];
        metadata = clustered ? null : new byte[sets];
        grace = (cost / 100) * gracePercent + (cost % 100) * gracePercent / 100;
        protectedSlots = grace != 0 ? new int[sets] : null;
        history = historyBits == 0 ? null : new History(size, historyBits, cost);
    }

    // Admission hints only. Two epochs of 1.5 permit intervals, four hashes.
    // Rotation is lazy. A false positive may reduce room for other keys.
    private static final class History {
        private long[] recent, prior;
        private final long span, salt = ThreadLocalRandom.current().nextLong();
        private long start;

        History(int size, int bits, long unit) {
            int words = Math.toIntExact(((long) size * bits + 63) / 64);
            recent = new long[words];
            prior = new long[words];
            span = unit + unit / 2;
        }

        void reset() {
            Arrays.fill(recent, 0L);
            Arrays.fill(prior, 0L);
            start = 0;
        }

        void rotate(long now) {
            long age = now - start;
            if (age < span) {
                return;
            }
            if (age >= 2 * span) {
                Arrays.fill(recent, 0L);
                Arrays.fill(prior, 0L);
            } else {
                long[] spare = prior;
                prior = recent;
                recent = spare;
                Arrays.fill(recent, 0L);
            }
            start = now - age % span;
        }

        boolean touch(long key, boolean write) {
            long h = PrimitiveHotCache.mix(key ^ salt);
            long step = PrimitiveHotCache.mix(~h) | 1L;
            boolean a = true, b = true;
            for (int i = 0; i < 4; i++, h += step) {
                int word = (int) ((h >>> 6) % recent.length);
                long mask = 1L << (h & 63);
                if (write) {
                    recent[word] |= mask;
                } else {
                    a &= (recent[word] & mask) != 0;
                    b &= (prior[word] & mask) != 0;
                    if (!a && !b) {
                        return false;
                    }
                }
            }
            return a || b;
        }
    }

    // The stripe supplies the omitted low bits of the bijective 64-bit mix.
    // For a fixed choice, xor and odd multiplication permute the remaining
    // bits. Set and suffix reconstruct the permuted value without aliasing.
    private long address(long payload, int choice) {
        long h = ((payload ^ salts[choice]) * 0x9e3779b97f4a7c15L) & mask;
        return h ^ (h >>> 31);
    }

    // A group covers an interval of at most 2^suffixBits addresses.
    // The unsigned multiply-high gives its index, corrected for Java sign.
    private int group(long address) {
        long scaled = address << shift;
        int sets = groups;
        return (int) Math.multiplyHigh(scaled, (long) sets) + ((int) (scaled >> 63) & sets);
    }

    private long tag(long key, long address, int choice) {
        return raw ? key : (address & suffixMask) | ((long) choice << suffixBits);
    }

    // The first possible suffix block contains the group's lower boundary.
    // One further block suffices even when the group straddles a boundary.
    // ceil(2^40 * floorPowerOfTwo(G) / G). For G <= 2^20 the
    // product error is strictly smaller than the nearest nonzero 1/G gap.
    static long reciprocal(int groups) {
        if (groups > (1 << 20)) {
            return 0;
        }
        long numerator = ((long) Integer.highestOneBit(groups)) << 40;
        return (numerator + groups - 1) / groups;
    }

    private long restore(int set, long suffix) {
        long block =
                reciprocal != 0
                        ? (set * reciprocal) >>> 40
                        : ((long) set << (64 - shift - suffixBits)) / groups;
        long a = (block << suffixBits) | suffix;
        return group(a) < set ? a + (1L << suffixBits) : a;
    }

    private long header(int word) {
        return lines == null ? lanes[word] : lines.getLong(word << 3);
    }

    private void header(int word, long value) {
        if (lines == null) {
            lanes[word] = value;
        } else {
            lines.putLong(word << 3, value);
        }
    }

    private static int sideIndex(int i) {
        return ((i >>> 5) << 3) + 6 + ((i >>> 4) & 1);
    }

    static int side(long tag, int suffix) {
        return (int) ((tag >>> suffix) << 1) | (int) (tag >>> 8) & 1;
    }

    private int nibble(int i) {
        if (offsets != null) {
            int w = (i >>> 5) * span;
            int choice = (int) (header(w + 6) >>> (2 * (i & 31))) & 3;
            return choice * 2 + ((int) (header(w + 7) >>> (i & 31)) & 1);
        }
        return (int) (header(sideIndex(i)) >>> ((i & 15) * 4)) & 15;
    }

    private int residentChoice(int i) {
        return lines != null ? nibble(i) >>> 1 : (int) (keys.get(i) >>> (suffixBits - 8));
    }

    // A rotation for each (low five bits, choice). All routes for one
    // source and nibble can be enumerated without the rest of the key.
    static int[] routes(int groups) {
        int[] v = new int[128];
        for (int b = 0; b < 32; b++) {
            for (int c = 1; c < 4; c++) {
                int d =
                        1
                                + (int)
                                        Long.remainderUnsigned(
                                                PrimitiveHotCache.mix(b * 4 + c), groups - 1);
                for (int j = 1; j < c; j++) {
                    if (v[4 * b + j] == d) {
                        if (++d == groups) {
                            d = 1;
                        }
                        j = 0;
                    }
                }
                v[4 * b + c] = d;
            }
        }
        return v;
    }

    private int rotate(int source, int bucket, int c, boolean back) {
        int d = offsets[bucket * 4 + c];
        int g = back ? source - d : source + d;
        return g < 0 ? g + groups : g >= groups ? g - groups : g;
    }

    private int lowBucket(int i) {
        return (int) (header(laneIndex(i)) >>> ((i & 7) * 8)) & 31;
    }

    private int oldHome(int i) {
        if (lines != null) {
            int c = residentChoice(i);
            if (offsets != null) {
                return c == 0 ? -1 : rotate(i >>> 5, lowBucket(i), c, true);
            }
            return c < 2 ? -1 : neighbour(i >>> 5, c, groups, true);
        }
        long high = keys.get(i);
        int choice = (int) (high >>> (suffixBits - 8));
        if (!raw && choice < 2) {
            return -1;
        }
        if (local != null) {
            return neighbour(i >>> 5, choice, groups, true);
        }
        long tag = (high << 8) | ((lanes[laneIndex(i)] >>> ((i & 7) << 3)) & 255);
        int set = i / WAYS;
        if (raw) {
            // Tiny tables keep the whole key. If a group is primary it
            // cannot be chosen as fallback while that same slot is free.
            long payload = PrimitiveHotCache.mix(tag) >>> shift;
            int home = group(address(payload, 0));
            return home == set || group(address(payload, 1)) == set ? -1 : home;
        }
        long a = restore(set, tag & suffixMask);
        long multiplied = a ^ (a >>> 31) ^ (a >>> 62);
        long payload = ((multiplied * 0xf1de83e19937733dL) ^ salts[choice]) & mask;
        return group(address(payload, 0));
    }

    private void removeRoute(int i) {
        int home = oldHome(i);
        if (home >= 0) {
            if ((directory[home] & ROUTES) == 0) {
                throw new IllegalStateException("missing route");
            }
            directory[home]--;
        }
    }

    private int used(int set) {
        return local == null ? directory[set] >>> 26 : lengthOf(header(set * span + 4));
    }

    private int liveMask(int set) {
        return (int) ((1L << used(set)) - 1);
    }

    private boolean routed(int set) {
        assert local == null;
        return (directory[set] & ROUTES) != 0;
    }

    static int digit(long word, int bucket) {
        return (int) (word >>> (2 * bucket)) & 3;
    }

    private static final long LOW = 0x7f7f7f7f7f7f7f7fL;
    private static final long ONES = 0x0101010101010101L;

    // Each masked byte sums to <= 254, so carries cannot cross a lane.
    // Only zero has neither an original nor a computed high bit.
    static long zeroLanes(long x) {
        return ~(((x & LOW) + LOW) | x | LOW);
    }

    private int laneIndex(int i) {
        return local == null ? i >>> 3 : (i >>> 5) * span + ((i >>> 3) & 3);
    }

    private void storeKey(int i, long tag) {
        int word = laneIndex(i), offset = (i & 7) << 3;
        header(word, (header(word) & ~(255L << offset)) | ((tag & 255) << offset));
        if (lines != null) {
            if (offsets != null) {
                int w = (i >>> 5) * span, bit = i & 31;
                header(
                        w + 6,
                        (header(w + 6) & ~(3L << (2 * bit))) | ((tag >>> suffixBits) << (2 * bit)));
                header(w + 7, (header(w + 7) & ~(1L << bit)) | (((tag >>> 8) & 1) << bit));
            } else {
                int w = sideIndex(i), shift = (i & 15) * 4;
                header(w, (header(w) & ~(15L << shift)) | ((long) side(tag, suffixBits) << shift));
            }
            keys.put(i, (tag & suffixMask) >>> 9);
        } else {
            keys.put(i, tag >>> 8);
        }
    }

    private int verify(int start, long candidates, int live, long high) {
        while (candidates != 0) {
            int i = start + (Long.numberOfTrailingZeros(candidates) >>> 3);
            if ((live & (1 << (i & 31))) != 0) {
                if (lines == null) {
                    if (keys.get(i) == high) {
                        return i;
                    }
                } else if (nibble(i) == side(high << 8, suffixBits)
                        && (!independent
                                ? keys.get(i) == ((high << 8) & suffixMask) >>> 9
                                : wordMatches(i, high))) {
                    return i;
                }
            }
            candidates &= candidates - 1;
        }
        return -1;
    }

    // Tag bits 0..7 and 8 plus the three choice bits were verified in the header.
    // Compare bit 9 in the header plane and bits 10..42 in the disjoint payload.
    private boolean wordMatches(int i, long high) {
        long plane = header((i >>> 5) * 8 + 5);
        return ((plane >>> (i & 31) ^ (high >>> 1)) & 1) == 0
                && fragment(i) == (short) (high >>> 2)
                && (row(i) >>> 47) == ((high >>> 18) & 0x1ffffL);
    }

    private short fragment(int i) {
        return payload == null ? fragments[i] : payload.getShort(blocked ? blockShort(i) : shortAt(i));
    }

    private long row(int i) {
        if (payload == null) {
            return keys.words[i];
        }
        return blocked ? blockRow(payload, i) : payload.getLong(longAt(i));
    }

    private int match(int set, long tag) {
        return match(set, tag, -1);
    }

    private int match(int set, long tag, int known) {
        long repeated = (tag & 255) * ONES;
        int w = set * span;
        long a = zeroLanes(header(w) ^ repeated);
        long b = zeroLanes(header(w + 1) ^ repeated);
        long c = zeroLanes(header(w + 2) ^ repeated);
        long d = zeroLanes(header(w + 3) ^ repeated);
        if ((a | b | c | d) == 0) {
            return -1;
        }
        int start = set * WAYS, live = known < 0 ? liveMask(set) : (int) ((1L << known) - 1), hit;
        long high = tag >>> 8;
        if (a != 0 && (hit = verify(start, a, live, high)) >= 0) {
            return hit;
        }
        if (b != 0 && (hit = verify(start + 8, b, live, high)) >= 0) {
            return hit;
        }
        if (c != 0 && (hit = verify(start + 16, c, live, high)) >= 0) {
            return hit;
        }
        return d == 0 ? -1 : verify(start + 24, d, live, high);
    }

    boolean contains(long key) {
        long payload = PrimitiveHotCache.mix(key) >>> shift;
        if (reserve != null && reserve.scan(payload, group(address(payload, 0))) >= 0) {
            return true;
        }
        if (local != null) {
            return localContains(key, payload);
        }
        int home = group(address(payload, 0));
        for (int c = 0; c < (routed(home) ? CHOICES : 2); c++) {
            long a = address(payload, c);
            if (match(group(a), tag(key, a, c)) >= 0) {
                return true;
            }
        }
        return false;
    }

    // One 11-bit field per pair of choices. Each digit counts 0..32
    // residents. A choice is a permutation so it has exactly one possible
    // destination per source and no destination holds more than WAYS.
    static final long ROUTE_FIELDS = (1L << 33) - 1;

    static int references(long word, int c) {
        int field = (int) (word >>> (((c >>> 1) - 1) * 11)) & 2047;
        return (c & 1) == 0 ? field % 33 : field / 33;
    }

    static long linkUnit(int c) {
        return ((c & 1) == 0 ? 1L : 33L) << (((c >>> 1) - 1) * 11);
    }

    // 0..31 and 64..95 are ordered and unordered sparse lengths.
    // 32..63 are full with that FIFO head, 96 is full and unordered.
    static int lengthOf(long word) {
        int s = (int) (word >>> 33);
        return (s & 32) != 0 ? WAYS : s & 31;
    }

    static int headOf(long word) {
        int s = (int) (word >>> 33);
        return (s & 64) != 0 ? UNKNOWN : (s & 32) != 0 ? s & 31 : 0;
    }

    static long stateOf(int n, int head) {
        return (long) (n + head) << 33;
    }

    // Two independent primary addresses. Each has three neighbours in
    // the same region. Merge a short tail into the last complete region.
    // Within a choice the destination and suffix still uniquely identify
    // the source group and therefore the original primary address.
    static final int REGION = 16;

    static int neighbour(int source, int c, int groups, boolean reverse) {
        int delta =
                switch (c) {
                    case 2 -> 1;
                    case 3 -> 2;
                    case 4 -> 4;
                    case 5 -> 7;
                    case 6 -> 8;
                    case 7 -> 13;
                    default -> throw new IllegalArgumentException("non-fallback choice");
                };
        int tail = (groups / REGION - 1) * REGION;
        if (source < tail || groups % REGION == 0) {
            return (source & -REGION) | ((source + (reverse ? -delta : delta)) & (REGION - 1));
        }
        int result = reverse ? source - delta : source + delta;
        if (result < tail) {
            return result + (groups - tail);
        }
        return result < groups ? result : result - (groups - tail);
    }

    // Header bits 0..31 are split into 8, 8, 4, 4, 4, 2, 2 buckets.
    // Use the same low suffix bits in lookup, insertion and retirement.
    static int routeBit(int c, int tag) {
        if (c <= 2) {
            return ((c - 1) << 3) + (tag & 7);
        }
        return c <= 5 ? 16 + ((c - 3) << 2) + (tag & 3) : 28 + ((c - 6) << 1) + (tag & 1);
    }

    static int routeMask(int tag) {
        return (0x0101 << (tag & 7)) | (0x01110000 << (tag & 3)) | (0x50000000 << (tag & 1));
    }

    static int[] rotations(int groups) {
        if (groups <= 32) {
            throw new IllegalArgumentException("insufficient groups");
        }
        int[] v = new int[32];
        for (int b = 0; b < v.length; b++) {
            int d = 1 + (int) Long.remainderUnsigned(PrimitiveHotCache.mix(b + 113), groups - 1);
            for (int j = 0; j < b; j++) {
                if (d == v[j]) {
                    d = d == groups - 1 ? 1 : d + 1;
                    j = -1;
                }
            }
            v[b] = d;
        }
        return v;
    }

    private int destination(int home, int bit) {
        int set = home + routes[bit];
        return set < groups ? set : set - groups;
    }

    private boolean localContains(long key, long payload) {
        if (routes != null) {
            long a = address(payload, 0);
            int home = group(a);
            for (int c = 0; c < CHOICES; c++) {
                int set = c == 0 ? home : destination(home, routeBit(c, (int) a));
                if (match(set, tag(key, a, c)) >= 0) {
                    return true;
                }
            }
            return false;
        }
        if (offsets != null) {
            long a = address(payload, 0);
            int home = group(a), b = (int) a & 31;
            if (match(home, tag(key, a, 0)) >= 0) {
                return true;
            }
            if (digit(header(home * span + (b < 16 ? 4 : 7)), b) == 0) {
                return false;
            }
            for (int c = 1; c < 4; c++) {
                if (match(rotate(home, b, c, false), tag(key, a, c)) >= 0) {
                    return true;
                }
            }
            return false;
        }
        for (int j = 0; j < 2; j++) {
            long a = address(payload, j);
            int source = group(a);
            if (match(source, tag(key, a, j)) >= 0) {
                return true;
            }
            long word = header(source * span + 4);
            for (int c = j + 2; c < CHOICES; c += 2) {
                if (references(word, c) != 0
                        && match(neighbour(source, c, groups, false), tag(key, a, c)) >= 0) {
                    return true;
                }
            }
        }
        return false;
    }

    private static final java.lang.invoke.VarHandle LONGS =
            java.lang.invoke.MethodHandles.arrayElementVarHandle(long[].class);

    // Exclusively for a static, fully initialized owner. Reuse its
    // mixed key instead of hashing again after the dispatch decision.
    long ownedPrimary(long mixed, Plan p) {
        assert offsets != null && nclaims == 0;
        long retry = local.primary(mixed, p);
        if (retry == 0) {
            local.publish(p);
        }
        return retry;
    }

    // Fixed placement. One 16-entry reserve set covers 512 home groups.
    // The home descriptor's sign bit marks physical reserve rows. An expired
    // row stays marked until replaced or cleared by a clock translation.
    private final class Reserve {
        final int limit = routes == null ? 16 : 96;
        final long[] rows = new long[((groups + 511) >>> 9) * 2 * limit];

        int start(int home) {
            return (home >>> 9) * 2 * limit;
        }

        private void mark(int home) {
            int k = home * span + 4;
            header(k, header(k) | Long.MIN_VALUE);
        }

        // No back pointers. Recount only the previous home on a rare reuse.
        private void retire(int home, int victim) {
            int first = start(home);
            for (int i = first; i < first + 2 * limit; i += 2) {
                if (i != victim && rows[i + 1] != 0 && group(address(rows[i], 0)) == home) {
                    return;
                }
            }
            int k = home * span + 4;
            header(k, header(k) & Long.MAX_VALUE);
        }

        // A ROUTED payload has 58 bits. The high bit means ever written,
        // including key zero. First-fit insertion cannot skip a virgin row.
        // Rebase can clear a deadline but never the occupied prefix. The
        // address permutation discards this high bit before its final xor.
        int scan(long payload, int home) {
            if (routes != null) {
                int first = start(home);
                for (int i = first; i < first + 2 * limit; i += 2) {
                    long key = rows[i];
                    if (key == 0) {
                        break;
                    }
                    if (key == (payload | Long.MIN_VALUE) && rows[i + 1] != 0) {
                        return i;
                    }
                }
                return -1;
            }
            int first = start(home);
            for (int i = first; i < first + 2 * limit; i += 2) {
                if (rows[i] == payload && rows[i + 1] != 0) {
                    return i;
                }
            }
            return -1;
        }

        long insert(long payload, int home, long retry) {
            return insert(payload, home, retry, 0, 0);
        }

        long insert(long payload, int home, long retry, int held, long grace) {
            int first = start(home);
            for (int i = first; i < first + 2 * (limit - held); i += 2) {
                long due = rows[i + 1];
                if (due > clock) {
                    retry = Math.min(retry, due - clock);
                    continue;
                }
                if (due != 0) {
                    if (clock - due < grace) {
                        retry = Math.min(retry, grace - (clock - due));
                        continue;
                    }
                    retire(group(address(rows[i], 0)), i);
                    reserveReuses++;
                }
                rows[i] = routes == null ? payload : payload | Long.MIN_VALUE;
                rows[i + 1] = clock + cost;
                mark(home);
                reserveWrites++;
                return 0;
            }
            reserveFull++;
            refused++;
            return retry;
        }

        void translate(long delta) {
            for (int i = 0; i < rows.length; i += 2) {
                long t = Math.max(0, rows[i + 1] - delta);
                rows[i + 1] = t;
                if (t != 0) {
                    mark(group(address(rows[i], 0)));
                }
            }
        }

        void clear() {
            Arrays.fill(rows, 0);
        }
    }

    // A window caches only immutable addresses. Opaque reads are hints.
    // The cursor, all routing metadata and membership are reread at commit.
    private static final java.lang.invoke.VarHandle HEADER =
            java.lang.invoke.MethodHandles.byteBufferViewVarHandle(
                    long[].class, ByteOrder.nativeOrder());

    long fixedAddress(long mixed, int c) {
        return address(mixed >>> shift, routes == null ? c : 0);
    }

    void hintHeader(long a) {
        HEADER.getOpaque(lines, (group(a) << 6) + 32);
    }

    void hintRow(long a) {
        int set = group(a);
        long word = (long) HEADER.getOpaque(lines, (set << 6) + 32);
        int n = lengthOf(word);
        int slot = n == WAYS ? headOf(word) : n;
        int i = set * WAYS + slot;
        if (slot < WAYS && i < size) {
            if (payload == null) {
                LONGS.getOpaque(keys.words, (int) (((long) i * keys.stride) >>> 6));
            } else {
                if (!blocked || (i & 31) < 30) {
                    HEADER.getOpaque(payload, blocked ? blockLong(i) : longAt(i));
                }
            }
        }
    }

    long descriptor(long address) {
        return header(group(address) * span + 4);
    }

    // Pure with respect to the ledger. Only the private plan changes. A
    // negative return requests ordinary execution at the commit frontier.
    long stage(long first, long second, long left, long right, long elapsed, Plan p) {
        assert reserve != null && nclaims == 0 && !overlap;
        long now = clock + Math.min(Math.max(0, elapsed), 2 * cost);
        if (left < 0 || now >= 4 * FixedPointQuota.MAX) {
            return -1;
        }
        long wait = local.two(first, second, group(first), group(second), left, right, p, now);
        if (wait == 0) {
            p.time = now + cost;
            p.nextIndex = -1;
            // Load only a final, ordered replacement's successor. This
            // request cannot slide, and no grant can interleave on its stripe.
            if (independent && p.replace && lengthOf(p.descriptor) == WAYS
                    && headOf(p.descriptor) < CACHED
                    && p.time - (p.descriptor & Local.BASE) <= times.mask) {
                int next = (p.slot & -WAYS) + ((p.slot + 1) & 31);
                p.nextTime = row(next);
                p.nextIndex = next;
            }
        }
        return wait;
    }

    void publishStage(Plan p) {
        assert p.time == clock + cost && reserve != null && !overlap;
        local.publish(p, true);
    }

    // Any clock advance is bounded by two costs. A translation can
    // rewrite both descriptors, so decline reuse near that boundary.
    boolean mayTranslate() {
        return clock >= 4 * FixedPointQuota.MAX - 2 * cost;
    }

    long ownedFixed(long mixed, long first, long second, Plan p) {
        assert reserve != null && nclaims == 0;
        long payload = mixed >>> shift;
        int home = group(first);
        long left = header(home * span + 4);
        int other = routes == null ? group(second) : home;
        long right = routes == null ? header(other * span + 4) : 0;
        int found = left < 0 ? reserve.scan(payload, home) : -1;
        if (found >= 0) {
            long wait = reserve.rows[found + 1] - clock;
            if (wait > 0) {
                return wait;
            }
            reserve.rows[found + 1] = clock + cost;
            reserveWrites++;
            return 0;
        }
        if (routes != null) {
            return local.routed(payload, first, home, left, p);
        }
        return finishFixed(payload, first, second, home, other, left, right, p);
    }

    // Same exact lookup as ownedFixed. Fresh traffic may refresh a matching
    // resident, but may never allocate a held row or steal a just-expired row.
    long freshFixed(long mixed, long first, long second, Plan p, long grace, int held) {
        assert reserve != null && routes == null && nclaims == 0;
        int home = group(first), other = group(second);
        long left = header(home * span + 4);
        if (left < 0 && reserve.scan(mixed >>> shift, home) >= 0) {
            return ownedFixed(mixed, first, second, p);
        }
        long right = header(other * span + 4);
        long wait = local.two(first, second, home, other, left, right, p, clock);
        if (wait != 0) {
            return wait < 0 ? reserve.insert(mixed >>> shift, home, -wait, held, grace) : wait;
        }
        if (p.replace && grace > 0) {
            long age = clock - local.due(p.slot, p.descriptor);
            if (age < grace) {
                return grace - age;
            }
        }
        local.publish(p);
        return 0;
    }

    long fixedWithHeaders(
            long mixed, long first, long second, long left, long right, Plan p) {
        assert left >= 0 && reserve != null && nclaims == 0;
        return finishFixed(mixed >>> shift, first, second, group(first), group(second), left, right, p);
    }

    private long finishFixed(
            long payload, long first, long second, int home, int other, long left, long right,
            Plan p) {
        long wait = local.two(first, second, home, other, left, right, p, clock);
        if (wait < 0) {
            return reserve.insert(payload, home, -wait);
        }
        if (wait == 0) {
            local.publish(p);
        }
        return wait;
    }

    boolean clustered() {
        return local != null;
    }

    // Hints may race a writer. They can only choose which in-bounds word
    // to warm. No hint escapes into membership, rate or placement checks.
    void warm(long key, boolean rows) {
        if (local == null || lines != null) {
            return;
        }
        long payload = PrimitiveHotCache.mix(key) >>> shift;
        for (int c = 0; c < 2; c++) {
            int set = group(address(payload, c));
            long word = (long) LONGS.getOpaque(lanes, set * 6 + 4);
            if (!rows) {
                continue;
            }
            int n = lengthOf(word);
            int pos = n == WAYS ? headOf(word) : n;
            if (pos >= WAYS) {
                continue;
            }
            int i = set * WAYS + pos;
            if (i < size) {
                LONGS.getOpaque(keys.words, (int) (((long) i * keys.stride) >>> 6));
            }
        }
    }

    void advanceWall(long elapsed) {
        if (wall && elapsed > 0) {
            clock += Math.min(elapsed, 2 * cost);
            if (clock >= 4 * FixedPointQuota.MAX) {
                if (local != null) {
                    long delta = clock & -Local.GRID;
                    local.translateAll(delta);
                    if (reserve != null) {
                        reserve.translate(delta);
                    }
                    clock -= delta;
                } else {
                    translate(clock);
                    clock = 0;
                }
            }
        }
    }

    void begin(boolean reset) {
        nclaims = 0;
        if (reset) {
            if (local != null) {
                if (reserve != null) {
                    reserve.clear();
                }
                if (lines == null) {
                    Arrays.fill(lanes, 0);
                } else {
                    for (int j = 0; j < groups * span; j++) {
                        header(j, 0);
                    }
                }
                return;
            }
            if (history != null) {
                history.reset();
            }
            Arrays.fill(directory, 0);
            Arrays.fill(metadata, (byte) 0);
            Arrays.fill(origins, 0);
            if (protectedSlots != null) {
                Arrays.fill(protectedSlots, 0);
            }
        }
    }

    private long deadline(int i) {
        long v = directTimes == null ? times.get(i) : Integer.toUnsignedLong(directTimes[i]);
        return origins[i / WAYS] + (sub ? v / ONE : v * quantum);
    }

    private int residue(int i) {
        return sub ? (int) (times.get(i) % ONE) : parts == null ? 0 : parts[i];
    }

    // Lazy translation of one set, preserving live deadlines exactly.
    // Subtract a whole number of quanta so encoded times remain on-grid.
    private void normalize(int set, long now) {
        long age = now - origins[set];
        if (age < 2 * cost) {
            return;
        }
        long delta = ((age - cost) / quantum) * quantum;
        if (age > (burst + 3L) * cost) {
            int end = set * WAYS + used(set);
            for (int i = set * WAYS; i < end; i++) {
                removeRoute(i);
            }
            directory[set] &= ROUTES; // Preserve routes to other sets.
            metadata[set] = 0;
            if (protectedSlots != null) {
                protectedSlots[set] = 0;
            }
        } else if (directTimes != null && parts == null && directory[set] < 0) {
            long d = delta / quantum;
            int start = set * WAYS;
            for (int i = start; i < start + WAYS; i++) {
                directTimes[i] = (int) Math.max(0, Integer.toUnsignedLong(directTimes[i]) - d);
            }
        } else {
            long d = sub ? delta * ONE : delta / quantum;
            for (int m = liveMask(set); m != 0; m &= m - 1) {
                int i = set * WAYS + Integer.numberOfTrailingZeros(m);
                long v =
                        directTimes == null ? times.get(i) : Integer.toUnsignedLong(directTimes[i]);
                if (v < d && parts != null) {
                    parts[i] = 0;
                }
                putTime(i, Math.max(0, v - d));
            }
        }
        origins[set] += delta;
    }

    private void putTime(int i, long value) {
        if (directTimes == null) {
            times.put(i, value);
        } else {
            assert value == Integer.toUnsignedLong((int) value);
            directTimes[i] = (int) value;
        }
    }

    void rebase(long now) {
        if (!wall) {
            translate(now);
        }
    }

    private void translate(long now) {
        if (history != null) {
            history.rotate(now);
            history.start -= now;
        }
        for (int set = 0; set < directory.length; set++) {
            normalize(set, now);
            origins[set] -= now;
        }
    }

    private void hint(int set, int value) {
        metadata[set] = (byte) value;
    }

    // Burst-one deadlines append monotonically. A renewal away from the
    // head or an out-of-order batch commit abandons the ring. Subsequent
    // full scans may still cache the minimum until the next write.
    private void appending(int set, int index, int bit) {
        int live = liveMask(set);
        int head = metadata[set];
        if (head >= CACHED || burst != 1 || grace != 0) {
            if (head != UNKNOWN) {
                hint(set, UNKNOWN);
            }
        } else if (live == -1 && head == index) {
            hint(set, (head + 1) & 31);
        } else if (live != bit - 1) {
            hint(set, UNKNOWN);
        }
    }

    private boolean reserved(int i) {
        for (int x = 0; x < nclaims; x++) {
            if (claims[x] == i) {
                return true;
            }
        }
        return false;
    }

    private void reserve(int slot) {
        if (nclaims == claims.length) {
            claims = Arrays.copyOf(claims, nclaims * 2);
        }
        claims[nclaims++] = slot;
    }

    private static boolean later(long a, long b, long now, long part) {
        return a > now || (a == now && b > part);
    }

    // An ordinary cold insertion has no debt, no claims and two
    // non-full groups. Keep the same choice and defer the actual writes
    // to commit, even for a single request. Any doubt takes the full path.
    private boolean newPrimary(long key, long payload, int home, long now, Plan p) {
        if (routed(home) || directory[home] < 0) {
            return false;
        }
        long b = address(payload, 1);
        int other = group(b);
        int last = size / WAYS;
        if (home >= last || other >= last || directory[other] < 0) {
            return false;
        }
        long left = origins[home], right = origins[other];
        if (now - left >= 2 * cost || now - right >= 2 * cost) {
            return false;
        }
        long first = tag(key, address(payload, 0), 0);
        long second = tag(key, b, 1);
        if (match(home, first) >= 0 || match(other, second) >= 0) {
            return false;
        }
        int aFree = ~liveMask(home), bFree = ~liveMask(other);
        boolean takeA = Integer.bitCount(aFree) >= Integer.bitCount(bFree);
        p.slot =
                (takeA ? home : other) * WAYS
                        + Integer.numberOfTrailingZeros(takeA ? aFree : bFree);
        p.tag = takeA ? first : second;
        p.time = now + cost - (takeA ? left : right);
        p.residue = p.count = 0;
        p.repeat = p.secondary = p.replace = false;
        p.insert = true;
        reserve(p.slot);
        return true;
    }

    // Most steady-state requests have just two groups. Check both tags
    // in parallel before choosing the older head, and only update on commit.
    private boolean pair(long key, long payload, int home, long now, Plan p) {
        long alt = address(payload, 1);
        int other = group(alt);
        int x = metadata[home], y = metadata[other];
        if ((x | y) >= CACHED || directory[other] >= 0) {
            return false;
        }
        long left = origins[home], right = origins[other];
        int i = home * WAYS + x, j = other * WAYS + y;
        long a = left + Integer.toUnsignedLong(directTimes[i]);
        long b = right + Integer.toUnsignedLong(directTimes[j]);
        if (Math.min(a, b) > now) {
            return false;
        }
        long first = tag(key, address(payload, 0), 0);
        long second = tag(key, alt, 1);
        if (match(home, first) >= 0 || match(other, second) >= 0) {
            return false;
        }
        boolean takeFirst = a <= b;
        int set = takeFirst ? home : other;
        long age = now - (takeFirst ? left : right);
        if (age >= 2 * cost) {
            if (age > 4 * cost) {
                return false;
            }
            normalize(set, now);
            age = now - origins[set];
        }
        p.slot = takeFirst ? i : j;
        p.tag = takeFirst ? first : second;
        p.time = age + cost;
        p.count = p.residue = 0;
        p.secondary = p.repeat = false;
        p.replace = p.insert = true;
        reserve(p.slot);
        return true;
    }

    // Full ordered burst-one groups with unsigned unit-scale deadlines.
    // A hit, clock translation or change of layout uses the general path.
    // No writes or claims escape on fallback. A negative result is internal.
    private long ordered(long key, long payload, int home, long now, long rate, Plan p) {
        int best = -1, choice = 0;
        long earliest = Long.MAX_VALUE, bestTag = 0;
        boolean extended = routed(home);
        for (int c = 0; c < CHOICES; c++) {
            if (c == 2 && best >= 0 && !extended) {
                break;
            }
            long a = address(payload, c);
            int set = c == 0 ? home : group(a);
            long code = tag(key, a, c);
            if (match(set, code) >= 0) {
                return -1;
            }
            if (c >= 2 && best >= 0) {
                continue;
            }
            int head = metadata[set];
            if (directory[set] >= 0 || head >= CACHED) {
                return -1;
            }
            int i = set * WAYS + head;
            long due = origins[set] + Integer.toUnsignedLong(directTimes[i]);
            if (due < earliest) {
                earliest = due;
                if (due <= now) {
                    best = i;
                    bestTag = code;
                    choice = c;
                }
            }
        }
        if (best < 0) {
            refused++;
            return wall ? earliest - now : FixedPointQuota.retry(earliest - now + 1, rate);
        }
        int set = best / WAYS;
        if (now - origins[set] >= 2 * cost) {
            if (now - origins[set] > 4 * cost) {
                return -1;
            }
            normalize(set, now);
        }
        p.slot = best;
        p.tag = bestTag;
        p.time = now + cost - origins[set];
        p.secondary = choice >= 2;
        p.count = p.residue = 0;
        p.repeat = false;
        p.replace = p.insert = true;
        reserve(best);
        return 0;
    }

    long prepare(long key, long now, long part, long floor, long cap, long rate, Plan p) {
        if (wall) {
            if (floor > now) {
                return FixedPointQuota.retryPermit(floor - now, -part, rate);
            }
            if (local != null) {
                return local.plan(key, p);
            }
            now = clock;
            part = 0;
            floor = 0;
            cap = cost;
        }
        long payload = PrimitiveHotCache.mix(key) >>> shift;
        int home = group(address(payload, 0));
        if (directTimes != null
                && burst == 1
                && !rounded
                && !sub
                && parts == null
                && grace == 0
                && history == null
                && nclaims == 0
                && floor <= now
                && directory[home] < 0) {
            if (!routed(home) && pair(key, payload, home, now, p)) {
                return 0;
            }
            long result = ordered(key, payload, home, now, rate, p);
            if (result >= 0) {
                return result;
            }
        }
        if (wall && history == null && nclaims == 0 && newPrimary(key, payload, home, now, p)) {
            return 0;
        }
        if (history != null) {
            history.rotate(now);
        }
        int best = -1, choice = 0, most = 0;
        long bestTag = 0, earliest = Long.MAX_VALUE;
        boolean hit = false;
        long firstReady = Long.MIN_VALUE;
        for (int c = 0; c < CHOICES; c++) {
            if (c == 2 && best >= 0 && !routed(home)) {
                break;
            }
            long a = address(payload, c);
            int set = c == 0 ? home : group(a);
            normalize(set, now);
            long code = tag(key, a, c);
            int found = match(set, code);
            if (found >= 0) {
                if (reserved(found)) {
                    refused++;
                    return 1; // Sibling proposes to reuse this expired key.
                }
                best = found;
                choice = c;
                bestTag = code;
                hit = true;
                break;
            }
            if (c >= 2 && best >= 0) {
                continue;
            }
            int start = set * WAYS;
            int length = Math.min(WAYS, size - start);
            int vacancies = ~liveMask(set) & (-1 >>> (WAYS - length));
            for (int x = 0; x < nclaims; x++) {
                int r = claims[x] - start;
                if (r >= 0 && r < length) {
                    vacancies &= ~(1 << r);
                }
            }
            int free = Integer.bitCount(vacancies);
            int candidate = free == 0 ? -1 : start + Integer.numberOfTrailingZeros(vacancies);
            int head = metadata[set];
            boolean full = directory[set] < 0 && nclaims == 0;
            if (full && head < CACHED) {
                // Earliest in cyclic order. For full FIFO groups compare
                // their heads directly rather than counting expired tails.
                candidate = start + head;
                long due = deadline(candidate);
                if (later(due, residue(candidate), now, part)) {
                    earliest = Math.min(earliest, due);
                    continue;
                }
                if (most == 1 && due < firstReady) {
                    most = 0;
                }
                firstReady = due;
                free = 1;
            } else if (free == 0) {
                if (full && head < UNKNOWN) {
                    int i = start + (head & 31);
                    long due = deadline(i);
                    if (protectedSlots != null && (protectedSlots[set] & (1 << (head & 31))) != 0) {
                        due += grace;
                    }
                    // Strict comparison so ties with different residues are scanned.
                    if (due > now) {
                        earliest = Math.min(earliest, due);
                        continue;
                    }
                }
                long oldest = Long.MAX_VALUE, minimum = Long.MAX_VALUE;
                int minIndex = -1;
                for (int m = liveMask(set); m != 0; m &= m - 1) {
                    int i = start + Integer.numberOfTrailingZeros(m);
                    if (reserved(i)) {
                        continue;
                    }
                    long due = deadline(i);
                    if (protectedSlots != null && (protectedSlots[set] & (1 << (i % WAYS))) != 0) {
                        due += grace;
                    }
                    if (later(due, residue(i), now, part)) {
                        if (due < minimum) {
                            minimum = due;
                            minIndex = i;
                        }
                    } else {
                        free++;
                        if (due < oldest) {
                            oldest = due;
                            candidate = i;
                        }
                    }
                }
                earliest = Math.min(earliest, minimum);
                if (full && free == 0) {
                    hint(set, CACHED + (minIndex & 31));
                }
            }
            if (free > most) {
                most = free;
                best = candidate;
                choice = c;
                bestTag = code;
            }
        }
        if (best < 0) {
            refused++;
            if (wall && earliest != Long.MAX_VALUE) {
                return Math.max(1, earliest - now);
            }
            return earliest == Long.MAX_VALUE
                    ? 1
                    : Math.max(1, FixedPointQuota.retry(earliest - now + 1, rate));
        }
        long tat = hit ? deadline(best) : 0;
        int fraction = hit ? residue(best) : 0;
        boolean fresh = !later(tat, fraction, now, part);
        boolean inherited = floor > tat;
        if (inherited) {
            tat = floor;
            fraction = 0;
        }
        int k = 0;
        if (!later(tat, fraction, now, part)) {
            tat = now;
            fraction = (int) part;
        } else {
            k = inherited || counts == null ? burst : (int) counts.get(best) + 1;
        }
        long next = tat + cost;
        // During a run of fewer than B debits since an empty anchor,
        // admission is always legal even if the anchor was rounded up.
        if (wall) {
            if (tat > now) {
                return tat - now;
            }
        } else if (k >= cap / ONE) {
            long wait = FixedPointQuota.retryPermit(next - now - cap, fraction - part, rate);
            if (wait != 0) {
                return wait;
            }
        }
        int set = best / WAYS;
        long relative = next - origins[set];
        p.time =
                sub
                        ? relative * ONE + fraction
                        : !rounded
                                ? relative
                                : (relative + quantum - 1 + (rounded && fraction > 0 ? 1 : 0))
                                        / quantum;
        p.residue = fraction;
        p.count = Math.min(k, burst - 1);
        p.repeat =
                fresh
                        && ((hit && later(deadline(best) + grace, residue(best), now, part))
                                || (history != null && history.touch(key, false)));
        p.insert = !hit;
        p.replace = !hit && (best & 31) < used(set);
        p.slot = best;
        p.tag = bestTag;
        p.secondary = choice >= 2;
        reserve(best);
        return 0;
    }

    void commit(long key, Plan p) {
        if (local != null) {
            local.publish(p);
            return;
        }
        int i = p.slot, set = i / WAYS;
        // A batch may skip an unselected alternative. Append the selected
        // records densely in the SAME set. Replacements and hits never move.
        boolean append = p.insert && !p.replace;
        if (append) {
            i = set * WAYS + used(set);
        }
        int bit = 1 << (i % WAYS);
        if (p.replace) {
            removeRoute(i);
        }
        if (p.insert && p.secondary) {
            int home = group(address(PrimitiveHotCache.mix(key) >>> shift, 0));
            directory[home]++;
        }
        if (history != null) {
            history.touch(key, true);
        }
        storeKey(i, p.tag);
        putTime(i, p.time);
        if (parts != null) {
            parts[i] = p.residue;
        }
        if (counts != null) {
            counts.put(i, p.count);
        }
        appending(set, i & 31, bit);
        if (append) {
            directory[set] += ONE_SLOT;
        }
        if (protectedSlots != null) {
            protectedSlots[set] = (protectedSlots[set] & ~bit) | (p.repeat ? bit : 0);
        }
        if (p.replace) {
            reclaims++;
        }
        if (p.secondary) {
            overflow++;
        }
        writes++;
    }

    /**
     * Large static wall clocks, burst one, no grace. Four tag words, a descriptor and the absolute
     * FIFO head deadline are contiguous. Bits 0..32 hold six counts, 33..39 the prefix/head, 40..62
     * the base in 2^40 ns units. Bit 63 marks a reserve row for this home. The rest of each
     * identity and its exact deadline share one packed row.
     */
    private final class Local {
        static final long GRID = 1L << 40;
        private static final long FLAGS = GRID - 1;
        // The clock is below 4 * MAX at each commit. Reserve visibility
        // occupies bit 63 and must never participate in deadline arithmetic.
        private static final long BASE = Long.MAX_VALUE & -GRID;

        long due(int i, long descriptor) {
            long base = descriptor & BASE;
            long raw = times.get(i);
            return base + (reserve == null ? raw : (raw - base) & times.mask);
        }

        // Fixed owners store absolute residues in [base, base + mask].
        // Moving the origin up to the oldest resident requires no row writes.
        // Unknown order and long idle gaps use a checked sweep instead.
        private long slide(int set, long word, long next) {
            int n = lengthOf(word);
            long base = clock & -GRID;
            if (n == 0) {
                return base | (word & ~BASE);
            }
            int start = set * WAYS;
            if (headOf(word) < CACHED) {
                long oldest = n == WAYS ? headFloor(set, word) : due(start, word);
                long safe = Math.min(base, oldest & -GRID);
                if (next - safe <= times.mask) {
                    return safe | (word & ~BASE);
                }
            }
            for (int i = start; i < start + n; i++) {
                if (due(i, word) < base) {
                    times.put(i, base & times.mask);
                }
            }
            return base | (word & ~BASE);
        }

        // WORDS caches bits 15..46 of the FIFO deadline above 32 identity bits.
        // The origin is a multiple of 2^40, so lifting the floor cannot wrap into
        // a different epoch. The lower 15 bits always survive in the payload.
        private long headFloor(int set, long descriptor) {
            long v = header(set * span + 5);
            if (!independent) {
                return v;
            }
            long base = descriptor & BASE;
            long raw = (v >>> 32) << 15;
            return base + ((raw - base) & times.mask);
        }

        // Only reached on complete ordinary exhaustion. All candidate groups
        // are full, but partial last groups may have fewer than 32 rows.
        private long exactRetry(int home, int other, long now) {
            long first = Long.MAX_VALUE;
            for (int c = 0; c < CHOICES; c++) {
                int src = (c & 1) == 0 ? home : other;
                int set = c < 2 ? src : neighbour(src, c, groups, false);
                long descriptor = header(set * span + 4);
                int start = set * WAYS, end = start + lengthOf(descriptor);
                for (int i = start; i < end; i++) {
                    first = Math.min(first, due(i, descriptor));
                }
            }
            assert first > now;
            return first - now;
        }

        // Advance the base only on a committed write, never on a speculative
        // reservation. Expired deadlines may clamp to base <= clock.
        private long moveBase(int set, long word, long base) {
            int start = set * WAYS, end = start + lengthOf(word);
            for (int i = start; i < end; i++) {
                times.put(i, Math.max(0L, due(i, word) - base));
            }
            return base | (word & ~BASE);
        }

        void translateAll(long delta) {
            for (int s = 0; s < groups; s++) {
                int k = s * span + 4;
                long word = moveBase(s, header(k), delta);
                // Drop all marks before Reserve.translate rebuilds the live ones.
                header(k, word & FLAGS);
                if (!independent) {
                    header(k + 1, Math.max(0L, header(k + 1) - delta));
                } else if (lengthOf(word) == WAYS && headOf(word) < CACHED) {
                    cacheHead(k, s * WAYS + headOf(word));
                }
            }
        }

        long plan(long key, Plan p) {
            if (reserve != null) {
                throw new IllegalStateException("fixed placement requires its owner");
            }
            if (offsets != null) {
                return primary(PrimitiveHotCache.mix(key), p);
            }
            long payload = PrimitiveHotCache.mix(key) >>> shift;
            long first = address(payload, 0), second = address(payload, 1);
            return two(first, second, group(first), p);
        }

        private long two(long first, long second, int home, Plan p) {
            int other = group(second);
            long left = header(home * span + 4), right = header(other * span + 4);
            return two(first, second, home, other, left, right, p, clock);
        }

        private long two(
                long first, long second, int home, int other, long left, long right, Plan p,
                long now) {
            boolean extended = ((left | right) & ROUTE_FIELDS) != 0;
            int best = -1, most = 0, choice = 0;
            long chosenWord = 0, bestTag = 0, earliest = Long.MAX_VALUE, chosenTime = Long.MAX_VALUE;
            for (int c = 0; c < CHOICES; c++) {
                boolean firstSide = (c & 1) == 0;
                long src = firstSide ? left : right;
                if (c >= 2 && best >= 0 && !extended) {
                    break;
                }
                boolean check = c < 2 || (extended && references(src, c) != 0);
                if (c >= 2 && best >= 0 && !check) {
                    continue;
                }
                long a = firstSide ? first : second;
                int source = firstSide ? home : other;
                int set = c < 2 ? source : neighbour(source, c, groups, false);
                long word = c < 2 ? src : header(set * span + 4);
                long code = (a & suffixMask) | ((long) c << suffixBits);
                if (check) {
                    int index = match(set, code, lengthOf(word));
                    if (index >= 0) {
                        if (reserved(index)) {
                            refused++;
                            return 1;
                        }
                        long wait = due(index, word) - now;
                        if (wait > 0) {
                            return wait;
                        }
                        p.descriptor = word;
                        return select(p, index, code, c, false, false);
                    }
                }
                if (c >= 2 && best >= 0) {
                    continue;
                }
                int start = set * WAYS;
                int used = lengthOf(word);
                int head = headOf(word);
                int candidate, free;
                long oldest = Long.MAX_VALUE;
                if (used == WAYS && head < CACHED && nclaims == 0) {
                    oldest = headFloor(set, word);
                    if (independent && (oldest >>> 15) == (now >>> 15)) {
                        oldest = due(start + head, word);
                    }
                    if (oldest > now) {
                        earliest = Math.min(earliest, oldest);
                        continue;
                    }
                    candidate = start + head;
                    free = 1;
                } else {
                    int length = Math.min(WAYS, size - start);
                    int empty = (int) ((1L << length) - (1L << used));
                    for (int j = 0; j < nclaims; j++) {
                        int rel = claims[j] - start;
                        if (rel >= 0 && rel < length) {
                            empty &= ~(1 << rel);
                        }
                    }
                    free = Integer.bitCount(empty);
                    candidate = start + Integer.numberOfTrailingZeros(empty);
                    if (free == 0) {
                        for (int i = start; i < start + used; i++) {
                            if (reserved(i)) {
                                continue;
                            }
                            long when = due(i, word);
                            if (when > now) {
                                earliest = Math.min(earliest, when);
                            } else {
                                free++;
                                if (when < oldest) {
                                    oldest = when;
                                    candidate = i;
                                }
                            }
                        }
                    }
                }
                // Preserve exact oldest-first tie breaking, including when one
                // group has unordered deadlines. Sparse candidates use sentinels.
                if (independent && free == 1 && most == 1 && used == WAYS
                        && chosenTime >= 0 && (oldest >>> 15) == (chosenTime >>> 15)) {
                    oldest = due(candidate, word);
                    chosenTime = due(best, chosenWord);
                }
                if (free > most || (free == 1 && most == 1 && oldest < chosenTime)) {
                    best = candidate;
                    most = free;
                    chosenWord = word;
                    bestTag = code;
                    choice = c;
                    chosenTime = used == WAYS ? oldest : Long.MIN_VALUE;
                    // Start the next head load before checking subsequent routes.
                    // A different winner replaces the hint. A hit bypasses it.
                    if (overlap && used == WAYS && head < CACHED) {
                        int next = start + ((head + 1) & 31);
                        p.nextTime = row(next);
                        p.nextIndex = next;
                    }
                }
            }
            if (best < 0) {
                long retry = earliest == Long.MAX_VALUE ? 1 : earliest - now;
                // Only exhaustion can consult the reserve. A resident's
                // positive delay must never become a second grant.
                if (reserve != null) {
                    return !independent ? -retry : -exactRetry(home, other, now);
                }
                refused++;
                return retry;
            }
            p.descriptor = chosenWord;
            return select(p, best, bestTag, choice, true, (best & 31) < lengthOf(chosenWord));
        }

        // A zero bucket proves absence outside home. An occupied
        // bucket requires checking every possible alternative for a hit.
        private long primary(long mixed, Plan p) {
            long a = address(mixed >>> shift, 0);
            int home = group(a), bucket = (int) a & 31;
            long first = header(home * span + 4);
            boolean extended = digit(bucket < 16 ? first : header(home * span + 7), bucket) != 0;
            long now = clock;
            int best = -1, most = 0, choice = 0;
            long bestTag = 0, earliest = Long.MAX_VALUE, chosenTime = Long.MAX_VALUE;
            lookups++;
            p.relocate = false;
            for (int c = 0; c < 4; c++) {
                if (c == 1 && !extended && best >= 0) {
                    homeOnly++;
                    if ((best & 31) >= lengthOf(first) || residentChoice(best) == 0) {
                        localOnly++;
                    }
                    break;
                }
                int set = c == 0 ? home : rotate(home, bucket, c, false);
                long word = c == 0 ? first : header(set * span + 4);
                long code = (a & suffixMask) | ((long) c << suffixBits);
                probes++;
                if (c == 0 || extended) {
                    int index = match(set, code);
                    if (index >= 0) {
                        if (c == 0) {
                            homeOnly++;
                            localOnly++;
                        }
                        if (reserved(index)) {
                            refused++;
                            return 1;
                        }
                        long wait = due(index, word) - now;
                        if (wait > 0) {
                            return wait;
                        }
                        return select(p, index, code, c, false, false);
                    }
                }
                if (c != 0 && best >= 0 && choice == 0) {
                    continue;
                }
                int start = set * WAYS;
                int used = lengthOf(word);
                int head = headOf(word);
                int candidate, free;
                long oldest = Long.MAX_VALUE;
                if (used == WAYS && head < CACHED && nclaims == 0) {
                    oldest = header(set * span + 5);
                    if (oldest > now) {
                        earliest = Math.min(earliest, oldest);
                        continue;
                    }
                    candidate = start + head;
                    free = 1;
                } else {
                    int length = Math.min(WAYS, size - start);
                    int empty = (int) ((1L << length) - (1L << used));
                    for (int j = 0; j < nclaims; j++) {
                        int rel = claims[j] - start;
                        if (rel >= 0 && rel < length) {
                            empty &= ~(1 << rel);
                        }
                    }
                    free = Integer.bitCount(empty);
                    candidate = start + Integer.numberOfTrailingZeros(empty);
                    if (free == 0) {
                        for (int i = start; i < start + used; i++) {
                            if (reserved(i)) {
                                continue;
                            }
                            long when = due(i, word);
                            if (when > now) {
                                earliest = Math.min(earliest, when);
                            } else {
                                free++;
                                if (when < oldest) {
                                    oldest = when;
                                    candidate = i;
                                }
                            }
                        }
                    }
                }
                if (free > most || (free == 1 && most == 1 && oldest < chosenTime)) {
                    best = candidate;
                    most = free;
                    bestTag = code;
                    choice = c;
                    chosenTime = used == WAYS ? oldest : Long.MIN_VALUE;
                }
            }
            if (best < 0 && nclaims == 0 && relocate(home, bucket, a, p)) {
                return 0;
            }
            if (best < 0) {
                refused++;
                return earliest == Long.MAX_VALUE ? 1 : earliest - now;
            }
            return select(p, best, bestTag, choice, true, (best & 31) < used(best >>> 5));
        }

        // Single-owner scalar calls only. No writes while searching.
        // Copy a primary resident to one legal alternate and reuse its
        // exact slot. A failed bounded search leaves the table unchanged.
        private boolean relocate(int home, int bucket, long address, Plan p) {
            for (int c = 0; c < 4; c++) {
                int set = rotate(home, bucket, c, false);
                int first = set * 32, n = used(set);
                int head = headOf(header(set * span + 4));
                for (int j = 0; j < n; j++) {
                    int i = first + ((j + (head < 32 ? head : 0)) & 31);
                    if (residentChoice(i) != 0) {
                        continue;
                    }
                    int b = lowBucket(i);
                    if (c == 0 && b == bucket) {
                        continue;
                    }
                    for (int d = 1; d < 4; d++) {
                        int alt = rotate(set, b, d, false);
                        int dest = alt * 32;
                        long word = header(alt * span + 4);
                        int used = lengthOf(word);
                        boolean replace = used == Math.min(32, size - dest);
                        if (replace) {
                            int x = headOf(word);
                            if (used == 32 && x < 32) {
                                if (header(alt * span + 5) > clock) {
                                    continue;
                                }
                                dest += x;
                            } else {
                                int k = 0;
                                while (k < used && due(dest + k, word) > clock) {
                                    k++;
                                }
                                if (k == used) {
                                    continue;
                                }
                                dest += k;
                            }
                        } else {
                            dest += used;
                        }
                        long suffix =
                                (keys.get(i) << 9)
                                        | ((long) (nibble(i) & 1) << 8)
                                        | ((header(laneIndex(i)) >>> ((i & 7) * 8)) & 255);
                        transfer.slot = dest;
                        transfer.tag = suffix | ((long) d << suffixBits);
                        transfer.time = due(i, header(set * span + 4));
                        transfer.secondary = transfer.insert = true;
                        transfer.replace = replace;
                        select(
                                p,
                                i,
                                (address & suffixMask) | ((long) c << suffixBits),
                                c,
                                true,
                                true);
                        p.relocate = true;
                        return true;
                    }
                }
            }
            return false;
        }

        private long select(Plan p, int i, long code, int choice, boolean insert, boolean replace) {
            p.slot = i;
            p.tag = code;
            p.time = clock + cost;
            p.secondary = choice >= (offsets == null ? 2 : 1);
            p.insert = insert;
            p.replace = replace;
            if (reserve == null) {
                reserve(i);
            }
            return 0;
        }

        // Return a free physical index. A coarse deadline tie always
        // falls through to the exact 47-bit timestamp.
        private int eligible(int set, long word) {
            int base = set * WAYS;
            int n = lengthOf(word);
            if (n < WAYS && base + n < size) {
                return base + n;
            }
            int head = headOf(word);
            if (n == WAYS && head < CACHED) {
                long floor = headFloor(set, word);
                if ((floor >>> 15) == (clock >>> 15)) {
                    floor = due(base + head, word);
                }
                return floor <= clock ? base + head : -1;
            }
            for (int i = base; i < base + n; i++) {
                if (due(i, word) <= clock) {
                    return i;
                }
            }
            return -1;
        }

        private long resident(int i, long word, long code, int c, Plan p) {
            long wait = due(i, word) - clock;
            if (wait > 0) {
                return wait;
            }
            p.descriptor = word;
            select(p, i, code, c, false, false);
            publish(p);
            return 0;
        }

        // Search all marked routes even after finding a free slot.
        // Unmarked routes can supply storage but cannot contain this key.
        private long routed(long payload, long a, int home, long left, Plan p) {
            long suffix = a & suffixMask;
            int found = match(home, suffix, lengthOf(left));
            if (found >= 0) {
                return resident(found, left, suffix, 0, p);
            }
            int slot = eligible(home, left);
            int pending = (int) left & routeMask((int) a);
            int choice = 0;
            long word = left;
            for (int c = 1; c < CHOICES && (pending != 0 || slot < 0); c++) {
                int bit = routeBit(c, (int) a);
                boolean check = (pending & (1 << bit)) != 0;
                if (!check && slot >= 0) {
                    continue;
                }
                int set = destination(home, bit);
                long alt = header(set * span + 4);
                if (check) {
                    pending &= ~(1 << bit);
                    long code = suffix | ((long) c << suffixBits);
                    found = match(set, code, lengthOf(alt));
                    if (found >= 0) {
                        return resident(found, alt, code, c, p);
                    }
                }
                if (slot < 0) {
                    slot = eligible(set, alt);
                    if (slot >= 0) {
                        word = alt;
                        choice = c;
                    }
                }
            }
            if (slot < 0) {
                long first = Long.MAX_VALUE;
                for (int c = 0; c < CHOICES; c++) {
                    int set = c == 0 ? home : destination(home, routeBit(c, (int) a));
                    long desc = header(set * span + 4);
                    int start = set * WAYS;
                    for (int j = 0; j < lengthOf(desc); j++) {
                        first = Math.min(first, due(start + j, desc));
                    }
                }
                assert first > clock;
                return reserve.insert(payload, home, first - clock);
            }
            p.descriptor = word;
            select(p, slot, suffix | ((long) choice << suffixBits), choice,
                    true, (slot & 31) < lengthOf(word));
            publish(p);
            return 0;
        }

        // All other sharers of one bit are in this very destination.
        // Compare choice nibbles in parallel, then test the tag bucket.
        private boolean sharedRoute(int set, int victim, int c, int bit) {
            int used = used(set);
            long low = 0x7777777777777777L;
            long target = (2L * c) * 0x1111111111111111L;
            for (int half = 0; half < 2; half++) {
                long x = (header(set * span + 6 + half) ^ target) & 0xeeeeeeeeeeeeeeeeL;
                long hits = ~(((x & low) + low) | x | low);
                while (hits != 0) {
                    int j = half * 16 + (Long.numberOfTrailingZeros(hits) >>> 2);
                    int i = set * 32 + j;
                    if (j < used && i != victim && routeBit(c, lowBucket(i)) == bit) {
                        return true;
                    }
                    hits &= hits - 1;
                }
            }
            return false;
        }

        private void updateRoutes(int set, int i, int before, int after, int tag) {
            int old = before == 0 ? -1 : routeBit(before, lowBucket(i));
            int next = after == 0 ? -1 : routeBit(after, tag);
            if (old == next) {
                return;
            }
            if (old >= 0 && !sharedRoute(set, i, before, old)) {
                int src = set - routes[old];
                int k = (src < 0 ? src + groups : src) * span + 4;
                long value = header(k);
                assert (value & (1L << old)) != 0;
                header(k, value & ~(1L << old));
            }
            if (next >= 0) {
                int src = set - routes[next];
                int k = (src < 0 ? src + groups : src) * span + 4;
                header(k, header(k) | (1L << next));
            }
        }

        private void change(int set, int choice, boolean add) {
            int k = neighbour(set, choice, groups, true) * span + 4;
            long word = header(k);
            int count = references(word, choice);
            if (add ? count >= WAYS : count == 0) {
                throw new IllegalStateException("invalid routing count");
            }
            long step = linkUnit(choice);
            header(k, add ? word + step : word - step);
        }

        // Physical counts are truncated at three. Recompute a saturated
        // count on removal, excluding the retiring slot before its overwrite.
        private int recount(int home, int bucket, int victim) {
            int found = 0;
            repairs++;
            for (int c = 1; c < 4; c++) {
                int set = rotate(home, bucket, c, false);
                int end = set * 32 + used(set);
                for (int i = set * 32; i < end; i++) {
                    if (i != victim && lowBucket(i) == bucket && residentChoice(i) == c) {
                        if (++found == 3) {
                            return 3;
                        }
                    }
                }
            }
            return found;
        }

        private void adjust(int set, int bucket, int choice, int victim, boolean add) {
            int home = rotate(set, bucket, choice, true), k = home * span + (bucket < 16 ? 4 : 7);
            long word = header(k);
            int count = digit(word, bucket);
            if (!add && count == 0) {
                throw new IllegalStateException("missing spill");
            }
            int next =
                    add
                            ? Math.min(3, count + 1)
                            : count == 3 ? recount(home, bucket, victim) : count - 1;
            header(k, (word & ~(3L << (bucket * 2))) | ((long) next << (bucket * 2)));
        }

        // A shift never changes a resident's group, bucket or route.
        // Copy all fields before filling the final hole. There is no
        // observer inside this single-owner commit.
        private void copyRow(int src, int dst) {
            long code =
                    (keys.get(src) << 9)
                            | ((long) (nibble(src) & 1) << 8)
                            | ((header(laneIndex(src)) >>> ((src & 7) * 8)) & 255)
                            | ((long) residentChoice(src) << suffixBits);
            storeKey(dst, code);
            times.put(dst, times.get(src));
        }

        // The other n-1 rows are ordered. The replacement can have
        // an arbitrary deadline. Keep the same logical head on this
        // slow path. No shift may cross a partial group's prefix.
        private int insertionHole(int set, int i, int n, int head, long time) {
            int start = set * WAYS;
            int rank = (i - head) & 31;
            while (rank > 0) {
                int prev = start + ((i - 1) & 31);
                if (times.get(prev) <= time) {
                    break;
                }
                copyRow(prev, i);
                i = prev;
                rank--;
            }
            while (rank + 1 < n) {
                int next = start + ((i + 1) & 31);
                if (times.get(next) >= time) {
                    break;
                }
                copyRow(next, i);
                i = next;
                rank++;
            }
            return i;
        }

        private void cacheHead(int k, int head) {
            long plane = header(k + 1) & 0xffffffffL;
            header(k + 1, plane | ((row(head) << 17) & 0xffffffff00000000L));
        }

        private void writeWords(
                Plan p, int i, long time, int k, int n, int head, boolean staged) {
            long tag = p.tag;
            int pos = (i >>> 5) * 64 + (i & 31);
            lines.put(ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN ? pos : pos ^ 7, (byte) tag);
            int side = sideIndex(i), shift = (i & 15) * 4;
            long nibble = side(tag, suffixBits);
            header(side, (header(side) & ~(15L << shift)) | (nibble << shift));
            int bit = i & 31;
            long plane = header(k + 1) & 0xffffffffL;
            plane = (plane & ~(1L << bit)) | (((tag >>> 9) & 1) << bit);
            if (n == WAYS && head < CACHED) {
                int next = (i & -WAYS) + head;
                assert next != i;
                // The only eligible path selected a full ordered victim in
                // this decision. A slide can sweep deadlines, so always reload
                // on that path even if the new origin would also decode them.
                boolean saved =
                        (overlap || staged) && p.insert && p.replace && p.nextIndex == next
                                && p.time - (p.descriptor & BASE) <= times.mask;
                if (blocked && !saved && (next & 31) >= 30) {
                    plane |= (long) payload.getInt(blockHigh(next)) << 32;
                } else {
                    long value = saved ? p.nextTime : row(next);
                    plane |= (value << 17) & 0xffffffff00000000L;
                }
            }
            header(k + 1, plane);
            // No read-modify-write. Publish all fields before another
            // decision or callback can run on this owner.
            short part = (short) (tag >>> 10);
            long value = ((tag >>> 26) << 47) | time;
            if (payload == null) {
                fragments[i] = part;
                keys.words[i] = value;
            } else if (blocked) {
                payload.putShort(blockShort(i), part);
                putBlock(payload, i, value);
            } else {
                payload.putShort(shortAt(i), part);
                payload.putLong(longAt(i), value);
            }
        }

        // Common daily geometry. Write the 81 contiguous bits once,
        // preserving the neighbouring bits on both sides of the row.
        void fixedRow(int i, long tag, long time) {
            assert time >= 0 && time <= times.mask;
            int pos = (i >>> 5) * 64 + (i & 31);
            lines.put(ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN ? pos : pos ^ 7, (byte) tag);
            int side = sideIndex(i), shift = (i & 15) * 4;
            long nibble = side(tag, suffixBits);
            header(side, (header(side) & ~(15L << shift)) | (nibble << shift));
            long low = ((tag >>> 9) & keys.mask) | (time << 34);
            long high = time >>> 30;
            long bit = (long) i * 81;
            int word = (int) (bit >>> 6);
            int bitOffset = (int) bit & 63;
            long[] rows = keys.words;
            long mask = (1L << bitOffset) - 1;
            rows[word] = (rows[word] & mask) | (low << bitOffset);
            long middle = (high << bitOffset) | (bitOffset == 0 ? 0 : low >>> -bitOffset);
            if (bitOffset > 47) {
                rows[word + 1] = middle;
                rows[word + 2] =
                        (rows[word + 2] & (-1L << (bitOffset - 47))) | (high >>> -bitOffset);
            } else {
                rows[word + 1] = (rows[word + 1] & ~(-1L >>> (47 - bitOffset))) | middle;
            }
        }

        void publish(Plan p) {
            publish(p, false);
        }

        private void publish(Plan p, boolean staged) {
            if (p.relocate) {
                publish(transfer);
                moves++;
            }
            int set = p.slot >>> 5, k = set * span + 4;
            boolean append = p.insert && !p.replace;
            // A fixed owner serializes planning through publish. No sibling
            // claim can change the free prefix or selected descriptor.
            int i = append && reserve == null ? set * WAYS + used(set) : p.slot;
            int before = p.replace ? residentChoice(i) : 0;
            int after = (int) (p.tag >>> suffixBits);
            if (p.insert && routes != null) {
                updateRoutes(set, i, before, after, (int) p.tag);
            } else if (p.insert && offsets != null) {
                int old = before == 0 ? 0 : lowBucket(i), fresh = (int) p.tag & 31;
                if (before != after || old != fresh) {
                    if (before != 0) {
                        adjust(set, old, before, i, false);
                    }
                    if (after != 0) {
                        adjust(set, fresh, after, i, true);
                    }
                }
            } else if (p.insert && before != after) {
                if (before >= 2) {
                    change(set, before, false);
                }
                if (after >= 2) {
                    change(set, after, true);
                }
            }
            // Regional link updates target a different set. Other layouts
            // may have multiple reservations and must always reload.
            long word = reserve == null ? header(k) : p.descriptor;
            long base = word & BASE;
            if (p.time - base > times.mask) {
                word = reserve == null ? moveBase(set, word, clock & -GRID) : slide(set, word, p.time);
                base = word & BASE;
            }
            int n = lengthOf(word);
            int head = headOf(word);
            if (offsets != null) {
                assert head < CACHED;
                if (append) {
                    n++;
                }
                if (p == transfer) {
                    // A moved debt can precede existing debts.
                    i = insertionHole(set, i, n, head, p.time - base);
                } else if (!append) {
                    // New debits are newest. Advance a full ring cheaply
                    // even when a relocation left a near-head hole.
                    if (n == WAYS) {
                        while ((i & 31) != head) {
                            int prev = set * WAYS + ((i - 1) & 31);
                            copyRow(prev, i);
                            i = prev;
                        }
                        head = (head + 1) & 31;
                    } else {
                        i = insertionHole(set, i, n, head, p.time - base);
                    }
                }
            } else if (append) {
                n++;
            } else if (n == WAYS && head == (i & 31)) {
                head = (head + 1) & 31;
            } else {
                head = UNKNOWN;
            }
            long encoded = reserve == null ? p.time - base : p.time & times.mask;
            if (independent) {
                writeWords(p, i, encoded, k, n, head, staged);
            } else if (reserve != null && keys.width == 34 && times.width == 47) {
                fixedRow(i, p.tag, encoded);
            } else {
                storeKey(i, p.tag);
                times.put(i, encoded);
            }
            if (!independent && n == WAYS && head < CACHED) {
                header(k + 1, due(set * WAYS + head, word));
            }
            header(k, (word & ~(127L << 33)) | stateOf(n, head));
            if (p != transfer) {
                if (p.replace && (!p.relocate || transfer.replace)) {
                    reclaims++;
                }
                if (p.secondary) {
                    overflow++;
                }
                writes++;
            }
        }
    }
}
