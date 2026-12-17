package com.riolu.vpn.ui.vm

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 工具审批与执行线程切换的回归用例：
 * 用户在界面上点确认后，点击回调不能因为等待方仍在主线程上而被后续工作拖慢。
 */
class ToolDispatchTest {

    @Test
    fun 工具本体切到后台线程执行且阻塞期间调用线程保持可用() {
        val mainExecutor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "test-main") }
        val mainDispatcher = mainExecutor.asCoroutineDispatcher()
        val scope = CoroutineScope(mainDispatcher)
        try {
            val mainThread = runBlocking(mainDispatcher) { Thread.currentThread() }
            val started = CountDownLatch(1)
            val release = CountDownLatch(1)
            val finished = CountDownLatch(1)
            var toolThread: Thread? = null
            val job = scope.launch {
                runToolOffMain {
                    toolThread = Thread.currentThread()
                    started.countDown()
                    release.await(5, TimeUnit.SECONDS)
                }
                finished.countDown()
            }
            assertTrue("工具应在后台线程启动", started.await(2, TimeUnit.SECONDS))
            assertNotSame("工具本体不应跑在调用线程上", mainThread, toolThread)

            // 工具被阻塞住时，调用线程仍能执行其他任务，说明主线程没有被占用
            val ping = CountDownLatch(1)
            scope.launch { ping.countDown() }
            assertTrue("工具执行期间调用线程应保持可用", ping.await(2, TimeUnit.SECONDS))

            release.countDown()
            assertTrue("工具最终应执行完成", finished.await(2, TimeUnit.SECONDS))
            runBlocking { job.join() }
        } finally {
            mainDispatcher.close()
            mainExecutor.shutdownNow()
        }
    }

    @Test
    fun 等待确认在后台线程恢复不拖慢确认回调() {
        val gate = CompletableDeferred<Boolean>()
        val done = CountDownLatch(1)
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val job = scope.launch {
            val allowed = awaitApprovalOffMain(gate)
            assertTrue(allowed)
            // 模拟确认后同一上下文中紧跟的耗时准备；修复前它会直接跑在点击所在线程上
            Thread.sleep(600)
            done.countDown()
        }
        val start = System.nanoTime()
        gate.complete(true)
        val elapsedMs = (System.nanoTime() - start) / 1_000_000
        assertTrue("点确认应立即返回，而不是等后续准备跑完（实际 ${elapsedMs}ms）", elapsedMs < 300)
        assertTrue("确认后的工作最终应完成", done.await(2, TimeUnit.SECONDS))
        runBlocking { job.join() }
    }
}