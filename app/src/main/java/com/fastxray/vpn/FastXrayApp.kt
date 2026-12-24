package com.fastxray.vpn

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.fastxray.vpn.network.LatencyTester

class FastXrayApp : Application() {

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        LatencyTester.ensureCoreEnv(this)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                VPN_CHANNEL_ID,
                getString(R.string.vpn_notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.vpn_notification_channel_desc)
                setShowBadge(false)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    companion object {
        const val VPN_CHANNEL_ID = "fastxray_vpn_channel"
        const val VPN_NOTIFICATION_ID = 1001
    }
}
