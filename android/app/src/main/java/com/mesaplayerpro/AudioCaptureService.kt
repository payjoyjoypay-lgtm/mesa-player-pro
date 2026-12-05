package com.mesaplayerpro

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlin.concurrent.thread
import kotlin.math.sqrt
import java.util.concurrent.atomic.AtomicBoolean

object CaptureEvents {
    @Volatile var listener: ((String, Double?, Double?) -> Unit)? = null
    fun emit(message: String, rms: Double? = null, peak: Double? = null) {
        listener?.invoke(message, rms, peak)
    }
}

class AudioCaptureService : Service() {
    companion object {
        const val ACTION_START = "com.mesaplayerpro.action.START_CAPTURE"
        const val ACTION_STOP = "com.mesaplayerpro.action.STOP_CAPTURE"
        const val EXTRA_RESULT_CODE = "projection_result_code"
        const val EXTRA_RESULT_DATA = "projection_result_data"
        private const val CHANNEL_ID = "mesa_audio_capture"
        private const val NOTIFICATION_ID = 4102
    }

    private var projection: MediaProjection? = null
    private var recorder: AudioRecord? = null
    private val capturing = AtomicBoolean(false)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopCapture()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> startCapture(intent)
        }
        return START_NOT_STICKY
    }

    private fun startCapture(intent: Intent) {
        try {
            createNotificationChannel()
            val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle("Mesa Player Pro")
                .setContentText("Captura de áudio em execução")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setOngoing(true)
                .build()

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }

            val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
            val resultData = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(EXTRA_RESULT_DATA)
            } ?: throw IllegalStateException("Dados de autorização ausentes")

            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projection = manager.getMediaProjection(resultCode, resultData)
            val activeProjection = projection ?: throw IllegalStateException("Autorização de captura inválida")
            activeProjection.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    stopCapture()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }, android.os.Handler(mainLooper))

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
            if (minBuffer <= 0) throw IllegalStateException("Buffer de áudio indisponível")

            val bufferSize = maxOf(minBuffer, sampleRate / 2)
            val audioRecord = AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferSize)
                .setAudioPlaybackCaptureConfig(config)
                .build()
            if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
                audioRecord.release()
                throw IllegalStateException("Captura indisponível neste aparelho")
            }

            recorder = audioRecord
            capturing.set(true)
            audioRecord.startRecording()
            CaptureEvents.emit("Captura ativa. Reproduza um vídeo para testar.")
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
                        CaptureEvents.emit("Captura ativa", sqrt(sum / count) / 32768.0, peak / 32768.0)
                    } else if (count < 0) {
                        CaptureEvents.emit("A leitura de áudio foi interrompida.")
                        break
                    }
                }
            }
        } catch (e: Exception) {
            CaptureEvents.emit("Não foi possível iniciar a captura: ${e.message ?: "erro do Android"}. O vídeo continua disponível.")
            stopCapture()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun stopCapture() {
        capturing.set(false)
        try { recorder?.stop() } catch (_: Exception) {}
        recorder?.release()
        recorder = null
        try { projection?.stop() } catch (_: Exception) {}
        projection = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                manager.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "Captura de áudio", NotificationManager.IMPORTANCE_LOW)
                )
            }
        }
    }

    override fun onDestroy() {
        stopCapture()
        super.onDestroy()
    }
}
