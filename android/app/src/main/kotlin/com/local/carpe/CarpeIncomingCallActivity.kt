package com.local.carpe

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.util.Locale

/**
 * Full-screen incoming call UI used automatically when a manufacturer hides or disables
 * third-party Telecom Calling Accounts (or before the user enables native Calling Accounts).
 */
class CarpeIncomingCallActivity : AppCompatActivity() {
    private var taskId: String = ""
    private var callerName: String = "Carpe Diem"
    private var callerNumber: String = "Carpe Diem Reminder"
    private var audioPath: String? = null

    private var mediaPlayer: MediaPlayer? = null
    private var tts: TextToSpeech? = null
    private var isAnswered = false
    private var isHandled = false

    private val handler = Handler(Looper.getMainLooper())
    private val ringTimeoutRunnable = Runnable {
        if (!isAnswered && !isHandled) {
            isHandled = true
            CallManager.cancelIncomingCallNotification(this)
            CallManager.updateTaskStatusInDatabase(this, taskId, "MISSED")
            CallManager.showMissedTaskNotification(this, callerName)
            finish()
        }
    }

    private lateinit var statusView: TextView
    private lateinit var ringingControls: LinearLayout
    private lateinit var activeControls: LinearLayout
    private lateinit var snoozeRow: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureLockScreenWindow()
        readExtras(intent)
        buildContentView()

        handler.postDelayed(ringTimeoutRunnable, 45_000L)

        if (intent.getBooleanExtra(CallManager.EXTRA_AUTO_ANSWER, false)) {
            answerCall()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val shouldAutoAnswer = intent.getBooleanExtra(CallManager.EXTRA_AUTO_ANSWER, false)
        readExtras(intent)
        if (shouldAutoAnswer && !isAnswered) {
            answerCall()
        }
    }

    private fun configureLockScreenWindow() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
            val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            keyguardManager?.requestDismissKeyguard(this, null)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD,
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun readExtras(src: Intent) {
        taskId = src.getStringExtra(CallManager.EXTRA_TASK_ID).orEmpty()
        callerName = src.getStringExtra(CallManager.EXTRA_CALLER_NAME) ?: "Carpe Diem"
        callerNumber = src.getStringExtra(CallManager.EXTRA_CALLER_NUMBER) ?: "Carpe Diem Reminder"
        audioPath = src.getStringExtra(CallManager.EXTRA_AUDIO_PATH)
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics,
        ).toInt()

    private fun pillBackground(colorHex: String, radiusDp: Int = 36): GradientDrawable =
        GradientDrawable().apply {
            setColor(Color.parseColor(colorHex))
            cornerRadius = dp(radiusDp).toFloat()
        }

    private fun buildContentView() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.parseColor("#0D0F14"))
            setPadding(dp(24), dp(72), dp(24), dp(56))
        }

        statusView = TextView(this).apply {
            text = "Incoming Reminder Call"
            setTextColor(Color.parseColor("#9CA3AF"))
            textSize = 15f
            gravity = Gravity.CENTER
        }
        root.addView(statusView)

        val avatar = TextView(this).apply {
            text = callerName.trim().take(1).uppercase(Locale.US).ifEmpty { "C" }
            setTextColor(Color.WHITE)
            textSize = 40f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = pillBackground("#6C63FF", 48)
        }
        val avatarParams = LinearLayout.LayoutParams(dp(96), dp(96)).apply {
            topMargin = dp(40)
            bottomMargin = dp(24)
        }
        root.addView(avatar, avatarParams)

        val nameView = TextView(this).apply {
            text = callerName
            setTextColor(Color.WHITE)
            textSize = 30f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
        }
        root.addView(nameView)

        val numberView = TextView(this).apply {
            text = callerNumber
            setTextColor(Color.parseColor("#9CA3AF"))
            textSize = 16f
            gravity = Gravity.CENTER
        }
        val numberParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            topMargin = dp(8)
        }
        root.addView(numberView, numberParams)

        val spacer = View(this)
        root.addView(spacer, LinearLayout.LayoutParams(0, 0, 1f))

        // Ringing controls: Decline & Answer
        ringingControls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val declineBtn = makeRoundActionButton("Decline", "#EF4444") { declineCall() }
        val answerBtn = makeRoundActionButton("Answer", "#22C55E") { answerCall() }
        ringingControls.addView(
            declineBtn,
            LinearLayout.LayoutParams(dp(120), dp(58)).apply { marginEnd = dp(24) },
        )
        ringingControls.addView(answerBtn, LinearLayout.LayoutParams(dp(120), dp(58)))
        root.addView(ringingControls)

        // Active controls: Done (1), Missed (2), Snooze (3), End
        activeControls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.GONE
        }

        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        actionRow.addView(
            makeRoundActionButton("Done", "#22C55E") { markDoneAndFinish() },
            LinearLayout.LayoutParams(dp(96), dp(50)).apply { marginEnd = dp(10) },
        )
        actionRow.addView(
            makeRoundActionButton("Missed", "#F59E0B") { markMissedAndFinish() },
            LinearLayout.LayoutParams(dp(96), dp(50)).apply { marginEnd = dp(10) },
        )
        actionRow.addView(
            makeRoundActionButton("Snooze", "#6C63FF") {
                snoozeRow.visibility =
                    if (snoozeRow.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            },
            LinearLayout.LayoutParams(dp(96), dp(50)),
        )
        activeControls.addView(actionRow)

        snoozeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        listOf(5L, 10L, 15L, 30L).forEachIndexed { index, mins ->
            val btn = makeRoundActionButton("${mins}m", "#252A36") { snoozeAndFinish(mins) }
            snoozeRow.addView(
                btn,
                LinearLayout.LayoutParams(dp(68), dp(42)).apply {
                    if (index < 3) marginEnd = dp(8)
                },
            )
        }
        activeControls.addView(
            snoozeRow,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                topMargin = dp(14)
            },
        )

        val endBtn = makeRoundActionButton("End Call", "#EF4444") { finish() }
        activeControls.addView(
            endBtn,
            LinearLayout.LayoutParams(dp(160), dp(52)).apply { topMargin = dp(24) },
        )

        root.addView(activeControls)
        setContentView(root)
    }

    private fun makeRoundActionButton(label: String, colorHex: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            isAllCaps = false
            setTextColor(Color.WHITE)
            textSize = 14f
            background = pillBackground(colorHex, 28)
            setOnClickListener { onClick() }
        }
    }

    private fun answerCall() {
        if (isAnswered) return
        isAnswered = true
        handler.removeCallbacks(ringTimeoutRunnable)
        CallManager.cancelIncomingCallNotification(this)

        statusView.text = "Connected"
        ringingControls.visibility = View.GONE
        activeControls.visibility = View.VISIBLE

        playTaskAudio()
    }

    private fun declineCall() {
        if (isHandled) return
        isHandled = true
        handler.removeCallbacks(ringTimeoutRunnable)
        CallManager.cancelIncomingCallNotification(this)
        CallManager.updateTaskStatusInDatabase(this, taskId, "MISSED")
        CallManager.showMissedTaskNotification(this, callerName)
        finish()
    }

    private fun markDoneAndFinish() {
        if (isHandled) return
        isHandled = true
        CallManager.updateTaskStatusInDatabase(this, taskId, "COMPLETED")
        finish()
    }

    private fun markMissedAndFinish() {
        if (isHandled) return
        isHandled = true
        CallManager.updateTaskStatusInDatabase(this, taskId, "MISSED")
        finish()
    }

    private fun snoozeAndFinish(minutes: Long) {
        if (isHandled) return
        isHandled = true
        val newTimeMs = System.currentTimeMillis() + minutes * 60_000L
        CallManager.snoozeTaskInDatabase(this, taskId, callerName, audioPath, newTimeMs)
        tts?.speak("Snoozed for $minutes minutes.", TextToSpeech.QUEUE_FLUSH, null, "SNOOZE_TTS")
        handler.postDelayed({ finish() }, 1500L)
    }

    private fun playTaskAudio() {
        if (!audioPath.isNullOrEmpty()) {
            try {
                mediaPlayer = MediaPlayer().apply {
                    setDataSource(this@CarpeIncomingCallActivity, Uri.parse(audioPath))
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build(),
                    )
                    prepareAsync()
                    setOnPreparedListener { start() }
                }
                return
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }

        val prefs = getSharedPreferences("FlutterSharedPreferences", Context.MODE_PRIVATE)
        var volume = 1.0f
        var speed = 0.5f
        try {
            volume = prefs.getFloat("flutter.tts_volume", 1.0f)
            speed = prefs.getFloat("flutter.tts_speed", 0.5f)
        } catch (_: Exception) {
            volume = prefs.getString("flutter.tts_volume", "1.0")?.toFloatOrNull() ?: 1.0f
            speed = prefs.getString("flutter.tts_speed", "0.5")?.toFloatOrNull() ?: 0.5f
        }

        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale.US
                tts?.setSpeechRate(speed)
                tts?.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                val params = Bundle().apply {
                    putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume)
                }
                tts?.speak(
                    "Task: $callerName. Tap Done, Missed, or Snooze.",
                    TextToSpeech.QUEUE_FLUSH,
                    params,
                    "FALLBACK_TTS",
                )
            }
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        CallManager.cancelIncomingCallNotification(this)
        mediaPlayer?.let {
            if (it.isPlaying) it.stop()
            it.release()
        }
        mediaPlayer = null
        tts?.stop()
        tts?.shutdown()
        tts = null
        super.onDestroy()
    }
}
