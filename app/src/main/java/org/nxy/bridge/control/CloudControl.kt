package org.nxy.bridge.control

import android.app.Activity
import android.app.Application
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.runBlocking
import org.nxy.bridge.BuildConfig
import org.nxy.bridge.MainActivity
import org.nxy.bridge.ui.activity.BrowserActivity
import org.nxy.bridge.ui.activity.ScannerActivity
import java.io.IOException

internal class CloudControl(private val app: Application) : Application.ActivityLifecycleCallbacks {
    private val worker = Dispatchers.IO.limitedParallelism(1).asExecutor()

    @Volatile
    private var foreground: Activity? = null
    private var browser: BrowserActivity? = null

    @Volatile
    private var server: ControlServer? = null
    private var registration: NsdManager.RegistrationListener? = null

    override fun onActivityResumed(activity: Activity) {
        foreground = activity
        if (activity is BrowserActivity) browser = activity
        worker.execute(::updateService)
    }

    override fun onActivityPaused(activity: Activity) {
        if (foreground === activity) foreground = null
    }

    override fun onActivityDestroyed(activity: Activity) {
        if (browser === activity) browser = null
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityStarted(activity: Activity) = Unit
    override fun onActivityStopped(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

    private fun visibleView() = browser?.takeIf { it === foreground && !it.isFinishing }
        ?.geckoView?.takeIf { it.isShown && it.isAttachedToWindow }

    private fun browserInfo(): Info = runBlocking(Dispatchers.Main) {
        browser?.takeUnless { it.isFinishing }?.page.info(visibleView() != null)
    }

    private fun appInfo(): Info {
        val activity = when (foreground) {
            is BrowserActivity -> "browser"
            is ScannerActivity -> "scanner"
            is MainActivity -> "main"
            else -> null
        }
        val memory = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
        val runtime = Runtime.getRuntime()
        return mapOf(
            "foreground" to (activity != null),
            "activity" to activity,
            "uptime" to (SystemClock.elapsedRealtime() - android.os.Process.getStartElapsedRealtime()) / 1000,
            "memoryPss" to memory.totalPss * 1024L,
            "heapUsed" to runtime.totalMemory() - runtime.freeMemory(),
            "heapMax" to runtime.maxMemory(),
            "cacheSize" to app.cacheDir.walkTopDown().filter { it.isFile }.sumOf { it.length() },
            "apiPort" to server?.listeningPort
        )
    }

    private val device by lazy { DeviceInfo(app) }

    private fun startServer(): ControlServer {
        val monitor = MonitorInfo(app)
        val groups = mapOf(
            "device" to device::device,
            "battery" to monitor::battery,
            "network" to monitor::network,
            "memory" to device::memory,
            "storage" to device::storage,
            "display" to monitor::display,
            "power" to monitor::power,
            "audio" to monitor::audio,
            "system" to device::system,
            "version" to device::version,
            "app" to ::appInfo,
            "settings" to device::settings,
            "permissions" to device::permissions,
            "browser" to ::browserInfo
        )
        return ControlServer.listen(BuildConfig.PASSWORD, groups) { options ->
            capturePage(options, ::visibleView)
        }
    }

    private fun updateService() {
        if (!app.hasLocalNetworkAccess()) {
            server?.stop()
            server = null
            registration?.let {
                app.getSystemService(NsdManager::class.java)?.unregisterService(it)
            }
            registration = null
            return
        }
        if (registration != null) return

        try {
            val current = server ?: startServer().also { server = it }
            val nsd = app.getSystemService(NsdManager::class.java) ?: return
            advertise(nsd, current.listeningPort)
        } catch (error: IOException) {
            Log.e("CloudControl", "Failed to start control service", error)
        } catch (error: SecurityException) {
            Log.e("CloudControl", "Local network access denied", error)
        }
    }

    private fun advertise(nsd: NsdManager, port: Int) {
        val service = NsdServiceInfo().apply {
            serviceName = "Bridge-${device.id.take(8)}"
            serviceType = "_bridge-control._tcp"
            this.port = port
            setAttribute("version", "1")
            setAttribute("path", ControlServer.PATH)
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                Log.i("CloudControl", "Registered ${serviceInfo.serviceName} on port $port")
            }

            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                Log.w("CloudControl", "Registration failed: $errorCode")
                worker.execute { if (registration === this) registration = null }
            }

            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) = Unit

            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                Log.w("CloudControl", "Unregistration failed: $errorCode")
            }
        }
        nsd.registerService(service, NsdManager.PROTOCOL_DNS_SD, listener)
        registration = listener
    }
}