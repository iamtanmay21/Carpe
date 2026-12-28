package com.local.carpe

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Handles notification actions (such as Decline) for the built-in incoming call fallback. */
class CarpeIncomingCallActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == CallManager.ACTION_DECLINE_INCOMING_CALL) {
            val taskId = intent.getStringExtra(CallManager.EXTRA_TASK_ID).orEmpty()
            val name = intent.getStringExtra(CallManager.EXTRA_CALLER_NAME) ?: "Carpe Diem"

            CallManager.cancelIncomingCallNotification(context)
            CallManager.updateTaskStatusInDatabase(context, taskId, "MISSED")
            CallManager.showMissedTaskNotification(context, name)
        }
    }
}
