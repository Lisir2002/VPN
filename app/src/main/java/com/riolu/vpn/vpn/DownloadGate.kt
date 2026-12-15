package com.riolu.vpn.vpn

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
 */
class DownloadGate {

    private val lock = ReentrantLock()
    private val resumed = lock.newCondition()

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

    /** 取消：结束等待并让下载循环抛出取消异常 */
    fun cancel() {
        lock.withLock {
            isCancelled = true
            isPaused = false
            resumed.signalAll()
        }
    }

    /** 下载循环每读一块前调用；暂停时挂起等待，取消时抛异常 */
    fun awaitResume() {
        lock.withLock {
            while (isPaused && !isCancelled) resumed.await()
            if (isCancelled) throw DownloadCancelledException()
        }
    }
}
