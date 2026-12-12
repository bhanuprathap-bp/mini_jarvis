package com.jarvis.assistant.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.jarvis.assistant.R
import com.jarvis.assistant.Settings
import com.jarvis.assistant.ui.MainActivity
import com.jarvis.assistant.voice.VoskWakeModel
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer

/**
 * Naomi-style passive wake listener. This service owns the microphone only while Jarvis is idle.
 * JarvisService takes the microphone over for command recognition after a wake word.
 */
class WakeService : Service() {

    private val main = Handler(Looper.getMainLooper())
    private var model: Model? = null
    private var recognizer: Recognizer? = null
    private var record: AudioRecord? = null
    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var audioThread: Thread? = null
    private var modelLoadThread: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null
    @Volatile private var serviceDestroyed = false
    @Volatile private var listening = false
    @Volatile private var firing = false
    @Volatile private var lastReadMs = 0L
    @Volatile private var lastSignalMs = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        serviceDestroyed = false
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                startForegroundCompat()
                armWhenReady()
            }
        }
        return START_STICKY
    }

    private fun armWhenReady() {
        if (serviceDestroyed || !Settings(this).alwaysListening) {
            stopSelf()
            return
        }
        if (model != null) {
            startWake(model!!)
            return
        }
        if (modelLoadThread != null) return
        modelLoadThread = Thread {
            try {
                val loaded = Model(VoskWakeModel.install(this).absolutePath)
                main.post {
                    if (serviceDestroyed || !Settings(this).alwaysListening) {
                        loaded.close()
                    } else {
                        model = loaded
                        startWake(loaded)
                    }
                }
            } catch (e: Throwable) {
                if (!serviceDestroyed && e !is InterruptedException) {
                    Log.e(TAG, "Vosk wake model load failed", e)
                    main.post {
                        if (!serviceDestroyed) stopSelf()
                    }
                }
            }
        }.also { it.start() }
    }

    @Suppress("MissingPermission")
    private fun startWake(loaded: Model) {
        stopWake()
        if (!Settings(this).alwaysListening) return
        try {
            recognizer = Recognizer(loaded, SAMPLE_RATE.toFloat(), WAKE_GRAMMAR).apply { setWords(true) }
            val minBuffer = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            record = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuffer, SAMPLE_RATE),
            )
            if (record?.state != AudioRecord.STATE_INITIALIZED) {
                Log.e(TAG, "AudioRecord is not initialized")
                stopWake()
                return
            }
            val session = record!!.audioSessionId
            echoCanceler = runCatching {
                if (AcousticEchoCanceler.isAvailable()) {
                    AcousticEchoCanceler.create(session)?.apply { enabled = true }
                } else null
            }.getOrNull()
            noiseSuppressor = runCatching {
                if (NoiseSuppressor.isAvailable()) {
                    NoiseSuppressor.create(session)?.apply { enabled = true }
                } else null
            }.getOrNull()
            record!!.startRecording()
            listening = true
            firing = false
            lastReadMs = System.currentTimeMillis()
            lastSignalMs = lastReadMs
            wakeLock = getSystemService(PowerManager::class.java)?.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "$TAG:WakeAudio",
            )?.apply { acquire() }
            audioThread = Thread({ audioLoop() }, "jarvis-wake").apply { start() }
            main.removeCallbacks(watchdog)
            main.postDelayed(watchdog, WATCHDOG_INTERVAL_MS)
            Log.i(TAG, "wake listening on")
        } catch (e: Throwable) {
            Log.e(TAG, "wake listener failed to start", e)
            stopWake()
        }
    }

    private fun audioLoop() {
        val currentRecord = record ?: return
        val currentRecognizer = recognizer ?: return
        val buffer = ShortArray(SAMPLE_RATE / 5)
        while (listening) {
            val count = currentRecord.read(buffer, 0, buffer.size)
            if (count <= 0) continue
            val now = System.currentTimeMillis()
            lastReadMs = now
            if (buffer.take(count).any { it.toInt() != 0 }) lastSignalMs = now
            if (!currentRecognizer.acceptWaveForm(buffer, count)) continue
            try {
                val json = JSONObject(currentRecognizer.result)
                val text = json.optString("text").trim().lowercase()
                if (firing || text.isEmpty() || text == "[unk]" || text !in WAKE_PHRASES) continue
                if (json.optJSONArray("result")?.let { words ->
                        (0 until words.length()).all {
                            (words.optJSONObject(it)?.optDouble("conf", 0.0) ?: 0.0) >= MIN_CONFIDENCE
                        }
                    } == false) continue
                firing = true
                Log.i(TAG, "wake word detected: $text")
                main.post { onWake() }
            } catch (e: Throwable) {
                Log.w(TAG, "wake result parse failed", e)
            }
        }
    }

    private fun onWake() {
        if (!listening || !Settings(this).alwaysListening) return
        stopWake()
        JarvisService.start(this, JarvisService.ACTION_LISTEN)
    }

    private val watchdog = object : Runnable {
        override fun run() {
            if (!listening) return
            val now = System.currentTimeMillis()
            if (now - lastReadMs > READ_STALL_MS || now - lastSignalMs > FEED_DEAD_MS) {
                Log.w(TAG, "wake watchdog restarting audio")
                model?.let { startWake(it) }
                return
            }
            main.postDelayed(this, WATCHDOG_INTERVAL_MS)
        }
    }

    private fun stopWake() {
        listening = false
        main.removeCallbacks(watchdog)
        try {
            if (audioThread !== Thread.currentThread()) audioThread?.join(500)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        audioThread = null
        runCatching { record?.stop() }
        record?.release()
        record = null
        echoCanceler?.release()
        echoCanceler = null
        noiseSuppressor?.release()
        noiseSuppressor = null
        recognizer?.close()
        recognizer = null
        if (wakeLock?.isHeld == true) wakeLock?.release()
        wakeLock = null
    }

    private fun createChannel() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Jarvis wake word", NotificationManager.IMPORTANCE_LOW),
        )
    }

    private fun startForegroundCompat() {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_jarvis)
            .setContentTitle("Jarvis is listening")
            .setContentText("Say \"Hey Jarvis\" to wake me.")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else 0,
        )
    }

    override fun onDestroy() {
        serviceDestroyed = true
        modelLoadThread?.interrupt()
        modelLoadThread = null
        main.removeCallbacksAndMessages(null)
        stopWake()
        model?.close()
        model = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "JarvisWakeService"
        private const val CHANNEL = "jarvis_wake"
        private const val NOTIFICATION_ID = 2
        private const val SAMPLE_RATE = 16_000
        private const val MIN_CONFIDENCE = 0.80
        private const val WATCHDOG_INTERVAL_MS = 10_000L
        private const val READ_STALL_MS = 12_000L
        private const val FEED_DEAD_MS = 90_000L
        private const val WAKE_GRAMMAR =
            "[\"hey jarvis\", \"hi jarvis\", \"hello jarvis\", \"good morning jarvis\", " +
                "\"good night jarvis\", \"okay jarvis\", \"jarvis\", \"[unk]\"]"
        private val WAKE_PHRASES = setOf(
            "jarvis", "hey jarvis", "hi jarvis", "hello jarvis",
            "good morning jarvis", "good night jarvis", "okay jarvis",
        )
        const val ACTION_STOP = "com.jarvis.assistant.STOP_WAKE"

        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, WakeService::class.java),
            )
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, WakeService::class.java))
        }
    }
}
