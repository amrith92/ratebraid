// Offline analysis only. Build with g++ -O3 -std=c++17 floor.cpp -lgmpxx -lgmp -o floor
#include <algorithm>
#include <array>
#include <cassert>
#include <cstdint>
#include <fstream>
#include <iostream>
#include <string>
#include <vector>
#include <gmpxx.h>
using namespace std;
using I = long;
using Q = mpq_class;
constexpr I U = 1000000000000L; // one permit. time in ms, rate in nanoper / s.
struct Event {int t,w,f,id;};
struct Point {int t,y,a,b;};
using Curve=vector<Point>;
static void insert(Curve& h, Point p) {
    if (!h.empty() && h.back().t==p.t) {
        if(h.back().y>=p.y)return;
        h.pop_back();
    }
    if(!h.empty() && h.back().y>=p.y)return;
    while(h.size()>=2) {
        auto l=h[h.size()-2],m=h.back();
        if(I(m.y-l.y)*(p.t-m.t)>I(p.y-m.y)*(m.t-l.t))break;
        h.pop_back();
    }
    h.push_back(p);
}
struct Windows {
    Curve all,ending,work;
    int last=0;
    // Extend suffixes by translating their entire hull. Discarded
    // points cannot reappear on an upper hull under translation.
    void append(const Event& e) {
        int dt=abs(e.t-last);
        last=e.t;
        work.clear(); insert(work,{0,1,e.id,e.id});
        for(auto p:ending)insert(work,{p.t+dt,p.y+1,p.a,e.id});
        work.swap(ending);
        work.clear();
        size_t j=0;
        for(auto p:all) {
            while(j<ending.size() && ending[j].t<p.t)insert(work,ending[j++]);
            insert(work,p);
        }
        for(;j<ending.size();j++)insert(work,ending[j]);
        work.swap(all);
    }
};
struct Budget {
    int n;
    I cap,rate;
    vector<Windows> worker;
    vector<int> times;
    Budget(int n,I c,I r):n(n),cap((c+n)*1000),rate(r),worker(n){}
    void reset(){for(auto& h:worker){h.all.clear(); h.ending.clear();}}
    pair<Point,Point> bracket(int w,int d)const{
        auto& h=worker[w].all;
        if(h.empty())return {{0,0,-1,-1},{0,0,-1,-1}};
        auto j=upper_bound(h.begin(),h.end(),d,[](int x,Point p){return x<p.t;});
        return {j[-1],j==h.end()?j[-1]:*j};
    }
    // Each worker's interpolated ordinate is a lower bound on its
    // required cap plus d times its rate. Equality at a hull vertex.
    int violation(int k) {
        times.clear();
        for(auto& w:worker)for(auto p:w.all)times.push_back(p.t);
        sort(times.begin(),times.end());
        int prev=-1;
        for(int d:times) {
            if(d==prev)continue;
            prev=d;
            I sum=0;
            for(int w=0;w<n;w++){
                auto [a,b]=bracket(w,d);
                sum+=I(a.y)*U;
                if(a.t!=b.t)sum+=I((__int128)(b.y-a.y)*(d-a.t)*U/(b.t-a.t));
            }
            I bound=cap+rate*d+(k-1)*U;
            if(sum>bound)return d;
            if(sum+n>bound) {
                Q exact=0;
                for(int w=0;w<n;w++){
                    auto [a,b]=bracket(w,d);
                    exact+=a.y;
                    if(a.t!=b.t)exact+=Q(I(b.y-a.y)*(d-a.t))/(b.t-a.t);
                }
                if(exact*U>bound)return d;
            }
        }
        return -1;
    }
    void dual(ostream& out,int d) const {
        for(int w=0;w<n;w++){
            auto [a,b]=bracket(w,d);
            out<<' '<<min(a.a,a.b)<<' '<<max(a.a,a.b)<<' '<<min(b.a,b.b)<<' '<<max(b.a,b.b);
        }
        out<<'\n';
    }
    // Construct a feasible fractional partition via supporting slopes.
    // Each rights pair is measured in permits and permits per millisecond.
    void primal(ostream& out) const {
        vector<int> ts{0};
        for(auto& h:worker)for(auto p:h.all)ts.push_back(p.t);
        Q best=-1;
        int d=0;
        for(int t:ts){
            Q y=-Q(rate*t)/U;
            for(int w=0;w<n;w++) {
                auto [a,b]=bracket(w,t);
                y+=a.y;
                if(a.t!=b.t)y+=Q(I(b.y-a.y)*(t-a.t))/(b.t-a.t);
            }
            if(y>best){best=y;d=t;}
        }
        assert(best*U<=cap);
        vector<Q> r(n),room(n);
        Q left=Q(rate)/U;
        for(int w=0;w<n;w++) {
            auto [a,b]=bracket(w,d);
            if(a.t<b.t)r[w]=Q(b.y-a.y)/(b.t-a.t);
            left-=r[w];
            if(a.t==d && d>0) {
                auto l=bracket(w,d-1).first;
                room[w]=Q(a.y-l.y)/(a.t-l.t)-r[w];
            }
        }
        assert(left>=0);
        Q total=0;
        for(int w=0;w<n;w++) {
            Q add=min(left,room[w]);
            left-=add; r[w]+=add;
            Point p=bracket(w,d).first;
            Q c=p.y-r[w]*p.t;
            assert(c>=0); total+=c;
            out<<' '<<c<<' '<<r[w];
        }
        assert(total*U<=cap);
        out<<'\n';
    }
};
static I take(istream& in,int n){
    I x=0;
    while(n--){int v=in.get();assert(v>=0);x=x*256+v;}
    return x;
}
#ifndef SCHEDULE_ONLY
int main(int argc,char**argv){
    assert(argc==3);
    ifstream in(argv[1],ios::binary);
    ofstream out(argv[2]);
    int n=take(in,4),period=take(in,4),m=take(in,4);
    assert(period>0&&n>0&&n<=64&&m==3);
    vector<Budget> bs;
    for(int i=0;i<m;i++){I cap=take(in,8),rate=take(in,8);bs.emplace_back(n,cap,rate);}
    vector<Event> legit;
    int id=0;
    while(in.peek()!=EOF) {
        int t=take(in,4),w=take(in,1),f=take(in,1);
        assert(w<n && t<=60000 && id<3000000);
        if(f&2)legit.push_back({t,w,f,id});
        id++;
    }
    int losses=0;
    vector<int> forced(legit.size()+1);
    int ct[3]={},need[3]={};
    for(int i=0;i<(int)legit.size();i++){
        auto e=legit[i];
        losses+=!(e.f&4);
        for(int b:{0,2-(e.f&1)})if(bs[b].rate){
            ct[b]++;
            need[b]=max(need[b],ct[b]-int((bs[b].rate*e.t)/U));
        }
        forced[i+1]=max(need[0],need[1]+need[2]);
    }
    assert(forced.back()<=losses);
    for(int k:{-1,0,1,2,4,8,16,32,64,128,256,512,1024,2048,4096,8192}){
        // k=0 keeps exactly the admitted legitimate subset. Otherwise
        // find disjoint suffix blocks requiring k losses or one event.
        if(k>1&&k>2*losses)break;
        int begin=k?id-1:0,cuts=0,best=0;
        for(auto& b:bs)b.reset();
        auto segment=[&](int stop){
            if(begin<=stop)for(int b=0;b<3;b++)if(bs[b].rate) {
                out<<"P "<<begin<<' '<<stop<<' '<<b;
                bs[b].primal(out);
            }
        };
        for(int j=0;j<(int)legit.size();j++){
            int z=k?(int)legit.size()-1-j:j;
            auto e=legit[z];
            if(k<=0&&!(e.f&4))continue;
            int witness=-1,d=-1;
            int lane=2-(e.f&1);
            Curve prior[3];
            for(int b:{0,lane})if(bs[b].rate) {
                if(!k) prior[b]=bs[b].worker[e.w].all;
                bs[b].worker[e.w].append(e);
                int x=bs[b].violation(max(k,1));
                if(x>=0){witness=b;d=x;}
            }
            if(witness<0)continue;
            ++cuts;
            out<<"W "<<k<<' '<<min(begin,e.id)<<' '<<max(begin,e.id)<<' '<<witness<<' '<<d;
            bs[witness].dual(out,d);
            if(!k){
                for(int b:{0,lane})if(bs[b].rate)bs[b].worker[e.w].all.swap(prior[b]);
                segment(e.id-1);
                begin=e.id+1;
                best=cuts;
            }else{
                best=k<0?cuts:max(best,cuts-(losses-forced[z])/k);
                begin=e.id-1;
            }
            for(auto& b:bs)b.reset();
        }
        if(!k)segment(id-1);
        out<<"R "<<k<<' '<<cuts<<' '<<best<<'\n';
        if(k>0&&cuts==0)break;
    }
    assert(out.good());
    return 0;
}
#endif
