#define _GNU_SOURCE
#include <stdint.h>
#include <time.h>
#include <stdio.h>
#include <stdlib.h>
#include <x86intrin.h>
static uint64_t r=42767;
static unsigned random32(void){r^=r<<13;r^=r>>7;r^=r<<17;return r;}
static uint64_t nanos(void){struct timespec t;clock_gettime(CLOCK_MONOTONIC_RAW,&t);return t.tv_sec*1000000000ull+t.tv_nsec;}
typedef struct {uint32_t next; char pad[60];} line;
int main(void){
 puts("bytes,chains,trial,loads,ns_per_load,tsc_ticks_per_load,checksum");
 unsigned sizes[]={512,16384,1048576,19933440};
 for(int i=0;i<4;i++){
  unsigned m=sizes[i],n=1<<22;
  line* a=aligned_alloc(64,(size_t)m*64);
  if(!a)return 1;
  a[0].next=0;
  for(unsigned j=1;j<m;j++){unsigned l=random32()%j;a[j].next=a[l].next;a[l].next=j;}
  for(int k=1;k<=8;k*=2){
   unsigned idx[8];for(int j=0;j<k;j++)idx[j]=random32()%m;
   for(int rep=0;rep<4;rep++){
    uint64_t t=nanos();_mm_lfence();uint64_t x=__rdtsc();_mm_lfence();
    for(int q=0;q<n;q+=k){
     idx[0]=a[idx[0]].next;
     if(k>=2)idx[1]=a[idx[1]].next;
     if(k>=4){idx[2]=a[idx[2]].next;idx[3]=a[idx[3]].next;}
     if(k==8)for(int j=4;j<8;j++)idx[j]=a[idx[j]].next;
    }
    _mm_lfence();uint64_t d=__rdtsc()-x;uint64_t elapsed=nanos()-t;
    unsigned sum=0;for(int j=0;j<k;j++)sum+=idx[j];
    if(rep)printf("%u,%d,%d,%d,%.3f,%.3f,%u\n",m*64,k,rep,n,(double)elapsed/n,(double)d/n,sum);
   }
  }
  free(a);
 }
}
