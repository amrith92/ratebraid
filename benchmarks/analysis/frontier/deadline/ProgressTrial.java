import io.ratebraid.core.OwnerMailbox;

/** Reproduce the old absolute watchdog under CPU starvation, retaining progress counters. */
public final class ProgressTrial {
    private volatile int received;
    private volatile boolean stop;
    private OwnerMailbox ring;
    private long longest;
    private static final int N = 250_000;
    private static void idle(boolean cooperate) {
        if (cooperate) Thread.yield();
        else Thread.onSpinWait();
    }
    void run(boolean cooperate) throws Exception {
        Thread consumer = new Thread(() -> {
            var batch = new OwnerMailbox.Batch(7);
            long last = System.nanoTime();
            while (!stop && received < N) {
                int n = ring.drain(batch, 0);
                if (n == 0) { idle(cooperate); continue; }
                for (int j = 0; j < n; j++) {
                    if (batch.ids[j] != received+j || batch.keys[j] != ~(received+j)) throw new AssertionError();
                }
                long now = System.nanoTime();
                longest = Math.max(longest, now-last);
                last = now;
                received += n;
            }
        });
        ring = new OwnerMailbox(Thread.currentThread(), consumer, 16, 100);
        int sent = 0, at20 = -1;
        long begin = System.nanoTime(), elapsed;
        consumer.start();
        while (received < N) {
            elapsed = System.nanoTime() - begin;
            if (elapsed >= 20_000_000_000L && at20 < 0) at20 = received;
            if (elapsed >= 30_000_000_000L || !consumer.isAlive()) break;
            if (sent < N && ring.offer(sent, ~sent, 0)) sent++;
            else idle(cooperate);
        }
        boolean truncated = received < N;
        stop = true;
        consumer.join(5000);
        elapsed = System.nanoTime() - begin;
        if (consumer.isAlive() || truncated && elapsed < 30_000_000_000L || sent-received > 16) throw new AssertionError();
        System.out.println(Runtime.getRuntime().availableProcessors()+","+cooperate+","+sent+","+received+","
                +at20+","+elapsed+","+longest+","+truncated);
    }
    public static void main(String[] args) throws Exception {
        new ProgressTrial().run(Boolean.parseBoolean(args[0]));
    }
}
