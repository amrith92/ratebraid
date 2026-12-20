from pathlib import Path
import sys
d=Path(sys.argv[1]) if len(sys.argv)>1 else Path('bench/twins')
root=Path(sys.argv[2]) if len(sys.argv)>2 else Path('previous/core/src/main/java/io/ratebraid/core')
label=sys.argv[3] if len(sys.argv)>3 else '6d05b06'
d.mkdir(exist_ok=True)
for name in ['PackedLedger','OwnedAdmission','OwnerDispatch']:
 s=(root/(name+'.java')).read_text()
 for old in ['PackedLedger','OwnedAdmission','OwnerDispatch']:
  s=s.replace(old,'Old'+old)
 (d/('Old'+name+'.java')).write_text(s)
s=Path('bench/Paired.java').read_text().replace('public class Paired','public class Twins')
s=s.replace('static final OwnedAdmission[] ledgers=new OwnedAdmission[2];','static OldOwnedAdmission prior;')
s=s.replace('implements OwnedAdmission.Handler','implements OwnedAdmission.Handler, OldOwnedAdmission.Handler')
s=s.replace('var ledger=ledgers[index];','var ledger=owned;')
s=s.replace('long delay=ledger.dispatchNanos(key[i],now,id,s);','long delay=index==0 ? prior.dispatchNanos(key[i],now,id,s) : ledger.dispatchNanos(key[i],now,id,s);')
s=s.replace('init("PRIMARY");ledgers[0]=owned;','''prior=new OldOwnedAdmission(new io.ratebraid.core.policy.LimitPolicy("daily",1.0/86400,1,1),
                    105000000,OldOwnedAdmission.Layout.FIXED,threads);
        Random rng=new Random(92843);
        for(Object stripe:(Object[])RouteTrace.field(prior,"shards")){
            long[] salts=(long[])RouteTrace.field(RouteTrace.field(stripe,"packed"),"salts");
            for(int i=0;i<salts.length;i++)salts[i]=rng.nextLong();
        }''')
s=s.replace('init("FIXED");ledgers[1]=owned;','init("FIXED");')
s=s.replace('"PRIMARY":"FIXED"',f'"{label}":"candidate"')
s=s.replace('if(delay!=0) {','if(delay!=0) {').replace('if(ok+refused!=2*N','if(refused!=0 || ok+refused!=2*N')
(d/'Twins.java').write_text(s)
