package com.mesaplayerpro

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat

class MainActivity : ComponentActivity() {
    private lateinit var webView: WebView
    private var pendingFileCallback: ValueCallback<Array<Uri>>? = null

    private val audioPicker =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            pendingFileCallback?.onReceiveValue(uris.toTypedArray())
            pendingFileCallback = null
        }

    private val projectionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK && result.data != null) {
                try {
                    val serviceIntent = Intent(this, AudioCaptureService::class.java).apply {
                        action = AudioCaptureService.ACTION_START
                        putExtra(AudioCaptureService.EXTRA_RESULT_CODE, result.resultCode)
                        putExtra(AudioCaptureService.EXTRA_RESULT_DATA, result.data)
                    }
                    ContextCompat.startForegroundService(this, serviceIntent)
                    status("Iniciando captura de áudio...")
                } catch (e: Exception) {
                    status("Não foi possível iniciar o serviço de captura: ${e.message ?: "erro do Android"}. O vídeo continua disponível.")
                }
            } else {
                status("Autorização de captura não concedida. O vídeo continua disponível.")
            }
        }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) requestProjection() else status("Permissão de áudio negada.")
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        webView = WebView(this)
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.settings.mediaPlaybackRequiresUserGesture = true
        webView.settings.allowFileAccess = true
        webView.settings.allowContentAccess = true
        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                view: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                pendingFileCallback?.onReceiveValue(null)
                pendingFileCallback = filePathCallback
                return try {
                    audioPicker.launch(arrayOf("audio/*"))
                    true
                } catch (e: Exception) {
                    pendingFileCallback?.onReceiveValue(null)
                    pendingFileCallback = null
                    status("Não foi possível abrir o seletor de músicas.")
                    false
                }
            }
        }
        webView.webViewClient = WebViewClient()
        webView.addJavascriptInterface(Bridge(), "MesaNative")
        setContentView(webView)
        val html = assets.open("index.html").bufferedReader(Charsets.UTF_8).use { it.readText() }
        webView.loadDataWithBaseURL(
            "https://com.mesaplayerpro/", html, "text/html", "UTF-8", null
        )
    }

    override fun onStart() {
        super.onStart()
        CaptureEvents.listener = { message, rms, peak ->
            runOnUiThread {
                status(message)
                if (rms != null && peak != null) {
                    webView.evaluateJavascript(
                        "window.updateAudioMeter && window.updateAudioMeter($rms,$peak)", null
                    )
                    if (rms > 0.0005) webView.evaluateJavascript(
                        "window.setCaptureStatus && window.setCaptureStatus('Sinal de áudio detectado')", null
                    )
                }
            }
        }
    }

    override fun onStop() {
        CaptureEvents.listener = null
        super.onStop()
    }

    private inner class Bridge {
        @android.webkit.JavascriptInterface fun requestCapture() {
            runOnUiThread {
                if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO)
                    == PackageManager.PERMISSION_GRANTED) requestProjection()
                else permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }

        @android.webkit.JavascriptInterface fun stopCapture() {
            runOnUiThread {
                stopService(Intent(this@MainActivity, AudioCaptureService::class.java).apply {
                    action = AudioCaptureService.ACTION_STOP
                })
                webView.evaluateJavascript("window.resetAudioMeter && window.resetAudioMeter()", null)
                status("Captura parada.")
            }
        }
    }

    private fun requestProjection() {
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as android.media.projection.MediaProjectionManager
        projectionLauncher.launch(manager.createScreenCaptureIntent())
    }

    private fun status(message: String) {
        if (::webView.isInitialized) {
            val safe = message.replace("\\", "\\\\").replace("'", "\\'")
            webView.evaluateJavascript("window.setCaptureStatus && window.setCaptureStatus('$safe')", null)
        }
    }

    override fun onDestroy() {
        pendingFileCallback?.onReceiveValue(null)
        pendingFileCallback = null
        CaptureEvents.listener = null
        webView.destroy()
        super.onDestroy()
    }
}