package io.ratebraid.benchmarks;

import static io.ratebraid.benchmarks.ArchetypeReplay.*;

public final class DynamicCardinalityContracts {
    static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
    static Request request(long now, long id, long resource) {
        var r = new Request(3);
        r.time = now; r.keys[0] = 1; r.keys[1] = key(id); r.keys[2] = key(resource + 100_000);
        return r;
    }
    public static void main(String[] args) {
        long time = 1_000_000_000L;
        var s = new Scenario("lifecycle-contract", 1000, 1,
                new Limit[]{p("root", 1000, 2), k("identity", 1, 1), k("resource", 1, 1)});
        for (int fixed : new int[]{0, 16}) {
            var life = new Lifecycle();
            var gate = new DeadlineExact(s, fixed, life);
            require(gate.admit(request(time, 1, 1)), "first grant");
            require(!gate.admit(request(time, 1, 2)), "indebted identity");
            require(gate.admit(request(time, 2, 2)), "rejection neither debits root nor resource");
            require(!gate.admit(request(time, 3, 3)), "exhausted root");
            require(gate.admit(request(time + 1_000_000, 3, 3)), "root rejection does not debit either key");
            require(gate.admit(request(time + 1_000_000_000, 1, 1)), "fully recovered identity and resource");
            require(gate.arrayBytes() == life.bytes, "array accounting");
        }
        var life = new Lifecycle();
        var gate = new DeadlineExact(DynamicCardinality.scenario(64), 16, life);
        for (int i = 1; i <= 11; i++) {
            require(gate.admit(request(time, i, i)), "fixed insertion");
        }
        require(!gate.admit(request(time, 12, 12)), "safe overflow");
        require(gate.entries() == 22, "fixed entries");
        require(!gate.admit(request(time + 63_999_999_999L, 1, 1)), "retains live debt until deadline");
        require(gate.admit(request(time + 64_000_000_000L, 12, 12)), "expiry on next request");
        require(gate.entries() == 2 && life.expired == 22, "all due debts reclaimed");
        require(gate.arrayBytes() == life.bytes && life.peakBytes == life.bytes, "fixed array cap");
        System.out.println("Deadline exact: atomic rejection, expiry boundary, fixed overflow," +
            " full idle-gap reclamation, array accounting passed");
    }
}
