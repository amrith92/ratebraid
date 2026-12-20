import io.ratebraid.core.OwnedAdmission;

// The 1M-slot unit-test fixture cannot represent a 43-bit suffix in every
// stripe. Use the full geometry, concentrating pressure on owner zero.
public final class BlockWindows extends Affinity {
    static final long[] next={0,1,2};

    static long keyFor(int lane) {
        for(;;){
            long key=next[lane];
            next[lane]+=3;
            long x=(key^(key>>>33))*0xff51afd7ed558ccdL;
            x=(x^(x>>>33))*0xc4ceb9fe1a85ec53L;
            if(((x^(x>>>33))&63)==4*lane)return key;
        }
    }

    public static void main(String[] args)throws Exception {
        threads[0]=Thread.currentThread();
        for(int i=1;i<W;i++)threads[i]=new Thread();
        init("WORDS");
        OwnedAdmission scalar=owned;
        init("BLOCKED");
        long[] keys=new long[32],times=keys.clone(),wait=keys.clone();
        long now=Long.MAX_VALUE-PERIOD/3;
        long grants=0,denials=0,recovered=0;
        for(int tick=0;tick<900000;tick++){
            boolean three=(tick&1)==0;
            int n=three?3:1+((tick>>>1)&31);
            if(tick==700000)now+=2*PERIOD;
            for(int j=0;j<n;j++){
                now+=PERIOD/6_000_000;
                keys[j]=(j!=0 && (tick+j)%19==0)?keys[j-1]:keyFor((tick+j)%3);
                times[j]=j==1 && tick%13==0?now-PERIOD/9:now;
            }
            if(three)owned.checkThreeNanos(keys,times,wait,0);
            else owned.checkStagedNanos(keys,times,wait,n);
            for(int j=0;j<n;j++){
                if(wait[j]!=scalar.checkNanos(keys[j],times[j]))throw new AssertionError("retry "+tick);
                if(wait[j]==0){
                    grants++;
                    if(tick>=700000)recovered++;
                } else denials++;
            }
        }
        long spills=0,full=0;
        for(Object stripe:(Object[])RouteTrace.field(owned,"shards")){
            Object p=RouteTrace.field(stripe,"packed");
            spills+=((Number)RouteTrace.field(p,"reserveWrites")).longValue();
            full+=((Number)RouteTrace.field(p,"reserveFull")).longValue();
        }
        if(spills==0 || full==0 || recovered<1_000_000 || denials==0)throw new AssertionError();
        System.out.println("comparisons,grants,denials,reserve_writes,reserve_full,grants_after_gap");
        System.out.println((grants+denials)+","+grants+","+denials+","+spills+","+full+","+recovered);
    }
}
