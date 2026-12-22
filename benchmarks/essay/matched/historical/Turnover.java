/** Fresh identifiers replace the whole cohort as individual debts expire. */
public class Turnover {
 public static void main(String[] args)throws Exception{
  int n=1000000;
  System.out.println("arm,seed,initial,served,late,duplicates,bytes");
  for(int seed=331;seed<=333;seed++)for(String mode:new String[]{"tag","prime"}){
   Study.seed=seed;
   Gate g=Study.make(mode,n,mode.equals("tag")?10000000:9990000);
   int initial=0,served=0,late=0,checks=0;
   for(int i=0;i<n;i++)if(g.get(Study.key(i),Study.time(i)))initial++;
   for(int i=0;i<n;i++){
    long now=Study.PERIOD+Study.time(i),key=Study.key(i+n);
    if(g.get(key,now)){
     served++;
     if(i>=9*n/10)late++;
     if((i&63)==0){
      if(g.get(key,now))throw new AssertionError();
      checks++;
     }
    }
   }
   System.out.println(mode+","+seed+","+initial+","+served+","+late+","+checks+","+Size.of(g));
  }
 }
}
