import io.ratebraid.core.RatebraidLimiter;
import io.ratebraid.core.policy.LimitPolicy;
import java.util.List;

/** Single-writer local admission for a stable account/tenant partition.
 * Time and routing come from a trusted ordered dispatcher, not the client.
 * The only exposed mutation is a whole decision or an epoch change.
 */
final class Owner {
    static final int WINDOW = 50, MAX_TICK = 50_000_000;
    private final int id;
    private final String era, boot;
    private final boolean fixed;
    private final RatebraidLimiter.Budget account, tenant;
    private final RatebraidLimiter.AdmissionBatch batch;
    private final int[] cap = {15000,10000,10000}; // one fourth, in hundredths
    private final int[] rate = new int[3];
    private final int[] credit = new int[3];
    private int last, end, epoch = -1;

    Owner(int id, String era, String boot, boolean fixed, int start, int period, int slots) {
        if (id<0 || id>=4 || start<0 || start>MAX_TICK || period<1 || period>16000)
            throw new IllegalArgumentException();
        this.id=id;
        this.era=era;
        this.boot=boot;
        this.fixed=fixed;
        last=start;
        if (start==0) System.arraycopy(cap,0,credit,0,3); // one virgin cohort only
        if (fixed) {
            rate[0]=3000;
            rate[1]=rate[2]=2000;
            end=MAX_TICK+1;
        } else end=start;
        var l=RatebraidLimiter.builder().withPolicies(List.of()).withSketch(4,512)
            .withShardCapacity(16384).withSegmentedExactMemory(1024,1024,64)
            .withStagedAdmission(1,1000).build();
        account=l.bindQuotient(new LimitPolicy("account",100.0/period,1,60),slots,10000000);
        tenant=l.bindPinned(new LimitPolicy("tenant",10000,500,60),id+1);
        batch=l.newBatch();
    }

    private void settle(int tick) {
        long dt=Math.max(0,Math.min(tick,end)-last);
        for (int j=0;j<3;j++) credit[j]=(int)Math.min(cap[j],credit[j]+dt*rate[j]);
        last=tick;
    }

    synchronized boolean install(int tick,String envelope) {
        if (fixed || tick<last || tick>MAX_TICK || envelope==null) return false;
        String[] fields=envelope.split(" ");
        if (fields.length!=6 || !era.equals(fields[0]) || !boot.equals(fields[2])) return false;
        int next=Integer.parseInt(fields[1]);
        if (next<=epoch || next!=tick/WINDOW) return false;
        int[] r=new int[3];
        for (int j=0;j<3;j++) {
            r[j]=Integer.parseInt(fields[j+3]);
            if (r[j]<0 || r[j]>(j==0?12000:8000)) return false;
        }
        settle(tick); // stop the old rate exactly at its boundary, discard any gap
        System.arraycopy(r,0,rate,0,3);
        epoch=next;
        end=(epoch+1)*WINDOW;
        return true;
    }

    // -1 unavailable, 0 policy or placement refusal, 1 grant
    synchronized int admit(int tick,long key,int warehouse) {
        if (tick<last || tick>=end || tick>MAX_TICK || key==0 || (key&3)!=id
                || warehouse<0 || warehouse>1) return -1;
        settle(tick);
        int w=warehouse+1;
        if (credit[0]<100 || credit[w]<100) return 0;
        batch.add(account,key);
        batch.add(tenant,id+1);
        if (batch.checkNanos(tick*10_000_000L)!=0) return 0;
        credit[0]-=100;
        credit[w]-=100;
        return 1;
    }
}
