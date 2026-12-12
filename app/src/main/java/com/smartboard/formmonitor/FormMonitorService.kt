package com.smartboard.formmonitor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.speech.tts.TextToSpeech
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

        private const val CHANNEL_SERVICE = "form_monitor_service"
        private const val CHANNEL_ALERTS = "form_monitor_alerts"
        private const val SERVICE_NOTIF_ID = 1001
        private const val ALERT_NOTIF_ID = 1002
        private const val CHECK_INTERVAL_SEC = 30L

        @Volatile var isRunning = false
        @Volatile var currentStatus = "IDLE"
        @Volatile var currentDetails = "Monitoring not started"
        @Volatile var lastChecked = "Never"
        var onStatusChanged: (() -> Unit)? = null
    }

    private var scheduler: ScheduledExecutorService? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var wakeLock: PowerManager.WakeLock? = null
    private var previousStatus: String? = null
    private var formUrl: String = DEFAULT_URL

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
        tts = TextToSpeech(this, this)

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FormMonitor::WakeLock")
        wakeLock?.acquire(12 * 60 * 60 * 1000L) // 12-hour max hold
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts?.language = Locale.US
            tts?.setSpeechRate(0.9f)
            ttsReady = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_TEST_AUDIO) {
            speak("Audio check successful. Form monitor voice alerts are working.")
            return START_STICKY
        }

        val incomingUrl = intent?.getStringExtra(EXTRA_FORM_URL)
        if (!incomingUrl.isNullOrBlank()) {
            formUrl = incomingUrl.trim()
        }

        startForeground(SERVICE_NOTIF_ID, buildServiceNotification("Starting monitor..."))

        if (!isRunning) {
            isRunning = true
            previousStatus = null
            speak("Monitoring started.")
            startPolling()
        }

        return START_STICKY
    }

    private fun startPolling() {
        scheduler?.shutdownNow()
        scheduler = Executors.newSingleThreadScheduledExecutor()
        scheduler?.scheduleWithFixedDelay(
            { checkFormStatus() },
            0L,
            CHECK_INTERVAL_SEC,
            TimeUnit.SECONDS
        )
    }

    private fun checkFormStatus() {
        val timeNow = SimpleDateFormat("hh:mm:ss a", Locale.getDefault()).format(Date())
        lastChecked = "Last checked: $timeNow"

        try {
            val connection = (URL(formUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 10000
                readTimeout = 10000
                setRequestProperty("User-Agent", "Mozilla/5.0")
            }

            val code = connection.responseCode
            if (code != 200) {
                updateState("UNKNOWN", "HTTP Error $code")
                return
            }

            val html = connection.inputStream.bufferedReader().use { it.readText() }
            connection.disconnect()

            if (html.contains("accounts.google.com")) {
                updateState("UNKNOWN", "Form requires Google sign-in")
                return
            }

            val visibleText = html
                .replace(Regex("<script[\\s\\S]*?</script>", RegexOption.IGNORE_CASE), "")
                .replace("&#39;", "'")
                .replace("&apos;", "'")
                .replace("’", "'")
                .lowercase(Locale.US)

            val closedMessages = listOf(
                "this form isn't accepting responses",
                "this form is no longer accepting responses",
                "this form is not accepting responses",
                "this form isn't accepting any responses"
            )

            val newStatus = when {
                closedMessages.any { visibleText.contains(it) } -> "CLOSED"
                html.lowercase(Locale.US).contains("formresponse") -> "OPEN"
                else -> "UNKNOWN"
            }

            val detailMsg = if (newStatus == "UNKNOWN") {
                "Could not determine form status"
            } else {
                "Checking every $CHECK_INTERVAL_SEC seconds in background"
            }

            updateState(newStatus, detailMsg)

            if (newStatus != previousStatus) {
                if (newStatus == "OPEN") {
                    val msg = "Attention! Attention! The form is now open. You can submit your responses."
                    speak(msg)
                    sendPopupAlert("FORM IS NOW OPEN", msg)
                } else if (newStatus == "CLOSED" && previousStatus == "OPEN") {
                    val msg = "The form is now closed."
                    speak(msg)
                    sendPopupAlert("FORM CLOSED", msg)
                }
                previousStatus = newStatus
            }

        } catch (e: Exception) {
            updateState("ERROR", e.message ?: "Network error")
        }
    }

    private fun updateState(status: String, details: String) {
        currentStatus = status
        currentDetails = details

        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(SERVICE_NOTIF_ID, buildServiceNotification("Status: $status ($lastChecked)"))
        onStatusChanged?.invoke()
    }

    private fun speak(text: String) {
        if (!ttsReady) return
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "FORM_ALERT_ID")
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
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent)
            .build()

        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(ALERT_NOTIF_ID, alert)
    }

    private fun buildServiceNotification(contentText: String): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_SERVICE)
            .setSmallIcon(android.R.drawable.ic_popup_sync)
            .setContentTitle("Smart Board Form Monitor")
            .setContentText(contentText)
            .setOngoing(true)
            .setContentIntent(openAppIntent)
            .build()
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

            val serviceChannel = NotificationChannel(
                CHANNEL_SERVICE,
                "Background Monitor Status",
                NotificationManager.IMPORTANCE_LOW
            )

            val alertChannel = NotificationChannel(
                CHANNEL_ALERTS,
                "Form Open/Close Alerts",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                enableVibration(true)
            }

            nm.createNotificationChannel(serviceChannel)
            nm.createNotificationChannel(alertChannel)
        }
    }

    override fun onDestroy() {
        isRunning = false
        currentStatus = "STOPPED"
        currentDetails = "Monitoring stopped"
        onStatusChanged?.invoke()

        scheduler?.shutdownNow()
        tts?.stop()
        tts?.shutdown()
        if (wakeLock?.isHeld == true) wakeLock?.release()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
