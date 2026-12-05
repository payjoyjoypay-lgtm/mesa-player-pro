package com.mesaplayerpro

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import kotlin.concurrent.thread
import kotlin.math.sqrt
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : ComponentActivity() {
    private lateinit var webView: WebView
    private var projection: MediaProjection? = null
    private var recorder: AudioRecord? = null
    private val capturing = AtomicBoolean(false)

    private val projectionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK && result.data != null) {
                try {
                    val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                    val grantedProjection = manager.getMediaProjection(result.resultCode, result.data!!)
                    projection = grantedProjection
                    startAudioCapture()
                } catch (e: Exception) {
                    try { projection?.stop() } catch (_: Exception) {}
                    projection = null
                    status("Não foi possível iniciar a captura de áudio: ${e.message ?: "erro do Android"}. O vídeo continua disponível.")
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
        webView.webChromeClient = WebChromeClient()
        webView.webViewClient = WebViewClient()
        webView.addJavascriptInterface(Bridge(), "MesaNative")
        setContentView(webView)
        val html = assets.open("index.html").bufferedReader(Charsets.UTF_8).use { it.readText() }
        // YouTube requires a valid Referer for embedded playback inside Android WebView.
        webView.loadDataWithBaseURL(
            "https://com.mesaplayerpro/", html, "text/html", "UTF-8", null
        )
    }

    private inner class Bridge {
        @JavascriptInterface fun requestCapture() {
            runOnUiThread {
                if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO)
                    == PackageManager.PERMISSION_GRANTED) requestProjection()
                else permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }

        @JavascriptInterface fun stopCapture() {
            runOnUiThread { stopAudioCapture() }
        }
    }

    private fun requestProjection() {
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projectionLauncher.launch(manager.createScreenCaptureIntent())
    }

    private fun startAudioCapture() {
        val activeProjection = projection ?: return
        try {
            val sampleRate = 48000
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sampleRate)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .build()
            val config = AudioPlaybackCaptureConfiguration.Builder(activeProjection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .build()
            val minBuffer = AudioRecord.getMinBufferSize(
                sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuffer <= 0) {
                status("Não foi possível preparar a captura de áudio.")
                return
            }
            val bufferSize = maxOf(minBuffer, sampleRate / 2)
            val audioRecord = AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferSize)
                .setAudioPlaybackCaptureConfig(config)
                .build()
            if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
                audioRecord.release()
                status("Captura indisponível neste aparelho.")
                return
            }
            recorder = audioRecord
            capturing.set(true)
            audioRecord.startRecording()
            status("Captura ativa. Reproduza um vídeo para testar.")
            thread(name = "MesaAudioCapture") {
                val samples = ShortArray(bufferSize / 2)
                while (capturing.get()) {
                    val count = try { audioRecord.read(samples, 0, samples.size) } catch (_: Exception) { -1 }
                    if (count > 0) {
                        var sum = 0.0
                        var peak = 0
                        for (i in 0 until count) {
                            val value = kotlin.math.abs(samples[i].toInt())
                            if (value > peak) peak = value
                            sum += value.toDouble() * value.toDouble()
                        }
                        val rms = sqrt(sum / count) / 32768.0
                        val peakLevel = peak / 32768.0
                        val hasSignal = rms > 0.0005
                        runOnUiThread {
                            webView.evaluateJavascript(
                                "window.updateAudioMeter && window.updateAudioMeter($rms,$peakLevel)", null
                            )
                            if (hasSignal) webView.evaluateJavascript(
                                "window.setCaptureStatus && window.setCaptureStatus('Sinal de áudio detectado')", null
                            )
                        }
                    } else if (count < 0) {
                        status("A leitura de áudio foi interrompida.")
                        break
                    }
                }
            }
        } catch (e: SecurityException) {
            status("O Android não autorizou a captura: ${e.message ?: "permissão bloqueada"}.")
            stopAudioCapture()
        } catch (e: Exception) {
            status("Falha ao iniciar captura: ${e.message ?: "erro desconhecido"}.")
            stopAudioCapture()
        }
    }

    private fun stopAudioCapture() {
        capturing.set(false)
        try { recorder?.stop() } catch (_: Exception) {}
        recorder?.release()
        recorder = null
        projection?.stop()
        projection = null
        status("Captura parada.")
        webView.evaluateJavascript("window.resetAudioMeter && window.resetAudioMeter()", null)
    }

    private fun status(message: String) {
        if (::webView.isInitialized) {
            val safe = message.replace("\\", "\\\\").replace("'", "\\'")
            webView.evaluateJavascript("window.setCaptureStatus && window.setCaptureStatus('$safe')", null)
        }
    }

    override fun onDestroy() {
        stopAudioCapture()
        webView.destroy()
        super.onDestroy()
    }
}
