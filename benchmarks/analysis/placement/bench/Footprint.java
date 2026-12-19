import io.ratebraid.core.*;
import io.ratebraid.core.policy.LimitPolicy;
import java.lang.management.*;
import java.lang.ref.Reference;

/** Track all allocated ledger arrays, owner scratch and one four-lane queue.
 * No warm-up direct buffers are released during this measurement. */
public final class Footprint {
    public static void main(String[] args) {
        var pool = ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class)
                .stream().filter(p -> p.getName().equals("direct")).findFirst().orElseThrow();
        var policy = new LimitPolicy("daily", 1.0 / 86400, 1, 1);
        Thread[] owners = {new Thread(),new Thread(),new Thread(),new Thread()};
        long heap = Frontier.used(), direct = pool.getMemoryUsed();
        var ledger = new OwnedAdmission(policy,105_000_000,OwnedAdmission.Layout.FIXED,owners);
        var queue = new OwnerDispatch(ledger, Thread.currentThread(), 256);
        long h = Frontier.used()-heap, d = pool.getMemoryUsed()-direct;
        System.out.println("slots,owners,queue_slots,heap,direct,total,bytes_per_100m_identity");
        System.out.println("105000000,4,1024,"+h+","+d+","+(h+d)+","+(h+d)/1e8);
        Reference.reachabilityFence(queue);
        if(d < 210005952 || h+d > 1277000000L) throw new AssertionError();
    }
}
