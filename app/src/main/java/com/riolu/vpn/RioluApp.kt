package com.riolu.vpn

import android.app.Application
import com.riolu.vpn.data.AccountRepository
import com.riolu.vpn.data.AiProviderRepository
import com.riolu.vpn.data.AppUpdateRepository
import com.riolu.vpn.data.ConversationRepository
import com.riolu.vpn.data.KernelRepository
import com.riolu.vpn.data.NodeRepository
import com.riolu.vpn.data.Repository
import com.riolu.vpn.data.RoutingRepository
import com.riolu.vpn.data.WorkspaceRepository
import com.riolu.vpn.linux.NativeExec
import com.riolu.vpn.log.CrashHandler
import com.riolu.vpn.log.Diagnostics
import com.riolu.vpn.log.RioluLogger
import com.riolu.vpn.net.PersistentCookieJar
import com.riolu.vpn.net.PortalClient
import com.riolu.vpn.net.SecretStore
import com.riolu.vpn.vpn.CoreApi
import com.riolu.vpn.vpn.CoreManager
import com.riolu.vpn.vpn.DownloadMirrors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class RioluApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        // 本地 Linux 环境与主进程共享 UID：尽早禁止 guest 通过 ptrace / process_vm_* 附加主进程
        runCatching { NativeExec.protectHostProcess() }
        // 日志与崩溃捕获要在任何业务初始化之前就位
        RioluLogger.init(this)
        // 公式渲染依赖的应用上下文；ContentProvider 也会初始化一次，这里再兜底一次
        runCatching { ru.noties.jlatexmath.JLatexMathAndroid.init(this) }
        CrashHandler.install(this)
        DownloadMirrors.init(this)
        RioluLogger.i("App", "应用启动，版本 ${packageManager.getPackageInfo(packageName, 0).versionName}")
        container = AppContainer(this)
        // 站点有访问校验，启动时就把挑战请求发出去，让等待和界面展示重叠
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            runCatching { container.portal.warmUp() }
        }
    }
}

/**
 * 手写依赖容器：组件数量少，不引入注入框架。
 *
 * 按域装配：自包含域（内核/应用更新/分流）与核心域（账号/节点）各自独立，
 * Repository 只做 facade 转发；UI 反馈三态注入各域，保证同一引用。
 */
class AppContainer(context: android.content.Context) {

    val secretStore = SecretStore(context)
    private val cookieJar = PersistentCookieJar(secretStore)
    val portal = PortalClient(cookieJar, secretStore)
    val coreApi = CoreApi(CoreManager.secret(secretStore))

    init {
        Diagnostics.init(context)
    }

    /** UI 共享反馈三态：notice/lastError/busy，注入各域与 facade 同一引用 */
    private val notice = MutableStateFlow<String?>(null)
    private val lastError = MutableStateFlow<String?>(null)
    private val busy = MutableStateFlow(false)

    // 自包含域
    val kernelRepository = KernelRepository(context)
    val routingRepository = RoutingRepository(context)
    val appUpdateRepository = AppUpdateRepository(context, notice)
    val workspaceRepository = WorkspaceRepository(secretStore)
    val conversationRepository = ConversationRepository(context, secretStore, workspaceRepository)
    val aiProviderRepository = AiProviderRepository(secretStore)

    // 核心域
    val nodeRepository = NodeRepository(context, secretStore, portal, coreApi, notice, lastError, busy)
    val accountRepository = AccountRepository(
        context = context,
        portal = portal,
        store = secretStore,
        notice = notice,
        lastError = lastError,
        busy = busy,
        nodes = nodeRepository,
        appUpdate = appUpdateRepository,
    )

    val repository = Repository(
        appContext = context,
        notice = notice,
        lastError = lastError,
        busy = busy,
        account = accountRepository,
        node = nodeRepository,
        kernel = kernelRepository,
        appUpdater = appUpdateRepository,
        routing = routingRepository,
        conversation = conversationRepository,
        workspace = workspaceRepository,
        aiProvider = aiProviderRepository,
        coreApi = coreApi,
    )
}
