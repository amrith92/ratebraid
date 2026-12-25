package io.ratebraid.core;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class SharedRetryPackingTest {
    @Test
    void idUpdatePreservesHeadersAndEveryOtherBlock() {
        Random rng = new Random(52354);
        for (boolean upper : new boolean[]{false, true}) {
            int buckets = upper ? 256 : 32;
            int[] ids = new int[buckets * 8];
            int[] data = new int[buckets * (upper ? 7 : 5)];
            for (int i = 0; i < buckets; i++) {
                data[i] = ~i;
            }
            int mask = upper ? 0xffffff : 0xffff;
            for (int k = 0; k < 50_000; k++) {
                int i = rng.nextInt(ids.length);
                int value = k % 9 == 0 ? 0 : k % 7 == 0 ? mask : rng.nextInt() & mask;
                IndexedOverflow.writeId(data, buckets, i, upper, value);
                ids[i] = value;
                for (int j = i & ~3; j < (i & ~3) + 4; j++) {
                    assertEquals(ids[j], IndexedOverflow.readId(data, buckets, j, upper));
                }
            }
            for (int i = 0; i < buckets; i++) {
                assertEquals(~i, data[i]);
            }
            for (int i = 0; i < ids.length; i++) {
                assertEquals(ids[i], IndexedOverflow.readId(data, buckets, i, upper));
            }
        }
    }

    @Test
    void invalidConfigurationsFailBeforeAllocation() {
        assertThrows(IllegalArgumentException.class, () ->
                RatebraidLimiter.builder().withSharedRetryAwareTagIndex(1 << 28));
        assertThrows(IllegalArgumentException.class, () ->
                RatebraidLimiter.builder().withSharedRetryAwareTagIndex(31));
        assertThrows(IllegalArgumentException.class, () ->
                RatebraidLimiter.builder().withShardCapacity(16).withSketch(4, 32)
                        .withSegmentedExactMemory(4, 4, 4).withStagedAdmission(2, 1200)
                        .withSharedRetryAwareTagIndex(1024).withSizedOverflow(1).build());
    }
}
