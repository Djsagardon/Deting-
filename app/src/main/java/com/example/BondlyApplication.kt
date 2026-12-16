package com.example

import android.app.Application
import com.example.service.BondlyNotificationManager
import com.example.util.AppLifecycleStateTracker
import com.example.util.NetworkConnectivityManager
import com.example.util.ThemePreferenceManager

class BondlyApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        NetworkConnectivityManager.initialize(this)
        ThemePreferenceManager.initialize(this)
        BondlyNotificationManager.createNotificationChannels(this)
        AppLifecycleStateTracker.register(this)
    }
}
