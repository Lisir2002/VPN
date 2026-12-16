/*
 * 宿主进程侧的进程与伪终端控制。
 *
 * 目标程序跑在 proot 提供的 Linux 用户态里，宿主负责 fork 出子进程：
 * 伪终端的主端留在应用这边读写，从端接给子进程的标准输入、标准输出与标准错误，
 * 子进程再 execve 目标程序。子进程在 execve 之前会装上系统调用过滤，
 * 过滤规则在同目录的 sandbox.c 里实现。
 */
#include <jni.h>
#include <unistd.h>
#include <fcntl.h>
#include <termios.h>
#include <sys/ioctl.h>
#include <sys/wait.h>
#include <sys/ptrace.h>
#include <sys/stat.h>
#include <errno.h>
#include <string.h>
#include <stdlib.h>
#include <poll.h>

/* 系统调用过滤的入口，实现在 sandbox.c */
extern int riolu_install_sandbox(void);

/* 伪终端从设备路径的长度上限 */
#define PTY_PATH_MAX 256

/* 从设备状态不明时的重试间隔与次数 */
#define EIO_RETRY_MS 20
#define EIO_RETRY_TIMES 3

/*
 * 子进程启动失败时把原因写到终端里。
 * 标准错误已经接到伪终端从端，调用方能直接看到失败原因。
 */
static void report_child_failure(const char *message) {
    if (message == NULL) {
        return;
    }
    size_t length = strlen(message);
    ssize_t written = write(STDERR_FILENO, message, length);
    (void)written;
}

/*
 * 关掉继承来的多余描述符。
 *
 * 子进程只需要伪终端，宿主的文件、套接字、日志都不该露进去，
 * 免得子进程里的程序把宿主的句柄一起带走。
 * 关闭的上限取一个够用的值：应用真正打开的描述符不会太多，
 * 按最大值一路关下去反而拖慢启动。
 */
static void close_inherited_fds(void) {
    long limit = sysconf(_SC_OPEN_MAX);
    if (limit < 0 || limit > 4096) {
        limit = 4096;
    }
    for (int fd = STDERR_FILENO + 1; fd < (int)limit; fd++) {
        close(fd);
    }
}

/*
 * 子进程的准备工作：伪终端、控制终端、工作目录、环境变量、系统调用过滤，
 * 最后才 execve 目标程序。任何一步失败都直接退出，不给目标程序运行的机会。
 *
 * slave 是伪终端从设备的描述符，由父进程在 fork 之前打开后传下来。
 */
static void run_child(int slave, const char *cwd,
                      char *const argv[], char *const envp[]) {
    /*
     * 换成新会话：断开原来的控制终端，才能把伪终端设成自己的控制终端。
     * setsid 只在不是进程组组长时才能成功，失败时退化成只换进程组，
     * 两种情况子进程都是独立的进程组，父进程才能用 kill(-pid, sig) 整组收掉。
     */
    if (setsid() == -1) {
        setpgid(0, 0);
    }

    /* 把伪终端设成控制终端，终端产生的信号（Ctrl-C 之类）才会送到子进程 */
    ioctl(slave, TIOCSCTTY, 0);

    /* 标准输入、标准输出、标准错误全部接到伪终端 */
    if (slave != STDIN_FILENO) {
        dup2(slave, STDIN_FILENO);
    }
    if (slave != STDOUT_FILENO) {
        dup2(slave, STDOUT_FILENO);
    }
    if (slave != STDERR_FILENO) {
        dup2(slave, STDERR_FILENO);
    }
    if (slave > STDERR_FILENO) {
        close(slave);
    }

    close_inherited_fds();

    /*
     * 默认 umask 会把新文件建成只有属主可读，隔离进程里建的文件
     * 应用进程就读不到了；统一放开到 022，让两边能共享工作目录里的文件。
     */
    umask(0022);

    /* 工作目录：目标程序默认在 rootfs 的根目录，这里切到调用方指定的位置 */
    if (cwd != NULL && cwd[0] != '\0') {
        if (chdir(cwd) != 0) {
            report_child_failure("无法切换到指定的工作目录\n");
            _exit(127);
        }
    }

    /*
     * 环境变量：putenv 不会复制字符串，必须自己留一份，
     * 否则函数返回后字符串被回收，子进程看到的环境变量就是乱码。
     */
    for (int i = 0; envp != NULL && envp[i] != NULL; i++) {
        if (strchr(envp[i], '=') == NULL) {
            continue;
        }
        char *entry = strdup(envp[i]);
        if (entry == NULL) {
            continue;
        }
        putenv(entry);
    }

    /* 装上系统调用过滤：装不上就不放目标程序出去跑 */
    if (riolu_install_sandbox() != 0) {
        report_child_failure("无法安装系统调用过滤\n");
        _exit(127);
    }

    execv(argv[0], argv);
    report_child_failure("无法执行目标程序\n");
    _exit(127);
}

/*
 * 把 Java 的字符串数组搬成 C 的字符串数组。
 *
 * 必须在 fork 之前做完：子进程里再调用 JNI 函数不安全，
 * 虚拟机并不保证 fork 出来的子进程还能正常回调。
 */
static char **copy_string_array(JNIEnv *env, jobjectArray array) {
    if (array == NULL) {
        return NULL;
    }
    jsize count = (*env)->GetArrayLength(env, array);
    char **items = calloc((size_t)count + 1, sizeof(char *));
    if (items == NULL) {
        return NULL;
    }
    for (jsize i = 0; i < count; i++) {
        jstring element = (jstring)(*env)->GetObjectArrayElement(env, array, i);
        if (element == NULL) {
            continue;
        }
        const char *text = (*env)->GetStringUTFChars(env, element, NULL);
        if (text != NULL) {
            items[i] = strdup(text);
            (*env)->ReleaseStringUTFChars(env, element, text);
        }
        (*env)->DeleteLocalRef(env, element);
    }
    return items;
}

static void free_string_array(char **items) {
    if (items == NULL) {
        return;
    }
    for (size_t i = 0; items[i] != NULL; i++) {
        free(items[i]);
    }
    free(items);
}

/*
 * 启动子进程：fork 之后把伪终端接给它，子进程再 execve 目标程序。
 * 返回 [子进程 pid, 伪终端主端描述符]。
 */
JNIEXPORT jintArray JNICALL
Java_com_riolu_vpn_linux_NativeExec_spawn(JNIEnv *env, jobject thiz,
                                          jobjectArray argv_array, jobjectArray envp_array,
                                          jstring cwd, jint cols, jint rows, jint flags) {
    (void)thiz;
    (void)flags;

    char **argv = copy_string_array(env, argv_array);
    char **envp = copy_string_array(env, envp_array);
    if (argv == NULL || argv[0] == NULL) {
        free_string_array(argv);
        free_string_array(envp);
        return NULL;
    }

    /* 工作目录同样要提前拷成 C 字符串 */
    char *cwd_path = NULL;
    if (cwd != NULL) {
        const char *text = (*env)->GetStringUTFChars(env, cwd, NULL);
        if (text != NULL) {
            cwd_path = strdup(text);
            (*env)->ReleaseStringUTFChars(env, cwd, text);
        }
    }

    /* 主端：应用一直握着它，用来读写子进程的终端 */
    int master = open("/dev/ptmx", O_RDWR | O_NOCTTY);
    if (master < 0) {
        free_string_array(argv);
        free_string_array(envp);
        free(cwd_path);
        return NULL;
    }
    if (grantpt(master) != 0 || unlockpt(master) != 0) {
        close(master);
        free_string_array(argv);
        free_string_array(envp);
        free(cwd_path);
        return NULL;
    }

    /* 从设备路径由主端算出来 */
    char slave_path[PTY_PATH_MAX];
    if (ptsname_r(master, slave_path, sizeof(slave_path)) != 0) {
        close(master);
        free_string_array(argv);
        free_string_array(envp);
        free(cwd_path);
        return NULL;
    }

    /*
     * 从设备在 fork 之前打开：
     * 一是确认伪终端配对正常，免得子进程带着半残的环境退出；
     * 二是让从设备从头到尾都有人持有。
     * 从设备要是被打开过又全部关掉，内核会把主端挂断（hangup），
     * 之后读主端拿到的是 EIO；子进程还没打开从设备的那一小会儿里，
     * 应用会把这个状态误判成"终端流结束了"。
     */
    int slave = open(slave_path, O_RDWR | O_NOCTTY);
    if (slave < 0) {
        close(master);
        free_string_array(argv);
        free_string_array(envp);
        free(cwd_path);
        return NULL;
    }

    /* 初始窗口大小，终端类程序一上来就按这个尺寸排版 */
    struct winsize size;
    size.ws_col = (unsigned short)(cols > 0 ? cols : 80);
    size.ws_row = (unsigned short)(rows > 0 ? rows : 24);
    size.ws_xpixel = 0;
    size.ws_ypixel = 0;
    ioctl(master, TIOCSWINSZ, &size);

    pid_t pid = fork();
    if (pid < 0) {
        close(master);
        close(slave);
        free_string_array(argv);
        free_string_array(envp);
        free(cwd_path);
        return NULL;
    }

    if (pid == 0) {
        /*
         * 子进程：主端必须马上关掉，
         * 否则主端在子进程里也开着，子进程退出后应用读不到结束标记。
         */
        close(master);
        run_child(slave, cwd_path, argv, envp);
        _exit(127);
    }

    /* 父进程只保留主端：从设备由子进程接着用 */
    close(slave);
    free_string_array(argv);
    free_string_array(envp);
    free(cwd_path);

    jint result[2];
    result[0] = (jint)pid;
    result[1] = (jint)master;
    jintArray output = (*env)->NewIntArray(env, 2);
    if (output != NULL) {
        (*env)->SetIntArrayRegion(env, output, 0, 2, result);
    }
    return output;
}

/*
 * 往伪终端主端写数据，返回实际写入的字节数。
 * 一次写不完时返回真实长度，调用方接着写剩下的部分。
 */
JNIEXPORT jint JNICALL
Java_com_riolu_vpn_linux_NativeExec_write(JNIEnv *env, jobject thiz, jint fd,
                                           jbyteArray data, jint offset, jint length,
                                           jint flags) {
    (void)thiz;
    (void)flags;

    if (data == NULL || offset < 0 || length < 0) {
        return -1;
    }
    jsize total = (*env)->GetArrayLength(env, data);
    if (offset > total || length > total - offset) {
        return -1;
    }
    if (length == 0) {
        return 0;
    }

    char *buffer = malloc((size_t)length);
    if (buffer == NULL) {
        return -1;
    }
    (*env)->GetByteArrayRegion(env, data, offset, length, (jbyte *)buffer);
    ssize_t written = write(fd, buffer, (size_t)length);
    free(buffer);
    return (jint)written;
}

/*
 * 从伪终端主端读一次数据。
 *
 * 返回读到的字节数，超时返回 -1，流结束返回 -2，
 * 从设备状态不明时返回 -3，交给调用方决定要不要再等。
 */
static jint read_once(int fd, char *buffer, size_t length, int timeout_ms) {
    /*
     * 先等可读再读：终端没有数据时不能一直阻塞着，
     * 调用方要能按超时决定是继续等还是先去做别的事。
     */
    struct pollfd descriptor;
    descriptor.fd = fd;
    descriptor.events = POLLIN;
    descriptor.revents = 0;

    int ready;
    do {
        ready = poll(&descriptor, 1, timeout_ms);
    } while (ready < 0 && errno == EINTR);

    if (ready <= 0) {
        return -1;
    }

    ssize_t got = read(fd, buffer, length);
    if (got > 0) {
        return (jint)got;
    }
    if (got == 0) {
        /* 对端已经关闭，终端流结束 */
        return -2;
    }
    if (errno == EINTR) {
        return -1;
    }
    if (errno == EIO) {
        /*
         * 伪终端有个坑：从设备还没打开或者已经关闭时，主端读出来是 EIO，
         * 不是读到 0。子进程刚起来时可能正处在"还没打开从设备"这个窗口里。
         */
        return -3;
    }
    return -1;
}

/*
 * 从伪终端主端读数据，最多阻塞 timeout_ms 毫秒。
 * 超时返回 -1，读到流末尾返回 -2，读到数据返回字节数。
 */
JNIEXPORT jint JNICALL
Java_com_riolu_vpn_linux_NativeExec_read(JNIEnv *env, jobject thiz, jint fd,
                                          jbyteArray buffer, jint offset, jint length,
                                          jint timeout_ms, jint flags) {
    (void)thiz;
    (void)flags;

    if (buffer == NULL || offset < 0 || length < 0) {
        return -1;
    }
    jsize total = (*env)->GetArrayLength(env, buffer);
    if (offset > total || length > total - offset) {
        return -1;
    }
    if (length == 0) {
        return 0;
    }

    char *temporary = malloc((size_t)length);
    if (temporary == NULL) {
        return -1;
    }

    jint got = -1;
    for (int attempt = 0; attempt <= EIO_RETRY_TIMES; attempt++) {
        got = read_once(fd, temporary, (size_t)length,
                        attempt == 0 ? timeout_ms : EIO_RETRY_MS);
        if (got != -3) {
            break;
        }
    }
    if (got == -3) {
        /* 从设备一直没出现：子进程已经退出，终端流结束 */
        got = -2;
    }
    if (got <= 0) {
        free(temporary);
        return got;
    }

    (*env)->SetByteArrayRegion(env, buffer, offset, (jsize)got, (const jbyte *)temporary);
    free(temporary);
    return got;
}

/*
 * 等待子进程退出，返回退出码；被信号杀死时返回负的信号编号。
 */
JNIEXPORT jint JNICALL
Java_com_riolu_vpn_linux_NativeExec_waitFor(JNIEnv *env, jobject thiz, jint pid,
                                             jint flags) {
    (void)env;
    (void)thiz;
    (void)flags;

    int status = 0;
    pid_t result;
    do {
        result = waitpid((pid_t)pid, &status, 0);
    } while (result < 0 && errno == EINTR);

    if (result < 0) {
        return -1;
    }
    if (WIFEXITED(status)) {
        return WEXITSTATUS(status);
    }
    if (WIFSIGNALED(status)) {
        return -WTERMSIG(status);
    }
    return -1;
}

/*
 * 给子进程所在的进程组发信号。
 * 子进程自成一个进程组，用负的 pid 表示整组，目标程序派生的子进程一起收掉。
 */
JNIEXPORT void JNICALL
Java_com_riolu_vpn_linux_NativeExec_signal(JNIEnv *env, jobject thiz, jint pid,
                                            jint sig, jint flags) {
    (void)env;
    (void)thiz;
    (void)flags;

    if (pid <= 0) {
        return;
    }
    kill(-(pid_t)pid, sig);
}

/*
 * 调整伪终端窗口大小，终端类程序收到信号后重新排版。
 */
JNIEXPORT void JNICALL
Java_com_riolu_vpn_linux_NativeExec_resize(JNIEnv *env, jobject thiz, jint fd,
                                            jint cols, jint rows, jint flags) {
    (void)env;
    (void)thiz;
    (void)flags;

    struct winsize size;
    size.ws_col = (unsigned short)(cols > 0 ? cols : 80);
    size.ws_row = (unsigned short)(rows > 0 ? rows : 24);
    size.ws_xpixel = 0;
    size.ws_ypixel = 0;
    ioctl(fd, TIOCSWINSZ, &size);
}

/*
 * 关闭描述符。
 */
JNIEXPORT void JNICALL
Java_com_riolu_vpn_linux_NativeExec_closeFd(JNIEnv *env, jobject thiz, jint fd,
                                             jint flags) {
    (void)env;
    (void)thiz;
    (void)flags;

    if (fd < 0) {
        return;
    }
    close(fd);
}
