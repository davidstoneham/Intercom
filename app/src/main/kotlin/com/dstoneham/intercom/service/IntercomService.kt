package com.dstoneham.intercom.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import com.dstoneham.intercom.MainActivity
import com.dstoneham.intercom.R
import com.dstoneham.intercom.core.IntercomController
import com.dstoneham.intercom.core.IntercomUiState
import com.dstoneham.intercom.ui.statusText
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * Keeps the intercom alive in the background. Started with startForegroundService while the app is
 * visible (a microphone service cannot be started from the background).
 */
@AndroidEntryPoint
class IntercomService : Service() {

    @Inject lateinit var controller: IntercomController

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var started = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE_MUTE -> {
                if (started) controller.toggleMuted() else stopSelf()
            }
            ACTION_TURN_OFF -> {
                if (started) controller.requestTurnOff() else stopSelf()
            }
            else -> begin()
        }
        return START_NOT_STICKY
    }

    private fun begin() {
        if (started) return
        started = true
        try {
            startForeground(
                NOTIFICATION_ID,
                buildNotification(controller.state.value),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            )
        } catch (e: Exception) {
            // Missing permission or started from the background: nothing sensible to run.
            started = false
            stopSelf()
            return
        }
        serviceScope.launch {
            if (!withContext(Dispatchers.Default) { controller.turnOn() }) {
                stopSelf()
                return@launch
            }
            launch {
                controller.state
                    .map { NotificationKey(it.phase.ordinal, it.muted, it.peerName, it.transport?.ordinal) }
                    .distinctUntilChanged()
                    .collect { getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(controller.state.value)) }
            }
            controller.running.first { !it }
            stopSelf()
        }
    }

    private data class NotificationKey(val phase: Int, val muted: Boolean, val peer: String?, val transport: Int?)

    private fun buildNotification(state: IntercomUiState): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val muteLabel = getString(if (state.muted) R.string.action_unmute else R.string.action_mute)
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(statusText(this, state))
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_CALL)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(Notification.Action.Builder(null, muteLabel, actionIntent(ACTION_TOGGLE_MUTE, 1)).build())
            .addAction(
                Notification.Action.Builder(null, getString(R.string.action_turn_off), actionIntent(ACTION_TURN_OFF, 2))
                    .build(),
            )
            .build()
    }

    private fun actionIntent(action: String, requestCode: Int): PendingIntent = PendingIntent.getService(
        this,
        requestCode,
        Intent(this, IntercomService::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    override fun onDestroy() {
        serviceScope.cancel()
        controller.requestTurnOff()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "intercom_session"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_TOGGLE_MUTE = "com.dstoneham.intercom.action.TOGGLE_MUTE"
        private const val ACTION_TURN_OFF = "com.dstoneham.intercom.action.TURN_OFF"

        fun startIntent(context: Context): Intent = Intent(context, IntercomService::class.java)
    }
}
