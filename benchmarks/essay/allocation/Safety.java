import java.util.*;
import java.util.concurrent.*;

/** Differential test against an eagerly updated exact token oracle. */
public final class Safety {
    static void require(boolean ok){if(!ok)throw new AssertionError();}
    public static void main(String[] args) throws Exception {
        Owner a=new Owner(0,"g","A",false,0,100,524288);
        require(a.admit(0,4,0)==-1);
        require(!a.install(0,"other 0 A 1 1 1"));
        require(!a.install(0,"g 0 B 1 1 1"));
        require(!a.install(0,"g 1 A 1 1 1"));
        require(a.install(0,"g 0 A 3000 2000 2000"));
        require(!a.install(0,"g 0 A 3000 2000 2000"));
        require(a.admit(0,5,0)==-1);
        for(int i=1;i<=100;i++)require(a.admit(0,4*i,0)==1);
        require(a.admit(0,404,0)==0);
        require(a.admit(0,404,1)==1);
        require(a.admit(0,404,0)==0);
        for(int i=102;i<=150;i++)require(a.admit(0,4*i,1)==1);
        require(a.admit(0,604,1)==0);
        require(a.admit(50,604,1)==-1);
        require(!a.install(50,"g 0 A 3000 2000 2000"));
        require(a.install(52,"g 1 A 3000 2000 2000"));
        require(a.admit(51,604,1)==-1);
        require(a.admit(52,4,0)==0);
        require(a.admit(52,604,1)==1);
        // A simultaneous race across two warehouses for one account.
        var pool=Executors.newFixedThreadPool(8);
        try {
            List<Callable<Integer>> ops=new ArrayList<>();
            for(int i=0;i<128;i++){int w=i%2;ops.add(()->a.admit(53,608,w));}
            int total=0;
            for(var v:pool.invokeAll(ops))total+=v.get();
            require(total==1);
        } finally {pool.shutdownNow();}
        int decisions=0;
        for(int worker=0;worker<4;worker++) {
            var b=new Owner(worker,"era","b",false,0,100,524288);
            var rng=new Random(1234+worker);
            int[] rates={0,0,0},bal={15000,10000,10000},max=bal.clone(),due=new int[4096];
            int valid=0,tenant=50000;
            for(int tick=0;tick<500;tick++){
                if(tick>0 && tick<=valid)for(int i=0;i<3;i++)bal[i]=Math.min(max[i],bal[i]+rates[i]);
                tenant=Math.min(50000,tenant+10000);
                if(tick%50==0 && tick!=150 || tick==167){
                    rates=new int[]{rng.nextInt(12001),rng.nextInt(8001),rng.nextInt(8001)};
                    valid=(tick/50+1)*50;
                    require(b.install(tick,"era "+tick/50+" b "+rates[0]+" "+rates[1]+" "+rates[2]));
                }
                for(int k=0;k<100;k++){
                    int id=rng.nextInt(4096),w=rng.nextInt(2);
                    int expected=tick>=valid?-1:
                        due[id]<=tick&&bal[0]>=100&&bal[1+w]>=100&&tenant>=100?1:0;
                    int got=b.admit(tick,(id+1L)*4+worker,w);
                    if(expected!=got) throw new AssertionError(worker+" "+tick+" "+k+" "+id+" "+expected+" "+got+" "+Arrays.toString(bal));
                    if(got==1){bal[0]-=100;bal[1+w]-=100;tenant-=100;due[id]=tick+100;}
                    decisions++;
                }
            }
        }
        System.out.println("Java authority, expiry, race, partial-spend and "+decisions+" oracle decisions passed");
    }
}
