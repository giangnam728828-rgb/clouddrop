package app.clouddrop.android.data

import android.content.Context
import android.content.SharedPreferences

class AppSettings(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("clouddrop_settings", Context.MODE_PRIVATE)

    var serverBaseUrl: String
        get() {
            val saved = prefs.getString(KEY_BASE_URL, DEFAULT_BASE_URL) ?: DEFAULT_BASE_URL
            // Upgrade installs may still have the old placeholder saved in SharedPreferences.
            return if (saved.contains("YOUR-SUBDOMAIN", ignoreCase = true)) {
                DEFAULT_BASE_URL
            } else {
                normalize(saved)
            }
        }
        set(value) {
            prefs.edit().putString(KEY_BASE_URL, normalize(value)).apply()
        }

    /** 分享链接是 bearer capability：本机单独保存，不随上传任务历史清理。 */
    fun saveShareUrl(collectionId: String, url: String) {
        if (collectionId.isBlank() || url.isBlank()) return
        prefs.edit().putString(KEY_SHARE_URL_PREFIX + collectionId, url).apply()
    }

    fun getShareUrl(collectionId: String): String? =
        prefs.getString(KEY_SHARE_URL_PREFIX + collectionId, null)

    fun removeShareUrl(collectionId: String) {
        prefs.edit().remove(KEY_SHARE_URL_PREFIX + collectionId).apply()
    }

    var lastExpiryChoice: String
        get() = prefs.getString(KEY_EXPIRY, "7d") ?: "7d"
        set(value) {
            prefs.edit().putString(KEY_EXPIRY, value).apply()
        }

    var parallelParts: Int
        get() = prefs.getInt(KEY_PARALLEL, 3)
        set(value) {
            prefs.edit().putInt(KEY_PARALLEL, value.coerceIn(1, 5)).apply()
        }

    val isConfigured: Boolean
        get() = !serverBaseUrl.contains("YOUR-SUBDOMAIN") && serverBaseUrl.startsWith("https://")

    companion object {
        const val DEFAULT_BASE_URL = "https://clouddrop-api.2127795416.workers.dev"
        private const val KEY_BASE_URL = "base_url"
        private const val KEY_EXPIRY = "last_expiry"
        private const val KEY_PARALLEL = "parallel_parts"
        private const val KEY_SHARE_URL_PREFIX = "share_url_"

        fun normalize(url: String): String {
            var v = url.trim()
            if (v.isEmpty()) return DEFAULT_BASE_URL
            if (!v.startsWith("http://") && !v.startsWith("https://")) v = "https://$v"
            return v.trimEnd('/')
        }
    }
}
