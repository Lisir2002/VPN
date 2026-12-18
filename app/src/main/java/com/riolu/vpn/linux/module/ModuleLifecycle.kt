package com.riolu.vpn.linux.module

/**
 * 模块生命周期外壳。
 *
 * 各模块按统一接口提供启动、停止、健康检查、日志目录、备份与回滚、升级钩子；
 * 具体进程的拉起与回收仍由现有容器运行环境执行，本接口不绕过容器隔离直接操作宿主。
 */
interface ModuleLifecycle {

    /** 模块清单（身份、版本、目录、socket 与资源限制） */
    fun manifest(): ModuleManifest

    /** 当前生命周期状态 */
    fun state(): ModuleState

    /** 启动模块；返回的启动命令在容器内执行，不拼接未经校验的外部输入 */
    fun startCommand(): List<String>

    /** 停止模块；返回的停止命令在容器内执行 */
    fun stopCommand(): List<String>

    /** 健康检查：基于就绪信号判定是否可用，不把进程存在误判为健康 */
    fun healthCheck(readySignal: Boolean, reason: String): ModuleHealth

    /** 备份模块数据；返回备份产物在容器内的存放目录 */
    fun backupCommand(): List<String>

    /** 回滚到上一个备份；升级失败时由宿主适配器触发 */
    fun rollbackCommand(): List<String>

    /** 升级钩子：返回升级前需要执行的步骤清单；物理数据路径保持不变 */
    fun upgradeHook(): List<String>
}
