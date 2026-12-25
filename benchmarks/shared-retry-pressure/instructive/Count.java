package bench;
import io.ratebraid.core.TestSalts;
public final class Count {
    public static void main(String[] args) throws Exception {
        System.out.println("arm,case,offers,grants,lookups,lookupSteps,appendSteps,borrows");
        for(String name : new String[]{"churn","returning"}) {
            long accepted=0;
            long[] visits=io.ratebraid.core.CountVisits.totals;
            java.util.Arrays.fill(visits,0);
            var w=Workload.load(name);
            for(int i=0;i<10;i++) {
                TestSalts.reset(5001+i);
                var gate=Matched.open(new Matched.Input(w,null,16384,false),"combined");
                for(int j=0;j<w.size();j++) if(gate.admit(w.time()[j],w.tenant()[j],w.account()[j])) accepted++;
            }
            System.out.printf("%s,%s,%d,%d,%d,%d,%d,%d%n",args[0],name,w.size()*10,accepted,
                    visits[0],visits[1],visits[2],visits[3]);
        }
    }
}
