package io.ratebraid.core;

import io.ratebraid.core.policy.LimitPolicy;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

public final class SplitCheck {
    public static void main(String[] args) {
        for(boolean escrow:new boolean[]{false,true}) {
            for(boolean adaptive:new boolean[]{false,true}) {
                var clock=new AtomicLong();
                var b=RatebraidLimiter.builder().withPolicies(List.of()).withMaxPolicies(2).withSliceWindow(java.time.Duration.ofSeconds(60))
                        .withShardCapacity(16).withSketch(1,1).withEscrowClock(clock::get);
                if (adaptive) b.withAdaptiveSegmentedExactMemory(4,4,4);
                else b.withSegmentedExactMemory(4,4,4);
                if(escrow) b.withIncrementalPairEscrow(2);
                var l=b.build();
                var a=l.bind(new LimitPolicy("a",1,1,60));
                var r=l.bindPinned(new LimitPolicy("r",12,12,60),0);
                int paid=0;
                for(int step=0;step<12;step++) {
                    long now=clock.addAndGet(1_000_000_000L);
                    int grants=0;
                    for(int i=0;i<192;i++) {
                        int key=step*256+1+(i%24);
                        var batch=escrow?l.newBatch(i%2):l.newBatch();
                        if(i%2==0) { batch.add(a,key); batch.add(r,0); }
                        else { batch.add(r,0); batch.add(a,key); }
                        if(batch.checkNanos(now)==0) {
                            if(i>=24) throw new AssertionError("duplicate");
                            grants++;
                            paid++;
                        }
                        if(l.sketchEstimate(1)!=paid) throw new AssertionError("observed "+l.sketchEstimate(1)+" expected "+paid+" step "+step+" "+i);
                    }
                    if(grants==0 || grants>12) throw new AssertionError("no grants or overspend");
                    while(grants<13 && r.checkNanos(0,now)==0) grants++;
                    if(grants!=12) throw new AssertionError("partial debit");
                }
                long end=clock.addAndGet(1_000_000_000L);
                l.reclaimSharedExactMemory(end,64);
                if(l.availableSharedExactPages()!=1) throw new AssertionError("page leak");
                System.out.println("escrow="+escrow+" adaptive="+adaptive+" counted="+paid);
            }
        }
    }
}
