package bench;

import io.ratebraid.core.TestSalts;
import java.util.List;

/** After matrix.sh. Control for footprint and recovery only, with fixed engine order. */
public class CheckFootprint {
    public static void main(String[] args) throws Exception {
        int round = Integer.parseInt(args[0]);
        var w = Workload.load("returning");
        var inputs = List.of(new Matched.Input(w, null, 16384, false),
                new Matched.Input(w, null, 65536, false), Matched.population());
        Matched.header();
        for (var data : inputs) {
            for (var arm : List.of("shared", "combined")) {
                TestSalts.reset(5000 + round);
                Matched.measure(data, arm, round, arm.equals("shared") ? 1 : 2);
            }
        }
    }
}
