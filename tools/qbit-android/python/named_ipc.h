// Android has no named semaphores and no named shared memory (sem_open answers ENOSYS, shm_open does not exist), so the
// official Python for Android comes without _multiprocessing, and qBittorrent's search (nova2.py) needs it for its pool
// of plugins. Here both are small files in $TMPDIR that every process maps; a semaphore is an ordinary shared sem_t.
#pragma once
#include "pyconfig.h"
#undef HAVE_BROKEN_SEM_GETVALUE  // guessed by the cross build; bionic's works
#define HAVE_SEM_OPEN 1
#define HAVE_SEM_UNLINK 1
#define HAVE_SHM_OPEN 1
#define HAVE_SHM_UNLINK 1

#include <errno.h>
#include <fcntl.h>
#include <semaphore.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

static inline int aurel_ipc_path(char *out, size_t size, const char *name) {
    const char *dir = getenv("TMPDIR");
    if (!dir || !*dir) dir = "/data/local/tmp";
    while (*name == '/') name++;
    int n = snprintf(out, size, "%s/%s", dir, name);
    if (n < 0 || (size_t)n >= size) { errno = ENAMETOOLONG; return -1; }
    return 0;
}

static inline sem_t *aurel_sem_open(const char *name, int flags, ...) {
    char path[1024];
    unsigned int value = 0;
    mode_t mode = 0600;
    if (flags & O_CREAT) {
        va_list ap;
        va_start(ap, flags);
        mode = (mode_t)va_arg(ap, int);
        value = va_arg(ap, unsigned int);
        va_end(ap);
    }
    if (aurel_ipc_path(path, sizeof path, name) < 0) return SEM_FAILED;
    int fd = open(path, O_RDWR | O_CLOEXEC | (flags & (O_CREAT | O_EXCL)), mode);
    if (fd < 0) return SEM_FAILED;
    sem_t *sem = MAP_FAILED;
    if (flags & O_CREAT) {
        // Written before it is mapped: a full disk is an error here, not a crash (SIGBUS) at the first use.
        sem_t fresh;
        memset(&fresh, 0, sizeof fresh);
        if (sem_init(&fresh, 1, value) == 0 && write(fd, &fresh, sizeof fresh) == (ssize_t)sizeof fresh)
            sem = mmap(NULL, sizeof(sem_t), PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
    } else {
        sem = mmap(NULL, sizeof(sem_t), PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
    }
    int saved = errno;
    close(fd);
    if (sem == MAP_FAILED) {
        if (flags & O_CREAT) unlink(path);
        errno = saved ? saved : ENOSPC;
        return SEM_FAILED;
    }
    return sem;
}

static inline int aurel_sem_close(sem_t *sem) { return munmap(sem, sizeof(sem_t)); }

static inline int aurel_ipc_unlink(const char *name) {
    char path[1024];
    return aurel_ipc_path(path, sizeof path, name) < 0 ? -1 : unlink(path);
}

static inline int aurel_shm_open(const char *name, int flags, mode_t mode) {
    char path[1024];
    return aurel_ipc_path(path, sizeof path, name) < 0 ? -1 : open(path, flags | O_CLOEXEC, mode);
}

#define sem_open aurel_sem_open
#define sem_close aurel_sem_close
#define sem_unlink aurel_ipc_unlink
#define shm_open aurel_shm_open
#define shm_unlink aurel_ipc_unlink
