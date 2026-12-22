import java.lang.reflect.*;
import java.util.*;

/** Read-only snapshot of the compacting stripe on refused first offers. */
final class Explain extends Study {
    static Object field(Object obj, String name) throws Exception {
        Field f = (obj.getClass().getSimpleName().equals("RetryStripe") ? obj.getClass().getSuperclass() : obj.getClass()).getDeclaredField(name);
        f.setAccessible(true);
        return f.get(obj);
    }
    static Method method(Object o, String name,Class<?>... p) throws Exception {
        Method m=(o.getClass().getSimpleName().equals("RetryStripe") ? o.getClass().getSuperclass() : o.getClass()).getDeclaredMethod(name,p);
        m.setAccessible(true);
        return m;
    }
    static void require(boolean b) {if (!b)throw new AssertionError();}
    public static void main(String[] args) throws Exception {
        seed=331;
        int n=1000000;
        var g=new Tag(1142384,512,2000000);
        int step=Integer.parseInt(args[0]);
        var miss=new BitSet(n);
        var paid=new BitSet(n);
        var same=new BitSet(n);
        var failed=new BitSet(n);
        for(int w=0;w<2;w++){
            for(int b=0;b<n;b+=GROUP){
                long now=time(b)+w*PERIOD;
                if(w==1 && step>0) for(int i=b;i<b+GROUP;i+=step) if(paid.get(i))
                    require(!g.get(key(i),now-1));
                for(int i=b;i<b+GROUP;i++){
                    long k=key(i);
                    boolean ok=g.get(k,now);
                    if(ok && step>0 && i%step==0) require(!g.get(k,now));
                    paid.set(i,ok);
                    if(ok)continue;
                    if(w==1){failed.set(i);continue;}
                    miss.set(i);
                    Object ledger=field(g.key,"ledger");
                    int stripe=(int)method(ledger,"stripe",long.class).invoke(ledger,k);
                    Object q=field(((Object[])field(ledger,"shards"))[stripe],"fine");
                    int code=(int)method(q,"fingerprint",long.class).invoke(q,k);
                    int j=(int)method(q,"lookup",int.class).invoke(q,code);
                    require(j>0);
                    long own=(long)method(q,"witness",long.class).invoke(q,k);
                    long old=(long)method(q,"packed",int.class).invoke(q,j-1);
                    if(own==(old>>>42))same.set(i);
                }
            }
            int live=paid.cardinality(),extra=0;
            while(live<n){
                require(extra<10000);
                if(g.get(key(n+extra++),time(n-1)+w*PERIOD))live++;
            }
        }
        System.out.println("salt,step,position,sameBits,deniedAgain");
        for(int i=miss.nextSetBit(0);i>=0;i=miss.nextSetBit(i+1))
            System.out.printf("%d,%d,%d,%b,%b%n",Long.getLong("salt"),step,i,same.get(i),failed.get(i));
    }
}
