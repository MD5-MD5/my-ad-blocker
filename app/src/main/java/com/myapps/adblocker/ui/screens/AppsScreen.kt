package com.myapps.adblocker.ui.screens

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.myapps.adblocker.data.AppProtectionMode
import com.myapps.adblocker.data.InstalledAppInfo
import com.myapps.adblocker.data.ShieldMode
import com.myapps.adblocker.ui.MainViewModel
import com.myapps.adblocker.ui.theme.ShieldAmber
import com.myapps.adblocker.ui.theme.ShieldEmerald
import com.myapps.adblocker.ui.theme.ShieldRed
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class AppFilter(val label: String) {
    ALL("All"),
    AD_BLOCK("Ads Blocked"),
    NO_INTERNET("No Internet"),
    SYSTEM("System")
}

@Composable
fun AppsScreen(
    viewModel: MainViewModel,
    onToggleShield: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val prefs by viewModel.preferences.collectAsStateWithLifecycle()
    val vpnRunning by viewModel.vpnRunning.collectAsStateWithLifecycle()
    val stats by viewModel.stats.collectAsStateWithLifecycle()
    val matcher by viewModel.matcher.collectAsStateWithLifecycle()
    val apps by viewModel.installedApps.collectAsStateWithLifecycle()
    val appsLoading by viewModel.appsLoading.collectAsStateWithLifecycle()
    val privateDnsActive by viewModel.privateDnsActive.collectAsStateWithLifecycle()
    val privateDnsServer by viewModel.privateDnsServer.collectAsStateWithLifecycle()

    var searchQuery by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(AppFilter.ALL) }

    val now = System.currentTimeMillis()
    val isPaused = vpnRunning && prefs.shieldMode == ShieldMode.AD_SHIELD && prefs.pauseUntilMs > now

    val filteredApps = remember(apps, prefs.selectedPackages, prefs.internetBlockedPackages, searchQuery, filter) {
        val q = searchQuery.trim().lowercase(Locale.ROOT)
        apps.filter { app ->
            val mode = prefs.modeFor(app.packageName)
            val passesFilter = when (filter) {
                AppFilter.ALL -> !app.isSystemApp || mode != AppProtectionMode.OFF
                AppFilter.AD_BLOCK -> mode == AppProtectionMode.AD_BLOCK
                AppFilter.NO_INTERNET -> mode == AppProtectionMode.NO_INTERNET
                AppFilter.SYSTEM -> app.isSystemApp
            }
            if (!passesFilter) return@filter false
            if (q.isEmpty()) return@filter true
            app.label.lowercase(Locale.ROOT).contains(q) ||
                app.packageName.lowercase(Locale.ROOT).contains(q)
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            HeroShieldCard(
                running = vpnRunning,
                paused = isPaused,
                shieldMode = prefs.shieldMode,
                pauseUntilMs = prefs.pauseUntilMs,
                adAppsCount = prefs.selectedPackages.size,
                cutoffAppsCount = prefs.internetBlockedPackages.size,
                blockedToday = stats.blockedToday,
                ruleCount = matcher.totalBlockCount,
                onToggleShield = onToggleShield,
                onSelectMode = { viewModel.setShieldMode(it) },
                onPause = { viewModel.pause15Minutes() },
                onResume = { viewModel.resumeShield() }
            )
        }

        if (prefs.shieldMode == ShieldMode.AD_SHIELD && prefs.internetBlockedPackages.isNotEmpty()) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = ShieldRed.copy(alpha = 0.12f)),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.WifiOff, null, tint = ShieldRed, modifier = Modifier.size(22.dp))
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${prefs.internetBlockedPackages.size} app(s) set to No Internet",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "Ad Shield blocks their DNS only. Switch to Internet Cutoff for 100% full raw-IP/IPv4/IPv6 cutoff.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        TextButton(onClick = { viewModel.setShieldMode(ShieldMode.INTERNET_CUTOFF) }) {
                            Text("Cutoff")
                        }
                    }
                }
            }
        }

        if (privateDnsActive && prefs.shieldMode == ShieldMode.AD_SHIELD) {
            item {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = ShieldAmber.copy(alpha = 0.14f)
                    ),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.WarningAmber,
                            contentDescription = null,
                            tint = ShieldAmber,
                            modifier = Modifier.size(24.dp)
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Private DNS is active",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = buildString {
                                    if (!privateDnsServer.isNullOrBlank()) {
                                        append("($privateDnsServer) ")
                                    }
                                    append("Turn Private DNS off in Android Settings so ads are filtered reliably.")
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        TextButton(onClick = {
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS))
                            }
                        }) {
                            Text("Open")
                        }
                    }
                }
            }
        }

        item {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Search apps...") },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(Icons.Rounded.Clear, contentDescription = "Clear search")
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            )
        }

        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AppFilter.entries.forEach { option ->
                    val label = when (option) {
                        AppFilter.AD_BLOCK -> "Ads (${prefs.selectedPackages.size})"
                        AppFilter.NO_INTERNET -> "No Internet (${prefs.internetBlockedPackages.size})"
                        else -> option.label
                    }
                    FilterChip(
                        selected = filter == option,
                        onClick = { filter = option },
                        label = { Text(label) }
                    )
                }
            }
        }

        item {
            Text(
                text = "Set each app to Off, Ads (blocks ad domains), or No Net (complete internet cutoff). For apps like OLX, enable + Meta ads.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
        }

        if (appsLoading) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 36.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator()
                }
            }
        } else if (filteredApps.isEmpty()) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 36.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = when (filter) {
                            AppFilter.AD_BLOCK -> "No apps set to Ads yet."
                            AppFilter.NO_INTERNET -> "No apps cut off from internet yet."
                            else -> "No matching apps found."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            items(filteredApps, key = { it.packageName }) { appInfo ->
                val mode = prefs.modeFor(appInfo.packageName)
                val strictAds = appInfo.packageName in prefs.strictAdPackages
                val blockedCount = stats.perAppBlocked[appInfo.packageName] ?: 0L
                AppRowCard(
                    app = appInfo,
                    mode = mode,
                    strictAds = strictAds,
                    blockedCount = blockedCount,
                    onModeSelected = { newMode ->
                        viewModel.setAppMode(appInfo.packageName, newMode)
                    },
                    onToggleStrictAds = { enabled ->
                        viewModel.setStrictAdsEnabled(appInfo.packageName, enabled)
                    }
                )
            }
        }

        item { Spacer(Modifier.height(8.dp)) }
    }
}

@Composable
private fun HeroShieldCard(
    running: Boolean,
    paused: Boolean,
    shieldMode: ShieldMode,
    pauseUntilMs: Long,
    adAppsCount: Int,
    cutoffAppsCount: Int,
    blockedToday: Long,
    ruleCount: Int,
    onToggleShield: (Boolean) -> Unit,
    onSelectMode: (ShieldMode) -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit
) {
    val isCutoffMode = shieldMode == ShieldMode.INTERNET_CUTOFF
    val accent = when {
        paused -> ShieldAmber
        running && isCutoffMode -> ShieldRed
        running -> ShieldEmerald
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    val pauseFormat = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    val statusText = when {
        paused -> "Paused until ${pauseFormat.format(Date(pauseUntilMs))}"
        running && isCutoffMode -> "Blocking ALL internet on $cutoffAppsCount ${if (cutoffAppsCount == 1) "app" else "apps"}"
        running -> "Protecting $adAppsCount ad-blocked • $cutoffAppsCount offline"
        isCutoffMode && cutoffAppsCount == 0 -> "Mark apps as No Net to start"
        !isCutoffMode && adAppsCount == 0 && cutoffAppsCount == 0 -> "Select apps below to start"
        else -> "Shield is off • tap switch to activate"
    }

    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = when {
                running && isCutoffMode -> ShieldRed.copy(alpha = 0.14f)
                running && !paused -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
            }
        )
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(52.dp)
                        .clip(CircleShape)
                        .background(accent.copy(alpha = 0.18f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isCutoffMode) Icons.Rounded.WifiOff else Icons.Rounded.Shield,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(28.dp)
                    )
                }

                Spacer(Modifier.width(14.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = when {
                            paused -> "Ad Shield Paused"
                            running && isCutoffMode -> "Internet Cutoff Active"
                            running -> "Ad Shield Active"
                            else -> "${shieldMode.label} Off"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Switch(
                    checked = running,
                    onCheckedChange = onToggleShield
                )
            }

            Spacer(Modifier.height(12.dp))

            // Mode switcher: DNS-only Ad Shield vs 100% full Internet Cutoff sinkhole
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = !isCutoffMode,
                    onClick = { onSelectMode(ShieldMode.AD_SHIELD) },
                    label = { Text("Ad Shield") },
                    leadingIcon = { Icon(Icons.Rounded.Shield, null, Modifier.size(16.dp)) },
                    modifier = Modifier.weight(1f)
                )
                FilterChip(
                    selected = isCutoffMode,
                    onClick = { onSelectMode(ShieldMode.INTERNET_CUTOFF) },
                    label = { Text("Internet Cutoff") },
                    leadingIcon = { Icon(Icons.Rounded.WifiOff, null, Modifier.size(16.dp)) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = ShieldRed.copy(alpha = 0.22f),
                        selectedLabelColor = ShieldRed,
                        selectedLeadingIconColor = ShieldRed
                    ),
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                StatPill("Ads / Net", "$adAppsCount / $cutoffAppsCount", Modifier.weight(1f))
                StatPill("Blocked", formatCount(blockedToday), Modifier.weight(1f))
                StatPill("Rules", formatCount(ruleCount.toLong()), Modifier.weight(1f))
            }

            if (running && !isCutoffMode) {
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    if (paused) {
                        AssistChip(
                            onClick = onResume,
                            label = { Text("Resume now") },
                            leadingIcon = {
                                Icon(Icons.Rounded.PlayArrow, null, Modifier.size(18.dp))
                            }
                        )
                    } else {
                        AssistChip(
                            onClick = onPause,
                            label = { Text("Pause 15 min") },
                            leadingIcon = {
                                Icon(Icons.Rounded.Pause, null, Modifier.size(18.dp))
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StatPill(label: String, value: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f)
    ) {
        Column(
            modifier = Modifier.padding(vertical = 10.dp, horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun AppRowCard(
    app: InstalledAppInfo,
    mode: AppProtectionMode,
    strictAds: Boolean,
    blockedCount: Long,
    onModeSelected: (AppProtectionMode) -> Unit,
    onToggleStrictAds: (Boolean) -> Unit
) {
    val iconBitmap = remember(app.packageName) {
        drawableToBitmap(app.icon)
    }

    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = when (mode) {
                AppProtectionMode.NO_INTERNET -> ShieldRed.copy(alpha = 0.10f)
                AppProtectionMode.AD_BLOCK -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
                AppProtectionMode.OFF -> MaterialTheme.colorScheme.surface
            }
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (iconBitmap != null) {
                    Image(
                        bitmap = iconBitmap.asImageBitmap(),
                        contentDescription = app.label,
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(10.dp))
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.Android, contentDescription = null)
                    }
                }

                Spacer(Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = app.label,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = app.packageName,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (blockedCount > 0) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = ShieldEmerald.copy(alpha = 0.16f)
                            ) {
                                Text(
                                    text = "$blockedCount blocked",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFF047857),
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = mode == AppProtectionMode.OFF,
                    onClick = { onModeSelected(AppProtectionMode.OFF) },
                    label = { Text("Off") }
                )
                FilterChip(
                    selected = mode == AppProtectionMode.AD_BLOCK,
                    onClick = { onModeSelected(AppProtectionMode.AD_BLOCK) },
                    label = { Text("Ads") },
                    leadingIcon = if (mode == AppProtectionMode.AD_BLOCK) {
                        { Icon(Icons.Rounded.Shield, null, Modifier.size(16.dp)) }
                    } else null
                )
                FilterChip(
                    selected = mode == AppProtectionMode.NO_INTERNET,
                    onClick = { onModeSelected(AppProtectionMode.NO_INTERNET) },
                    label = { Text("No Net") },
                    leadingIcon = if (mode == AppProtectionMode.NO_INTERNET) {
                        { Icon(Icons.Rounded.WifiOff, null, Modifier.size(16.dp)) }
                    } else null,
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = ShieldRed.copy(alpha = 0.22f),
                        selectedLabelColor = ShieldRed,
                        selectedLeadingIconColor = ShieldRed
                    )
                )
                if (mode == AppProtectionMode.AD_BLOCK) {
                    FilterChip(
                        selected = strictAds,
                        onClick = { onToggleStrictAds(!strictAds) },
                        label = { Text("+ Meta ads") },
                        leadingIcon = if (strictAds) {
                            { Icon(Icons.Rounded.Block, null, Modifier.size(15.dp)) }
                        } else null,
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = ShieldAmber.copy(alpha = 0.22f),
                            selectedLabelColor = ShieldAmber,
                            selectedLeadingIconColor = ShieldAmber
                        )
                    )
                }
            }
        }
    }
}

private fun drawableToBitmap(drawable: Drawable?, sizePx: Int = 96): Bitmap? {
    if (drawable == null) return null
    return runCatching {
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        bitmap
    }.getOrNull()
}

internal fun formatCount(count: Long): String {
    return when {
        count >= 1_000_000 -> String.format(Locale.US, "%.1fM", count / 1_000_000.0)
        count >= 1_000 -> String.format(Locale.US, "%.1fk", count / 1_000.0)
        else -> count.toString()
    }
}
