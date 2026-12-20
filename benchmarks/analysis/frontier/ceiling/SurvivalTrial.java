import io.ratebraid.core.*;
import java.util.*;

/** Server evidence for one set, generated independently of admission outcomes. */
final class SurvivalTrial implements SurvivalAdmission.Authority {
    static final int WIDTH=QueueTrial.WIDTH;
    static final long HORIZON=71_000_000_000L;
    final SurvivalAdmission gate;
    final SurvivalAdmission.Ticket[] proof=new SurvivalAdmission.Ticket[WIDTH];
    final QueueTrial.Box box;
    int n;
    long issuing;
    SurvivalTrial(int owner,int live,QueueTrial.Box b) {
        box=b;
        int slots=Scale.slots/2;
        var ordinary=new SurvivalAdmission.Lane(45,1_000_000,
                new DebtPlan(slots-350000,Scale.period,HORIZON,new DebtPlan.Cohort(live,Scale.period)));
        var newcomer=new SurvivalAdmission.Lane(5,1_000_000,
                new DebtPlan(350000,Scale.period,HORIZON));
        var policy=new SurvivalAdmission.Policy(slots,0,ordinary,newcomer,
                Integer.getInteger("reserve",85),WIDTH,64,1_000_000,120_000_000_000L);
        gate=new SurvivalAdmission(policy,this,QueueTrial.ledger::checkNanos,0,new SplittableRandom(17+owner));
        // Independent synthetic audit for the stationary population.
        gate.update(new SurvivalAdmission.Audit(0,1700,1700,30,830),0);
        System.err.printf("owner=%d initial=%d slots=%d%n",owner,live,slots);
    }
    public boolean verified(long k,long t) {
        for(int j=0;j<n;j++)if(box.keys[j]==k)return box.trusted[j];
        throw new AssertionError("unmapped principal");
    }
    public boolean eligibleNewcomer(long k,long t){return issuing==k;}
    int admit(int head,int size,long t) {
        n=size;
        for(int j=0;j<size;j++){
            proof[j]=null;
            int rank=box.logical[(head+j)&(QueueTrial.CAP-1)]%500;
            if(rank>=415)continue;
            // A simulated independent credential check passes 80% of legitimate
            // newcomers and approximately 1% of bots. No score reaches the guard.
            if(Long.remainderUnsigned(Scale.mix(box.keys[j]+17803),100)<(rank>=400?80:1)){
                issuing=box.keys[j];
                proof[j]=gate.issue(issuing,t);
                if(proof[j]!=null)box.issued++;
            }
        }
        int granted=gate.admit(box.keys,proof,box.result,n,t);
        for(int j=0;j<size;j++){
            if(box.result[j]==SurvivalAdmission.DEBT_LIMIT)box.debtDenied++;
            if(proof[j]!=null && box.result[j]==1){
                if(box.logical[(head+j)&(QueueTrial.CAP-1)]%500>=400)box.goodTickets++;
                else box.badTickets++;
            }
        }
        return granted;
    }
}
