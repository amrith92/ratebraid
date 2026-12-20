import io.ratebraid.core.*;
import java.util.*;

/** Controlled audit freshness, verification leakage and credential abuse on one live ledger. */
public final class PolicyReplay implements SurvivalAdmission.Authority {
    final HashSet<Long> verified = new HashSet<>();
    final HashSet<Long> eligible = new HashSet<>();
    final long[] keys=new long[500];
    final SurvivalAdmission.Ticket[] tickets=new SurvivalAdmission.Ticket[500];
    final byte[] out=new byte[500];
    final Scale.Gate ledger;
    int next;
    long now;
    PolicyReplay() {
        Scale.configure(100000000,86400);
        ledger=Scale.build("BLOCKED");
        for(next=0;next<Scale.n;next++)if(!ledger.take(Scale.key(next),0))throw new AssertionError(next);
    }
    public boolean verified(long k,long t) {return verified.contains(k);}
    public boolean eligibleNewcomer(long k,long t){return eligible.contains(k);}
    SurvivalAdmission create(int seed) {
        var primary=new SurvivalAdmission.Lane(90,1000000,
            new DebtPlan(104500000,Scale.period,1_000_000_000,new DebtPlan.Cohort(100000000,Scale.period)));
        var newcomers=new SurvivalAdmission.Lane(10,1000000,new DebtPlan(500000,Scale.period,1_000_000_000));
        var config=new SurvivalAdmission.Policy(105000000,0,primary,newcomers,85,500,128,1000000,500000000);
        return new SurvivalAdmission(config,this,(k,t)->ledger.take(k,t)?0:1,now,new SplittableRandom(seed));
    }
    void run(int compromised,String mode,int fraud, int seed) {
        // Distinct key ranges and disjoint policies per arm. Actual aggregate
        // new grants over all arms stay below the physical shared headroom.
        var g=create(seed);
        int m=mode.equals("lagged")?0:compromised;
        // Explicit sensitivity analysis. Class proportions are supplied to
        // the synthetic report. This harness does not estimate them in production.
        if(!mode.equals("absent"))g.update(new SurvivalAdmission.Audit(now,
            85*100,(85+m)*100,15*100,(415-m)*100),now);
        int vg=0,og=0,badV=0,badOpen=0,badTicket=0,goodTicket=0,count=0;
        for(int r=0;r<128;r++){
            now+=1_000_000;
            verified.clear();eligible.clear();Arrays.fill(tickets,null);
            for(int i=0;i<500;i++){
                long key=keys[i]=Scale.key(next++);
                boolean v=i<compromised || i>=415;
                if(v) verified.add(key);
                else if(Long.remainderUnsigned(Scale.mix(key+17803),100)<(i>=400?80:fraud)) {
                    eligible.add(key);tickets[i]=g.issue(key,now);
                }
            }
            if(verified.size()!=85+compromised)throw new AssertionError("class split");
            int total=g.admit(keys,tickets,out,500,now);
            if(total>100)throw new AssertionError("overshoot");
            count+=total;
            for(int i=0;i<500;i++){
                if(out[i]==ReadyAdmission.KEY_LIMIT)throw new AssertionError("storage coupling");
                if(out[i]!=ReadyAdmission.GRANTED)continue;
                if(ledger.take(keys[i],now))throw new AssertionError("repeat");
                if(i>=415)vg++;
                else if(i>=400)og++;
                else if(i<compromised)badV++;
                else badOpen++;
                if(tickets[i]!=null){
                    if(i>=400)goodTicket++;else badTicket++;
                }
            }
        }
        var state=g.state(now);
        if(count!=vg+og+badV+badOpen || goodTicket+badTicket!=state.redeemed()
                || count!=state.ordinary().live()-Scale.n+state.newcomers().live())throw new AssertionError("account");
        System.out.printf(Locale.ROOT,"%d,%s,%d,%b,128,%d,%d,%d,%d,%d,%d,%d,%d%n",
            compromised,mode,fraud,state.prioritizingVerified(),vg,og,badV,badOpen,
            goodTicket,badTicket,state.issued(),count);
    }
    public static void main(String[] args){
        var trial=new PolicyReplay();
        System.out.println("compromised,audit,botEligibilityPct,priority,sets,verifiedGood,openGood,verifiedBad,openBad,goodTickets,badTickets,issued,grants");
        int seed=2753;
        for(int m:new int[]{0,10,40,71,90,200,320,340,360,400}){
            for(String mode:new String[]{"current","lagged","absent"})trial.run(m,mode,1,seed++);
            for(int fraud:new int[]{0,10,50,100})trial.run(m,"current",fraud,seed++);
        }
    }
}
