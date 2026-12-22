import java.util.BitSet;

/** All scored offers use the same original names, including past refusals.
 * Extras fill the missing live debts, but never replace a scored account. */
public final class Matched extends Study {
    static void require(boolean b) { if (!b) throw new AssertionError(); }
    public static void main(String[] args) throws Exception {
        int n=Integer.parseInt(args[0]), waves=Integer.parseInt(args[1]);
        int every=Integer.parseInt(args[2]);
        int side=Integer.getInteger("side",0);
        int slots=Tag.slots(n)-(side==0?0:side*64*3+2048);
        long cap=switch(n){case 1000000 -> 9991256;case 10000000 -> 99991256;default -> 962242520;};
        seed=331;
        var gate=new Tag(slots,Tag.width(n),2000000);
        long size=Size.of(gate);
        require(size<=cap);
        System.err.println("gate "+size+" slots "+slots);
        BitSet firstMiss=new BitSet(n), paid=new BitSet(n);
        long originalHash=0;
        System.out.println("n,salt,side,step,pass,initialMiss,recovered,denied,previousLost,immediate,early,extras,live,bytes,slots,firstHash,sample,p50,p99,p999,max,slow,wallNs");
        for(int w=0;w<waves;w++) {
            Hist all=new Hist();
            long start=System.nanoTime();
            int recovered=0, lost=0, immediate=0, early=0, misses=0;
            for(int base=0;base<n;base+=GROUP) {
                long now=time(base)+w*PERIOD;
                int stop=Math.min(base+GROUP,n);
                if(w!=0 && every>0) {
                    for(int i=base;i<stop;i+=every) if(paid.get(i)){
                        require(!gate.get(key(i),now-1));early++;
                    }
                }
                for(int i=base;i<stop;i++){
                    long k=key(i);
                    long begin=System.nanoTime();
                    boolean ok=gate.get(k,now);
                    all.add(System.nanoTime()-begin);
                    if(ok){
                        if(firstMiss.get(i))recovered++;
                        if(every>0 && (i-base)%every==0){
                            require(!gate.get(k,now));immediate++;
                        }
                    }else{
                        misses++;
                        if(w==0){firstMiss.set(i);originalHash=mix(originalHash+i);}
                        if(paid.get(i))lost++;
                    }
                    paid.set(i,ok);
                }
                if(stop%10000000==0)System.err.printf("pass %d through %d missed %d recovered %d seconds %.2f%n",w,stop,misses,recovered,(System.nanoTime()-start)/1e9);
            }
            long wall=System.nanoTime()-start;
            if(w==1 && n==100000000) {
                int seedId=Integer.getInteger("salt");
                var path=java.nio.file.Path.of("return-"+seedId+".bits");
                if(Boolean.getBoolean("record")){
                    java.nio.file.Files.write(path,paid.toByteArray());
                }else{
                    BitSet previous=BitSet.valueOf(java.nio.file.Files.readAllBytes(path));
                    previous.xor(paid);
                    System.err.println("differences "+previous.cardinality());
                    for(int id=previous.nextSetBit(0),j=0;id>=0 && j<20;id=previous.nextSetBit(id+1),j++)
                        System.err.println("changed "+id+" admitted="+paid.get(id));
                }
                for(int id:new int[]{92825345,99083107})System.err.println("probe "+id+" missedFirst="+firstMiss.get(id)+" served="+paid.get(id));
            }
            int live=paid.cardinality(),extra=0;
            require(live==n-misses);
            long last=time(n-1)+w*PERIOD;
            while(live<n){
                require(extra<n/100);
                if(gate.get(key(n+extra++),last))live++;
            }
            size=Math.max(size,Size.of(gate)); require(size<=cap);
            System.out.printf("%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%s,%d%n",
                    n,Long.getLong("salt"),side,every,w,firstMiss.cardinality(),recovered,misses,lost,
                    immediate,early,extra,live,size,slots,originalHash,all.fmt(),wall);
        }
    }
}
