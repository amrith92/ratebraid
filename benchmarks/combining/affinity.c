#define _GNU_SOURCE
#include <jni.h>
#include <sched.h>
#include <errno.h>

/* Called by the worker itself before the timed barrier. Linux only. */
JNIEXPORT jint JNICALL Java_io_ratebraid_core_PlacementTrial_pin
  (JNIEnv *env, jclass klass, jint cpu) {
    (void)env;
    (void)klass;
    if (cpu < 0 || cpu >= CPU_SETSIZE) return -EINVAL;
    cpu_set_t allowed;
    CPU_ZERO(&allowed);
    if (sched_getaffinity(0, sizeof(allowed), &allowed)) return -errno;
    if (!CPU_ISSET(cpu, &allowed)) return -EINVAL;
    CPU_ZERO(&allowed);
    CPU_SET(cpu, &allowed);
    if (sched_setaffinity(0, sizeof(allowed), &allowed)) return -errno;
    CPU_ZERO(&allowed);
    if (sched_getaffinity(0, sizeof(allowed), &allowed)) return -errno;
    if (CPU_COUNT(&allowed) != 1 || !CPU_ISSET(cpu, &allowed)) return -EINVAL;
    return sched_getcpu();
}
