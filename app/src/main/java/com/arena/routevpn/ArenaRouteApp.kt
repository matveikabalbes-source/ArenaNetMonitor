package com.arena.routevpn

import android.app.Application
import android.util.Log
import com.wireguard.android.backend.GoBackend
import java.util.concurrent.Executors

class ArenaRouteApp : Application() {
    override fun onCreate() {
        super.onCreate()
        GoBackend.setAlwaysOnCallback {
            Executors.newSingleThreadExecutor().execute {
                try {
                    val store = TunnelStore(this)
                    if (store.hasConfig()) store.connect()
                } catch (error: Exception) {
                    Log.e("ArenaRoute", "Always-on tunnel restore failed", error)
                }
            }
        }
    }
}
