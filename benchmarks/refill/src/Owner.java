package io.ratebraid.core;

import java.util.List;

final class Owner {
    static final long U = 1_000_000_000L, RATE = 1_666_666_666L, CAP = 100 * U;

    static LocalPermitEscrow pool() {
        var e = new LocalPermitEscrow(
                1, 16, false, List.of(new LocalPermitEscrow.Budget("user_101", 1, 100)), () -> 0L);
        e.configure(0, RATE / 2, CAP / 2, -1, 0);
        return e;
    }
}
