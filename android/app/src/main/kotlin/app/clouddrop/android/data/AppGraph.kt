package app.clouddrop.android.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import app.clouddrop.android.upload.UploadEngine
import app.clouddrop.android.upload.UploadScheduler
import app.clouddrop.android.upload.UploadService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** 极简依赖容器：应用里没有 DI 框架，靠这一个单例把依赖串起来 */
object AppGraph {

    private val networkScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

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

    @Volatile
    private var initialized = false

    @Synchronized
    fun init(context: Context) {
        if (initialized) return
        val app = context.applicationContext
        settings = AppSettings(app)
        secureStore = SecureStore(app)
        db = UploadDb(app)
        api = ApiClient(settings, secureStore)
        engine = UploadEngine(app, db, api, settings)
        initialized = true

        // WorkManager can touch its internal database during enqueue. It is not
        // required to render the first frame, so keep startup orchestration off main.
        networkScope.launch {
            runCatching { UploadScheduler.ensurePeriodic(app) }
            runCatching { registerNetworkCallback(app) }
        }
    }

    val loggedIn: Boolean get() = !secureStore.loadToken().isNullOrBlank()

    private fun registerNetworkCallback(context: Context) {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
        try {
            cm.registerDefaultNetworkCallback(
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        // Connectivity callbacks can arrive on the main thread. Resume
                        // checks touch SQLite, so keep all of that work off the UI thread.
                        networkScope.launch {
                            val resumed = engine.resumeNetworkPaused()
                            if (resumed > 0) UploadService.start(context)
                        }
                    }
                },
            )
        } catch (e: Exception) {
            // 极少数设备上权限/回调不可用时不影响主流程
        }
    }
}
