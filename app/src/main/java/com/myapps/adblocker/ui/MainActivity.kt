package com.myapps.adblocker.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import com.myapps.adblocker.ui.screens.AdBlockerScaffold
import com.myapps.adblocker.ui.theme.MyAdBlockerTheme

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            viewModel.startVpnService()
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        // Proceed with VPN toggle regardless of notification permission choice
        requestStartVpn()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            MyAdBlockerTheme {
                AdBlockerScaffold(
                    viewModel = viewModel,
                    onToggleShield = { enable ->
                        if (enable) {
                            requestStartWithNotificationCheck()
                        } else {
                            viewModel.stopVpnService()
                        }
                    }
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        (application as com.myapps.adblocker.AdBlockerApp).logStore.isUiActive = true
    }

    override fun onResume() {
        super.onResume()
        viewModel.checkPrivateDns()
    }

    override fun onStop() {
        (application as com.myapps.adblocker.AdBlockerApp).logStore.isUiActive = false
        super.onStop()
    }

    private fun requestStartWithNotificationCheck() {
        if (!viewModel.preferences.value.hasAnySelectedApp) {
            viewModel.startVpnService()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }
        requestStartVpn()
    }

    private fun requestStartVpn() {
        val prepareIntent = viewModel.prepareVpnIntent()
        if (prepareIntent != null) {
            vpnPermissionLauncher.launch(prepareIntent)
        } else {
            viewModel.startVpnService()
        }
    }
}
