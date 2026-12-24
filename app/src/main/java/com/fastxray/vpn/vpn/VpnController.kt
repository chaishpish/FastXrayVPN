package com.fastxray.vpn.vpn

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.fastxray.vpn.model.ServerNode
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

object VpnController {

    fun start(context: Context, server: ServerNode) {
        val intent = Intent(context, XrayVpnService::class.java).apply {
            action = XrayVpnService.ACTION_START
            putExtra(XrayVpnService.EXTRA_SERVER_JSON, Json.encodeToString(server))
        }
        ContextCompat.startForegroundService(context, intent)
    }

    fun stop(context: Context) {
        val intent = Intent(context, XrayVpnService::class.java).apply {
            action = XrayVpnService.ACTION_STOP
        }
        runCatching { context.startService(intent) }
    }
}
