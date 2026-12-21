#include <sstream>
// Offline witness, no traffic labels required beyond a prescribed set of charges.
// Give one pooled debit to each cut, use only private token buckets between cuts.
#define SCHEDULE_ONLY
#include "floor.cpp"
#undef SCHEDULE_ONLY
using V=vector<I>;
static int strategy;
struct Allocation {V rate,cap,start;I end;};
struct Grant {
    int n,id;
    I B,R;
    V need;
    bool hit(Event e) const {return id==0 || 2-(e.f&1)==id;}
    void init(const vector<Event>& ev) {
        need.resize(ev.size()+1,0);
        for(int i=(int)ev.size()-1;i>=0;i--){
            I dt=i+1<(int)ev.size()?ev[i+1].t-ev[i].t:0;
            need[i]=(hit(ev[i])?U:0)+max(0L,need[i+1]-R*dt);
            assert(need[i]<=B);
        }
    }
    bool attempt(const vector<Event>& ev,int l,int h,I X,Allocation& best) const {
        bool first=l<0;
        int from=first?0:ev[l].t;
        int until=h==(int)ev.size()?ev.back().t:ev[h].t;
        if(!first&&hit(ev[l]))X-=U;
        assert(X>=0);
        V counts(n,0);
        I m=0;
        for(int j=l+1;j<h;j++)if(hit(ev[j])){counts[ev[j].w]++;m++;}
        vector<V> candidates;
        auto add=[&](V weights) {
            I total=0,run=0,paid=0;
            for(auto a:weights)total+=a;
            if(!total)return;
            for(auto& a:weights) {
                run+=a;
                I upto=I((__int128)run*R/total);
                a=upto-paid;paid=upto;
            }
            candidates.push_back(weights);
        };
        add(counts);
        add(V(n,1));
        // An empty grant imposes individual prefix-rate constraints.
        // A second candidate covers each worker's peak simultaneous batch.
        if (strategy) {
            V required(n), peaks(n), seen(n), last(n,-1), batch(n);
            for(int j=l+1;j<h;j++)if(hit(ev[j])) {
                int w=ev[j].w;
                I t=ev[j].t-from;
                ++seen[w];
                if(t)required[w]=max(required[w],(seen[w]*U+t-1)/t);
                if(last[w]!=t) {last[w]=t;batch[w]=0;}
                peaks[w]=max(peaks[w],++batch[w]);
            }
            add(peaks);
            if(first){
                I minRate=0;
                for(I f:required)minRate+=f;
                if(minRate<=R && m){
                    I before=0,done=0;
                    for(int i=0;i<n;i++){
                        done+=counts[i];
                        I upto=I((__int128)done*(R-minRate)/m);
                        required[i]+=upto-before;before=upto;
                    }
                    candidates.push_back(required);
                }
            }
        }
        // Tangents to the cap hull provide a third candidate rate vector.
        if(m>0 && n>1) {
            Budget g(n,B/1000,R);
            for(int j=l+1;j<h;j++)if(hit(ev[j]))g.worker[ev[j].w].append(ev[j]);
            vector<pair<int,int>> edges;
            V slopes(n,0);
            for(int i=0;i<n;i++){
                auto& v=g.worker[i].all;
                for(int j=0;j+1<(int)v.size();j++)edges.push_back({v[j].t,i});
            }
            sort(edges.begin(),edges.end());
            I sum=0;
            for(auto [d,i]:edges) {
                auto [a,b]=g.bracket(i,d);
                I slope=I(b.y-a.y)*U/(b.t-a.t);
                slopes[i]=slope;sum+=slope;
            }
            for(auto [d,i]:edges){
                if(sum<=R)break;
                auto [a,b]=g.bracket(i,g.bracket(i,d).second.t);
                I slope=a.t==b.t?0:I(b.y-a.y)*U/(b.t-a.t);
                I decrease=min(sum-R,slopes[i]-slope);
                slopes[i]-=decrease;sum-=decrease;
            }
            if(sum<=R){
                I paid=0,done=0;
                for(int i=0;i<n;i++){
                    done+=counts[i];
                    I upto=I((__int128)done*(R-sum)/m);
                    slopes[i]+=upto-paid;paid=upto;
                }
                candidates.push_back(slopes);
            }
        }
        best.end=-1;
        for(auto& rate:candidates) {
            V top(n),low(n),burst(n),work(n);
            for(int j=l+1;j<h;j++)if(hit(ev[j])){
                int w=ev[j].w;
                I before=work[w]-rate[w]*(ev[j].t-from);
                low[w]=min(low[w],before);
                top[w]=max(top[w],before+U);
                burst[w]=max(burst[w],before+U-low[w]);
                work[w]+=U;
            }
            I used=0,initial=0;
            for(int i=0;i<n;i++){
                low[i]=min(low[i],work[i]-rate[i]*(until-from));
                used+=burst[i];initial+=top[i];
            }
            if(initial>X||used>B)continue;
            I extra=B-used;
            for(int i=0;i<n;i++){
                I give=min(extra,top[i]-low[i]-burst[i]);
                assert(give>=0);
                burst[i]+=give;extra-=give;
            }
            I both=min(extra,X-initial);
            burst[0]+=both;top[0]+=both;
            I finalCredit=0;
            for(int i=0;i<n;i++){
                I s=work[i]-rate[i]*(until-from);
                I remain=min(top[i],burst[i]+low[i])-s;
                assert(remain>=0 && remain<=burst[i]);
                finalCredit+=remain;
            }
            if(finalCredit>=need[h] && finalCredit>best.end)best={rate,burst,top,finalCredit};
        }
        return best.end>=0;
    }
};
int main(int argc,char**argv) {
    assert(argc==3);
    ifstream in(argv[1],ios::binary);
    ofstream out(argv[2]);
    int n=take(in,4);take(in,4);int m=take(in,4);
    vector<Grant> grants;
    for(int b=0;b<m;b++){
        I c=take(in,8),r=take(in,8);
        if(r)grants.push_back({n,b,1000*c,r,{}});
    }
    vector<Event> ev;
    int seq=0;
    while(in.peek()!=EOF) {
        int t=take(in,4),w=take(in,1),f=take(in,1);
        if((f&6)==6 && any_of(grants.begin(),grants.end(),[&](const Grant& g){return g.id==0||g.id==2-(f&1);}))
            ev.push_back({t,w,f,seq});
        seq++;
    }
    for(auto& g:grants)g.init(ev);
    vector<string> bestPlan;
    for (strategy=0;strategy<2;strategy++){
    vector<string> candidate;
    int N=ev.size(),l=-1;
    V bank(grants.size(),0);
    while(l<N) {
        vector<Allocation> opt(grants.size());
        auto test=[&](int h){
            vector<Allocation> temp(grants.size());
            for(size_t i=0;i<grants.size();i++)
                if(!grants[i].attempt(ev,l,h,bank[i],temp[i]))return false;
            opt.swap(temp);
            return true;
        };
        int h=l+1;
        assert(test(h));
        for(int step=1;h<N;step*=2){
            int u=min(N,h+step);
            if(test(u)){h=u;continue;}
            while(u-h>1){
                int v=(u+h)/2;
                if(test(v))h=v;else u=v;
            }
            break;
        }
        ostringstream line;
        line<<l<<' '<<h;
        for(size_t j=0;j<grants.size();j++){
            auto& a=opt[j];
            for(int w=0;w<n;w++)line<<' '<<a.start[w]<<' '<<a.cap[w]<<' '<<a.rate[w];
            bank[j]=a.end;
        }
        candidate.push_back(line.str());
        l=h;
    }
    if(!strategy || candidate.size()<bestPlan.size())bestPlan=move(candidate);
    }
    for(auto& row:bestPlan)out<<row<<'\n';
    assert(out.good());
}
