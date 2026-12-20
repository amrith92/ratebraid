import io.ratebraid.core.*;
import java.util.*;

/** Conditional audit experiment. Unique principals, sufficient slots, no hardware timing. */
public final class AuditTrial implements SurvivalAdmission.Authority {
    static final boolean COMPARE=Boolean.getBoolean("compare");
    static int seed;
    static final int SETS=128;
    static final int[] ATTACK={0,0,40,200,340,360,400,400,0,0};
    final int floor,missing,leak;
    final boolean manual;
    int m,next;
    long now;
    final long[] keys=new long[500];
    final byte[] result=new byte[500];
    final SurvivalAdmission.Ticket[] tickets=new SurvivalAdmission.Ticket[500];
    final List<OutcomeAudit.Sample> samples=new ArrayList<>();
    final OutcomeAudit audit;
    final SurvivalAdmission gate;
    long commits;
    AuditTrial(int floor,int missing,int leak,boolean manual){
        this.floor=floor;this.missing=missing;this.leak=leak;this.manual=manual;
        var ordinary=new SurvivalAdmission.Lane(90,1_000_000,new DebtPlan(1200000,10_000_000_000L,1_000_000_000));
        var fresh=new SurvivalAdmission.Lane(10,1_000_000,new DebtPlan(200000,10_000_000_000L,1_000_000_000));
        var p=new SurvivalAdmission.Policy(1400000,0,ordinary,fresh,85,500,128,1_000_000,400_000_000);
        audit=manual?null:new OutcomeAudit(4,30000,samples::add,new SplittableRandom(91+seed));
        ReadyAdmission.KeyGate ledger=(k,t)->{commits++;return 0;};
        var rng=new SplittableRandom(51+seed);
        gate=floor<0?SurvivalAdmission.adaptive(p,this,ledger,0,rng,15,audit)
            :new SurvivalAdmission(p,this,ledger,0,rng,floor,audit);
    }
    public boolean verified(long k,long t){return k%500<m || k%500>=415;}
    public boolean eligibleNewcomer(long k,long t){return !verified(k,t) &&
            Long.remainderUnsigned(Scale.mix(k+17803),100)<(k%500>=400?80:leak);}
    void window(int idx){
        m=ATTACK[idx];
        if(manual){
            int old=ATTACK[Math.max(0,idx-1)];
            gate.update(new SurvivalAdmission.Audit(now,85*32,(85+old)*32,15*32,(415-old)*32),now);
        }
        int used=gate.openFloorPercent(now);
        boolean priority=gate.state(now).prioritizingVerified();
        int vg=0,og=0,tg=0,tb=0,unaided=0,goodPass=0,badPass=0,deniedLabels=0,total=0;
        for(int set=0;set<SETS;set++){
            now+=1_000_000;
            for(int j=0;j<500;j++){
                long k=keys[j]=next++;
                boolean pass=eligibleNewcomer(k,now);
                if(pass){if(j>=400)goodPass++;else badPass++;}
                tickets[j]=pass?gate.issue(k,now):null;
            }
            total+=gate.admit(keys,tickets,result,500,now);
            for(int i=0;i<500;i++)if(result[i]==ReadyAdmission.GRANTED){
                if(i>=415)vg++;
                else if(i>=400){og++;if(tickets[i]==null)unaided++;}
                if(tickets[i]!=null){if(i>=400)tg++;else tb++;}
            }
            // Deliberately censor labels for bad verified and good open applicants.
            for(var s:samples){
                int rank=(int)(s.principal()%500);
                if(result[rank]!=ReadyAdmission.GRANTED)deniedLabels++;
                boolean good=rank>=400;
                if((rank<m || rank>=400 && rank<415) &&
                        Long.remainderUnsigned(Scale.mix(s.principal()+200),100)<missing)continue;
                if(!audit.resolve(s,good))throw new AssertionError("audit replay");
            }
            samples.clear();
        }
        var r=manual?null:gate.closeAudit(now);
        var state=gate.state(now);
        if(commits!=state.ordinary().live()+state.newcomers().live() || total>SETS*100 ||
                tg+tb>10*SETS || vg+og>total || unaided+tg!=og)throw new AssertionError();
        System.out.print((manual?"raw":"sampled")+","+floor+","+missing+","+leak+","+idx+","+m+","+priority);
        for(long v:new long[]{total,vg,og,unaided,tg,tb,goodPass,badPass,r==null?0:r.sampled(),
                r==null?0:r.missing(),deniedLabels,r==null?0:r.decision().verifiedTotal(),
                r==null?0:r.decision().openTotal(),r==null?0:r.tickets()})System.out.print(","+v);
        if(COMPARE)System.out.print(","+seed+","+used);
        System.out.println();
    }
    public static void main(String[] args){
        System.out.println("audit,floor,censor,leak,window,compromised,priority,grants,vg,og,unaided,goodTickets,badTickets,goodEligible,badEligible,samples,missing,denialSamples,vSamples,oSamples,tSamples"+(COMPARE?",seed,used":""));
        if(COMPARE){
            for(seed=0;seed<8;seed++)for(int leak:new int[]{1,10})for(int missing:new int[]{0,50})
                for(int floor:new int[]{0,10,-1}){
                    var a=new AuditTrial(floor,missing,leak,false);
                    for(int i=0;i<ATTACK.length;i++)a.window(i);
                }
            return;
        }
        for(int leak:new int[]{1,10})for(int arm=0;arm<4;arm++){
            var a=new AuditTrial(arm<2?0:10,arm==3?50:0,leak,arm==0);
            for(int i=0;i<ATTACK.length;i++)a.window(i);
        }
    }
}
