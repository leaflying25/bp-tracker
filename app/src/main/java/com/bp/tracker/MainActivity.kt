package com.bp.tracker

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var filePathCallback: android.webkit.ValueCallback<Array<android.net.Uri>>? = null
    private val fileChooserRequest = 1001

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        webView = WebView(this)
        webView.setBackgroundColor(0xFFF2F4F8.toInt())

        webView.settings.apply {
            javaScriptEnabled = true
            // 关键：不打开 domStorageEnabled，页面里的 localStorage 就是空的，
            // 记录看起来"保存成功"，切换页面或重启后全部消失。
            domStorageEnabled = true
            databaseEnabled = true
            allowFileAccess = true
            allowContentAccess = true
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = false
            displayZoomControls = false
            setSupportZoom(false)
            cacheMode = WebSettings.LOAD_DEFAULT
            textZoom = 100
        }

        webView.webViewClient = WebViewClient()
        // 没有 WebChromeClient 时，JS 的 alert/confirm 会被静默丢弃
        webView.webChromeClient = object : WebChromeClient() {
            // 让页面里的 <input type="file"> 能弹出系统文件选择器（导入 JSON 备份用）
            override fun onShowFileChooser(
                view: WebView?,
                callback: android.webkit.ValueCallback<Array<android.net.Uri>>,
                params: FileChooserParams
            ): Boolean {
                if (filePathCallback != null) filePathCallback?.onReceiveValue(null)
                filePathCallback = callback
                return try {
                    val intent = params.createIntent().apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "*/*"
                    }
                    startActivityForResult(intent, fileChooserRequest)
                    true
                } catch (e: Exception) {
                    filePathCallback = null
                    Toast.makeText(this@MainActivity, "未找到可用的文件管理器", Toast.LENGTH_SHORT).show()
                    false
                }
            }
        }
        webView.addJavascriptInterface(Bridge(), "AndroidBP")

        setContentView(webView)

        val restored = savedInstanceState != null && webView.restoreState(savedInstanceState) != null
        if (!restored) {
            webView.loadUrl("file:///android_asset/index.html")
            // 从通知点进来时，直接跳到提醒设置
            if (intent.getBooleanExtra("openReminders", false)) {
                webView.evaluateJavascript("window.__openReminders && window.__openReminders()", null)
            }
        }
        // 无论哪种进入方式，都确保通知渠道存在、闹钟对齐
        ReminderStore.ensureChannel(this)
        ReminderStore.scheduleAll(this)
        requestNotificationPermissionIfNeeded()
    }

    /**
     * Android 13（API 33）起通知属于运行时权限，不请求就不会弹任何提醒通知，
     * 也不会被系统明确拒绝——用户只会发现"提醒没效果"。启动时请求一次。
     */
    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 2001)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra("openReminders", false)) {
            webView.evaluateJavascript("window.__openReminders && window.__openReminders()", null)
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == fileChooserRequest) {
            val uris = WebChromeClient.FileChooserParams.parseResult(resultCode, data)
            filePathCallback?.onReceiveValue(uris ?: arrayOf())
            filePathCallback = null
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        webView.saveState(outState)
    }

    /** 给页面提供的原生能力，JS 里通过 window.AndroidBP 调用 */
    inner class Bridge {

        @JavascriptInterface
        fun toast(message: String) {
            runOnUiThread {
                Toast.makeText(this@MainActivity, message, Toast.LENGTH_SHORT).show()
            }
        }

        /** JS 每次改动提醒后调用：原生保存全部提醒并重新排闹钟 */
        @JavascriptInterface
        fun syncReminders(json: String) {
            val list = ReminderStore.fromJson(json)
            ReminderStore.saveAll(applicationContext, list)
            ReminderStore.ensureChannel(applicationContext)
            ReminderStore.scheduleAll(applicationContext)
            // 用户主动设置提醒时补一次通知权限请求（此前可能拒绝过或未弹窗）
            runOnUiThread { requestNotificationPermissionIfNeeded() }
        }

        /** 打开系统的"闹钟和提醒"权限页（Android 14 起精确闹钟需要用户授权一次） */
        @JavascriptInterface
        fun requestExactAlarmPermission() {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val am = getSystemService(ALARM_SERVICE) as android.app.AlarmManager
                if (!am.canScheduleExactAlarms()) {
                    runOnUiThread {
                        try {
                            startActivity(
                                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
                                    .setData(android.net.Uri.parse("package:$packageName"))
                            )
                        } catch (e: Exception) {
                            Toast.makeText(this@MainActivity, "请在系统设置里允许\"闹钟和提醒\"", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }

        /** 提醒功能是否可用 + 当前是否有精确闹钟权限，返回 "1"/"0","exact"/"inexact" */
        @JavascriptInterface
        fun reminderStatus(): String {
            val notifOk = if (Build.VERSION.SDK_INT >= 33) {
                checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED
            } else true
            val canExact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (getSystemService(ALARM_SERVICE) as android.app.AlarmManager).canScheduleExactAlarms()
            } else true
            return "1," + (if (canExact) "exact" else "inexact") + "," + (if (notifOk) "notif" else "nonotif")
        }

        /** 引导用户关闭电池优化：很多手机在 App 退到后台/被划掉后会冻结它，导致闹钟不触发 */
        @JavascriptInterface
        fun requestIgnoreBatteryOptimization() {
            runOnUiThread {
                try {
                    val i = Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                        .setData(android.net.Uri.parse("package:$packageName"))
                    startActivity(i)
                } catch (e: Exception) {
                    try {
                        startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                    } catch (e2: Exception) {
                        Toast.makeText(this@MainActivity, "请在系统设置 → 电池 中允许本应用后台运行", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }

        /** 是否已被电池优化豁免 */
        @JavascriptInterface
        fun isIgnoringBatteryOptimizations(): Boolean =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                (getSystemService(POWER_SERVICE) as android.os.PowerManager)
                    .isIgnoringBatteryOptimizations(packageName)
            } else true

        /** 把 JSON 备份写到「下载/BpTracker/」，返回给用户看的位置说明，失败返回空串 */
        @JavascriptInterface
        fun saveBackup(name: String, content: String): String {
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, name)
                        put(MediaStore.Downloads.MIME_TYPE, "application/json")
                        put(
                            MediaStore.Downloads.RELATIVE_PATH,
                            Environment.DIRECTORY_DOWNLOADS + "/BpTracker"
                        )
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }
                    val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    if (uri == null) {
                        saveToAppDir(name, content)
                    } else {
                        contentResolver.openOutputStream(uri)?.use { out ->
                            out.write(content.toByteArray(Charsets.UTF_8))
                            out.flush()
                        }
                        values.clear()
                        values.put(MediaStore.Downloads.IS_PENDING, 0)
                        contentResolver.update(uri, values, null, null)
                        "下载/BpTracker/$name"
                    }
                } else {
                    saveToAppDir(name, content)
                }
            } catch (e: Exception) {
                ""
            }
        }
    }

    private fun saveToAppDir(name: String, content: String): String {
        val dir = getExternalFilesDir("backup") ?: filesDir
        if (!dir.exists()) dir.mkdirs()
        val file = File(dir, name)
        file.writeText(content, Charsets.UTF_8)
        return file.absolutePath
    }
}
