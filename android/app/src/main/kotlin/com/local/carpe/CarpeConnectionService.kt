package com.local.carpe

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.telecom.Connection
import android.telecom.ConnectionRequest
import android.telecom.ConnectionService
import android.telecom.DisconnectCause
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import java.util.Locale

class CarpeConnectionService : ConnectionService() {
    override fun onCreateIncomingConnection(
        connectionManagerPhoneAccount: PhoneAccountHandle?,
        request: ConnectionRequest?
    ): Connection {
        val bundle = request?.extras
        val telecomExtras = bundle?.getBundle(TelecomManager.EXTRA_INCOMING_CALL_EXTRAS)
        
        val name = telecomExtras?.getString(CallManager.EXTRA_CALLER_NAME)
            ?: bundle?.getString(CallManager.EXTRA_CALLER_NAME)
            ?: "Carpe Diem"
        val numberUri = bundle?.getParcelable<Uri>(TelecomManager.EXTRA_INCOMING_CALL_ADDRESS)
        val taskId = telecomExtras?.getString(CallManager.EXTRA_TASK_ID)
            ?: bundle?.getString(CallManager.EXTRA_TASK_ID)
            ?: ""
        val audioPath = telecomExtras?.getString(CallManager.EXTRA_AUDIO_PATH)
            ?: bundle?.getString(CallManager.EXTRA_AUDIO_PATH)

        val connection = CarpeConnection(applicationContext, taskId, name, audioPath)
        if (numberUri != null) {
            connection.setAddress(numberUri, TelecomManager.PRESENTATION_ALLOWED)
        }
        connection.setCallerDisplayName(name, TelecomManager.PRESENTATION_ALLOWED)
        connection.audioModeIsVoip = true
        connection.setInitializing()
        connection.setRinging()

        return connection
    }

    override fun onCreateIncomingConnectionFailed(
        connectionManagerPhoneAccount: PhoneAccountHandle?,
        request: ConnectionRequest?
    ) {
        super.onCreateIncomingConnectionFailed(connectionManagerPhoneAccount, request)
        val bundle = request?.extras
        val telecomExtras = bundle?.getBundle(TelecomManager.EXTRA_INCOMING_CALL_EXTRAS)
        val taskId = telecomExtras?.getString(CallManager.EXTRA_TASK_ID)
            ?: bundle?.getString(CallManager.EXTRA_TASK_ID)
            ?: ""
        val name = telecomExtras?.getString(CallManager.EXTRA_CALLER_NAME)
            ?: bundle?.getString(CallManager.EXTRA_CALLER_NAME)
            ?: "Carpe Diem"
        val number = telecomExtras?.getString(CallManager.EXTRA_CALLER_NUMBER)
            ?: bundle?.getString(CallManager.EXTRA_CALLER_NUMBER)
            ?: "Reminder"
        val audioPath = telecomExtras?.getString(CallManager.EXTRA_AUDIO_PATH)
            ?: bundle?.getString(CallManager.EXTRA_AUDIO_PATH)

        CallManager.showFallbackIncomingCall(applicationContext, taskId, name, number, audioPath)
    }
}

class CarpeConnection(
    private val context: Context,
    private val taskId: String,
    private val name: String,
    private val audioPath: String?
) : Connection() {

    private var mediaPlayer: MediaPlayer? = null
    private var tts: TextToSpeech? = null
    
    private var isSnoozeMode = false
    private var snoozeInput = ""
    private var isTaskHandled = false
    private val snoozeHandler = Handler(Looper.getMainLooper())
    private var snoozeRunnable: Runnable? = null

    private val ringTimeoutHandler = Handler(Looper.getMainLooper())
    private val ringTimeoutRunnable = Runnable {
        if (state == STATE_RINGING) {
            updateTaskStatusInDatabase("MISSED")
            setDisconnected(DisconnectCause(DisconnectCause.MISSED, "Missed reminder"))
            destroyConnection()
        }
    }

    init {
        ringTimeoutHandler.postDelayed(ringTimeoutRunnable, 45000)
    }

    override fun onAnswer() {
        super.onAnswer()
        ringTimeoutHandler.removeCallbacks(ringTimeoutRunnable)
        setActive()
        
        if (!audioPath.isNullOrEmpty()) {
            try {
                mediaPlayer = MediaPlayer().apply {
                    setDataSource(context, Uri.parse(audioPath))
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    prepareAsync()
                    setOnPreparedListener { start() }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        } else {
            val prefs = context.getSharedPreferences("FlutterSharedPreferences", Context.MODE_PRIVATE)
            
            var volume = 1.0f
            var speed = 0.5f 
            try {
                volume = prefs.getFloat("flutter.tts_volume", 1.0f)
                speed = prefs.getFloat("flutter.tts_speed", 0.5f) 
            } catch (e: Exception) {
                volume = prefs.getString("flutter.tts_volume", "1.0")?.toFloatOrNull() ?: 1.0f
                speed = prefs.getString("flutter.tts_speed", "0.5")?.toFloatOrNull() ?: 0.5f 
            }

            tts = TextToSpeech(context) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    tts?.language = Locale.US
                    tts?.setSpeechRate(speed)
                    
                    val audioAttributes = AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION) 
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                    tts?.setAudioAttributes(audioAttributes)

                    val params = Bundle().apply {
                        putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume)
                    }

                    speak("Task: $name. Press 1 for done, 2 for missed, or 3 to snooze.", params)
                }
            }
        }
    }
    
    private fun speak(text: String, params: Bundle? = null) {
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, params, "TTS_ID")
    }

    override fun onPlayDtmfTone(c: Char) {
        super.onPlayDtmfTone(c)
        
        if (isSnoozeMode) {
            if (c.isDigit()) {
                snoozeInput += c
                resetSnoozeTimer() 
            }
            return
        }

        when (c) {
            '1' -> {
                isTaskHandled = true
                updateTaskStatusInDatabase("COMPLETED")
                endCall()
            }
            '2' -> {
                isTaskHandled = true
                updateTaskStatusInDatabase("MISSED")
                endCall()
            }
            '3' -> {
                isSnoozeMode = true
                snoozeInput = ""
                speak("Enter minutes to snooze.")
                resetSnoozeTimer()
            }
        }
    }
    
    private fun resetSnoozeTimer() {
        snoozeRunnable?.let { snoozeHandler.removeCallbacks(it) }
        
        snoozeRunnable = Runnable {
            if (snoozeInput.isNotEmpty()) {
                val minutes = snoozeInput.toLongOrNull() ?: 0
                if (minutes > 0) {
                    val newTimeMs = System.currentTimeMillis() + (minutes * 60 * 1000)
                    snoozeTaskInDatabase(newTimeMs)
                    
                    speak("Snoozed for $snoozeInput minutes.")
                    Handler(Looper.getMainLooper()).postDelayed({ endCall() }, 2500)
                    return@Runnable
                }
            }
            isSnoozeMode = false
            speak("Snooze cancelled.")
        }
        
        snoozeHandler.postDelayed(snoozeRunnable!!, 5000)
    }

    private fun endCall() {
        setDisconnected(DisconnectCause(DisconnectCause.LOCAL))
        destroyConnection()
    }

    override fun onDisconnect() {
        super.onDisconnect()
        endCall()
    }

    override fun onReject() {
        super.onReject()
        if (!isTaskHandled) {
            updateTaskStatusInDatabase("MISSED")

            CallManager.showMissedTaskNotification(context, name)
        }
        setDisconnected(DisconnectCause(DisconnectCause.REJECTED))
        destroyConnection()
    }

    override fun onAbort() {
        super.onAbort()
        if (!isTaskHandled) {
            updateTaskStatusInDatabase("MISSED")
        }
        setDisconnected(DisconnectCause(DisconnectCause.CANCELED))
        destroyConnection()
    }

    private fun destroyConnection() {
        ringTimeoutHandler.removeCallbacks(ringTimeoutRunnable)
        
        mediaPlayer?.let {
            if (it.isPlaying) it.stop()
            it.release()
        }
        mediaPlayer = null
        
        tts?.stop()
        tts?.shutdown()
        tts = null
        
        snoozeRunnable?.let { snoozeHandler.removeCallbacks(it) }
        
        destroy()
    }

    private fun updateTaskStatusInDatabase(status: String) {
        CallManager.updateTaskStatusInDatabase(context, taskId, status)
    }

    private fun snoozeTaskInDatabase(newTimestamp: Long) {
        CallManager.snoozeTaskInDatabase(context, taskId, name, audioPath, newTimestamp)
    }
}
