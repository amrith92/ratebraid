package io.ratebraid.core;

import java.time.Duration;
import java.util.Arrays;

/**
 * One stripe of a static burst-one policy. Its stripe number supplies the
 * low bits of the bijective key permutation. The remaining bits are divided
 * by a prime. Given the stored quotient and probe number, subtract that
 * probe's displacement from the physical position to recover the remainder.
 * All state, including clock maintenance, is protected by the existing lock.
 */
final class QuotientLedger extends PermitLedger {
    private static final int MASK = 32767;
    private static final long TOMBSTONE = 1L << 15;
    private static final int PAGE_SHIFT = 8;
    private final int stripeBits;
    private final int quotientBits;
    private final int probes;
    private final long period;
    private final int quantum;
    private final long[] cells;
    private final long[] origins;
    private final int[] offsets;
    private boolean started;
    private long last;
    private long tick;
    private int fraction;

    static int capacity(int slots, int stripes) {
        int count = slots / stripes;
        if (count < 3) {
            throw new IllegalArgumentException("too few quotient slots");
        }
        outer: for (int m = count | 1; m >= 3; m -= 2) {
            if (m > count) {
                continue;
            }
            for (int i = 3; (long) i * i <= m; i += 2) {
                if (m % i == 0) {
                    continue outer;
                }
            }
            int bits = quotientBits(Integer.numberOfTrailingZeros(stripes), m);
            if (bits > 48) {
                throw new IllegalArgumentException("quotient pool too small for two probes");
            }
            return m;
        }
        throw new IllegalArgumentException("no prime capacity");
    }

    private static int quotientBits(int shift, int size) {
        return 64 - Long.numberOfLeadingZeros(Long.divideUnsigned(-1L >>> shift, size));
    }

    QuotientLedger(Duration window, int stripes, int size, long period, int grid) {
        super(window, 0, true, false);
        this.period = period;
        stripeBits = Integer.numberOfTrailingZeros(stripes);
        quotientBits = quotientBits(stripeBits, size);
        probes = Math.min(size, 1 << Math.min(grid == 0 ? 5 : 7, 49 - quotientBits));
        long unit = grid == 0 ? (period + 15999) / 16000 : grid;
        if (unit <= 0 || unit > Integer.MAX_VALUE || period > unit * 16000
                || (grid != 0 && period % unit != 0)) {
            throw new IllegalArgumentException("choose an integral grid of at most 16000 ticks per permit");
        }
        quantum = (int) unit;
        cells = new long[size];
        origins = new long[((size - 1) >>> PAGE_SHIFT) + 1];
        offsets = grid == 0 && quantum > 1 ? new int[size] : null;
    }

    @Override boolean initialized() {
        return started;
    }

    @Override long effectiveNow(long now) {
        return started && now - last < 0 ? last : now;
    }

    @Override void advanceFixed(long now, FixedPointQuota.Grant grant, long debt) {
        if (!started) {
            fraction = Math.floorMod(now, quantum);
            started = true;
        } else {
            long elapsed = now - last;
            long part = fraction + elapsed % quantum;
            long step = elapsed / quantum + part / quantum;
            fraction = (int) (part % quantum);
            if (step > Long.MAX_VALUE - MASK - tick) {
                // A new origin is safe only after every outstanding debit drains.
                // Renormalize all pages instead if the last interval was short.
                for (int p = 0; p < origins.length; p++) {
                    slide(p);
                    origins[p] -= tick;
                }
                tick = 0;
                if (step > Long.MAX_VALUE - MASK) {
                    Arrays.fill(cells, 0L);
                    Arrays.fill(origins, 0L);
                    step = 0;
                }
            }
            tick += step;
        }
        last = now;
    }

    // A zero cell terminates a search. Expiry must leave a tombstone so
    // displaced live keys remain reachable. Relative stamps start at one.
    private void slide(int page) {
        long base = tick - 16000;
        long shift = base - origins[page];
        int start = page << PAGE_SHIFT;
        int end = start + Math.min(1 << PAGE_SHIFT, cells.length - start);
        for (int i = start; i < end; i++) {
            long v = cells[i];
            if ((v & MASK) != 0) {
                long relative = (v & MASK) - shift;
                cells[i] = relative <= 0 ? TOMBSTONE : (v & ~((long) MASK)) | relative;
            }
        }
        origins[page] = base;
    }

    @Override long prepare(long key, double rate, double burst, Probe probe) {
        return prepareDistinct(key, probe, null, 0);
    }

    long prepareDistinct(long key, Probe probe, RatebraidLimiter.Target[] targets, int index) {
        probe.slot = -1;
        long k = PrimitiveHotCache.mix(key) >>> stripeBits;
        int m = cells.length;
        long q = Long.divideUnsigned(k, m);
        int i = (int) (k - q * m);
        int step = 1 + (int) Long.remainderUnsigned(PrimitiveHotCache.mix(q + 1), m - 1);
        long soonest = period;
        for (int j = 0; j < probes; j++) {
            int page = i >>> PAGE_SHIFT;
            if (tick - origins[page] >= MASK) {
                slide(page);
            }
            long v = cells[i];
            long id = (q | ((long) j << quotientBits)) << 15;
            long stamp = v & MASK;
            boolean match = stamp != 0 && (v & ~((long) MASK)) == id;
            long left = 0;
            if (stamp != 0) {
                left = period + (stamp - 1 - (tick - origins[page])) * quantum
                        + (offsets == null ? 0 : offsets[i]) - fraction;
                if (match && left > 0) {
                    probe.slot = -2;
                    return left;
                }
                if (left > 0) {
                    soonest = Math.min(soonest, left);
                }
            }
            if ((probe.slot < 0 && left <= 0) || match) {
                int prior = index == 0 ? 0 : RatebraidLimiter.reservation(targets, index, i);
                if (prior == 0) {
                    probe.slot = i;
                    probe.versionOrFingerprint = id | (tick - origins[page] + 1);
                } else if (v == 0 && prior == 2) {
                    return 1;
                }
            }
            if ((v == 0 && probe.slot >= 0) || match) {
                break;
            }
            i = i >= m - step ? i - (m - step) : i + step;
        }
        if (probe.slot < 0) {
            return soonest;
        }
        if (offsets == null && fraction != 0) {
            probe.slot = -1;
            return quantum - fraction;
        }
        return 0;
    }

    @Override void commit(long key, Probe probe) {
        cells[probe.slot] = probe.versionOrFingerprint;
        if (offsets != null) {
            offsets[probe.slot] = fraction;
        }
    }

    @Override boolean isHot(long key) {
        if (!started) {
            return false;
        }
        prepare(key, 0, 0, singleProbe);
        return singleProbe.slot == -2;
    }

    @Override long observations(long key) {
        return 0; // No observation sketch on this policy.
    }
}
