import hashlib,struct,sys
from collections import defaultdict
for name in sys.argv[1:]:
    by=defaultdict(list); users={}; keys={}; backwards=0; last=-1
    with open('inputs/twitter/samples/2020Mar/'+name,'rb') as f:
        for raw in f:
            stamp,other=raw.rstrip(b'\r\n').split(b',',1)
            key,ks,vs,client,op,ttl=other.rsplit(b',',5)
            assert key and client and op and ks and vs and ttl
            t=int(stamp);backwards+=t<last;last=t
            by[t].append((users.setdefault(client,len(users)),keys.setdefault(key,len(keys))))
    assert sum(map(len,by.values()))==1000000
    assert backwards==dict(cluster001=46,cluster002=66,cluster003=55,cluster006=54)[name]
    start=min(by);digest=hashlib.sha256()
    for t in sorted(by):
        group=by[t]
        for i,(u,a) in enumerate(group):
            digest.update(struct.pack('>qii',(t-start)*10**9+i*10**9//len(group),u,a))
    print(name,digest.hexdigest())
