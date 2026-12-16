package com.riolu.vpn.vpn

import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class DownloadGateTest {

    @Test
    fun 暂停后等待继续才放行() {
        val gate = DownloadGate()
        gate.pause()
        val started = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val worker = Thread {
            started.countDown()
            gate.awaitResume()
            finished.countDown()
        }
        worker.start()
        assertTrue(started.await(2, TimeUnit.SECONDS))
        assertFalse("暂停中不应放行", finished.await(200, TimeUnit.MILLISECONDS))
        gate.resume()
        assertTrue("继续后应接着往下走", finished.await(2, TimeUnit.SECONDS))
    }

    @Test
    fun 取消后等待中的下载抛出取消异常() {
        val gate = DownloadGate()
        gate.pause()
        val started = CountDownLatch(1)
        val thrown = CountDownLatch(1)
        val cancelled = AtomicBoolean(false)
        val worker = Thread {
            started.countDown()
            try {
                gate.awaitResume()
            } catch (e: DownloadCancelledException) {
                cancelled.set(true)
            } finally {
                thrown.countDown()
            }
        }
        worker.start()
        assertTrue(started.await(2, TimeUnit.SECONDS))
        gate.cancel()
        assertTrue(thrown.await(2, TimeUnit.SECONDS))
        assertTrue(cancelled.get())
        assertThrows(DownloadCancelledException::class.java) { gate.awaitResume() }
    }

    @Test
    fun 取消后登记的连接立刻断开() {
        val gate = DownloadGate()
        val call = OkHttpClient().newCall(
            Request.Builder().url("https://example.com/").build(),
        )
        gate.cancel()
        gate.track(call)
        assertTrue(call.isCanceled())
    }

    @Test
    fun 复位后回到正常下载() {
        val gate = DownloadGate()
        gate.pause()
        gate.cancel()
        gate.reset()
        gate.awaitResume()
        assertFalse(gate.isPaused)
        assertFalse(gate.isCancelled)
    }
}
