import java.util.BitSet;

/** Off-grid initial arrivals. Reoffer the same accounts before any refill,
 * including the initially refused cohort. Repeat for 20 periods across slides. */
public class Bursts extends Study {
    static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    public static void main(String[] args) throws Exception {
        seed=331;
        int n=1000000, side=Integer.getInteger("side",0);
        var g=new Tag(Tag.slots(n)-(side==0?0:side*64*3+2048), Tag.width(n),2000000);
        var first=new BitSet(n);
        var paid=new BitSet(n);
        long size=Size.of(g), hash=0;
        System.out.println("side,pass,miss,rec,missRetries,paidRetries,instant,early,extras,live,bytes,hash,sample,p50,p99,p999,max,slow,wallNs");
        long tick0=137L, gap=31001L;
        for (int w=0;w<20;w++) {
            long t=tick0+PERIOD*w;
            int missed=0,recovered=0,instant=0,early=0,blocked=0,eligible=0;
            Hist h=new Hist();
            long start=System.nanoTime();
            for(int i=0;i<n;i++){
                long k=key(i), at=t+i*gap;
                if(paid.get(i) && i%64==0) {check(!g.get(k,at-1));early++;}
                long before=System.nanoTime();
                boolean ok=g.get(k,at);
                h.add(System.nanoTime()-before);
                if(!ok){
                    if(w==0){first.set(i);hash=mix(hash+i);}
                    missed++;
                }else{
                    if(first.get(i))recovered++;
                    if(i%64==0){check(!g.get(k,at));instant++;}
                }
                paid.set(i,ok);
            }
            long wall=System.nanoTime()-start;
            int live=paid.cardinality(),extra=0;
            while(live<n) {
                check(extra<10000);
                if(g.get(key(n+extra++),t+(n-1)*gap))live++;
            }
            if(w==0) {
                for(int delay:new int[]{32,43,57}) {
                    for(int i=0;i<n;i++){
                        // Each retry sweep spans just under 250 ms.
                        check(!g.get(key(i),t+delay*1000000000L+i*250L));
                        if(paid.get(i))blocked++;else eligible++;
                    }
                }
            }
            size=Math.max(size,Size.of(g));check(size<=9991256);
            System.out.printf("%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%s,%d%n",
                    side,w,missed,recovered,eligible,blocked,instant,early,extra,live,size,hash,h.fmt(),wall);
        }
    }
}
