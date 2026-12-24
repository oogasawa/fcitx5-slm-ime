// A library preloaded into engine-e2e-test: every new thread is refused, as by a system that has no more of them.
// The engine must then convert on the thread of the keys, and must still be able to end.
#include <cerrno>
#include <pthread.h>

extern "C" int pthread_create(pthread_t *, const pthread_attr_t *, void *(*)(void *), void *) noexcept { return EAGAIN; }
