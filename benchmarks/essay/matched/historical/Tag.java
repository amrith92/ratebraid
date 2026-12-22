import java.util.*;
import io.ratebraid.core.RatebraidLimiter;
import io.ratebraid.core.policy.LimitPolicy;
final class Tag implements Gate {
 final RatebraidLimiter l;
 final RatebraidLimiter.Budget root,key;
 final RatebraidLimiter.AdmissionBatch batch;
 Tag(int slots,int width,int burst){
 l=RatebraidLimiter.builder().withPolicies(List.of()).withSketch(4,width)
    .withShardCapacity(16384).withSegmentedExactMemory(1024,1024,64)
    .withIndexedOverflow(slots,true).withStagedAdmission(2,1200).build();
 batch=l.newBatch();
 key=l.bind(new LimitPolicy("account",1.0/64,1,60));
 root=l.bindPinned(new LimitPolicy("root",10000000,burst,60),1);
 }
 public boolean get(long k,long now){
  batch.add(key,k);batch.add(root,1);
  return batch.checkNanos(now)==0;
 }
 static int width(int n){return n<=1000000?512:n<=10000000?8192:131072;}
 static int slots(int n,long cap)throws Exception{
  int b=32;
  while(b<65536&&cap/8>64L*112*b)b*=2;
  var test=new Tag(1048576,width(n),2000000);
  test.get(1,0);
  long fixed=Size.of(test)-8L*1048576+64L*36*(b-256);
  return (int)((cap-fixed-8192)/128)*16;
 }
 public static void main(String[] args)throws Exception{
 for(int n:new int[]{1000000,10000000,100000000}){
 int s=slots(n,10L*n);
 System.out.println(n+" slots="+s+" width="+width(n));
 if(n==1000000){Tag a=new Tag(s,width(n),2000000);a.get(1,0);System.out.println(Size.of(a));}
 }
 }
}
interface Gate {boolean get(long k,long now);}
