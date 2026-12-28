package com.local.carpe

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteDatabase
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import java.io.File

object CallManager {
    private const val TAG = "CallManager"
    private const val ACCOUNT_ID = "CarpeDiemAccount"
    private const val ACCOUNT_LABEL = "Carpe Diem"
    private const val ACCOUNT_SHORT_DESC = "Carpe Diem Tasks"
    private const val DESIRED_CAPABILITIES = PhoneAccount.CAPABILITY_CALL_PROVIDER
    private const val FEATURE_TELECOM = "android.software.telecom"
    private const val FEATURE_CONNECTION_SERVICE = "android.software.connectionservice"

    const val INCOMING_CALL_CHANNEL_ID = "incoming_call_reminders"
    const val INCOMING_CALL_NOTIFICATION_ID = 2042
    const val ACTION_DECLINE_INCOMING_CALL = "com.local.carpe.DECLINE_INCOMING_CALL"

    const val EXTRA_TASK_ID = "EXTRA_TASK_ID"
    const val EXTRA_CALLER_NAME = "EXTRA_CALLER_NAME"
    const val EXTRA_CALLER_NUMBER = "EXTRA_CALLER_NUMBER"
    const val EXTRA_AUDIO_PATH = "EXTRA_AUDIO_PATH"
    const val EXTRA_AUTO_ANSWER = "EXTRA_AUTO_ANSWER"

    private var lastCallTime: Long = 0

    fun hasTelecomSupport(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return false
        val pm = context.packageManager
        val hasFeature = pm.hasSystemFeature(FEATURE_TELECOM) ||
            pm.hasSystemFeature(FEATURE_CONNECTION_SERVICE)
        val telecomManager = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
        return telecomManager != null && (hasFeature || telecomManager.defaultDialerPackage != null)
    }

    private fun accountHandle(context: Context): PhoneAccountHandle {
        val componentName = ComponentName(context, CarpeConnectionService::class.java)
        return PhoneAccountHandle(componentName, ACCOUNT_ID)
    }

    fun registerAccount(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return false
        if (!hasTelecomSupport(context)) return false
        val telecomManager = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
            ?: return false
        val handle = accountHandle(context)

        try {
            val existing = telecomManager.getPhoneAccount(handle)
            if (existing != null &&
                existing.capabilities == DESIRED_CAPABILITIES &&
                existing.supportsUriScheme(PhoneAccount.SCHEME_TEL)
            ) {
                return true
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to inspect existing PhoneAccount: ${e.message}")
        }

        // Keep capabilities aligned with CarpeTelecomPlugin (CAPABILITY_CALL_PROVIDER
        // only + SCHEME_TEL) so Calling Accounts lists Carpe Diem consistently on all OEMs.
        return try {
            val account = PhoneAccount.builder(handle, ACCOUNT_LABEL)
                .setCapabilities(DESIRED_CAPABILITIES)
                .addSupportedUriScheme(PhoneAccount.SCHEME_TEL)
                .setIcon(Icon.createWithResource(context, R.mipmap.ic_launcher))
                .setShortDescription(ACCOUNT_SHORT_DESC)
                .build()
            telecomManager.registerPhoneAccount(account)
            true
        } catch (e: Exception) {
            Log.w(TAG, "registerPhoneAccount with icon failed, retrying without icon: ${e.message}")
            try {
                val fallback = PhoneAccount.builder(handle, ACCOUNT_LABEL)
                    .setCapabilities(DESIRED_CAPABILITIES)
                    .addSupportedUriScheme(PhoneAccount.SCHEME_TEL)
                    .setShortDescription(ACCOUNT_SHORT_DESC)
                    .build()
                telecomManager.registerPhoneAccount(fallback)
                true
            } catch (retryError: Exception) {
                Log.w(TAG, "registerPhoneAccount failed: ${retryError.message}")
                false
            }
        }
    }

    fun isAccountEnabled(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return false
        if (!hasTelecomSupport(context)) return false
        val telecomManager = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager
            ?: return false
        return try {
            registerAccount(context)
            val handle = accountHandle(context)
            val directEnabled = telecomManager.getPhoneAccount(handle)?.isEnabled == true
            if (directEnabled) return true

            try {
                telecomManager.callCapablePhoneAccounts.any { it == handle }
            } catch (_: SecurityException) {
                false
            }
        } catch (e: Exception) {
            Log.w(TAG, "isAccountEnabled failed: ${e.message}")
            false
        }
    }

    fun scheduleNativeAlarm(
        context: Context,
        taskId: String,
        name: String,
        number: String,
        audioPath: String?,
        timestampMs: Long
    ) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, CarpeAlarmReceiver::class.java).apply {
            action = "com.local.carpe.ALARM_TRIGGER"
            putExtra(EXTRA_TASK_ID, taskId)
            putExtra(EXTRA_CALLER_NAME, name)
            putExtra(EXTRA_CALLER_NUMBER, number)
            putExtra(EXTRA_AUDIO_PATH, audioPath)
        }

        val pendingIntent = PendingIntent.getBroadcast(
            context,
            taskId.hashCode() and 0x7FFFFFFF,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        try {
            val alarmClockInfo = AlarmManager.AlarmClockInfo(timestampMs, pendingIntent)
            alarmManager.setAlarmClock(alarmClockInfo, pendingIntent)
        } catch (e: SecurityException) {
            Log.w(TAG, "Exact alarm denied, falling back to allow-while-idle alarm: ${e.message}")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, timestampMs, pendingIntent)
            } else {
                alarmManager.set(AlarmManager.RTC_WAKEUP, timestampMs, pendingIntent)
            }
        }
    }

    fun cancelNativeAlarm(context: Context, taskId: String) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, CarpeAlarmReceiver::class.java).apply {
            action = "com.local.carpe.ALARM_TRIGGER"
        }
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            taskId.hashCode() and 0x7FFFFFFF,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        alarmManager.cancel(pendingIntent)
    }

    fun triggerIncomingCall(
        context: Context,
        taskId: String,
        name: String,
        number: String,
        audioPath: String?
    ) {
        val now = System.currentTimeMillis()
        if (now - lastCallTime < 10000) {
            Log.w(TAG, "Duplicate call blocked by debounce lock.")
            return
        }
        lastCallTime = now

        val cleanNumber = number.replace(Regex("[^0-9+]"), "")
        val safeNumber = if (cleanNumber.isEmpty()) "12345" else cleanNumber

        // Path 1: Native system dialer call when Calling Account is supported & enabled.
        if (hasTelecomSupport(context) && isAccountEnabled(context)) {
            try {
                val telecomManager = context.getSystemService(Context.TELECOM_SERVICE) as TelecomManager
                val handle = accountHandle(context)

                val callExtras = Bundle().apply {
                    putString(EXTRA_CALLER_NAME, name)
                    putString(EXTRA_CALLER_NUMBER, number)
                    putString(EXTRA_TASK_ID, taskId)
                    putString(EXTRA_AUDIO_PATH, audioPath)
                }

                val bundle = Bundle().apply {
                    putParcelable(
                        TelecomManager.EXTRA_INCOMING_CALL_ADDRESS,
                        Uri.fromParts(PhoneAccount.SCHEME_TEL, safeNumber, null),
                    )
                    putString(EXTRA_CALLER_NAME, name)
                    putString(EXTRA_CALLER_NUMBER, number)
                    putString(EXTRA_TASK_ID, taskId)
                    putString(EXTRA_AUDIO_PATH, audioPath)
                    putBundle(TelecomManager.EXTRA_INCOMING_CALL_EXTRAS, callExtras)
                }

                telecomManager.addNewIncomingCall(handle, bundle)
                return
            } catch (e: Exception) {
                Log.w(TAG, "Native Telecom call failed, falling back to built-in call UI: ${e.message}")
            }
        } else {
            Log.i(TAG, "Telecom PhoneAccount unavailable or disabled; using built-in call UI.")
        }

        // Path 2: Built-in full-screen incoming call fallback for OEMs that hide/block
        // third-party Calling Accounts (e.g., certain Realme/Oppo/OnePlus/tablet builds).
        showFallbackIncomingCall(context, taskId, name, number, audioPath)
    }

    fun showFallbackIncomingCall(
        context: Context,
        taskId: String,
        name: String,
        number: String,
        audioPath: String?
    ) {
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        ensureIncomingCallChannel(notificationManager)

        val fullScreenIntent = Intent(context, CarpeIncomingCallActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_TASK_ID, taskId)
            putExtra(EXTRA_CALLER_NAME, name)
            putExtra(EXTRA_CALLER_NUMBER, number)
            putExtra(EXTRA_AUDIO_PATH, audioPath)
            putExtra(EXTRA_AUTO_ANSWER, false)
        }
        val fullScreenPendingIntent = PendingIntent.getActivity(
            context,
            20420,
            fullScreenIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val answerIntent = Intent(fullScreenIntent).apply {
            putExtra(EXTRA_AUTO_ANSWER, true)
        }
        val answerPendingIntent = PendingIntent.getActivity(
            context,
            20421,
            answerIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val declineIntent = Intent(context, CarpeIncomingCallActionReceiver::class.java).apply {
            action = ACTION_DECLINE_INCOMING_CALL
            putExtra(EXTRA_TASK_ID, taskId)
            putExtra(EXTRA_CALLER_NAME, name)
        }
        val declinePendingIntent = PendingIntent.getBroadcast(
            context,
            20422,
            declineIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val canUseFsi = Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
            notificationManager.canUseFullScreenIntent()

        val iconResId = context.resources.getIdentifier("ic_notification", "drawable", context.packageName)
        val smallIconId = if (iconResId != 0) iconResId else R.mipmap.ic_launcher

        val callerPerson = Person.Builder()
            .setName(name)
            .setImportant(true)
            .build()

        val ringtoneUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)

        val builder = NotificationCompat.Builder(context, INCOMING_CALL_CHANNEL_ID)
            .setSmallIcon(smallIconId)
            .setContentTitle(name)
            .setContentText(if (number.isNotBlank()) "Carpe Diem • $number" else "Carpe Diem Reminder")
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            .setSound(ringtoneUri)
            .setVibrate(longArrayOf(0, 800, 400, 800, 400))
            .setContentIntent(fullScreenPendingIntent)

        if (canUseFsi) {
            builder.setFullScreenIntent(fullScreenPendingIntent, true)
            try {
                builder.setStyle(
                    NotificationCompat.CallStyle.forIncomingCall(
                        callerPerson,
                        declinePendingIntent,
                        answerPendingIntent,
                    ),
                )
            } catch (e: Exception) {
                Log.w(TAG, "CallStyle unavailable, using standard call actions: ${e.message}")
                builder.addAction(0, "Decline", declinePendingIntent)
                builder.addAction(0, "Answer", answerPendingIntent)
            }
        } else {
            // Android 14+ without USE_FULL_SCREEN_INTENT: degrade cleanly to a high-priority
            // heads-up notification with direct Answer (Activity) and Decline (Broadcast) buttons.
            builder.addAction(0, "Decline", declinePendingIntent)
            builder.addAction(0, "Answer", answerPendingIntent)
        }

        val notification = builder.build().apply {
            flags = flags or Notification.FLAG_INSISTENT
        }

        try {
            notificationManager.notify(INCOMING_CALL_NOTIFICATION_ID, notification)
        } catch (e: SecurityException) {
            Log.w(TAG, "Unable to post incoming call notification (POST_NOTIFICATIONS denied?): ${e.message}")
        }
    }

    fun cancelIncomingCallNotification(context: Context) {
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.cancel(INCOMING_CALL_NOTIFICATION_ID)
    }

    fun showMissedTaskNotification(context: Context, name: String) {
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val iconResId = context.resources.getIdentifier("ic_notification", "drawable", context.packageName)
        val smallIconId = if (iconResId != 0) iconResId else android.R.drawable.ic_dialog_info

        val launchIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
        val pendingIntent = if (launchIntent != null) {
            PendingIntent.getActivity(
                context,
                0,
                launchIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        } else {
            null
        }

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(context, "task_reminders")
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context)
        }
            .setSmallIcon(smallIconId)
            .setContentTitle("Missed Task")
            .setContentText(name)
            .setAutoCancel(true)
        if (pendingIntent != null) {
            builder.setContentIntent(pendingIntent)
        }

        try {
            notificationManager.notify(System.currentTimeMillis().toInt(), builder.build())
        } catch (e: SecurityException) {
            Log.w(TAG, "Unable to post missed task notification: ${e.message}")
        }
    }

    private fun ensureIncomingCallChannel(notificationManager: NotificationManager) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (notificationManager.getNotificationChannel(INCOMING_CALL_CHANNEL_ID) != null) return

        val ringtoneUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        val channel = NotificationChannel(
            INCOMING_CALL_CHANNEL_ID,
            "Incoming Call Reminders",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Full-screen call alerts when native Calling Accounts is unavailable."
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 800, 400, 800, 400)
            setSound(ringtoneUri, audioAttributes)
            setBypassDnd(true)
        }
        notificationManager.createNotificationChannel(channel)
    }

    fun updateTaskStatusInDatabase(context: Context, taskId: String, status: String) {
        if (taskId.isEmpty()) return
        try {
            val appFlutterDir = context.getDir("flutter", Context.MODE_PRIVATE)
            val dbFile = File(appFlutterDir, "carpe_diem.db")
            Log.d("DatabaseDiagnostics", "[Kotlin] resolved_path=${dbFile.absolutePath}")

            if (!dbFile.exists()) return

            val db = SQLiteDatabase.openDatabase(
                dbFile.absolutePath,
                null,
                SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING
            )
            logDatabaseDiagnostics(db, dbFile)
            db.execSQL("UPDATE tasks SET status = ? WHERE id = ?", arrayOf(status, taskId))
            db.close()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    fun snoozeTaskInDatabase(
        context: Context,
        taskId: String,
        name: String,
        audioPath: String?,
        newTimestamp: Long
    ) {
        if (taskId.isEmpty()) return
        try {
            val appFlutterDir = context.getDir("flutter", Context.MODE_PRIVATE)
            val dbFile = File(appFlutterDir, "carpe_diem.db")
            Log.d("DatabaseDiagnostics", "[Kotlin] resolved_path=${dbFile.absolutePath}")

            if (!dbFile.exists()) return

            val db = SQLiteDatabase.openDatabase(
                dbFile.absolutePath,
                null,
                SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING
            )
            logDatabaseDiagnostics(db, dbFile)
            db.execSQL(
                "UPDATE tasks SET due_date = ?, status = 'PENDING' WHERE id = ?",
                arrayOf(newTimestamp, taskId)
            )
            db.close()

            scheduleNativeAlarm(
                context,
                taskId,
                name,
                "Reminder",
                audioPath,
                newTimestamp
            )
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun logDatabaseDiagnostics(db: SQLiteDatabase, dbFile: File) {
        // Temporary diagnostics: retain these logs until Flutter and native paths
        // and connection-level SQLite settings have been compared on a device.
        Log.d("DatabaseDiagnostics", "[Kotlin] path=${dbFile.absolutePath}")
        db.rawQuery("PRAGMA journal_mode;", null).use { cursor ->
            if (cursor.moveToFirst()) {
                Log.d("DatabaseDiagnostics", "[Kotlin] journal_mode=${cursor.getString(0)}")
            }
        }
        db.rawQuery("PRAGMA busy_timeout;", null).use { cursor ->
            if (cursor.moveToFirst()) {
                Log.d("DatabaseDiagnostics", "[Kotlin] busy_timeout=${cursor.getLong(0)}")
            }
        }
    }
}
