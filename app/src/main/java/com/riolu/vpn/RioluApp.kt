package com.riolu.vpn

import android.app.Application
import com.riolu.vpn.data.Repository
import com.riolu.vpn.log.CrashHandler
import com.riolu.vpn.log.RioluLogger
import com.riolu.vpn.net.PersistentCookieJar
import com.riolu.vpn.net.PortalClient
import com.riolu.vpn.net.SecretStore
import com.riolu.vpn.vpn.CoreApi
import com.riolu.vpn.vpn.CoreManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class RioluApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        // 日志与崩溃捕获要在任何业务初始化之前就位
        RioluLogger.init(this)
        CrashHandler.install(this)
        RioluLogger.i("App", "应用启动，版本 ${packageManager.getPackageInfo(packageName, 0).versionName}")
        container = AppContainer(this)
        // 站点有访问校验，启动时就把挑战请求发出去，让等待和界面展示重叠
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            runCatching { container.portal.warmUp() }
        }
    }
}

/** 手写依赖容器：组件数量少，不引入注入框架 */
class AppContainer(context: android.content.Context) {

    val secretStore = SecretStore(context)
    private val cookieJar = PersistentCookieJar(secretStore)
    val portal = PortalClient(cookieJar, secretStore)
    val coreApi = CoreApi(CoreManager.secret(secretStore))
    val repository = Repository(context, portal, coreApi, secretStore)
}
