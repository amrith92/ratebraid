#include <stdio.h>
#include <linux/perf_event.h>
#include <unistd.h>
#include <sys/syscall.h>
#include <errno.h>
#include <string.h>
int main(){
 for(int i=0;i<=10;i++){
 struct perf_event_attr a={.type=i==10?PERF_TYPE_SOFTWARE:PERF_TYPE_HARDWARE,.size=sizeof a,.config=i==10?PERF_COUNT_SW_TASK_CLOCK:i,.exclude_kernel=1,.exclude_hv=1};
 int fd=syscall(SYS_perf_event_open,&a,0,-1,-1,0);printf("type=%d config=%d %s\n",a.type,(int)a.config,fd<0?strerror(errno):"available");if(fd>=0)close(fd);}
}
