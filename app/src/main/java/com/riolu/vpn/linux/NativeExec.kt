package com.riolu.vpn.linux

/**
 * 本地 Linux 用户态的进程控制。
 *
 * 应用要在 Android 上跑真正的 Linux 用户态（proot + Alpine rootfs）：
 * 宿主进程 fork 出子进程，把伪终端接给子进程的标准输入、标准输出与标准错误，
 * 子进程再 execve 目标程序。
 * 子进程在 execve 之前会装上系统调用过滤，限制它能调用的系统调用。
 */
object NativeExec {

    /** 原生库有没有加载成功，调用前先看它 */
    @Volatile
    var loaded: Boolean = false
        private set

    init {
        loaded = runCatching {
            System.loadLibrary(LIBRARY_NAME)
        }.isSuccess
    }

    /**
     * 启动子进程，并把伪终端接给它。
     *
     * 返回 [子进程 pid, 伪终端主端描述符]，
     * 主端就是读写子进程终端数据的那个描述符。
     */
    fun spawn(argv: Array<String>, envp: Array<String>, cwd: String, cols: Int, rows: Int): IntArray? {
        ensureLoaded()
        return spawn(argv, envp, cwd, cols, rows, RESERVED)
    }

    /**
     * 往伪终端主端写数据，返回实际写入的字节数。
     * 一次写不完时返回真实长度，调用方接着写剩下的部分。
     */
    fun write(fd: Int, data: ByteArray, offset: Int, length: Int): Int {
        ensureLoaded()
        return write(fd, data, offset, length, RESERVED)
    }

    /**
     * 从伪终端主端读数据，最多阻塞 timeoutMs 毫秒。
     *
     * 超时返回 -1，读到流末尾返回 -2，读到数据返回字节数。
     */
    fun read(fd: Int, buffer: ByteArray, offset: Int, length: Int, timeoutMs: Int): Int {
        ensureLoaded()
        return read(fd, buffer, offset, length, timeoutMs, RESERVED)
    }

    /**
     * 等待子进程退出，返回退出码。
     * 被信号杀死时返回负的信号编号。
     */
    fun waitFor(pid: Int): Int {
        ensureLoaded()
        return waitFor(pid, RESERVED)
    }

    /**
     * 给子进程所在的进程组发信号，进程组里的子程序一起收掉。
     */
    fun signal(pid: Int, sig: Int) {
        ensureLoaded()
        signal(pid, sig, RESERVED)
    }

    /**
     * 调整伪终端窗口大小，终端类程序收到后重新排版。
     */
    fun resize(fd: Int, cols: Int, rows: Int) {
        ensureLoaded()
        resize(fd, cols, rows, RESERVED)
    }

    /**
     * 关闭描述符。
     */
    fun closeFd(fd: Int) {
        ensureLoaded()
        closeFd(fd, RESERVED)
    }

    /**
     * 给当前进程装上系统调用过滤，成功返回 true。
     *
     * 过滤器一旦装上就撤不下来，装好之后这个进程再也不能调用被拦掉的系统调用，
     * 只适合在确定用不到这些能力的子进程里用。
     */
    fun installChildSandbox(): Boolean {
        ensureLoaded()
        return installChildSandbox(RESERVED)
    }

    /**
     * 禁止同 UID 进程（包括本地 Linux 环境里的 guest）用 ptrace / process_vm_*
     * 附加并读写当前进程内存。应用启动早期调用一次即可。
     */
    fun protectHostProcess(): Boolean {
        if (!loaded) return false
        return protectHostProcess(RESERVED)
    }

    /**
     * 原生库没加载成功时抛出中文提示。
     *
     * 直接调用原生方法会得到 UnsatisfiedLinkError，
     * 那个异常看不出是哪个环节没配好，换成中文提示更容易定位。
     */
    private fun ensureLoaded() {
        if (!loaded) {
            throw IllegalStateException("本地 Linux 运行库未能加载，无法启动本地 Linux 环境")
        }
    }

    /*
     * 下面的原生方法与上面的公开方法同名，多一个保留参数。
     * 公开方法先做加载检查再调它们，参数个数不同才能在字节码里分成两个方法，
     * 公开方法的名字与 JNI 符号才能保持一致。
     */

    private external fun spawn(
        argv: Array<String>,
        envp: Array<String>,
        cwd: String,
        cols: Int,
        rows: Int,
        reserved: Int,
    ): IntArray?

    private external fun write(
        fd: Int,
        data: ByteArray,
        offset: Int,
        length: Int,
        reserved: Int,
    ): Int

    private external fun read(
        fd: Int,
        buffer: ByteArray,
        offset: Int,
        length: Int,
        timeoutMs: Int,
        reserved: Int,
    ): Int

    private external fun waitFor(pid: Int, reserved: Int): Int

    private external fun signal(pid: Int, sig: Int, reserved: Int)

    private external fun resize(fd: Int, cols: Int, rows: Int, reserved: Int)

    private external fun closeFd(fd: Int, reserved: Int)

    private external fun installChildSandbox(reserved: Int): Boolean

    private external fun protectHostProcess(reserved: Int): Boolean

    /** 原生库名，对应 CMake 里的 riolu_exec 目标 */
    private const val LIBRARY_NAME = "riolu_exec"

    /** 原生方法的保留参数，当前固定为 0 */
    private const val RESERVED = 0
}
