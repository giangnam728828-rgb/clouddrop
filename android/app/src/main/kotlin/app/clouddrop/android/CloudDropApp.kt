package app.clouddrop.android

import android.app.Application
import app.clouddrop.android.data.AppGraph

class CloudDropApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppGraph.init(this)
    }
}
