/*
 * 子进程的系统调用过滤（seccomp-BPF）。
 *
 * 应用要在 Android 上跑真正的 Linux 用户态（proot + Alpine rootfs）。
 * 子进程用不到挂载、改根目录、切换命名空间这类能影响宿主环境的调用，
 * 把它们拦掉，跑偏的子进程就破坏不了宿主的环境。
 * proot 靠 ptrace 与跨进程内存读写来拦截系统调用、改写路径，
 * 这几个必须放行，否则 proot 根本起不来。注意：该过滤不是 UID 隔离边界，
 * 应用主进程在启动时另通过 PR_SET_DUMPABLE=0 阻止 guest 附加/读写主进程内存。
 */
#include <jni.h>
#include <unistd.h>
#include <errno.h>
#include <string.h>
#include <stdlib.h>
#include <stddef.h>
#include <sys/prctl.h>
#include <sys/ptrace.h>
#include <sys/syscall.h>
#include <linux/filter.h>
#include <linux/seccomp.h>
#include <linux/audit.h>

/*
 * 架构检查用的值必须与运行架构一致：
 * 规则里的系统调用号是按 64 位架构写的，架构对不上就不能按这套规则解释。
 * 正式构建只有 arm64-v8a，见工程里的 abiFilters 配置。
 */
#ifndef AUDIT_ARCH_AARCH64
#define AUDIT_ARCH_AARCH64 0xC00000B7
#endif
#if defined(__aarch64__)
#define SANDBOX_AUDIT_ARCH AUDIT_ARCH_AARCH64
#else
#define SANDBOX_AUDIT_ARCH AUDIT_ARCH_X86_64
#endif

/* 过滤表的长度上限：规则条数固定，够用即可 */
#define FILTER_MAX_INSNS 160

/*
 * 命名空间标志位。
 * CLONE_NEW* 分布在低位与高位，而且高位里并不连续：
 * 0x01000000 是普通的 CLONE_CHILD_SETTID，不是命名空间标志，
 * 不能用一个连续掩码把整段高位都拦掉，否则正常的 fork/clone 都会返回 EPERM。
 * 这里按每个命名空间标志逐位组合：NEWTIME/NEWNS/NEWCGROUP/NEWUTS/NEWIPC/NEWUSER/NEWPID/NEWNET。
 */
#define CLONE_NS_MASK 0x7e020080u

/*
 * 要拦掉的系统调用。
 *
 * 挂载、改根目录、切换命名空间会动到宿主的环境；
 * 改身份、加载内核模块、换时间、改时钟属于本地 Linux 环境用不到的能力；
 * bpf 与 perf_event_open 能拿到内核里的执行上下文，一并挡掉。
 */
static const int kDeniedSyscalls[] = {
    __NR_mount, __NR_umount2, __NR_chroot, __NR_pivot_root,
    __NR_setns, __NR_unshare, __NR_reboot,
    __NR_kexec_load, __NR_init_module, __NR_finit_module, __NR_delete_module,
    __NR_mount_setattr, __NR_open_tree, __NR_move_mount,
    __NR_fsopen, __NR_fsconfig, __NR_fsmount,
    __NR_setuid, __NR_setgid, __NR_setreuid, __NR_setregid, __NR_setgroups, __NR_capset,
    __NR_add_key, __NR_keyctl, __NR_request_key,
    __NR_perf_event_open, __NR_bpf, __NR_userfaultfd,
    __NR_personality, __NR_settimeofday, __NR_clock_settime, __NR_clock_adjtime, __NR_adjtimex,
    __NR_acct, __NR_quotactl, __NR_execveat,
    /* 以下调用可能绕过 proot 的路径翻译或异步发起文件访问，本地环境用不到，一并拒绝 */
#ifdef __NR_openat2
    __NR_openat2,
#endif
#ifdef __NR_io_uring_setup
    __NR_io_uring_setup,
#endif
#ifdef __NR_io_uring_enter
    __NR_io_uring_enter,
#endif
#ifdef __NR_io_uring_register
    __NR_io_uring_register,
#endif
#ifdef __NR_pidfd_getfd
    __NR_pidfd_getfd,
#endif
};

/* 组装规则用的缓冲 */
struct filter_builder {
    struct sock_filter *insn;
    size_t count;
    size_t capacity;
};

/* 追加一条普通指令 */
static void put_stmt(struct filter_builder *builder, unsigned short code, unsigned int k) {
    if (builder->count >= builder->capacity) {
        return;
    }
    struct sock_filter *insn = &builder->insn[builder->count++];
    insn->code = code;
    insn->jt = 0;
    insn->jf = 0;
    insn->k = k;
}

/* 追加一条跳转指令，jt 与 jf 是命中与否各跳过的指令条数 */
static void put_jump(struct filter_builder *builder, unsigned short code, unsigned int k,
                     unsigned char jt, unsigned char jf) {
    if (builder->count >= builder->capacity) {
        return;
    }
    struct sock_filter *insn = &builder->insn[builder->count++];
    insn->code = code;
    insn->jt = jt;
    insn->jf = jf;
    insn->k = k;
}

/*
 * clone 的处理。
 *
 * 第一个参数就是标志位，带了 CLONE_NEW* 才拒绝，其余放行。
 * 系统调用号取自 <sys/syscall.h>，编译到 arm64 上就是 aarch64 的编号：
 * clone 是 220；x86_64 的 56 在 aarch64 上是 openat，按 56 过滤会把打开文件全拦掉。
 * 规则布局（相对块首）：
 *   0 载入系统调用号
 *   1 不是 clone 就跳过整块（跳过 4 条，落到下一块开头）
 *   2 载入标志位
 *   3 命中任一命名空间标志 → 跳过 1 条到拒绝
 *   4 放行
 *   5 拒绝
 */
static void build_clone_rule(struct filter_builder *builder) {
    put_stmt(builder, BPF_LD | BPF_W | BPF_ABS, (unsigned int)offsetof(struct seccomp_data, nr));
    put_jump(builder, BPF_JMP | BPF_JEQ | BPF_K, (unsigned int)__NR_clone, 0, 4);
    put_stmt(builder, BPF_LD | BPF_W | BPF_ABS, (unsigned int)offsetof(struct seccomp_data, args[0]));
    put_jump(builder, BPF_JMP | BPF_JSET | BPF_K, CLONE_NS_MASK, 1, 0);
    put_stmt(builder, BPF_RET | BPF_K, SECCOMP_RET_ALLOW);
    put_stmt(builder, BPF_RET | BPF_K, SECCOMP_RET_ERRNO | (EPERM & SECCOMP_RET_DATA));
}

/*
 * clone3 的处理。
 *
 * clone3 的标志位藏在 clone_args 结构体里，经典 BPF 过滤器读不到用户内存，
 * 无法安全地逐位检查命名空间标志。这里统一让 clone3 返回 ENOSYS，
 * 调用方会回退到 clone，clone 的规则会完整检查命名空间标志。
 *
 * 规则布局（相对块首）：
 *   0 载入系统调用号
 *   1 不是 clone3 就跳过整块
 *   2 返回 ENOSYS
 */
static void build_clone3_rule(struct filter_builder *builder) {
    put_stmt(builder, BPF_LD | BPF_W | BPF_ABS, (unsigned int)offsetof(struct seccomp_data, nr));
    put_jump(builder, BPF_JMP | BPF_JEQ | BPF_K, (unsigned int)__NR_clone3, 0, 1);
    put_stmt(builder, BPF_RET | BPF_K, SECCOMP_RET_ERRNO | (ENOSYS & SECCOMP_RET_DATA));
}

/*
 * 组装完整规则。
 *
 * 顺序：架构检查 → 放行 proot 依赖的调用 → 拦掉危险调用 →
 * 处理 clone 与 clone3 → 其余放行。
 * 每个分支块都自己重新载入系统调用号，谁也不依赖别人的寄存器状态。
 */
static void build_filter(struct filter_builder *builder) {
    put_stmt(builder, BPF_LD | BPF_W | BPF_ABS, (unsigned int)offsetof(struct seccomp_data, arch));
    /* 架构对上就跳过这条，架构对不上说明规则里的系统调用号不能按这套解释 */
    put_jump(builder, BPF_JMP | BPF_JEQ | BPF_K, SANDBOX_AUDIT_ARCH, 1, 0);
    put_stmt(builder, BPF_RET | BPF_K, SECCOMP_RET_KILL_PROCESS);

    put_stmt(builder, BPF_LD | BPF_W | BPF_ABS, (unsigned int)offsetof(struct seccomp_data, nr));

    /*
     * proot 依赖 ptrace 与跨进程内存读写来拦截系统调用，
     * 这几个放在拦截规则前面，保证它们一定被放行。
     */
    put_jump(builder, BPF_JMP | BPF_JEQ | BPF_K, (unsigned int)__NR_ptrace, 0, 1);
    put_stmt(builder, BPF_RET | BPF_K, SECCOMP_RET_ALLOW);
    put_jump(builder, BPF_JMP | BPF_JEQ | BPF_K, (unsigned int)__NR_process_vm_readv, 0, 1);
    put_stmt(builder, BPF_RET | BPF_K, SECCOMP_RET_ALLOW);
    put_jump(builder, BPF_JMP | BPF_JEQ | BPF_K, (unsigned int)__NR_process_vm_writev, 0, 1);
    put_stmt(builder, BPF_RET | BPF_K, SECCOMP_RET_ALLOW);

    for (size_t i = 0; i < sizeof(kDeniedSyscalls) / sizeof(kDeniedSyscalls[0]); i++) {
        put_jump(builder, BPF_JMP | BPF_JEQ | BPF_K, (unsigned int)kDeniedSyscalls[i], 0, 1);
        put_stmt(builder, BPF_RET | BPF_K, SECCOMP_RET_ERRNO | (EPERM & SECCOMP_RET_DATA));
    }

    build_clone_rule(builder);
    build_clone3_rule(builder);

    put_stmt(builder, BPF_RET | BPF_K, SECCOMP_RET_ALLOW);
}

/*
 * 把规则装到当前进程。
 *
 * 过滤器一旦装上就撤不下来，只能在 execve 之前的子进程里用，
 * 所以调用点必须落在 fork 之后的子进程分支里。
 */
static int install_filter(void) {
    struct sock_filter insns[FILTER_MAX_INSNS];
    struct sock_fprog program;
    struct filter_builder builder;

    builder.insn = insns;
    builder.count = 0;
    builder.capacity = FILTER_MAX_INSNS;

    build_filter(&builder);
    if (builder.count == 0) {
        return -1;
    }

    program.len = (unsigned short)builder.count;
    program.filter = insns;

    /*
     * 普通应用没有特权，必须先声明放弃提权，内核才肯装过滤器。
     * 这一步必须在装过滤器之前做，装上就撤不掉了。
     */
    if (prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0) != 0) {
        return -1;
    }
    if (prctl(PR_SET_SECCOMP, SECCOMP_MODE_FILTER, &program) != 0) {
        return -1;
    }
    return 0;
}

/*
 * 给当前进程装上系统调用过滤，成功返回 0。
 */
int riolu_install_sandbox(void) {
    return install_filter();
}

/*
 * 给当前进程装上系统调用过滤。
 *
 * 装好之后这个进程再也不能调用被拦掉的那些系统调用，而且撤不下来，
 * 只适合在确定用不到这些能力的子进程里用。
 */
JNIEXPORT jboolean JNICALL
Java_com_riolu_vpn_linux_NativeExec_installChildSandbox(JNIEnv *env, jobject thiz, jint flags) {
    (void)env;
    (void)thiz;
    (void)flags;

    return riolu_install_sandbox() == 0 ? JNI_TRUE : JNI_FALSE;
}

/*
 * 主进程侧防护：禁止同 UID 的其他进程（含本地 Linux 环境里的 guest）通过
 * ptrace / process_vm_readv / process_vm_writev 附加并读写当前进程内存。
 * 子进程 execve 后 dumpable 会恢复默认值，不影响 proot 跟踪自己的子进程。
 */
JNIEXPORT jboolean JNICALL
Java_com_riolu_vpn_linux_NativeExec_protectHostProcess(JNIEnv *env, jobject thiz, jint reserved) {
    (void)env;
    (void)thiz;
    (void)reserved;

    return prctl(PR_SET_DUMPABLE, 0, 0, 0, 0) == 0 ? JNI_TRUE : JNI_FALSE;
}
