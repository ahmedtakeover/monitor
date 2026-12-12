package com.smartboard.formmonitor

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var detailsText: TextView
    private lateinit var lastCheckText: TextView
    private lateinit var urlInput: EditText

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    100
                )
            }
        }

        buildLayout()
        refreshUi()
    }

    override fun onResume() {
        super.onResume()
        FormMonitorService.onStatusChanged = {
            runOnUiThread { refreshUi() }
        }
        refreshUi()
    }

    override fun onPause() {
        super.onPause()
        FormMonitorService.onStatusChanged = null
    }

    private fun buildLayout() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#151922"))
            setPadding(64, 48, 64, 48)
        }

        val title = TextView(this).apply {
            text = "FORM MONITOR"
            textSize = 26f
            setTextColor(Color.parseColor("#AAAAAA"))
            gravity = Gravity.CENTER
        }

        statusText = TextView(this).apply {
            text = "IDLE"
            textSize = 64f
            setTextColor(Color.parseColor("#FFCA28"))
            gravity = Gravity.CENTER
            setPadding(0, 40, 0, 20)
        }

        detailsText = TextView(this).apply {
            text = "Ready"
            textSize = 20f
            setTextColor(Color.parseColor("#CCCCCC"))
            gravity = Gravity.CENTER
        }

        lastCheckText = TextView(this).apply {
            text = "Last checked: Never"
            textSize = 16f
            setTextColor(Color.parseColor("#888888"))
            gravity = Gravity.CENTER
            setPadding(0, 16, 0, 40)
        }

        urlInput = EditText(this).apply {
            setText(FormMonitorService.DEFAULT_URL)
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#222836"))
            setPadding(24, 20, 24, 20)
            textSize = 14f
        }

        val buttonRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, 36, 0, 0)
        }

        val startBtn = Button(this).apply {
            text = "START BACKGROUND MONITOR"
            setBackgroundColor(Color.parseColor("#2962FF"))
            setTextColor(Color.WHITE)
            setPadding(32, 24, 32, 24)
            setOnClickListener {
                val intent = Intent(this@MainActivity, FormMonitorService::class.java).apply {
                    putExtra(FormMonitorService.EXTRA_FORM_URL, urlInput.text.toString())
                }
                ContextCompat.startForegroundService(this@MainActivity, intent)
            }
        }

        val testAudioBtn = Button(this).apply {
            text = "TEST AUDIO"
            setBackgroundColor(Color.parseColor("#37474F"))
            setTextColor(Color.WHITE)
            setPadding(32, 24, 32, 24)
            setOnClickListener {
                val intent = Intent(this@MainActivity, FormMonitorService::class.java).apply {
                    action = FormMonitorService.ACTION_TEST_AUDIO
                }
                ContextCompat.startForegroundService(this@MainActivity, intent)
            }
        }

        val stopBtn = Button(this).apply {
            text = "STOP"
            setBackgroundColor(Color.parseColor("#C62828"))
            setTextColor(Color.WHITE)
            setPadding(32, 24, 32, 24)
            setOnClickListener {
                stopService(Intent(this@MainActivity, FormMonitorService::class.java))
            }
        }

        buttonRow.addView(startBtn)
        buttonRow.addView(testAudioBtn)
        buttonRow.addView(stopBtn)

        root.addView(title)
        root.addView(statusText)
        root.addView(detailsText)
        root.addView(lastCheckText)
        root.addView(urlInput)
        root.addView(buttonRow)

        setContentView(root)
    }

    private fun refreshUi() {
        val status = FormMonitorService.currentStatus
        statusText.text = status
        detailsText.text = FormMonitorService.currentDetails
        lastCheckText.text = FormMonitorService.lastChecked

        statusText.setTextColor(
            when (status) {
                "OPEN" -> Color.parseColor("#00E676")
                "CLOSED" -> Color.parseColor("#FF5252")
                else -> Color.parseColor("#FFCA28")
            }
        )
    }
}
