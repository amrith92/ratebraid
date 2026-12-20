// Reconstruct the matched owner's ready windows outside the timed process.
// A distinct stripe is an opportunity for overlap, not a hardware event.
public final class StageDepth extends Affinity {
    static final int width=Integer.getInteger("depthWidth",8);
    static final int[] count=new int[W];
    static final long[] bits=new long[W], histogram=new long[width+1];
    static long calls;

    static void append(int j) {
        long h=Frontier.key(j);
        h=(h^(h>>>33))*0xff51afd7ed558ccdL;
        h=(h^(h>>>33))*0xc4ceb9fe1a85ec53L;
        int stripe=(int)(h^(h>>>33))&63;
        int owner=stripe&(W-1);
        bits[owner]|=1L<<stripe;
        calls++;
        if(++count[owner]==width)flush(owner);
    }
    static void flush(int owner){
        if(count[owner]>0)histogram[Long.bitCount(bits[owner])]++;
        bits[owner]=0;
        count[owner]=0;
    }
    public static void main(String[] args){
        Frontier.seed=Integer.getInteger("depthSeed",4);
        if (width < 1 || width > 32) throw new IllegalArgumentException();
        for(int first=N;first<2*N;first+=STEP){
            for(int j=first;j<first+STEP;j++){
                append(j);
                if((j&31)==3)append(j);
                if((j&127)==20 && j<2*N-STEP)append(j-N+STEP);
            }
            for(int owner=0;owner<W;owner++)flush(owner);
        }
        if(calls!=103906172)throw new AssertionError();
        System.out.println("distinct_stripes,windows");
        for(int i=1;i<=width;i++)System.out.println(i+","+histogram[i]);
    }
}
