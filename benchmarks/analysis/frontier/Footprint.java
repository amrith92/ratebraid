/** Independent retained-size check with small fixed TLABs, without the trace arrays. */
public final class Footprint {
    public static void main(String[] args) {
        int n=Integer.parseInt(args[1]), sec=Integer.parseInt(args[2]);
        Scale.configure(n,sec);
        long ignored=Scale.used();
        long before=Scale.used();
        Scale.gate=Scale.build(args[0]);
        int count=switch(args[0]) {
            case "map","lru","bucket" -> n;
            default -> 1;
        };
        for(int i=0;i<count;i++) Scale.gate.take(Scale.key(i),Scale.time(i));
        long bytes=Scale.used()-before;
        System.out.println(args[0]+","+n+","+sec+","+count+","+bytes);
    }
}
