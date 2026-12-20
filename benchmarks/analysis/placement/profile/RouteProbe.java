package io.ratebraid.core;

import java.util.Random;

// Reproduce one whole stripe over repeated turnovers. The same horizon is
// used for the two layouts. Count distinct header and payload lines per call.
public final class RouteProbe {
    static final int N=100_000_000, STEP=10000;
    static final long PERIOD=1+(1_000_000_000_000_000_000L-1)/11574;
    static final boolean routed=Boolean.getBoolean("routed");
    static final class Lines {
        final int[] data=new int[1024];
        int n;
        void add(int line){
            for(int j=0;j<n;j++)if(data[j]==line)return;
            data[n++]=line;
        }
    }
    static final Lines headers=new Lines(),payload=new Lines();
    static final long[] calls=new long[2],heads=new long[2],rows=new long[2],single=new long[2];
    static final int[] end=new int[(((105000000/64+31)/32)+511)/512];
    static long examined,bounded;
    static long skip,reserveScans,retired,last;
    static boolean started;
    static PackedLedger ledger;
    static final PackedLedger.Plan plan=new PackedLedger.Plan();

    static void header(int line){headers.add(line);}
    static void fragment(int i){payload.add(PackedLedger.blockShort(i)/64);}
    static void floor(int i){payload.add(PackedLedger.blockHigh(i)/64);}
    static void wide(int i){
        if((i&31)<30)payload.add(PackedLedger.blockLong(i)/64);
        else {floor(i);payload.add(PackedLedger.blockLow(i)/64);}
    }
    static void store(int i,int next){wide(i);fragment(i);}
    static long when(int tick){return tick*(PERIOD/N)+tick*(PERIOD%N)/N;}
    static void check(long h,long t,long expected){
        if((h&63)!=0)return;
        headers.n=payload.n=0;
        ledger.begin(false);
        if(started)ledger.advanceWall(t-last);
        last=t;started=true;
        long wait=ledger.ownedFixed(h,ledger.fixedAddress(h,0),ledger.fixedAddress(h,1),plan);
        if(wait!=expected)throw new AssertionError("retry "+wait+" expected "+expected+" at "+t);
        int kind=expected==0?0:1;
        calls[kind]++;heads[kind]+=headers.n;rows[kind]+=payload.n;
        if(headers.n==1)single[kind]++;
    }

    public static void main(String[] args)throws Exception{
        ledger=new PackedLedger(105000000/64,6,FixedPointQuota.ONE,true,0,0,11574,0,true,false,true,true,true,false,true,routed);
        var f=PackedLedger.class.getDeclaredField("salts");f.setAccessible(true);
        var rng=new Random(92843);long[] salts=(long[])f.get(ledger);
        for(int i=0;i<salts.length;i++)salts[i]=rng.nextLong();
        System.out.println("mode,epoch,grants,probes,grant_headers,grant_payload,probe_headers,probe_payload,single_grant,single_probe,skip,retired,reserve_scans,reserve_writes,full,scan_rows,bounded_rows");
        for(int epoch=0;epoch<=5;epoch++){
            calls[0]=calls[1]=heads[0]=heads[1]=rows[0]=rows[1]=single[0]=single[1]=0;
            skip=reserveScans=retired=examined=bounded=0;
            long before=ledger.reserveWrites;
            for(int tick=epoch*N;tick<(epoch+1)*N;tick+=STEP){
                long t=when(tick);
                for(int j=tick;j<tick+STEP;j++){
                    long h=PrimitiveHotCache.mix(BlockProbe.key(j));
                    check(h,t,0);
                    if(epoch>0 && (j&31)==3)check(h,t,PERIOD);
                    if(epoch>0 && (j&127)==20 && j<(epoch+1)*N-STEP){
                        check(PrimitiveHotCache.mix(BlockProbe.key(j-N+STEP)),t,when(tick+STEP)-t);
                    }
                }
            }
            System.out.println((routed?"ROUTED":"BLOCKED")+","+epoch+","+calls[0]+","+calls[1]+","+heads[0]+","+rows[0]+","+heads[1]+","+rows[1]+","+single[0]+","+single[1]+","+skip+","+retired+","+reserveScans+","+(ledger.reserveWrites-before)+","+ledger.reserveFull+","+examined+","+bounded);
        }
    }
}
