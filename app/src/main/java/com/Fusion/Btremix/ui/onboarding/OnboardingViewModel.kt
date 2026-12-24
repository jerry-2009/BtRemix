package com.Fusion.Btremix.ui.onboarding

import android.app.Application
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import com.Fusion.Btremix.BtRemixApplication
import com.Fusion.Btremix.core.permissions.AndroidBluetoothPermissionManager
import com.Fusion.Btremix.core.permissions.BatteryOptimizationHelper
import com.Fusion.Btremix.core.permissions.PermissionStatus

class OnboardingViewModel(application: Application, private val saved: SavedStateHandle) :
    AndroidViewModel(application) {
    private val app = application as BtRemixApplication
    private val permissions = AndroidBluetoothPermissionManager()
    val packages = app.packageRepository.packages
    val drivers = app.driverRepository.drivers
    val currentStep = saved.getStateFlow("step", OnboardingStep.WELCOME)
    val bluetoothSettingsOpened = saved.getStateFlow("bt_settings_opened", false)
    var showRestart by mutableStateOf(false)
    var cacheRefreshed by mutableStateOf(false)
    var bluetoothGranted by mutableStateOf(false)
        private set
    var ignoringBattery by mutableStateOf(false)
        private set

    fun goTo(step: OnboardingStep) {
        saved["step"] = step
    }

    fun markBluetoothSettingsOpened() {
        saved["bt_settings_opened"] = true
    }

    fun refresh() {
        bluetoothGranted = permissions.status(Build.VERSION.SDK_INT) {
            ContextCompat.checkSelfPermission(app, it) == PackageManager.PERMISSION_GRANTED
        } == PermissionStatus.Granted
        ignoringBattery = BatteryOptimizationHelper.isIgnoringBatteryOptimizations(app)
        app.moduleStatus.refresh()
        if (bluetoothGranted) {
            app.deviceDiscovery.refresh()
            app.deviceRegistry.refresh()
        }
    }

    fun rescan() = app.moduleStatus.requestDexRescan()
}
