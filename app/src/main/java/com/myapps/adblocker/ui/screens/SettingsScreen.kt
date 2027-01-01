package com.myapps.adblocker.ui.screens

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.myapps.adblocker.data.UpstreamDnsMode
import com.myapps.adblocker.ui.MainViewModel
import com.myapps.adblocker.vpn.DnsCodec

@Composable
fun SettingsScreen(
    viewModel: MainViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val prefs by viewModel.preferences.collectAsStateWithLifecycle()
    var customDnsText by remember(prefs.customDnsServer) { mutableStateOf(prefs.customDnsServer) }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f)
                )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Info, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "Motorola Edge 60 Pro Setup Tips",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "1. Turn Private DNS Off (Settings → Network & internet → Private DNS) so apps don't bypass ad filtering.\n" +
                            "2. Set Battery usage to Unrestricted for My Ad Blocker so Hello UI keeps it active.\n" +
                            "3. Add the Ad Shield tile to Quick Settings for one-tap toggling.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                runCatching {
                                    context.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS))
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.Dns, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("Private DNS", maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = {
                                runCatching {
                                    val intent = Intent(
                                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        Uri.fromParts("package", context.packageName, null)
                                    )
                                    context.startActivity(intent)
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.BatteryChargingFull, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("Battery", maxLines = 1)
                        }
                    }
                }
            }
        }

        item {
            Card(shape = RoundedCornerShape(18.dp)) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "Block Response Mode",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(6.dp))
                    RadioOptionRow(
                        title = "0.0.0.0 / :: (Recommended)",
                        subtitle = "Fast, clean sinkhole that avoids retry loops in most apps",
                        selected = prefs.blockMode == DnsCodec.BlockMode.UNSPECIFIED_IP,
                        onClick = { viewModel.setBlockMode(DnsCodec.BlockMode.UNSPECIFIED_IP) }
                    )
                    RadioOptionRow(
                        title = "NXDOMAIN",
                        subtitle = "Reports ad domain as nonexistent; instant fail for some ad SDKs",
                        selected = prefs.blockMode == DnsCodec.BlockMode.NXDOMAIN,
                        onClick = { viewModel.setBlockMode(DnsCodec.BlockMode.NXDOMAIN) }
                    )
                }
            }
        }

        item {
            Card(shape = RoundedCornerShape(18.dp)) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "Upstream DNS (for allowed traffic)",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(6.dp))
                    UpstreamDnsMode.entries.forEach { mode ->
                        RadioOptionRow(
                            title = mode.label,
                            subtitle = mode.subtitle,
                            selected = prefs.upstreamDnsMode == mode,
                            onClick = { viewModel.setUpstreamDnsMode(mode) }
                        )
                    }
                    if (prefs.upstreamDnsMode == UpstreamDnsMode.CUSTOM) {
                        Spacer(Modifier.height(8.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = customDnsText,
                                onValueChange = { customDnsText = it },
                                placeholder = { Text("1.1.1.1") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedButton(onClick = { viewModel.setCustomDnsServer(customDnsText) }) {
                                Text("Save")
                            }
                        }
                    }
                }
            }
        }

        item {
            Card(shape = RoundedCornerShape(18.dp)) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SwitchOptionRow(
                        title = "Identify app per DNS query",
                        subtitle = "Shows which app requested each blocked ad in the Activity tab",
                        checked = prefs.appAttributionEnabled,
                        onCheckedChange = { viewModel.setAppAttributionEnabled(it) }
                    )
                    SwitchOptionRow(
                        title = "Restart after phone reboot",
                        subtitle = "Automatically resume Ad Shield when you restart your phone",
                        checked = prefs.startOnBoot,
                        onCheckedChange = { viewModel.setStartOnBoot(it) }
                    )
                    OutlinedButton(
                        onClick = { viewModel.resetTodayStats() },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Reset Today's Blocked Counters")
                    }
                }
            }
        }

        item {
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "How battery optimization & safety work",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "• Ad Shield (DNS-only): Only DNS queries enter the filter. Video, calls, gaming, banking & downloads go straight over Wi-Fi / 5G.\n" +
                            "• Internet Cutoff (Full Sinkhole): Drops 100% of IPv4, IPv6, TCP, UDP, and DNS packets for No Net apps with zero leaks and near-0% battery.\n" +
                            "• + Meta ads toggle: Blocks Meta Audience Network (graph.facebook.com / fbcdn.net), CleverTap & OLX tracking only for apps where you enable it.\n" +
                            "• Battery optimizations: 1024-entry DNS cache (10m max TTL), NetworkCallback-cached DNS (no per-packet IPC), shrinking 0-idle worker pool, background log throttling & 60s disk writes.\n" +
                            "• Note: Android allows only one active VPN at a time, and same-domain ads (e.g. YouTube) cannot be split by DNS alone.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        item { Spacer(Modifier.height(8.dp)) }
    }
}

@Composable
private fun RadioOptionRow(
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Spacer(Modifier.width(6.dp))
        Column {
            Text(text = title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun SwitchOptionRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
