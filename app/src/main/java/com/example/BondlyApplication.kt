package com.example

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.example.ads.BondlyAdManager
import com.example.service.BondlyNotificationManager
import com.example.util.AppLifecycleStateTracker
import com.example.util.BondlyImageCache
import com.example.util.NetworkConnectivityManager
import com.example.util.ThemePreferenceManager

class BondlyApplication : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        NetworkConnectivityManager.initialize(this)
        ThemePreferenceManager.initialize(this)
        BondlyNotificationManager.createNotificationChannels(this)
        AppLifecycleStateTracker.register(this)
        BondlyAdManager.registerLifecycleHooks(this)
    }

    override fun newImageLoader(): ImageLoader {
        return BondlyImageCache.buildImageLoader(this)
    }
}
