/*
 * SysV 共享内存的用户态文件映射实现。
 *
 * 部分 Android 内核与 proot 组合不提供 shmget 系统调用。PostgreSQL 即使使用
 * mmap 作为主共享内存，仍会创建一个很小的 SysV 段用于进程间发现，因此仅调整
 * shared_memory_type 不能完全避开该系统调用。本库通过 LD_PRELOAD 接管
 * shmget/shmat/shmdt/shmctl，用容器内文件支撑 MAP_SHARED 映射。
 *
 * 实现只依赖 Linux 系统调用和加载器提供的 __errno_location，避免引入特定
 * libc 版本的动态依赖。
 */

typedef unsigned long riolu_size_t;
typedef long riolu_ssize_t;
typedef int riolu_key_t;

#define RIOLU_AT_FDCWD (-100)
#define RIOLU_O_RDWR 02
#define RIOLU_O_CREAT 0100
#define RIOLU_O_EXCL 0200
#define RIOLU_PROT_READ 0x1
#define RIOLU_PROT_WRITE 0x2
#define RIOLU_MAP_SHARED 0x01

#define RIOLU_SYS_read 63
#define RIOLU_SYS_write 64
#define RIOLU_SYS_close 57
#define RIOLU_SYS_ftruncate 46
#define RIOLU_SYS_mkdirat 34
#define RIOLU_SYS_unlinkat 35
#define RIOLU_SYS_openat 56
#define RIOLU_SYS_mmap 222
#define RIOLU_SYS_munmap 215
#define RIOLU_SYS_getpid 172
#define RIOLU_SYS_lseek 62

#define RIOLU_IPC_RMID 0
#define RIOLU_IPC_SET 1
#define RIOLU_IPC_STAT 2
#define RIOLU_IPC_INFO 3
#define RIOLU_SHM_INFO 14

#define RIOLU_ENOENT 2
#define RIOLU_EEXIST 17
#define RIOLU_EINVAL 22
#define RIOLU_ENOSPC 28

#define RIOLU_MAX_SEGMENTS 256
#define RIOLU_MAX_MAPPINGS 256
#define RIOLU_PATH_SIZE 128
#define RIOLU_PAGE_SIZE 4096

extern int *__errno_location(void);

static long riolu_syscall6(long number, long a0, long a1, long a2, long a3,
                           long a4, long a5) {
    register long x8 __asm__("x8") = number;
    register long x0 __asm__("x0") = a0;
    register long x1 __asm__("x1") = a1;
    register long x2 __asm__("x2") = a2;
    register long x3 __asm__("x3") = a3;
    register long x4 __asm__("x4") = a4;
    register long x5 __asm__("x5") = a5;

    __asm__ volatile("svc 0"
                     : "+r"(x0)
                     : "r"(x8), "r"(x1), "r"(x2), "r"(x3), "r"(x4), "r"(x5)
                     : "memory", "cc");
    return x0;
}

static long riolu_syscall3(long number, long a0, long a1, long a2) {
    return riolu_syscall6(number, a0, a1, a2, 0, 0, 0);
}

static long riolu_fail(long result) {
    if (result < 0) {
        *__errno_location() = (int)-result;
        return -1;
    }
    return result;
}

static int riolu_strlen(const char *value) {
    int length = 0;
    while (value[length] != '\0') {
        length++;
    }
    return length;
}

static void riolu_copy_str(char *target, int *offset, int capacity,
                           const char *source) {
    while (*source != '\0' && *offset < capacity - 1) {
        target[*offset] = *source;
        (*offset)++;
        source++;
    }
    target[*offset < capacity ? *offset : capacity - 1] = '\0';
}

static void riolu_copy_ulong(char *target, int *offset, int capacity,
                             unsigned long value) {
    char digits[24];
    int count = 0;

    if (value == 0) {
        digits[count++] = '0';
    } else {
        while (value != 0 && count < (int)sizeof(digits)) {
            digits[count++] = (char)('0' + (value % 10));
            value /= 10;
        }
    }

    while (count > 0 && *offset < capacity - 1) {
        target[*offset] = digits[--count];
        (*offset)++;
    }
    target[*offset < capacity ? *offset : capacity - 1] = '\0';
}

struct riolu_segment {
    int used;
    int removed;
    int fd;
    int nattch;
    riolu_key_t key;
    riolu_size_t size;
    riolu_size_t map_size;
    char path[RIOLU_PATH_SIZE];
};

struct riolu_mapping {
    int used;
    int segment;
    void *address;
    riolu_size_t length;
};

static struct riolu_segment riolu_segments[RIOLU_MAX_SEGMENTS];
static struct riolu_mapping riolu_mappings[RIOLU_MAX_MAPPINGS];
static unsigned long riolu_private_counter;

static void riolu_build_key_path(char *path, riolu_key_t key) {
    int offset = 0;
    riolu_copy_str(path, &offset, RIOLU_PATH_SIZE,
                   "/tmp/.riolu-shm/k-");
    riolu_copy_ulong(path, &offset, RIOLU_PATH_SIZE,
                     (unsigned long)(long)key);
}

static void riolu_build_private_path(char *path) {
    long pid = riolu_syscall3(RIOLU_SYS_getpid, 0, 0, 0);
    int offset = 0;
    riolu_copy_str(path, &offset, RIOLU_PATH_SIZE,
                   "/tmp/.riolu-shm/p-");
    riolu_copy_ulong(path, &offset, RIOLU_PATH_SIZE,
                     pid < 0 ? 0UL : (unsigned long)pid);
    riolu_copy_str(path, &offset, RIOLU_PATH_SIZE, "-");
    riolu_copy_ulong(path, &offset, RIOLU_PATH_SIZE,
                     ++riolu_private_counter);
}

static int riolu_find_segment_by_id(int shmid) {
    int index = shmid - 1000;
    if (index < 0 || index >= RIOLU_MAX_SEGMENTS ||
        !riolu_segments[index].used) {
        return -1;
    }
    return index;
}

static riolu_size_t riolu_page_align(riolu_size_t size) {
    return (size + RIOLU_PAGE_SIZE - 1) & ~(riolu_size_t)(RIOLU_PAGE_SIZE - 1);
}

int shmget(riolu_key_t key, riolu_size_t size, int flags) {
    char directory[] = "/tmp/.riolu-shm";
    char path[RIOLU_PATH_SIZE];
    long fd;
    int index;
    int path_offset = 0;
    int open_flags = RIOLU_O_RDWR;

    riolu_syscall3(RIOLU_SYS_mkdirat, RIOLU_AT_FDCWD, (long)directory, 0700);

    if (key != 0) {
        for (index = 0; index < RIOLU_MAX_SEGMENTS; index++) {
            if (riolu_segments[index].used &&
                !riolu_segments[index].removed &&
                riolu_segments[index].key == key) {
                if ((flags & 02000) != 0) {
                    *__errno_location() = RIOLU_EEXIST;
                    return -1;
                }
                return 1000 + index;
            }
        }
    }

    if (key == 0) {
        riolu_build_private_path(path);
        open_flags |= RIOLU_O_CREAT | RIOLU_O_EXCL;
    } else {
        riolu_build_key_path(path, key);
        if ((flags & 01000) != 0) { /* IPC_CREAT */
            open_flags |= RIOLU_O_CREAT;
        }
        if ((flags & 02000) != 0) { /* IPC_EXCL */
            open_flags |= RIOLU_O_EXCL;
        }
    }

    fd = riolu_syscall6(RIOLU_SYS_openat, RIOLU_AT_FDCWD, (long)path,
                        open_flags, 0600, 0, 0);
    if (fd < 0) {
        return (int)riolu_fail(fd);
    }

    if (size > 0) {
        long truncated = riolu_syscall3(RIOLU_SYS_ftruncate, fd,
                                        (long)size, 0);
        if (truncated < 0 && truncated != -RIOLU_EINVAL) {
            riolu_syscall3(RIOLU_SYS_close, fd, 0, 0);
            return (int)riolu_fail(truncated);
        }
    }

    /* 附加已有段时调用方传入 size=0，必须从文件读取真实大小。 */
    {
        long actual = riolu_syscall3(RIOLU_SYS_lseek, fd, 0, 2);
        if (actual > 0) {
            size = (riolu_size_t)actual;
        }
    }

    for (index = 0; index < RIOLU_MAX_SEGMENTS; index++) {
        if (!riolu_segments[index].used) {
            break;
        }
    }
    if (index == RIOLU_MAX_SEGMENTS) {
        riolu_syscall3(RIOLU_SYS_close, fd, 0, 0);
        *__errno_location() = RIOLU_ENOSPC;
        return -1;
    }

    riolu_segments[index].used = 1;
    riolu_segments[index].removed = 0;
    riolu_segments[index].fd = (int)fd;
    riolu_segments[index].nattch = 0;
    riolu_segments[index].key = key;
    riolu_segments[index].size = size;
    riolu_segments[index].map_size = riolu_page_align(size);
    if (riolu_segments[index].map_size == 0) {
        riolu_segments[index].map_size = RIOLU_PAGE_SIZE;
    }
    riolu_copy_str(riolu_segments[index].path, &path_offset,
                   RIOLU_PATH_SIZE, path);

    return 1000 + index;
}

void *shmat(int shmid, const void *requested_address, int flags) {
    int index = riolu_find_segment_by_id(shmid);
    void *address;
    int mapping_index;

    (void)requested_address;
    (void)flags;

    if (index < 0) {
        *__errno_location() = RIOLU_EINVAL;
        return (void *)-1;
    }

    address = (void *)riolu_syscall6(
        RIOLU_SYS_mmap, 0,
        (long)riolu_segments[index].map_size,
        RIOLU_PROT_READ | RIOLU_PROT_WRITE, RIOLU_MAP_SHARED,
        riolu_segments[index].fd, 0);

    if ((long)address < 0 && (long)address > -4096) {
        *__errno_location() = (int)-(long)address;
        return (void *)-1;
    }

    for (mapping_index = 0; mapping_index < RIOLU_MAX_MAPPINGS;
         mapping_index++) {
        if (!riolu_mappings[mapping_index].used) {
            break;
        }
    }
    if (mapping_index == RIOLU_MAX_MAPPINGS) {
        riolu_syscall3(RIOLU_SYS_munmap, (long)address,
                       (long)riolu_segments[index].map_size, 0);
        *__errno_location() = RIOLU_ENOSPC;
        return (void *)-1;
    }

    riolu_mappings[mapping_index].used = 1;
    riolu_mappings[mapping_index].segment = index;
    riolu_mappings[mapping_index].address = address;
    riolu_mappings[mapping_index].length =
        riolu_segments[index].map_size;
    riolu_segments[index].nattch++;

    return address;
}

int shmdt(const void *address) {
    int index;

    for (index = 0; index < RIOLU_MAX_MAPPINGS; index++) {
        if (riolu_mappings[index].used &&
            riolu_mappings[index].address == (void *)address) {
            long result = riolu_syscall3(
                RIOLU_SYS_munmap, (long)address,
                (long)riolu_mappings[index].length, 0);
            int segment = riolu_mappings[index].segment;

            riolu_mappings[index].used = 0;
            riolu_mappings[index].address = 0;
            riolu_mappings[index].length = 0;
            if (segment >= 0 && segment < RIOLU_MAX_SEGMENTS) {
                if (riolu_segments[segment].nattch > 0) {
                    riolu_segments[segment].nattch--;
                }
                if (riolu_segments[segment].removed &&
                    riolu_segments[segment].nattch == 0) {
                    if (riolu_segments[segment].fd >= 0) {
                        riolu_syscall3(RIOLU_SYS_close,
                                       riolu_segments[segment].fd, 0, 0);
                    }
                    riolu_segments[segment].used = 0;
                    riolu_segments[segment].removed = 0;
                    riolu_segments[segment].fd = -1;
                }
            }
            if (result < 0) {
                return (int)riolu_fail(result);
            }
            return 0;
        }
    }

    *__errno_location() = RIOLU_EINVAL;
    return -1;
}

int shmctl(int shmid, int command, void *buffer) {
    int index = riolu_find_segment_by_id(shmid);

    if (index < 0) {
        *__errno_location() = RIOLU_EINVAL;
        return -1;
    }

    if (command == RIOLU_IPC_RMID) {
        if (riolu_segments[index].path[0] != '\0') {
            riolu_syscall3(RIOLU_SYS_unlinkat, RIOLU_AT_FDCWD,
                           (long)riolu_segments[index].path, 0);
            riolu_segments[index].path[0] = '\0';
        }
        riolu_segments[index].removed = 1;
        if (riolu_segments[index].nattch == 0) {
            if (riolu_segments[index].fd >= 0) {
                riolu_syscall3(RIOLU_SYS_close,
                               riolu_segments[index].fd, 0, 0);
            }
            riolu_segments[index].fd = -1;
            riolu_segments[index].used = 0;
            riolu_segments[index].removed = 0;
        }
        return 0;
    }

    if (command == RIOLU_IPC_STAT && buffer != 0) {
        char *bytes = (char *)buffer;
        riolu_size_t size = riolu_segments[index].size;
        unsigned long nattch = (unsigned long)riolu_segments[index].nattch;
        int offset;

        /* 只写 PostgreSQL 会读取的字段，避免依赖不同 libc 的结构体尾部填充。 */
        /* arm64 Linux struct shmid_ds：shm_segsz 偏移 48，shm_nattch 偏移 88。 */
        for (offset = 0; offset < 8; offset++) {
            bytes[48 + offset] = (char)(size >> (8 * offset));
            bytes[88 + offset] = (char)(nattch >> (8 * offset));
        }
        return 0;
    }

    if (command == RIOLU_IPC_SET || command == RIOLU_IPC_INFO ||
        command == RIOLU_SHM_INFO) {
        return 0;
    }

    return 0;
}
