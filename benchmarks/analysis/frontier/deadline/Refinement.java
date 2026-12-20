import io.ratebraid.core.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** Replay one shortest witness per TLC edge on the real Java handoff and guard. */
public final class Refinement {
    static final ExecutorService service = Executors.newSingleThreadExecutor();
    static final SurvivalAdmission.Authority auth = new SurvivalAdmission.Authority() {
        public boolean verified(long k, long t) { return false; }
        public boolean eligibleNewcomer(long k, long t) { return false; }
    };
    static final SurvivalAdmission.Policy policy = new SurvivalAdmission.Policy(2, 0,
        new SurvivalAdmission.Lane(2, 100, new DebtPlan(2, 64, 64)),
        new SurvivalAdmission.Lane(1, 100, new DebtPlan(0, 64, 64)), 0, 1, 1, 1, 1);

    static String digits(StringBuilder s) { return s.length() == 0 ? "-" : s.toString(); }

    static void replay(String line, Thread producer) throws Exception {
        var box = new OwnerMailbox(producer, Thread.currentThread(), 2, 2);
        var paid = new HashSet<Long>();
        var gate = new SurvivalAdmission(policy, auth, (k,t) -> paid.add(k) ? 0 : 1, 0, new Random(1));
        var dispatcher = new MailboxAdmission(box, gate, 1, k -> false);
        String[] expected = line.split(" ");
        StringBuilder status = new StringBuilder();
        int t = 0;
        long[] stale = new long[2];
        for (char event : expected[0].toCharArray()) {
            switch (event) {
                case 'T' -> t++;
                case 'O' -> {
                    int id = status.length()+1, now = t;
                    var result = service.submit(() -> box.submit(id, id%3, id/2, now)).get();
                    status.append(switch (result) {
                        case QUEUED -> '1';
                        case EXPIRED -> '2';
                        case FULL -> '3';
                        default -> throw new AssertionError(line);
                    });
                }
                case 'P' -> {
                    int n = box.purgeExpired(stale, t);
                    if (n == 0) throw new AssertionError(line);
                    for (int j = 0; j < n; j++) {
                        int pos = (int) stale[j]-1;
                        if (status.indexOf("1") != pos) throw new AssertionError(line);
                        status.setCharAt(pos, '4');
                    }
                }
                case 'D' -> {
                    if (dispatcher.drain(t) != 1) throw new AssertionError(line);
                    int pos = (int) dispatcher.requestId(0)-1;
                    if (status.indexOf("1") != pos) throw new AssertionError(line);
                    status.setCharAt(pos, switch (dispatcher.decision(0)) {
                        case MailboxAdmission.EXPIRED -> '5';
                        case ReadyAdmission.GRANTED -> '6';
                        case SurvivalAdmission.DEBT_LIMIT -> '7';
                        case ReadyAdmission.KEY_LIMIT -> '8';
                        default -> throw new AssertionError(line);
                    });
                }
                case 'X' -> { }
                default -> throw new AssertionError(line);
            }
        }
        StringBuilder pending = new StringBuilder();
        var b = new OwnerMailbox.Batch(2);
        while (box.ready()) {
            int n = box.drain(b, t);
            for (int j = 0; j < n; j++) {
                long id = b.ids[j];
                if (b.times[j] != id/2 || b.keys[j] != id%3 || b.expired(j) != (t-id/2>=2))
                    throw new AssertionError(line);
                pending.append(id);
            }
        }
        var expectedKeys = new HashSet<Long>();
        for (int j=0; j<status.length(); j++) if (status.charAt(j)=='6') expectedKeys.add((j+1L)%3);
        if (t != Integer.parseInt(expected[1]) || !digits(pending).equals(expected[2])
                || !digits(status).equals(expected[3]) || !paid.equals(expectedKeys)
                || paid.size() != gate.state(t).ordinary().live()) {
            throw new AssertionError(line+" observed "+t+" "+pending+" "+status+" "+paid);
        }
    }

    public static void main(String[] args) throws Exception {
        int n=0;
        try (var in = new BufferedReader(new FileReader(args[0]))) {
            Thread producer = service.submit(Thread::currentThread).get();
            for (String line; (line=in.readLine())!=null; n++) replay(line, producer);
            if (n==0) throw new AssertionError();
            System.out.println("Matched "+n+" TLC edges on Java with a single owner and producer");
        } finally {
            service.shutdownNow();
        }
    }
}
