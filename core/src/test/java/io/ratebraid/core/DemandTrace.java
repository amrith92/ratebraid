package io.ratebraid.core;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Sequential logical time. Flags are recorded after the decision only. */
final class DemandTrace {
    static final String DIR = System.getProperty("ratebraid.boundTraces");
    private final DataOutputStream out;

    DemandTrace(String name, int workers, int period, long... budgets) {
        try {
            Path target = Path.of(DIR, name + ".bin");
            Files.createDirectories(target.getParent());
            out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(target)));
            out.writeInt(workers);
            out.writeInt(period);
            out.writeInt(budgets.length / 2);
            for (long x : budgets) {
                out.writeLong(x);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    void record(long nanos, int worker, boolean eligible, boolean legit, boolean admitted, boolean coordinated) {
        try {
            if (nanos % 1_000_000 != 0 || worker < 0 || worker >= 64) {
                throw new AssertionError("trace units");
            }
            out.writeInt(Math.toIntExact(nanos / 1_000_000));
            out.writeByte(worker);
            out.writeByte((eligible ? 1 : 0) | (legit ? 2 : 0) | (admitted ? 4 : 0) | (coordinated ? 8 : 0));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    void close() {
        try {
            out.close();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
