package com.bp.tracker

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.webkit.*
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {
    private lateinit var webView: WebView
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private val FILE_CHOOSER_REQUEST = 1001

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        webView = WebView(this)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
        }
        webView.webViewClient = WebViewClient()
        webView.webChromeClient = object : WebChromeClient() {
            // 让网页里的 <input type="file"> 能弹出系统文件选择器（导入 JSON 用）
            override fun onShowFileChooser(
                webView: WebView?,
                callback: ValueCallback<Array<Uri>>,
                params: FileChooserParams
            ): Boolean {
                if (filePathCallback != null) filePathCallback!!.onReceiveValue(null)
                filePathCallback = callback
                try {
                    val intent = params.createIntent()
                    intent.addCategory(Intent.CATEGORY_OPENABLE)
                    intent.type = "*/*"
                    startActivityForResult(intent, FILE_CHOOSER_REQUEST)
                } catch (e: Exception) {
                    filePathCallback = null
                    Toast.makeText(this@MainActivity, "未找到文件管理器", Toast.LENGTH_SHORT).show()
                    return false
                }
                return true
            }

            override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                android.app.AlertDialog.Builder(this@MainActivity)
                    .setMessage(message).setPositiveButton("确定") { _, _ -> result?.confirm() }
                    .setOnCancelListener { result?.cancel() }.show()
                return true
            }
        }
        webView.addJavascriptInterface(Bridge(), "Native")
        webView.loadUrl("file:///android_asset/index.html")
        setContentView(webView)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == FILE_CHOOSER_REQUEST) {
            val uris = WebChromeClient.FileChooserParams.parseResult(resultCode, data)
            filePathCallback?.onReceiveValue(uris ?: arrayOf())
            filePathCallback = null
        }
    }

    override fun onBackPressed() {
        if (webView.canGoBack()) webView.goBack() else super.onBackPressed()
    }

    // 请求 Android 14+ 精确闹钟权限（提醒功能）
    fun requestExactAlarm() {
        if (Build.VERSION.SDK_INT >= 31 &&
            !ReminderStore.canScheduleExactAlarms(this)) {
            try {
                startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                    Uri.parse("package:$packageName")))
            } catch (e: Exception) { }
        }
    }

    inner class Bridge {
        @android.webkit.JavascriptInterface
        fun requestExactAlarmPermission() { requestExactAlarm() }

        @android.webkit.JavascriptInterface
        fun reminderStatus(): String = ReminderStore.statusJson(this@MainActivity)

        @android.webkit.JavascriptInterface
        fun syncReminders(json: String) {
            runOnUiThread {
                val ok = ReminderStore.sync(this@MainActivity, json)
                Toast.makeText(this@MainActivity, if (ok) "提醒已更新" else "提醒设置失败", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
