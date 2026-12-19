import io.ratebraid.core.RatebraidLimiter;
import io.ratebraid.core.policy.LimitPolicy;

public class Cadence {
    public static void main(String[] args) {
        int slots = 112000;
        System.out.println("mode,spacing_ms,second,new_offers,new_ok,return_offers,return_ok,unsafe");
        for (int spacing : new int[]{8,9,11}) {
            for (String mode : args.length == 0 ? new String[]{"hybrid","packed","grace","half","whole"} : args) {
                var g=mode.equals("hybrid") ? RatebraidLimiter.builder().withExactLedger(slots).withSketch(4,2048).build() :
                        RatebraidLimiter.builder().withPackedLedger(slots,0,switch(mode) {case "grace" -> 25;case "half" -> 50;case "whole" -> 100; default -> mode.startsWith("history") ? 50 : 0;},mode.startsWith("history") ? Integer.parseInt(mode.substring(7)) : 0).build();
                var b=g.bind(new LimitPolicy("c",1,1,1));
                int id=10000;
                for (int epoch=0;epoch<16;epoch++) {
                    int n=epoch>=5 && epoch<9 ? 24000:12000;
                    int ok=0,ret=0,offered=0,unsafe=0;
                    for(int phase=0;phase<8;phase++){
                        int step=epoch*8+phase;
                        long now=125000000L*step;
                        for(int i=0;i<n;i++){
                            long k=Frontier.key(id++);
                            if(b.checkNanos(k,now)==0){
                                ok++;
                                if(b.checkNanos(k,now)==0)unsafe++;
                            }
                        }
                        for(int j=step%spacing;j<4096;j+=spacing){
                            long k=Frontier.key(j);
                            offered++;
                            if(b.checkNanos(k,now)==0){
                                ret++;
                                if(b.checkNanos(k,now)==0)unsafe++;
                            }
                        }
                    }
                    if(unsafe!=0)throw new AssertionError();
                    System.out.printf("%s,%d,%d,%d,%d,%d,%d,%d%n",mode,spacing*125,epoch,n*8,ok,offered,ret,unsafe);
                }
            }
        }
    }
}
