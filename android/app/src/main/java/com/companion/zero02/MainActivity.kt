package com.companion.zero02

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import com.companion.zero02.screen.ScreenCaptureService
import com.companion.zero02.ui.CompanionViewModel
import com.companion.zero02.ui.Zero02App

class MainActivity : ComponentActivity() {

    private val viewModel: CompanionViewModel by viewModels()

    private val audioPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            viewModel.startVoiceCall()
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        launchMediaProjectionIntent()
    }

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val data = result.data
        if (result.resultCode == RESULT_OK && data != null) {
            val serviceIntent = ScreenCaptureService.startIntent(this, result.resultCode, data)
            startForegroundService(serviceIntent)
        }
    }

    private val glbDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.onCustomGlbPicked(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences(Zero02Application.CRASH_PREFS, MODE_PRIVATE)
        val savedCrash = prefs.getString(Zero02Application.KEY_LAST_CRASH, null)
        val initCrash = Zero02Application.filamentInitError

        if (!initCrash.isNullOrBlank()) {
            showCrashScreen(initCrash)
            return
        }
        if (!savedCrash.isNullOrBlank()) {
            showCrashScreen(savedCrash)
            return
        }

        launchMainApp()
    }

    private fun launchMainApp() {
        try {
            enableEdgeToEdge()
            setContent {
                Zero02App(
                    viewModel = viewModel,
                    onRequestVoiceCall = { requestMicAndStartVoice() },
                    onLaunchScreenShareConsent = { requestNotificationAndScreenShare() },
                    onLaunchGlbPicker = {
                        glbDocumentLauncher.launch(arrayOf("*/*"))
                    }
                )
            }
        } catch (t: Throwable) {
            showCrashScreen(Log.getStackTraceString(t))
        }
    }

    private fun showCrashScreen(errorText: String) {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0A0B10"))
            setPadding(40, 100, 40, 40)
        }

        val title = TextView(this).apply {
            text = "002 Startup Error Log"
            setTextColor(Color.WHITE)
            textSize = 20f
        }

        val buttonRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 24, 0, 24)
        }

        val copyBtn = Button(this).apply {
            text = "Copy Error"
            setOnClickListener {
                val cm = getSystemService(ClipboardManager::class.java)
                cm.setPrimaryClip(ClipData.newPlainText("002 Crash Log", errorText))
                Toast.makeText(this@MainActivity, "Error copied!", Toast.LENGTH_SHORT).show()
            }
        }

        val retryBtn = Button(this).apply {
            text = "Clear & Retry"
            setOnClickListener {
                getSharedPreferences(Zero02Application.CRASH_PREFS, MODE_PRIVATE)
                    .edit()
                    .remove(Zero02Application.KEY_LAST_CRASH)
                    .commit()
                Zero02Application.filamentInitError = null
                launchMainApp()
            }
        }

        buttonRow.addView(copyBtn)
        buttonRow.addView(retryBtn)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        val traceView = TextView(this).apply {
            text = errorText
            setTextColor(Color.parseColor("#FF8A80"))
            textSize = 12f
            setTextIsSelectable(true)
        }

        scroll.addView(traceView)
        root.addView(title)
        root.addView(buttonRow)
        root.addView(scroll)
        setContentView(root)
    }

    private fun requestMicAndStartVoice() {
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if (granted) {
            viewModel.startVoiceCall()
        } else {
            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun requestNotificationAndScreenShare() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val notifGranted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!notifGranted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }
        launchMediaProjectionIntent()
    }

    private fun launchMediaProjectionIntent() {
        val projectionManager = getSystemService(MediaProjectionManager::class.java)
        val intent: Intent = projectionManager.createScreenCaptureIntent()
        screenCaptureLauncher.launch(intent)
    }
}

