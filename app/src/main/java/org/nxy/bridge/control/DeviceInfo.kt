package org.nxy.bridge.control

import android.Manifest
import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.StatFs
import android.os.SystemClock
import com.google.gson.JsonParser
import org.nxy.bridge.BuildConfig
import org.nxy.bridge.ui.model.PreferenceKeys
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import kotlin.math.round

internal fun Context.hasLocalNetworkAccess(): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.CINNAMON_BUN ||
            checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

internal class DeviceInfo(private val app: Application) {
    private val packageManager = app.packageManager
    private val activityManager = app.getSystemService(ActivityManager::class.java)!!
    private val storage get() = StatFs(app.filesDir.path)
    private val memory
        get() = ActivityManager.MemoryInfo().also { activityManager.getMemoryInfo(it) }

    val id: String by lazy {
        val file = app.noBackupFilesDir.resolve("device-id")
        if (file.exists()) file.readText() else UUID.randomUUID().toString()
            .also { file.writeText(it) }
    }

    fun device(): Info = mapOf(
        "id" to id,
        "brand" to Build.BRAND,
        "manufacturer" to Build.MANUFACTURER,
        "model" to Build.MODEL,
        "device" to Build.DEVICE,
        "product" to Build.PRODUCT,
        "hardware" to Build.HARDWARE,
        "supportedAbis" to Build.SUPPORTED_ABIS,
        "socManufacturer" to if (Build.VERSION.SDK_INT >= 31) Build.SOC_MANUFACTURER.takeUnless { it == Build.UNKNOWN } else null,
        "socModel" to if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL.takeUnless { it == Build.UNKNOWN } else null,
        "totalMemory" to memory.totalMem,
        "totalStorage" to storage.totalBytes,
        "features" to with(packageManager) {
            mapOf(
                "camera" to hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY),
                "frontCamera" to hasSystemFeature(PackageManager.FEATURE_CAMERA_FRONT),
                "microphone" to hasSystemFeature(PackageManager.FEATURE_MICROPHONE),
                "bluetooth" to hasSystemFeature(PackageManager.FEATURE_BLUETOOTH),
                "wifi" to hasSystemFeature(PackageManager.FEATURE_WIFI),
                "nfc" to hasSystemFeature(PackageManager.FEATURE_NFC),
                "gps" to hasSystemFeature(PackageManager.FEATURE_LOCATION_GPS),
                "telephony" to hasSystemFeature(PackageManager.FEATURE_TELEPHONY),
                "accelerometer" to hasSystemFeature(PackageManager.FEATURE_SENSOR_ACCELEROMETER),
                "gyroscope" to hasSystemFeature(PackageManager.FEATURE_SENSOR_GYROSCOPE)
            )
        }
    )

    private fun capacity(total: Long, available: Long): Info = mapOf(
        "available" to available,
        "used" to total - available,
        "usage" to if (total > 0) round((total - available) * 1000.0 / total) / 10 else null
    )

    fun memory(): Info = with(memory) {
        capacity(totalMem, availMem) + mapOf("lowMemory" to lowMemory, "threshold" to threshold)
    }

    fun storage(): Info = with(storage) { capacity(totalBytes, availableBytes) }

    fun system(): Info = mapOf(
        "timestamp" to System.currentTimeMillis(),
        "timezone" to TimeZone.getDefault().id,
        "locale" to Locale.getDefault().toLanguageTag(),
        "uptime" to SystemClock.elapsedRealtime() / 1000
    )

    @Suppress("DEPRECATION")
    fun version(): Info {
        val installed = packageManager.getPackageInfo(app.packageName, 0)
        return mapOf(
            "android" to mapOf(
                "version" to Build.VERSION.RELEASE,
                "sdk" to Build.VERSION.SDK_INT,
                "securityPatch" to Build.VERSION.SECURITY_PATCH,
                "buildId" to Build.ID
            ),
            "app" to mapOf(
                "packageName" to app.packageName,
                "versionName" to installed.versionName,
                "versionCode" to if (Build.VERSION.SDK_INT >= 28) installed.longVersionCode else installed.versionCode.toLong(),
                "firstInstallTime" to installed.firstInstallTime,
                "lastUpdateTime" to installed.lastUpdateTime
            ),
            "geckoView" to BuildConfig.GECKOVIEW_VERSION,
            "apiVersion" to 1
        )
    }

    fun settings(): Info =
        with(app.getSharedPreferences(PreferenceKeys.PREFS, Context.MODE_PRIVATE)) {
            mapOf(
                "url" to getString(PreferenceKeys.KEY_URL, null),
                "parameters" to JsonParser.parseString(getString(PreferenceKeys.KEY_PARAMETERS, "{}") ?: "{}"),
                "landscape" to getBoolean(PreferenceKeys.KEY_LANDSCAPE, true),
                "keepScreenOn" to getBoolean(PreferenceKeys.KEY_KEEP_SCREEN_ON, false),
                "disableBack" to getBoolean(PreferenceKeys.KEY_DISABLE_BACK, false),
                "legacyViewport" to getBoolean(PreferenceKeys.KEY_LEGACY_VIEWPORT, false)
            )
        }

    fun permissions(): Info = mapOf(
        "camera" to (app.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED),
        "microphone" to (app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED),
        "localNetwork" to app.hasLocalNetworkAccess(),
        "installPackages" to packageManager.canRequestPackageInstalls()
    )
}