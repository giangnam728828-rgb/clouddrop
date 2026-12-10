package app.clouddrop.android.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import app.clouddrop.android.upload.UploadEngine
import app.clouddrop.android.upload.UploadScheduler
import app.clouddrop.android.upload.UploadService

/** 极简依赖容器：应用里没有 DI 框架，靠这一个单例把依赖串起来 */
object AppGraph {

    lateinit var settings: AppSettings
        private set
    lateinit var secureStore: SecureStore
        private set
    lateinit var db: UploadDb
        private set
    lateinit var api: ApiClient
        private set
    lateinit var engine: UploadEngine
        private set

    private var initialized = false

    fun init(context: Context) {
        if (initialized) return
        val app = context.applicationContext
        settings = AppSettings(app)
        secureStore = SecureStore(app)
        db = UploadDb(app)
        api = ApiClient(settings, secureStore)
        engine = UploadEngine(app, db, api, settings)
        UploadScheduler.ensurePeriodic(app)
        registerNetworkCallback(app)
        initialized = true
    }

    val loggedIn: Boolean get() = !secureStore.loadToken().isNullOrBlank()

    private fun registerNetworkCallback(context: Context) {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
        try {
            cm.registerDefaultNetworkCallback(
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        // 网络恢复：只续传"因断网暂停"的任务，用户手动暂停的不动
                        val resumed = engine.resumeNetworkPaused()
                        if (resumed > 0) UploadService.start(context)
                    }
                },
            )
        } catch (e: Exception) {
            // 极少数设备上权限/回调不可用时不影响主流程
        }
    }
}
