package io.ratebraid.stress;

import io.ratebraid.core.OwnerMailbox;
import org.openjdk.jcstress.annotations.*;
import org.openjdk.jcstress.infra.results.II_Result;

/** Registration is published before any offer. The mailbox alone publishes payloads. */
@JCStressTest
@Outcome(id = "0, 0", expect = Expect.ACCEPTABLE, desc = "No registration overlap")
@Outcome(id = {"1, 0","1, 1"}, expect = Expect.ACCEPTABLE, desc = "One accepted, none or one drained")
@Outcome(id = {"2, 1","2, 2"}, expect = Expect.ACCEPTABLE_INTERESTING, desc = "Slot reuse after release")
@Outcome(expect = Expect.FORBIDDEN, desc = "Torn payload, duplicate, overwrite or impossible count")
@State
public class MailboxPublication {
    volatile Thread consumer;
    volatile OwnerMailbox mailbox;

    @Actor
    public void producer(II_Result result) {
        for(int i=0;i<64 && consumer==null;i++)Thread.onSpinWait();
        if(consumer==null)return;
        var q=new OwnerMailbox(Thread.currentThread(),consumer,1,50);
        mailbox=q;
        if(!q.offer(1,-1,10)){result.r1=-1;return;}
        result.r1=q.offer(2,-2,20)?2:1;
    }

    @Actor
    public void reader(II_Result result) {
        var batch=new OwnerMailbox.Batch(1);
        consumer=Thread.currentThread();
        for(int i=0;i<256 && mailbox==null;i++)Thread.onSpinWait();
        var q=mailbox;
        if(q==null)return;
        int count=0;
        for(int j=0;j<8;j++){
            if(q.drain(batch,60)==0)continue;
            count++;
            if(batch.ids[0]!=count || batch.keys[0]!=-count || batch.times[0]!=count*10
                    || batch.expired(0)!=(count==1)){
                result.r2=-1;return;
            }
        }
        result.r2=count;
    }
}
