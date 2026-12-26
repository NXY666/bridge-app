package org.nxy.bridge.control

import android.app.Application
import android.app.KeyguardManager
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.ScanResult
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.view.Display
import android.view.Surface
import java.net.Inet4Address
import java.net.Inet6Address

internal class MonitorInfo(private val app: Application) {
    private val powerManager = app.getSystemService(PowerManager::class.java)!!

    fun battery(): Info {
        val state = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val manager = app.getSystemService(BatteryManager::class.java)
        fun extra(key: String) =
            state?.getIntExtra(key, Int.MIN_VALUE)?.takeUnless { it == Int.MIN_VALUE }

        fun current(property: Int) = manager?.getLongProperty(property)
            ?.takeUnless { it == Long.MIN_VALUE }?.div(1000.0)

        val scale = extra(BatteryManager.EXTRA_SCALE)
        val level = extra(BatteryManager.EXTRA_LEVEL)
        val status = when (extra(BatteryManager.EXTRA_STATUS)) {
            BatteryManager.BATTERY_STATUS_CHARGING -> "charging"
            BatteryManager.BATTERY_STATUS_DISCHARGING -> "discharging"
            BatteryManager.BATTERY_STATUS_FULL -> "full"
            BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "notCharging"
            else -> "unknown"
        }
        val plugged = when (extra(BatteryManager.EXTRA_PLUGGED)) {
            0 -> "none"
            BatteryManager.BATTERY_PLUGGED_AC -> "ac"
            BatteryManager.BATTERY_PLUGGED_USB -> "usb"
            BatteryManager.BATTERY_PLUGGED_WIRELESS -> "wireless"
            BatteryManager.BATTERY_PLUGGED_DOCK -> "dock"
            else -> null
        }
        val health = when (extra(BatteryManager.EXTRA_HEALTH)) {
            BatteryManager.BATTERY_HEALTH_GOOD -> "good"
            BatteryManager.BATTERY_HEALTH_OVERHEAT -> "overheat"
            BatteryManager.BATTERY_HEALTH_DEAD -> "dead"
            BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "overVoltage"
            BatteryManager.BATTERY_HEALTH_UNSPECIFIED_FAILURE -> "failure"
            BatteryManager.BATTERY_HEALTH_COLD -> "cold"
            else -> null
        }

        return mapOf(
            "present" to state?.getBooleanExtra(BatteryManager.EXTRA_PRESENT, false),
            "level" to if (scale != null && scale > 0 && level != null && level >= 0) level * 100 / scale else null,
            "charging" to manager?.isCharging,
            "status" to status,
            "plugged" to plugged,
            "temperature" to extra(BatteryManager.EXTRA_TEMPERATURE)?.div(10.0),
            "voltage" to extra(BatteryManager.EXTRA_VOLTAGE),
            "current" to current(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW),
            "averageCurrent" to current(BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE),
            "health" to health,
            "technology" to state?.getStringExtra(BatteryManager.EXTRA_TECHNOLOGY),
            "cycleCount" to if (Build.VERSION.SDK_INT >= 34) extra(BatteryManager.EXTRA_CYCLE_COUNT) else null
        )
    }

    fun network(): Info {
        val manager = app.getSystemService(ConnectivityManager::class.java)!!
        val network = manager.activeNetwork
        val capabilities = network?.let { manager.getNetworkCapabilities(it) }
        val link = network?.let { manager.getLinkProperties(it) }
        val addresses = link?.linkAddresses.orEmpty().map { it.address }
        val type = when {
            network == null -> "none"
            capabilities == null -> null
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            else -> "other"
        }

        return mapOf(
            "connected" to (network != null),
            "type" to type,
            "validated" to capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            "metered" to capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                ?.not(),
            "interfaceName" to link?.interfaceName,
            "ipv4" to addresses.filterIsInstance<Inet4Address>().map { it.hostAddress },
            "ipv6" to addresses.filterIsInstance<Inet6Address>().map { it.hostAddress },
            "gateway" to link?.routes?.firstOrNull {
                it.isDefaultRoute && it.gateway?.isAnyLocalAddress == false
            }?.gateway?.hostAddress,
            "dns" to link?.dnsServers?.map { it.hostAddress }.orEmpty(),
            "wifi" to if (type == "wifi" && capabilities != null) wifi(capabilities) else null
        )
    }

    @Suppress("DEPRECATION")
    private fun wifi(capabilities: NetworkCapabilities): Info? {
        val wifi = try {
            if (Build.VERSION.SDK_INT >= 31) {
                capabilities.transportInfo as? WifiInfo
            } else {
                app.getSystemService(WifiManager::class.java)?.connectionInfo
            }
        } catch (_: SecurityException) {
            null
        } ?: return null

        val standard = if (Build.VERSION.SDK_INT >= 30) {
            when (wifi.wifiStandard) {
                ScanResult.WIFI_STANDARD_LEGACY -> "802.11a/b/g"
                ScanResult.WIFI_STANDARD_11N -> "802.11n"
                ScanResult.WIFI_STANDARD_11AC -> "802.11ac"
                ScanResult.WIFI_STANDARD_11AX -> "802.11ax"
                ScanResult.WIFI_STANDARD_11AD -> "802.11ad"
                ScanResult.WIFI_STANDARD_11BE -> "802.11be"
                else -> null
            }
        } else null
        return mapOf(
            "rssi" to wifi.rssi.takeIf { it > -127 },
            "linkSpeed" to wifi.linkSpeed.takeIf { it > 0 },
            "frequency" to wifi.frequency.takeIf { it > 0 },
            "standard" to standard
        )
    }

    fun display(): Info {
        val display =
            app.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
        val mode = display?.mode
        val rotation = display?.rotation
        val rotated = rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270
        val width = if (rotated) mode?.physicalHeight else mode?.physicalWidth
        val height = if (rotated) mode?.physicalWidth else mode?.physicalHeight
        val brightnessMode =
            Settings.System.getInt(app.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, -1)

        return mapOf(
            "screenOn" to display?.let { it.state == Display.STATE_ON },
            "locked" to app.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked,
            "brightness" to Settings.System.getInt(
                app.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS,
                -1
            ).takeIf { it >= 0 },
            "autoBrightness" to brightnessMode.takeIf { it >= 0 }
                ?.let { it == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC },
            "width" to width,
            "height" to height,
            "refreshRate" to mode?.refreshRate,
            "densityDpi" to app.resources.displayMetrics.densityDpi,
            "orientation" to when {
                width == null || height == null -> null
                width > height -> "landscape"
                else -> "portrait"
            },
            "rotation" to rotation?.times(90)
        )
    }

    fun power(): Info {
        val thermalStatus = if (Build.VERSION.SDK_INT >= 29) {
            when (powerManager.currentThermalStatus) {
                PowerManager.THERMAL_STATUS_NONE -> "none"
                PowerManager.THERMAL_STATUS_LIGHT -> "light"
                PowerManager.THERMAL_STATUS_MODERATE -> "moderate"
                PowerManager.THERMAL_STATUS_SEVERE -> "severe"
                PowerManager.THERMAL_STATUS_CRITICAL -> "critical"
                PowerManager.THERMAL_STATUS_EMERGENCY -> "emergency"
                PowerManager.THERMAL_STATUS_SHUTDOWN -> "shutdown"
                else -> null
            }
        } else null
        return mapOf(
            "powerSaveMode" to powerManager.isPowerSaveMode,
            "deviceIdleMode" to powerManager.isDeviceIdleMode,
            "ignoringBatteryOptimizations" to powerManager.isIgnoringBatteryOptimizations(app.packageName),
            "thermalStatus" to thermalStatus
        )
    }

    fun audio(): Info {
        val manager = app.getSystemService(AudioManager::class.java)
        return mapOf(
            "mediaVolume" to manager?.getStreamVolume(AudioManager.STREAM_MUSIC),
            "maxMediaVolume" to manager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC),
            "mediaMuted" to manager?.isStreamMute(AudioManager.STREAM_MUSIC),
            "ringerMode" to when (manager?.ringerMode) {
                AudioManager.RINGER_MODE_NORMAL -> "normal"
                AudioManager.RINGER_MODE_SILENT -> "silent"
                AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
                else -> null
            },
            "musicActive" to manager?.isMusicActive
        )
    }
}