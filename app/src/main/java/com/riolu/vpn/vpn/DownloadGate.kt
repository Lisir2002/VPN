package com.riolu.vpn.vpn

import okhttp3.Call
import java.io.IOException
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** 用户主动取消了下载：上层据此清理半截文件，不再当成失败报错 */
class DownloadCancelledException : IOException("下载已取消")

/**
 * 下载暂停闸门。
 *
 * 下载循环每读一块之前调用 [awaitResume]：暂停时原地等待，继续后接着读同一条连接，
 * 已经写进文件的字节不会丢；取消时抛 [DownloadCancelledException]，由上层删除半截文件。
 * 安装包、内核与字体包共用同一套语义：暂停保留进度，取消才清空。
 *
 * 分块并行下载会同时开多条连接，取消时这些连接由这里一并断开，
 * 下载线程不会卡在下一次读取上等超时。
 */
class DownloadGate {

    private val lock = ReentrantLock()
    private val resumed = lock.newCondition()

    /** 正在进行的连接：取消时一并断开 */
    private val calls = mutableSetOf<Call>()

    /** 是否处于暂停中，界面据此显示「继续下载」 */
    var isPaused: Boolean = false
        private set

    /** 是否已被取消，下载循环与线路切换都靠它判断该不该继续 */
    var isCancelled: Boolean = false
        private set

    /** 每次新的下载开始时复位状态 */
    fun reset() {
        lock.withLock {
            isPaused = false
            isCancelled = false
            calls.clear()
        }
    }

    /** 暂停：保留当前连接与已下载的部分，等用户点继续 */
    fun pause() {
        lock.withLock {
            if (!isCancelled) isPaused = true
        }
    }

    /** 继续：唤醒等待中的读取循环，从断点接着读 */
    fun resume() {
        lock.withLock {
            isPaused = false
            resumed.signalAll()
        }
    }

    /** 取消：结束等待、断开在途连接并让下载循环抛出取消异常 */
    fun cancel() {
        val pending = lock.withLock {
            isCancelled = true
            isPaused = false
            resumed.signalAll()
            calls.toList().also { calls.clear() }
        }
        pending.forEach { call -> runCatching { call.cancel() } }
    }

    /** 下载循环每读一块前调用；暂停时挂起等待，取消时抛异常 */
    fun awaitResume() {
        lock.withLock {
            while (isPaused && !isCancelled) resumed.await()
            if (isCancelled) throw DownloadCancelledException()
        }
    }

    /** 登记一条连接；已经取消时立刻断开，随后读取会失败并由下载循环报出取消 */
    fun track(call: Call) {
        val drop = lock.withLock {
            if (isCancelled) {
                true
            } else {
                calls.add(call)
                false
            }
        }
        if (drop) runCatching { call.cancel() }
    }

    /** 连接结束（成功或失败）后撤销登记 */
    fun untrack(call: Call) {
        lock.withLock { calls.remove(call) }
    }

    /** 断开当前登记的全部连接，但不改取消状态：分块失败要退回单连接时用 */
    fun cancelCalls() {
        val pending = lock.withLock { calls.toList().also { calls.clear() } }
        pending.forEach { call -> runCatching { call.cancel() } }
    }
}
