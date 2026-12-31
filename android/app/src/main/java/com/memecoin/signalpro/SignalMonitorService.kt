package com.memecoin.signalpro

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class SignalMonitorService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var scanner: SignalVm
    private val notified = LinkedHashSet<String>()

    override fun onCreate() {
        super.onCreate()
        createChannel()
        scanner = SignalVm()
        startForeground(NOTIFICATION_ID, buildNotification("Сканер активен · подключение к Bybit"))
        scope.launch {
            while (isActive) {
                try {
                    scanner.scan()
                    while (scanner.loading) delay(500)
                    scanner.signals.forEach { signal ->
                        val key = "${signal.symbol}:${signal.side}:${signal.createdAt.take(16)}"
                        if (notified.add(key)) notifySignal(signal)
                    }
                    if (notified.size > 500) notified.clear()
                    updateNotification("Проверено пар: ${scanner.scanned} · сигналов: ${scanner.signals.size}")
                } catch (_: Exception) {
                    updateNotification("Ожидание сети · повторная проверка")
                }
                delay(60_000L)
            }
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "Сигналы Bybit", NotificationManager.IMPORTANCE_HIGH)
            channel.description = "Уведомления о новых сигналах MEMECOIN AI SIGNAL PRO"
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val open = Intent(this, MainActivity::class.java)
        val pending = PendingIntent.getActivity(this, 0, open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_popup_sync)
            .setContentTitle("MEMECOIN AI SIGNAL PRO")
            .setContentText(text)
            .setContentIntent(pending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun notifySignal(s: Signal) {
        val text = "${s.symbol} ${s.side} · ${s.strength} · ${s.score}/100 · ${s.verdict}"
        val n = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Новый сигнал Bybit")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                "$text\nВход: ${"%.8g".format(s.entry)}\nSTOP: ${"%.8g".format(s.stop)}\nTP1: ${"%.8g".format(s.tp1)} · TP2: ${"%.8g".format(s.tp2)}\nСпред: ${"%.3f".format(s.spreadPct)}%"
            ))
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(s.symbol.hashCode(), n)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY
    override fun onDestroy() { scope.cancel(); super.onDestroy() }
    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL_ID = "memecoin_signals"
        private const val NOTIFICATION_ID = 7101
    }
}
