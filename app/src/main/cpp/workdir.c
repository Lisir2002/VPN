#include <jni.h>
#include <unistd.h>
#include <fcntl.h>
#include <stdio.h>
#include <errno.h>

static int saved_stdout = -1;
static int saved_stderr = -1;

/*
 * 把当前进程的工作目录切到指定路径。
 *
 * 内核用相对路径读写配置与数据文件，进程默认的工作目录是只读的根目录，
 * 必须先切到应用自己的目录，内核才能正常初始化。
 */
JNIEXPORT jint JNICALL
Java_com_riolu_vpn_vpn_NativeWorkDir_nativeSet(JNIEnv *env, jclass clazz, jstring path) {
    if (path == NULL) {
        return -1;
    }
    const char *dir = (*env)->GetStringUTFChars(env, path, NULL);
    if (dir == NULL) {
        return -1;
    }
    int result = chdir(dir);
    (*env)->ReleaseStringUTFChars(env, path, dir);
    return result;
}

/*
 * 把标准输出与标准错误接到指定文件。
 *
 * 内核是原生库，启动与运行中的诊断信息直接写到进程的标准错误，
 * 不经过应用的日志系统；接出来才能看到内核自己报的原因。
 * 重复调用时保留第一次的备份，只还原一次。
 */
JNIEXPORT jboolean JNICALL
Java_com_riolu_vpn_vpn_NativeWorkDir_nativeRedirect(JNIEnv *env, jclass clazz, jstring path) {
    if (path == NULL || saved_stdout >= 0) {
        return JNI_FALSE;
    }
    const char *file = (*env)->GetStringUTFChars(env, path, NULL);
    if (file == NULL) {
        return JNI_FALSE;
    }
    int fd = open(file, O_WRONLY | O_CREAT | O_APPEND, 0600);
    (*env)->ReleaseStringUTFChars(env, path, file);
    if (fd < 0) {
        return JNI_FALSE;
    }
    saved_stdout = dup(STDOUT_FILENO);
    saved_stderr = dup(STDERR_FILENO);
    if (saved_stdout < 0 || saved_stderr < 0) {
        if (saved_stdout >= 0) close(saved_stdout);
        if (saved_stderr >= 0) close(saved_stderr);
        saved_stdout = -1;
        saved_stderr = -1;
        close(fd);
        return JNI_FALSE;
    }
    dup2(fd, STDOUT_FILENO);
    dup2(fd, STDERR_FILENO);
    close(fd);
    return JNI_TRUE;
}

/* 还原标准输出与标准错误 */
JNIEXPORT void JNICALL
Java_com_riolu_vpn_vpn_NativeWorkDir_nativeRestore(JNIEnv *env, jclass clazz) {
    if (saved_stdout < 0) {
        return;
    }
    fflush(stdout);
    fflush(stderr);
    dup2(saved_stdout, STDOUT_FILENO);
    dup2(saved_stderr, STDERR_FILENO);
    close(saved_stdout);
    close(saved_stderr);
    saved_stdout = -1;
    saved_stderr = -1;
}

/*
 * 探测一个文件描述符是否仍然有效、属于什么类型。
 * 返回的字符串里带着符号链接目标和文件类型，用于确认隧道有没有被接管。
 * 无效时返回以 "error:" 开头的串。
 */
JNIEXPORT jstring JNICALL
Java_com_riolu_vpn_vpn_NativeWorkDir_nativeInspectFd(JNIEnv *env, jclass clazz, jint fd) {
    char link[64];
    char target[256];
    snprintf(link, sizeof(link), "/proc/self/fd/%d", fd);
    ssize_t n = readlink(link, target, sizeof(target) - 1);
    if (n < 0) {
        snprintf(target, sizeof(target), "error:%d", errno);
    } else {
        target[n] = '\0';
    }
    char info[512];
    snprintf(info, sizeof(info), "%s", target);
    return (*env)->NewStringUTF(env, info);
}
