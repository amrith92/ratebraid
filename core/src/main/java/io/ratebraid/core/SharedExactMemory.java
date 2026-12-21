package io.ratebraid.core;

import java.util.Arrays;

/**
 * Fixed arena of exact-state pages. Only a page's exclusive owner touches its
 * slots. The free-list monitor is taken on page transfers, never on lookup.
 * A page is cleared before publication to the free list.
 */
final class SharedExactMemory {
    static final int DEFAULT_PAGE = 64;
    final int pageSlots;
    final int pageShift;
    final int pageMask;
    private final int[] free;
    private volatile int available;
    final long[] keys;
    final long[] deadlines;
    final int[] residues;
    final char[] links;

    SharedExactMemory(int slots) {
        this(slots, DEFAULT_PAGE);
    }

    SharedExactMemory(int slots, int pageSlots) {
        this(slots, pageSlots, false);
    }

    SharedExactMemory(int slots, int pageSlots, boolean segmented) {
        if (pageSlots < 4 || pageSlots > 64 || Integer.bitCount(pageSlots) != 1
                || slots < pageSlots || slots % pageSlots != 0) {
            throw new IllegalArgumentException("shared slots must align with a 4..64 power-of-two page");
        }
        this.pageSlots = pageSlots;
        pageShift = Integer.numberOfTrailingZeros(pageSlots);
        pageMask = pageSlots - 1;
        keys = new long[slots];
        deadlines = new long[slots];
        residues = new int[slots];
        links = segmented ? new char[slots] : null;
        free = new int[slots / pageSlots];
        for (int i = 0; i < free.length; i++) {
            free[i] = i * pageSlots;
        }
        available = free.length;
    }

    boolean exhausted() {
        return available == 0;
    }

    int availablePages() {
        return available;
    }

    synchronized int borrow() {
        return available == 0 ? -1 : free[--available];
    }

    void release(int base) {
        Arrays.fill(keys, base, base + pageSlots, 0L);
        Arrays.fill(deadlines, base, base + pageSlots, 0L);
        Arrays.fill(residues, base, base + pageSlots, 0);
        if (links != null) {
            Arrays.fill(links, base, base + pageSlots, (char) 0);
        }
        synchronized (this) {
            free[available++] = base;
        }
    }
}
