package io.ratebraid.core;

import io.ratebraid.core.policy.LimitPolicy;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/** Absolute arrival times, no expiration, all queued work is drained. */
public final class OpenPairs {
    static { System.loadLibrary("pin"); }
    private static native int pin(int cpu);
    static final class Trace {
        long start, acquired, wait, held;
        void begin() { start = System.nanoTime(); }
        void enter() { acquired = System.nanoTime(); wait = acquired - start; }
        void leave() { held = System.nanoTime() - acquired; }
    }
    static final ThreadLocal<Trace> CLOCK = ThreadLocal.withInitial(Trace::new);
    // Read the calling thread's own Linux accounting outside the service loop.
    // Missing or disabled scheduler statistics are not evidence of zero stalls.
    static long[] scheduler() {
        try {
            String[] s=java.nio.file.Files.readString(java.nio.file.Path.of("/proc/thread-self/schedstat"))
                    .trim().split(" +");
            return new long[]{Long.parseLong(s[0]),Long.parseLong(s[1]),Long.parseLong(s[2])};
        } catch (Exception absent) {
            return new long[]{-1,-1,-1};
        }
    }
    static final class Run {
        final String arm, shape, mode;
        final int n, rate, seed;
        final int[] cpu;
        final long[] keys, due, queue, service, total, wait, hold;
        final boolean[] ok;
        final boolean escrow, resident, burst, skew;
        volatile long origin;
        Run(String[] args) {
            arm=args[0]; mode=args[1]; shape=args[2];
            rate=Integer.parseInt(args[3]); seed=Integer.parseInt(args[4]);
            cpu=Arrays.stream(args[5].split(",")).mapToInt(Integer::parseInt).toArray();
            n=Integer.parseInt(args[6]);
            if (n%40!=0 || rate<=0) throw new IllegalArgumentException();
            keys=new long[n]; due=new long[n]; queue=new long[n]; service=new long[n];
            total=new long[n]; wait=new long[n]; hold=new long[n]; ok=new boolean[n];
            escrow=mode.startsWith("escrow");
            resident=shape.equals("resident"); burst=shape.equals("burst");
            skew=shape.equals("skew");
            // Generate keys before timing. Each worker gets a disjoint range.
            for (int w=0;w<4;w++) {
                long key=((long)seed*4+w)<<32;
                for (int j=0;j<n/4;j++) {
                    int i=w*(n/4)+j;
                    if (resident) keys[i]=key+(j&1023);
                    else if (j%10==9) keys[i]=keys[i-1];
                    else {
                        do {
                            key++;
                        } while (skew && ((PrimitiveHotCache.mix(key)>>>5)&1)!=(j<n/8?0:1));
                        keys[i]=key;
                    }
                    long t=(4L*j+w)*1_000_000_000L/rate;
                    due[i]=burst ? t/8_000_000L*8_000_000L+t%8_000_000L/4 : t;
                }
            }
        }

        void run(int length, boolean measured) throws Exception {
            var builder=RatebraidLimiter.builder().withPolicies(List.of()).withMaxPolicies(2)
                    .withShardCapacity(22528).withSketch(4,512);
            if (arm.endsWith("adaptive")) builder.withAdaptiveSegmentedExactMemory(48704,6144,16);
            else builder.withSegmentedExactMemory(48704,6144,16);
            if (escrow) builder.withIncrementalPairEscrow(4);
            var limiter=builder.build();
            var root=limiter.bindPinned(new LimitPolicy("route",10_000_000,1_000_000,60),0);
            var user=limiter.bind(new LimitPolicy("account",resident ? 100000 : 32,resident ? 100000 : 1,60));
            var barrier=new CyclicBarrier(4,()->origin=System.nanoTime()+5_000_000L);
            long[][] usage=new long[4][3];
            var jobs=new java.util.ArrayList<FutureTask<Void>>();
            for (int w=0;w<4;w++) {
                int id=w;
                var task=new FutureTask<Void>(()->{
                    int c=cpu[id%cpu.length];
                    if(pin(c)!=c) throw new AssertionError("worker affinity");
                    var trace=CLOCK.get();
                    var batch=escrow ? limiter.newBatch(mode.equals("escrow2")? id%2 : id) : limiter.newBatch();
                    barrier.await(10,TimeUnit.SECONDS);
                    long[] prior=scheduler();
                    for(int j=0;j<length/4;j++) {
                        int i=id*(n/4)+j;
                        long at=origin+(measured?due[i]:0);
                        long now;
                        while ((now=System.nanoTime())-at<0) Thread.onSpinWait();
                        batch.add(root,0);
                        batch.add(user,keys[i]);
                        boolean yes=batch.checkNanos(now)==0;
                        long end=System.nanoTime();
                        ok[i]=yes;
                        service[i]=end-now; queue[i]=now-at; total[i]=end-at;
                        wait[i]=trace.wait; hold[i]=trace.held;
                        if (yes && !resident && j%10==9 && ok[i-1]
                                && end-(origin+(measured?due[i-1]:0)+queue[i-1])<31_250_000L)
                            throw new AssertionError("retry before refill");
                        if (resident && !yes) throw new AssertionError("funded request denied");
                    }
                    long[] post=scheduler();
                    for (int z=0;z<3;z++)
                        usage[id][z]=post[z]<0 || prior[z]<0 ? -1 : post[z]-prior[z];
                    return null;
                });
                jobs.add(task);
                var thread=new Thread(task,"offer-"+id);
                thread.setDaemon(true);
                thread.start();
            }
            for (var job:jobs) job.get(40,TimeUnit.SECONDS);
            if (!measured) return;
            long[] grants=new long[n], denials=new long[n];
            int g=0,d=0,onTime=0,retries=0;
            long elapsed=0;
            for (int i=0;i<n;i++) {
                if (total[i]!=queue[i]+service[i] || queue[i]<0 || service[i]<0) throw new AssertionError();
                if (ok[i]) {
                    grants[g++]=total[i];
                    if (!resident && i%10==9) retries++;
                    if (total[i]<=100_000) onTime++;
                } else denials[d++]=total[i];
                elapsed=Math.max(elapsed,due[i]+total[i]);
            }
            long[] cpuStats=new long[3];
            for (var u:usage) for (int z=0;z<3;z++)
                cpuStats[z]=cpuStats[z]<0 || u[z]<0 ? -1 : cpuStats[z]+u[z];
            System.out.println(String.join(",",arm,mode,shape,""+rate,""+seed,""+n,""+g,""+d,""+retries,
                    ""+onTime,""+elapsed,q(queue,n),q(service,n),q(total,n),q(grants,g),q(denials,d),
                    q(wait,n),q(hold,n),""+cpuStats[0],""+cpuStats[1],""+cpuStats[2]));
        }
    }
    static String q(long[] a,int n) {
        if(n==0) return "0,0,0";
        Arrays.sort(a,0,n);
        return a[(n*500-1)/1000]+","+a[(n*990-1)/1000]+","+a[(n*999-1)/1000];
    }
    public static void main(String[] args) throws Exception {
        var run=new Run(args);
        for(int i=0;i<Integer.getInteger("warm",5);i++) run.run(Math.min(run.n,64000),false);
        run.run(run.n,true);
    }
}
