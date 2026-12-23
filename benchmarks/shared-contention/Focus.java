package bench;

import java.util.concurrent.Executors;

/** Use Admission Bench's sample verbatim with more repeats of the hot tenant burst. */
public final class Focus {
    public static void main(String[] args) throws Exception {
        System.out.println("round,adapter,workers,shape,offered,granted,opsPerSec,p50Ns,p99Ns,p999Ns,maxNs");
        try (var pool = Executors.newFixedThreadPool(8)) {
            for (int round = -5; round <= 12; round++) {
                Contention.sample(pool, round, "ratebraid-shared", 8, "hot-tenant");
            }
        }
    }
}
