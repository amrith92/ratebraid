// Linux x86-64. Open self-only events on the calling Java owner thread.
// No VM objects or JNI operations are needed for these two void callbacks.
#include <linux/perf_event.h>
#include <sys/syscall.h>
#include <sys/ioctl.h>
#include <stdint.h>
#include <stdio.h>
#include <unistd.h>
#include <errno.h>
#include <string.h>

struct event {const char *name; int type, config, fd, error;};
#define HW(label, id) {label,PERF_TYPE_HARDWARE,PERF_COUNT_HW_##id,-1,0}
#define SW(label, id) {label,PERF_TYPE_SOFTWARE,PERF_COUNT_SW_##id,-1,0}
static struct event events[]={
    HW("cycles",CPU_CYCLES),HW("instructions",INSTRUCTIONS),
    HW("cache-references",CACHE_REFERENCES),HW("cache-misses",CACHE_MISSES),
    HW("branches",BRANCH_INSTRUCTIONS),HW("branch-misses",BRANCH_MISSES),
    HW("frontend-stalls",STALLED_CYCLES_FRONTEND),HW("backend-stalls",STALLED_CYCLES_BACKEND),
    SW("task-clock-ns",TASK_CLOCK),SW("minor-faults",PAGE_FAULTS_MIN),
    SW("major-faults",PAGE_FAULTS_MAJ),SW("switches",CONTEXT_SWITCHES),
    SW("migrations",CPU_MIGRATIONS)
};
#define EACH for(struct event *e=events;e<events+sizeof events/sizeof *events;e++)
void Java_Counters_startEvents(void *env,void *type) {
    EACH {
        struct perf_event_attr a={.size=sizeof a,.type=e->type,.config=e->config,
            .disabled=1,.exclude_kernel=1,.exclude_hv=1,
            .read_format=PERF_FORMAT_TOTAL_TIME_ENABLED|PERF_FORMAT_TOTAL_TIME_RUNNING};
        e->fd=syscall(SYS_perf_event_open,&a,0,-1,-1,0);
        if(e->fd<0)e->error=errno;
    }
    EACH if(e->fd>=0 && ioctl(e->fd,PERF_EVENT_IOC_ENABLE,0)<0)e->error=errno;
}
void Java_Counters_stopEvents(void *env,void *type) {
    EACH if(e->fd>=0 && ioctl(e->fd,PERF_EVENT_IOC_DISABLE,0)<0)e->error=errno;
    fprintf(stderr,"PERF,event,status,raw,enabled_ns,running_ns\n");
    EACH {
        uint64_t val[3]={0};
        if(e->fd>=0){
            if(read(e->fd,val,sizeof val)!=sizeof val)e->error=EIO;
            close(e->fd);
        }
        fprintf(stderr,"PERF,%s,%s,%lu,%lu,%lu\n",e->name,
            e->error?strerror(e->error):(val[2]?"ok":"never scheduled"),val[0],val[1],val[2]);
    }
}
