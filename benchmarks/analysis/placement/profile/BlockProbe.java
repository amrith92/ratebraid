package io.ratebraid.core;

import java.util.Random;

// Replay one complete independent stripe selected before the run. Preserve
// global tick boundaries and every probe. No extrapolated time measurements.
public final class BlockProbe {
    static final int N=100_000_000, STEP=10000;
    static final long PERIOD=1+(1_000_000_000_000_000_000L-1)/11574;
    static final String[] names={"blocked","oldOffsets","words0","words8","words16","words24",
                                  "words32","words40","words48","words56"};
    static final class Lines {
        final int[] data=new int[1024];
        int n;
        void add(int line){
            for(int j=0;j<n;j++)if(data[j]==line)return;
            data[n++]=line;
        }
    }
    static final Lines headers=new Lines();
    static final Lines[] lines=new Lines[names.length];
    static final long[][] total=new long[2][names.length],one=new long[2][names.length];
    static final long[] checks=new long[2],sumHeads=new long[2];
    static long stores,paired,fifo,combined,rare;
    static boolean on,started;
    static long last;
    static PackedLedger p;
    static final PackedLedger.Plan plan=new PackedLedger.Plan();

    static void header(int line){if(on)headers.add(line);}
    static void fragment(int i){
        if(!on)return;
        lines[0].add(PackedLedger.blockShort(i)/64);
        lines[1].add(PackedLedger.shortAt(i)/64);
        for(int a=0;a<8;a++)lines[a+2].add(-1-((i*2+a*8)/64));
    }
    static void common(int i){
        lines[1].add(PackedLedger.longAt(i)/64);
        for(int a=0;a<8;a++)lines[a+2].add((i*8+a*8)/64);
    }
    static void wide(int i){
        if(!on)return;
        if((i&31)<30)lines[0].add(PackedLedger.blockLong(i)/64);
        else {
            lines[0].add(PackedLedger.blockHigh(i)/64);
            lines[0].add(PackedLedger.blockLow(i)/64);
        }
        common(i);
    }
    static void floor(int i){
        if(!on)return;
        lines[0].add(PackedLedger.blockHigh(i)/64);
        common(i);
    }
    static void store(int i,int next){
        if(!on)return;
        wide(i);fragment(i);
        stores++;
        if((i&31)<30)paired++;else rare++;
        if(next>=0){
            fifo++;
            int line=((next&31)<30?PackedLedger.blockLong(next):PackedLedger.blockHigh(next))/64;
            if((i&31)<30 && line==PackedLedger.blockLong(i)/64)combined++;
        }
    }

    static long key(int j){
        long x=0x9e3779b97f4a7c15L*4+j;
        x=(x^(x>>>30))*0xbf58476d1ce4e5b9L;
        x=(x^(x>>>27))*0x94d049bb133111ebL;
        return x^(x>>>31);
    }
    static void check(long h,long t,int kind){
        if((h&63)!=0)return;
        if(on){
            headers.n=0;
            for(Lines l:lines)l.n=0;
        }
        p.begin(false);
        if(started)p.advanceWall(t-last);
        last=t;started=true;
        long wait=p.ownedFixed(h,p.fixedAddress(h,0),p.fixedAddress(h,1),plan);
        if((wait==0)!=(kind==0))throw new AssertionError("decision");
        if(!on)return;
        checks[kind]++;sumHeads[kind]+=headers.n;
        for(int a=0;a<lines.length;a++){
            total[kind][a]+=lines[a].n;
            if(lines[a].n==1)one[kind][a]++;
        }
    }
    public static void main(String[] args)throws Exception{
        for(int i=0;i<lines.length;i++)lines[i]=new Lines();
        p=new PackedLedger(105000000/64,6,FixedPointQuota.ONE,true,0,0,11574,0,true,false,true,true,true,false,true);
        var f=PackedLedger.class.getDeclaredField("salts");f.setAccessible(true);
        var rng=new Random(92843);long[] salts=(long[])f.get(p);
        for(int i=0;i<salts.length;i++)salts[i]=rng.nextLong();
        for(int tick=0;tick<2*N;tick+=STEP){
            on=tick>=N;
            long t=tick*(PERIOD/N)+tick*(PERIOD%N)/N;
            for(int j=tick;j<tick+STEP;j++){
                long h=PrimitiveHotCache.mix(key(j));
                check(h,t,0);
                if(on && (j&31)==3)check(h,t,1);
                if(on && (j&127)==20 && j<2*N-STEP)check(PrimitiveHotCache.mix(key(j-N+STEP)),t,1);
            }
        }
        System.out.println("shape,layout,calls,header_lines,payload_lines,single_payload,stores,paired,split,fifo,combined");
        for(int kind=0;kind<2;kind++)for(int a=0;a<lines.length;a++){
            String counts=kind==0 && a==0?stores+","+paired+","+rare+","+fifo+","+combined:",,,,";
            System.out.println((kind==0?"grant":"denial")+","+names[a]+","+checks[kind]+","+sumHeads[kind]+","+
                 total[kind][a]+","+one[kind][a]+","+counts);
        }
    }
}
