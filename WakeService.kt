package com.pardhan.ultron

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

class WakeService : Service() {
    private var wl: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            val l = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ultron:wake")
            l.setReferenceCounted(false)
            l.acquire()
            wl = l
        } catch (e: Exception) { }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            val chId = "ultron_listen"
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(NotificationChannel(chId, "Ultron listening", NotificationManager.IMPORTANCE_LOW))
            }
            val open = Intent(this, MainActivity::class.java)
            val piFlags = if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0
            val pi = PendingIntent.getActivity(this, 0, open, piFlags)
            val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, chId) else Notification.Builder(this)
            b.setContentTitle("Ultron AI")
            b.setContentText("Hey Ultron bolo, main sun raha hoon")
            b.setSmallIcon(android.R.drawable.ic_btn_speak_now)
            b.setContentIntent(pi)
            b.setOngoing(true)
            val n = b.build()
            if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            else startForeground(1, n)
        } catch (e: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        try {
            val l = wl
            if (l != null && l.isHeld) l.release()
        } catch (e: Exception) { }
        super.onDestroy()
    }
}
