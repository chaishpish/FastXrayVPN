package com.fastxray.vpn.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fastxray.vpn.model.ConnectionState
import com.fastxray.vpn.model.DelaySource
import com.fastxray.vpn.model.ServerListSource
import com.fastxray.vpn.model.ServerNode
import com.fastxray.vpn.model.StatsSource
import com.fastxray.vpn.ui.theme.BrandBlue
import com.fastxray.vpn.ui.theme.ConnectedEmerald
import com.fastxray.vpn.ui.theme.ConnectingAmber
import com.fastxray.vpn.ui.theme.ErrorCrimson
import com.fastxray.vpn.ui.theme.HairlineBorder
import com.fastxray.vpn.ui.theme.InkPrimary
import com.fastxray.vpn.ui.theme.InkSecondary
import com.fastxray.vpn.ui.theme.SurfaceCanvas
import com.fastxray.vpn.ui.theme.SurfaceCard
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    uiState: MainUiState,
    onConnectClick: () -> Unit,
    onDisconnectClick: () -> Unit,
    onRefreshClick: () -> Unit,
    onSelectServer: (ServerNode) -> Unit
) {
    var showServerSheet by remember { mutableStateOf(false) }
    val isBusyTransition = uiState.connectionState == ConnectionState.CONNECTING ||
        uiState.connectionState == ConnectionState.VERIFYING ||
        uiState.connectionState == ConnectionState.DISCONNECTING

    val statusColor by animateColorAsState(
        targetValue = when (uiState.connectionState) {
            ConnectionState.CONNECTED -> ConnectedEmerald
            ConnectionState.CONNECTING,
            ConnectionState.VERIFYING,
            ConnectionState.DISCONNECTING -> ConnectingAmber
            ConnectionState.ERROR -> ErrorCrimson
            ConnectionState.DISCONNECTED -> BrandBlue
        },
        animationSpec = tween(220),
        label = "statusColor"
    )

    val statusLabel = when (uiState.connectionState) {
        ConnectionState.CONNECTED -> "Protected"
        ConnectionState.CONNECTING -> "Connecting..."
        ConnectionState.VERIFYING -> "Verifying Tunnel..."
        ConnectionState.DISCONNECTING -> "Disconnecting..."
        ConnectionState.ERROR -> "Connection Failed"
        ConnectionState.DISCONNECTED -> "Not Connected"
    }

    val sourceCaption = when (uiState.listSource) {
        ServerListSource.FRESH -> uiState.lastUpdatedMillis?.let {
            "Fresh list · ${formatTime(it)}"
        } ?: "Fresh list"
        ServerListSource.CACHED -> uiState.lastUpdatedMillis?.let {
            "Cached list · ${formatTime(it)}"
        } ?: "Cached list"
        ServerListSource.NONE -> "No server list loaded"
    }

    Scaffold(
        containerColor = SurfaceCanvas
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Top bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Rounded.Shield,
                        contentDescription = null,
                        tint = BrandBlue,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "FastXray VPN",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = InkPrimary
                    )
                }

                IconButton(
                    onClick = onRefreshClick,
                    enabled = !uiState.isRefreshing && !uiState.isTestingLatency
                ) {
                    if (uiState.isRefreshing || uiState.isTestingLatency) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = BrandBlue
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Refresh servers",
                            tint = InkPrimary
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.weight(0.55f))

            // Primary status text & timer / test progress
            Text(
                text = statusLabel,
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
                color = InkPrimary
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = when {
                    uiState.connectionState == ConnectionState.CONNECTED ->
                        formatDuration(uiState.traffic.connectedDurationSec)
                    uiState.connectionState == ConnectionState.VERIFYING ->
                        "Testing HTTPS through Xray tunnel..."
                    uiState.isTestingLatency ->
                        "Testing proxy delay (${uiState.testedCount}/${uiState.servers.size})"
                    uiState.isRefreshing ->
                        "Refreshing server list..."
                    uiState.selectedServer != null -> {
                        val pingLabel = if (
                            uiState.selectedServer.delaySource == DelaySource.XRAY_PROXY &&
                            uiState.selectedServer.latencyMs != null
                        ) {
                            "${uiState.selectedServer.latencyMs} ms"
                        } else {
                            "Untested"
                        }
                        "${uiState.selectedServer.protocol.displayName} · $pingLabel"
                    }
                    else -> "Ready to connect"
                },
                fontSize = 13.sp,
                fontFamily = FontFamily.Monospace,
                color = InkSecondary
            )

            uiState.fallbackStatusMessage?.let { fallbackMsg ->
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = fallbackMsg,
                    fontSize = 12.sp,
                    color = ConnectingAmber,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.height(28.dp))

            // Circular Fast-OpenVPN inspired power button
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(184.dp)
                    .clip(CircleShape)
                    .background(statusColor.copy(alpha = 0.10f))
                    .clickable(
                        enabled = !isBusyTransition &&
                            (uiState.connectionState == ConnectionState.CONNECTED || uiState.selectedServer != null)
                    ) {
                        if (uiState.connectionState == ConnectionState.CONNECTED) {
                            onDisconnectClick()
                        } else {
                            onConnectClick()
                        }
                    }
            ) {
                Surface(
                    shape = CircleShape,
                    color = statusColor,
                    shadowElevation = 6.dp,
                    modifier = Modifier.size(136.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (isBusyTransition) {
                            CircularProgressIndicator(
                                color = Color.White,
                                strokeWidth = 3.dp,
                                modifier = Modifier.size(44.dp)
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.PowerSettingsNew,
                                contentDescription = if (uiState.connectionState == ConnectionState.CONNECTED) {
                                    "Disconnect"
                                } else {
                                    "Connect"
                                },
                                tint = Color.White,
                                modifier = Modifier.size(52.dp)
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(22.dp))

            // Explicit Connect / Disconnect button
            if (uiState.connectionState == ConnectionState.CONNECTED || isBusyTransition) {
                OutlinedButton(
                    onClick = onDisconnectClick,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, ErrorCrimson.copy(alpha = 0.4f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = ErrorCrimson),
                    modifier = Modifier.height(44.dp)
                ) {
                    Text(text = "Disconnect", fontWeight = FontWeight.SemiBold)
                }
            } else {
                Button(
                    onClick = onConnectClick,
                    enabled = uiState.selectedServer != null,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = BrandBlue),
                    modifier = Modifier.height(44.dp)
                ) {
                    Text(text = "Connect Fastest Server", fontWeight = FontWeight.SemiBold)
                }
            }

            uiState.errorMessage?.let { msg ->
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = msg,
                    fontSize = 12.sp,
                    color = ErrorCrimson,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.weight(0.65f))

            // Live speed & ping readout card
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = SurfaceCard,
                border = BorderStroke(1.dp, HairlineBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 16.dp, horizontal = 12.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        MetricColumn(
                            icon = Icons.Rounded.ArrowDownward,
                            label = "Download",
                            value = formatSpeed(uiState.traffic.downloadBytesPerSec),
                            tint = ConnectedEmerald
                        )
                        MetricColumn(
                            icon = Icons.Rounded.ArrowUpward,
                            label = "Upload",
                            value = formatSpeed(uiState.traffic.uploadBytesPerSec),
                            tint = BrandBlue
                        )
                        MetricColumn(
                            icon = Icons.Rounded.Speed,
                            label = "Proxy Ping",
                            value = if (
                                uiState.selectedServer?.delaySource == DelaySource.XRAY_PROXY &&
                                uiState.selectedServer.latencyMs != null
                            ) {
                                "${uiState.selectedServer.latencyMs} ms"
                            } else {
                                "--"
                            },
                            tint = InkPrimary
                        )
                    }
                    if (uiState.connectionState == ConnectionState.CONNECTED) {
                        val statsLabel = when (uiState.traffic.statsSource) {
                            StatsSource.TUNNEL_NATIVE ->
                                "TUN · ${formatBytes(uiState.traffic.totalDownloadBytes)}↓ / ${formatBytes(uiState.traffic.totalUploadBytes)}↑ · ${uiState.traffic.rxPackets}/${uiState.traffic.txPackets} pkts"
                            StatsSource.XRAY_CORE ->
                                "Core · ${formatBytes(uiState.traffic.totalDownloadBytes)}↓ / ${formatBytes(uiState.traffic.totalUploadBytes)}↑"
                            StatsSource.NONE -> "Measuring tunnel counters..."
                        }
                        HorizontalDivider(color = HairlineBorder)
                        Text(
                            text = statsLabel,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = InkSecondary,
                            modifier = Modifier
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Selected server card
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = SurfaceCard,
                border = BorderStroke(1.dp, HairlineBorder),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showServerSheet = true }
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = uiState.selectedServer?.remark
                                ?: if (uiState.servers.isNotEmpty()) "Select a server (${uiState.servers.size} imported)" else "No server loaded",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = InkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = uiState.selectedServer?.let {
                                "${it.protocol.displayName} · ${it.network.uppercase(Locale.ROOT)} · ${it.security.uppercase(Locale.ROOT)}"
                            } ?: "${uiState.servers.size} servers imported",
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            color = InkSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        val skippedSuffix = if (uiState.skippedConfigCount > 0) " · ${uiState.skippedConfigCount} skipped" else ""
                        Text(
                            text = "$sourceCaption$skippedSuffix",
                            fontSize = 11.sp,
                            color = if (uiState.listSource == ServerListSource.CACHED || uiState.skippedConfigCount > 0) ConnectingAmber else InkSecondary
                        )
                    }
                    Icon(
                        imageVector = Icons.Rounded.ChevronRight,
                        contentDescription = "Choose server",
                        tint = InkSecondary
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
        }
    }

    if (showServerSheet) {
        ModalBottomSheet(
            onDismissRequest = { showServerSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = SurfaceCard
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Available Servers (${uiState.servers.size})",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = InkPrimary
                    )
                    IconButton(
                        onClick = onRefreshClick,
                        enabled = !uiState.isRefreshing && !uiState.isTestingLatency
                    ) {
                        if (uiState.isRefreshing || uiState.isTestingLatency) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = BrandBlue
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "Refresh subscription",
                                tint = InkPrimary
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(2.dp))
                val workingCount = uiState.servers.count {
                    it.isReachable == true && it.delaySource == DelaySource.XRAY_PROXY
                }
                Text(
                    text = "$workingCount verified working of ${uiState.servers.size} imported · $sourceCaption",
                    fontSize = 12.sp,
                    color = InkSecondary
                )
                if (uiState.skippedConfigCount > 0) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "${uiState.skippedConfigCount} skipped/unsupported" +
                            if (uiState.skippedReasons.isNotEmpty()) {
                                ": " + uiState.skippedReasons.joinToString(" | ")
                            } else {
                                ""
                            },
                        fontSize = 11.sp,
                        color = ConnectingAmber,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.height(14.dp))

                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    items(uiState.servers, key = { it.id }) { server ->
                        val isSelected = server.id == uiState.selectedServer?.id
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onSelectServer(server)
                                    showServerSheet = false
                                }
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = server.remark,
                                    fontSize = 14.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    color = InkPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${server.protocol.displayName} · ${server.network.uppercase(Locale.ROOT)} · ${server.address}:${server.port}",
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = InkSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = when {
                                    server.delaySource == DelaySource.XRAY_PROXY && server.latencyMs != null ->
                                        "${server.latencyMs} ms"
                                    server.isReachable == false -> "Failed"
                                    else -> "..."
                                },
                                fontSize = 13.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold,
                                color = when {
                                    server.delaySource == DelaySource.XRAY_PROXY && server.latencyMs != null && server.latencyMs < 200 -> ConnectedEmerald
                                    server.delaySource == DelaySource.XRAY_PROXY && server.latencyMs != null && server.latencyMs < 600 -> ConnectingAmber
                                    else -> ErrorCrimson
                                }
                            )
                            if (isSelected) {
                                Spacer(modifier = Modifier.width(6.dp))
                                Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = "Selected",
                                    tint = BrandBlue,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        HorizontalDivider(color = HairlineBorder)
                    }
                }
            }
        }
    }
}

@Composable
private fun MetricColumn(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    value: String,
    tint: Color
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(16.dp)
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = value,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = FontFamily.Monospace,
            color = InkPrimary
        )
        Text(
            text = label,
            fontSize = 11.sp,
            color = InkSecondary
        )
    }
}

private fun formatSpeed(bytesPerSec: Long): String {
    return when {
        bytesPerSec >= 1_048_576L -> String.format(Locale.US, "%.1f MB/s", bytesPerSec / 1_048_576.0)
        bytesPerSec >= 1024L -> String.format(Locale.US, "%.0f KB/s", bytesPerSec / 1024.0)
        else -> "$bytesPerSec B/s"
    }
}

private fun formatBytes(bytes: Long): String {
    return when {
        bytes >= 1_073_741_824L -> String.format(Locale.US, "%.2f GB", bytes / 1_073_741_824.0)
        bytes >= 1_048_576L -> String.format(Locale.US, "%.1f MB", bytes / 1_048_576.0)
        bytes >= 1024L -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
        else -> "$bytes B"
    }
}

private fun formatDuration(totalSec: Long): String {
    val hours = totalSec / 3600
    val minutes = (totalSec % 3600) / 60
    val seconds = totalSec % 60
    return String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
}

private fun formatTime(epochMs: Long): String {
    return runCatching {
        SimpleDateFormat("HH:mm", Locale.US).format(Date(epochMs))
    }.getOrDefault("")
}
