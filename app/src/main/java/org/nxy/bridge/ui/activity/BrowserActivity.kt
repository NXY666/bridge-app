package org.nxy.bridge.ui.activity

import android.Manifest
import android.content.Context
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Base64
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebRequestError
import org.nxy.bridge.ui.model.GeckoViewModel
import org.nxy.bridge.ui.model.PreferenceKeys
import org.nxy.bridge.ui.theme.BridgeTheme

/**
 * 全屏承载 GeckoView，按偏好锁定方向并隐藏系统栏。
 */
class BrowserActivity : ComponentActivity() {

    internal var geckoView: GeckoView? = null
        private set
    private val geckoVM: GeckoViewModel by viewModels()
    internal val page get() = geckoVM.page
    private var promptState by mutableStateOf<BrowserPromptState?>(null)
    private val promptDelegate by lazy {
        BrowserPromptDelegate { state -> promptState = state }
    }

    interface AndroidPermissionRequester {
        fun request(permissions: Array<String>, onResult: (allGranted: Boolean) -> Unit)
        fun hasAll(permissions: Array<String>): Boolean
    }

    private val requester: AndroidPermissionRequester by lazy {
        object : AndroidPermissionRequester {
            private var pending: ((Boolean) -> Unit)? = null

            private val launcher =
                registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
                    val ok = res.values.all { it }
                    pending?.invoke(ok)
                    pending = null
                }

            override fun request(
                permissions: Array<String>,
                onResult: (allGranted: Boolean) -> Unit
            ) {
                pending = onResult
                launcher.launch(permissions)
            }

            override fun hasAll(permissions: Array<String>): Boolean {
                return permissions.all { p ->
                    checkSelfPermission(p) == android.content.pm.PackageManager.PERMISSION_GRANTED
                }
            }
        }
    }

    class AutoGrantPermissionDelegate(
        private val requester: AndroidPermissionRequester
    ) : GeckoSession.PermissionDelegate {

        // 处理 Android runtime permission（系统层）
        override fun onAndroidPermissionsRequest(
            session: GeckoSession,
            permissions: Array<String>?,
            callback: GeckoSession.PermissionDelegate.Callback
        ) {
            val perms = permissions ?: emptyArray()
            if (perms.isEmpty() || requester.hasAll(perms)) {
                callback.grant()
                return
            }
            requester.request(perms) { ok ->
                if (ok) callback.grant() else callback.reject()
            }
        }

        // 处理 autoplay（站点内容权限层，新签名：返回 GeckoResult<Int>）
        override fun onContentPermissionRequest(
            session: GeckoSession,
            perm: GeckoSession.PermissionDelegate.ContentPermission
        ): GeckoResult<Int>? {
            return when (perm.permission) {
                GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE,
                GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE ->
                    GeckoResult.fromValue(GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW)

                else -> null // 其它权限不加壳层 UI，走默认
            }
        }

        // 处理 getUserMedia（摄像头/麦克风）
        override fun onMediaPermissionRequest(
            session: GeckoSession,
            uri: String,
            video: Array<out GeckoSession.PermissionDelegate.MediaSource>?,
            audio: Array<out GeckoSession.PermissionDelegate.MediaSource>?,
            callback: GeckoSession.PermissionDelegate.MediaCallback
        ) {
            val chosenVideo = video?.firstOrNull()
            val chosenAudio = audio?.firstOrNull()

            val need = buildList {
                if (chosenVideo != null) add(Manifest.permission.CAMERA)
                if (chosenAudio != null) add(Manifest.permission.RECORD_AUDIO)
            }.toTypedArray()

            if (need.isEmpty()) {
                callback.reject()
                return
            }

            if (requester.hasAll(need)) {
                callback.grant(chosenVideo, chosenAudio)
                return
            }

            requester.request(need) { ok ->
                if (ok) callback.grant(chosenVideo, chosenAudio) else callback.reject()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        geckoVM.session.permissionDelegate = AutoGrantPermissionDelegate(requester)
        geckoVM.session.promptDelegate = promptDelegate
        geckoVM.session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                permissions: List<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean
            ) {
                page.url = url
            }

            override fun onCanGoBack(
                session: GeckoSession,
                canGoBack: Boolean
            ) {
                page.canGoBack = canGoBack
            }

            override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
                page.canGoForward = canGoForward
            }

            override fun onLoadError(
                session: GeckoSession,
                uri: String?,
                error: WebRequestError
            ): GeckoResult<String>? {
                if (uri.isNullOrEmpty() || !uri.startsWith("https://", ignoreCase = true)) {
                    return null
                }

                if (error.category != WebRequestError.ERROR_CATEGORY_SECURITY ||
                    error.code != WebRequestError.ERROR_SECURITY_BAD_CERT
                ) {
                    return null
                }

                return GeckoResult.fromValue(buildCertificateErrorPage(uri))
            }
        }
        geckoVM.open()

        WindowCompat.setDecorFitsSystemWindows(window, false)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        val landscape = getSharedPreferences(
            PreferenceKeys.PREFS,
            MODE_PRIVATE
        ).getBoolean(PreferenceKeys.KEY_LANDSCAPE, true)
        requestedOrientation =
            if (landscape) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

        val keepScreenOn =
            getSharedPreferences(
                PreferenceKeys.PREFS,
                MODE_PRIVATE
            ).getBoolean(PreferenceKeys.KEY_KEEP_SCREEN_ON, false)
        if (keepScreenOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }

        val disableBack =
            getSharedPreferences(
                PreferenceKeys.PREFS,
                MODE_PRIVATE
            ).getBoolean(PreferenceKeys.KEY_DISABLE_BACK, false)
        onBackPressedDispatcher.addCallback(this, true) {
            if (!disableBack && page.canGoBack) {
                geckoVM.session.goBack()
            }
        }

        setContent {
            BridgeTheme(dynamicColor = false) {
                AndroidView(
                    modifier = Modifier
                        .fillMaxSize()
                        .clipToBounds(),
                    factory = { ctx ->
                        FrameLayout(ctx).apply {
                            clipChildren = true
                            clipToPadding = true
                            addView(
                                GeckoView(ctx).also { view ->
                                    geckoView = view
                                    view.setSession(geckoVM.session)
                                    val url = intent.getStringExtra(PreferenceKeys.KEY_URL)
                                        ?: getSavedUrl(this@BrowserActivity)
                                    if (!url.isNullOrEmpty()) {
                                        geckoVM.loadUrl(url)
                                    }
                                },
                                FrameLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT
                                )
                            )
                        }
                    }
                )
                BrowserPromptHost(
                    state = promptState,
                    delegate = promptDelegate
                )
            }
        }
    }

    private fun getSavedUrl(context: Context): String? {
        val prefs = context.getSharedPreferences(PreferenceKeys.PREFS, MODE_PRIVATE)
        return prefs.getString(PreferenceKeys.KEY_URL, null)
    }

    private fun buildCertificateErrorPage(uri: String): String {
        val encodedUri = Uri.encode(uri)
        val html = """
            <!doctype html>
            <meta charset="utf-8">
            <title>证书错误</title>
            <script>
            const failedUri = decodeURIComponent('$encodedUri');
            if (window.confirm('此网站提供的证书无效，是否信任此证书？')) {
                document.addCertException(false).then(function () {
                    location.replace(failedUri);
                });
            }
            </script>
        """.trimIndent()
        val encodedHtml = Base64.encodeToString(html.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        return "data:text/html;base64,$encodedHtml"
    }

    override fun onDestroy() {
        promptDelegate.dismissCurrent()
        if (geckoVM.session.promptDelegate === promptDelegate) {
            geckoVM.session.promptDelegate = null
        }
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            val windowInsetsController = WindowInsetsControllerCompat(window, window.decorView)
            windowInsetsController.hide(WindowInsetsCompat.Type.systemBars())
            windowInsetsController.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }
}