package com.smartboard.formmonitor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.app.NotificationCompat
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

class FormMonitorService : Service(), TextToSpeech.OnInitListener {

    companion object {
    
        const val EXTRA_FORM_URL = "extra_form_url"
        const val ACTION_TEST_AUDIO = "action_test_audio"
        const val DEFAULT_URL =
            "https://docs.google.com/forms/d/e/1FAIpQLSdsN5yjoxL2yuu8g3p5EkIQDHwjoVCekDH_PuJ3S9DTR7t6Cg/viewform"

        private const val PREFS_NAME = "form_monitor_settings"
        private const val KEY_FORM_URL = "form_url"
        private const val KEY_MONITORING_ENABLED = "monitoring_enabled"
        private const val KEY_LAST_DEFINITE_STATUS = "last_definite_status"
        private const val KEY_LAST_DEFINITE_URL = "last_definite_url"

        private const val CHANNEL_SERVICE = "form_monitor_service"
        private const val CHANNEL_ALERTS = "form_monitor_alerts"
        private const val SERVICE_NOTIF_ID = 1001
        private const val ALERT_NOTIF_ID = 1002
        private const val CHECK_INTERVAL_SEC = 30L
        private const val CONNECT_TIMEOUT_MS = 10000
        private const val READ_TIMEOUT_MS = 15000
        private const val WAKE_LOCK_TAG = "FormMonitor::WakeLock"
        private const val TEST_UTTERANCE_ID = "FORM_MONITOR_TEST_AUDIO"

        @Volatile var isRunning = false
        @Volatile var currentStatus = "IDLE"
        @Volatile var currentDetails = "Monitoring not started"
        @Volatile var lastChecked = "Last checked: Never"
        @Volatile var onStatusChanged: (() -> Unit)? = null

        fun savedUrl(context: Context): String =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_FORM_URL, DEFAULT_URL) ?: DEFAULT_URL

        fun isMonitoringEnabled(context: Context): Boolean =
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_MONITORING_ENABLED, false)

        fun stopMonitoring(context: Context) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_MONITORING_ENABLED, false)
                .apply()
            context.stopService(Intent(context, FormMonitorService::class.java))
        }
    }

    private var scheduler: ScheduledExecutorService? = null
    private var tts: TextToSpeech? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var ttsReady = false
    private var pendingSpeech: String? = null
    private var stopAfterTestSpeech = false
    private var wakeLock: PowerManager.WakeLock? = null
    private var previousStatus: String? = null
    @Volatile private var formUrl: String = DEFAULT_URL

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
        tts = TextToSpeech(this, this)
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit

            override fun onDone(utteranceId: String?) {
                if (utteranceId == TEST_UTTERANCE_ID && stopAfterTestSpeech && !isRunning) {
                    stopSelf()
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                if (utteranceId == TEST_UTTERANCE_ID && stopAfterTestSpeech && !isRunning) {
                    stopSelf()
                }
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                if (utteranceId == TEST_UTTERANCE_ID && stopAfterTestSpeech && !isRunning) {
                    stopSelf()
                }
            }
        })

        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        formUrl = prefs.getString(KEY_FORM_URL, DEFAULT_URL) ?: DEFAULT_URL
        previousStatus = prefs.getString(KEY_LAST_DEFINITE_STATUS, null)
        val previousUrl = prefs.getString(KEY_LAST_DEFINITE_URL, null)
        if (previousUrl != null && previousUrl != formUrl) {
            previousStatus = null
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val languageResult = tts?.setLanguage(Locale.US)
            if (languageResult == TextToSpeech.LANG_MISSING_DATA ||
                languageResult == TextToSpeech.LANG_NOT_SUPPORTED
            ) {
                currentDetails = "Text-to-Speech language is unavailable"
                if (stopAfterTestSpeech && !isRunning) stopSelf()
                return
            }
            tts?.setSpeechRate(0.9f)
            ttsReady = true
            pendingSpeech?.let { message ->
                pendingSpeech = null
                speakNow(message, if (stopAfterTestSpeech) TEST_UTTERANCE_ID else "FORM_MONITOR_SPEECH")
            }
        } else {
            currentDetails = "Text-to-Speech initialization failed"
            if (stopAfterTestSpeech && !isRunning) stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android requires a foreground service to promote itself promptly after startForegroundService().
        startAsForeground(buildServiceNotification("Preparing..."))

        if (intent?.action == ACTION_TEST_AUDIO) {
            stopAfterTestSpeech = !isRunning
            queueSpeech("Audio check successful. Form monitor voice alerts are working.")
            if (isRunning) {
                updateState(currentStatus, currentDetails)
            }
            return if (isRunning) START_STICKY else START_NOT_STICKY
        }

        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val incomingUrl = intent?.getStringExtra(EXTRA_FORM_URL)?.trim().orEmpty()
        if (intent == null && !prefs.getBoolean(KEY_MONITORING_ENABLED, false)) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val requestedUrl = if (incomingUrl.isNotBlank()) {
            incomingUrl
        } else {
            prefs.getString(KEY_FORM_URL, DEFAULT_URL) ?: DEFAULT_URL
        }

        if (!isValidFormUrl(requestedUrl)) {
            updateState("ERROR", "Enter a valid HTTPS Google Forms URL")
            if (!isRunning) {
                prefs.edit().putBoolean(KEY_MONITORING_ENABLED, false).apply()
                stopSelf(startId)
                return START_NOT_STICKY
            }
            return START_STICKY
        }
        formUrl = requestedUrl

        val oldUrl = prefs.getString(KEY_FORM_URL, DEFAULT_URL)
        if (oldUrl != formUrl) {
            previousStatus = null
        }
        prefs.edit()
            .putString(KEY_FORM_URL, formUrl)
            .putBoolean(KEY_MONITORING_ENABLED, true)
            .apply()

        if (!isRunning || scheduler == null || scheduler?.isShutdown == true) {
            isRunning = true
            currentStatus = "CHECKING"
            currentDetails = "Starting background monitoring"
            acquireWakeLock()
            queueSpeech("Monitoring started.")
            startPolling()
            notifyStatusChanged()
        } else {
            updateState(currentStatus, "Monitoring this form every $CHECK_INTERVAL_SEC seconds")
        }

        return START_STICKY
    }

    private fun isValidFormUrl(value: String): Boolean {
        return runCatching {
            val parsed = Uri.parse(value)
            parsed.scheme.equals("https", ignoreCase = true) &&
                parsed.host.equals("docs.google.com", ignoreCase = true) &&
                parsed.path.orEmpty().contains("/forms/")
        }.getOrDefault(false)
    }

    private fun startAsForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                SERVICE_NOTIF_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(SERVICE_NOTIF_ID, notification)
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
                setReferenceCounted(false)
            }
        }
        if (wakeLock?.isHeld != true) {
            // A partial wake lock keeps the 30-second polling schedule running with the screen off.
            // It is released when monitoring stops; this has a battery cost.
            wakeLock?.acquire()
        }
    }

    private fun startPolling() {
        scheduler?.shutdownNow()
        scheduler = Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "FormMonitor-Checker").apply { isDaemon = true }
        }
        scheduler?.scheduleWithFixedDelay(
            { checkFormStatus() },
            0L,
            CHECK_INTERVAL_SEC,
            TimeUnit.SECONDS
        )
    }

    private fun checkFormStatus() {
        lastChecked = "Last checked: " +
            SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())

        var connection: HttpURLConnection? = null
        try {
            connection = (URL(formUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = true
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                useCaches = false
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36")
                setRequestProperty("Accept", "text/html,application/xhtml+xml")
                setRequestProperty("Accept-Language", "en-US,en;q=0.9")
            }

            val responseCode = connection.responseCode
            val finalUrl = connection.url.toString()
            if (responseCode !in 200..299) {
                updateState("ERROR", "Google Forms returned HTTP $responseCode")
                return
            }

            val html = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val result = FormStatusDetector.detect(finalUrl, html)
            updateState(result.status, result.details)

            if (result.status == "OPEN" || result.status == "CLOSED") {
                handleDefinitiveStatus(result.status)
            }
        } catch (e: Exception) {
            updateState("ERROR", e.message ?: "Network error")
        } finally {
            connection?.disconnect()
        }
    }

    private fun handleDefinitiveStatus(newStatus: String) {
        if (newStatus == previousStatus) return

        when {
            newStatus == "OPEN" -> {
                val message = "Attention! The attendance form is now open. You can submit your response."
                queueSpeech(message)
                sendPopupAlert("FORM IS NOW OPEN", message)
            }
            newStatus == "CLOSED" && previousStatus == "OPEN" -> {
                val message = "The attendance form is now closed."
                queueSpeech(message)
                sendPopupAlert("FORM CLOSED", message)
            }
        }

        previousStatus = newStatus
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_LAST_DEFINITE_STATUS, newStatus)
            .putString(KEY_LAST_DEFINITE_URL, formUrl)
            .apply()
    }

    private fun updateState(status: String, details: String) {
        currentStatus = status
        currentDetails = details
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(SERVICE_NOTIF_ID, buildServiceNotification("$status • $lastChecked"))
        notifyStatusChanged()
    }

    private fun notifyStatusChanged() {
        onStatusChanged?.invoke()
    }

    private fun queueSpeech(message: String) {
        // TextToSpeech is coordinated on the main thread so initialization and
        // background status changes cannot race over the pending utterance.
        mainHandler.post {
            if (!ttsReady) {
                pendingSpeech = message
            } else {
                val utteranceId = if (stopAfterTestSpeech) TEST_UTTERANCE_ID else "FORM_MONITOR_SPEECH"
                speakNow(message, utteranceId)
            }
        }
    }

    private fun speakNow(message: String, utteranceId: String) {
        val result = tts?.speak(message, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        if (result == TextToSpeech.ERROR && utteranceId == TEST_UTTERANCE_ID && !isRunning) {
            stopSelf()
        }
    }

    private fun sendPopupAlert(title: String, body: String) {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val alert = NotificationCompat.Builder(this, CHANNEL_ALERTS)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setDefaults(NotificationCompat.DEFAULT_SOUND or NotificationCompat.DEFAULT_VIBRATE)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent)
            .build()

        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(ALERT_NOTIF_ID, alert)
    }

    private fun buildServiceNotification(contentText: String): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_SERVICE)
            .setSmallIcon(android.R.drawable.ic_popup_sync)
            .setContentTitle("Smart Board Form Monitor")
            .setContentText(contentText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent)
            .build()
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_SERVICE,
                    "Background Monitor Status",
                    NotificationManager.IMPORTANCE_LOW
                )
            )

            val alertChannel = NotificationChannel(
                CHANNEL_ALERTS,
                "Form Open/Close Alerts",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                enableVibration(true)
                setSound(
                    Settings.System.DEFAULT_NOTIFICATION_URI,
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                        .build()
                )
            }
            nm.createNotificationChannel(alertChannel)
        }
    }

    override fun onDestroy() {
        isRunning = false
        currentStatus = "STOPPED"
        currentDetails = "Monitoring stopped"
        scheduler?.shutdownNow()
        scheduler = null
        tts?.stop()
        tts?.shutdown()
        tts = null
        ttsReady = false
        pendingSpeech = null
        if (wakeLock?.isHeld == true) wakeLock?.release()
        wakeLock = null
        notifyStatusChanged()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
