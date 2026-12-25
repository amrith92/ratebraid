package bench;
import io.ratebraid.core.TestSalts;
import java.util.List;

/** Identical inputs and placement streams in two separate JVMs per round. */
public class Run {
    static int round, position;
    static void replay(Matched.Input data) throws Exception {
        TestSalts.reset(5000 + round);
        Matched.measure(data, "combined", round, position);
    }
    public static void main(String[] args) throws Exception {
        round=Integer.parseInt(args[0]);
        position=Integer.parseInt(args[1]);
        Matched.header();
        for(String name : List.of("churn","returning")) {
            var w=Workload.load(name);
            for(int i=0;i<4;i++) Matched.warm(new Matched.Input(w,null,16384,false),"combined");
        }
        for(String name : List.of("churn","returning","flash","hot-route","stock")) {
            var w=Workload.load(name);
            replay(new Matched.Input(w,null,16384,false));
            if(name.equals("returning")) {
                var larger=new Workload("returning-sized",w.policy(),w.time(),w.tenant(),w.account(),w.tenants(),w.accounts());
                replay(new Matched.Input(larger,null,65536,false));
            }
        }
        replay(Matched.population());
        for(String name: List.of("cluster006","cluster001","cluster002","cluster003")) {
            var w=Workload.load(name);
            replay(new Matched.Input(w,null,16384,false));
            var tight=new Workload(name+"-tight",Workload.policy(500,50,1,1),w.time(),w.tenant(),w.account(),w.tenants(),w.accounts());
            replay(new Matched.Input(tight,null,16384,false));
        }
    }
}
