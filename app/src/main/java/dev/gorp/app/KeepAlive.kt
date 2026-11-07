package dev.gorp.app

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
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * 生成和改造在跑时挂一个前台服务，切到后台、锁屏也不会被系统杀掉；都结束就撤掉。
 * 服务本身不干活，活还在应用作用域里跑，它只是让进程保持前台优先级，通知栏显示在做哪一步。
 */
class KeepAlive : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val text = intent?.getStringExtra(EXTRA_TEXT) ?: "正在生成"
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        runCatching { ServiceCompat.startForeground(this, ID, notification(this, text), type) }
            .onFailure { error ->
                runCatching { (application as? GoRPApp)?.crashLog?.note("keepalive", "前台通知起不来：${error.javaClass.simpleName}") }
                stopSelf()
            }
        return START_NOT_STICKY
    }

    companion object {
        private const val ID = 1
        private const val CHANNEL = "work"
        private const val EXTRA_TEXT = "text"

        /** 盯住生成和工作台：有活就挂前台服务、更新通知文字，没活就停。 */
        fun watch(app: GoRPApp, scope: CoroutineScope) {
            // 在后台线程盯：第一次取 chats / workbench 会把整套引擎建出来，放主线程会拖慢冷启动。
            scope.launch(Dispatchers.Default) {
                combine(app.chats.generations, app.workbench.status) { chats, bench ->
                    val chat = chats.values.firstOrNull { it.running }
                    val card = bench.values.firstOrNull { it.running }
                    when {
                        chat != null -> chat.phase?.substringBefore(" · ") ?: "正在生成"
                        card != null -> "正在改造角色卡" + card.step?.let { " · ${it.label}" }.orEmpty()
                        else -> null
                    }
                }.distinctUntilChanged().collect { text ->
                    val intent = Intent(app, KeepAlive::class.java)
                    if (text == null) app.stopService(intent)
                    else runCatching { ContextCompat.startForegroundService(app, intent.putExtra(EXTRA_TEXT, text)) }
                        .onFailure { error -> app.crashLog.note("keepalive", "前台服务起不来：${error.javaClass.simpleName}") }
                }
            }
        }

        private fun notification(context: Context, text: String): Notification {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager.getNotificationChannel(CHANNEL) == null) {
                manager.createNotificationChannel(NotificationChannel(CHANNEL, "后台任务", NotificationManager.IMPORTANCE_LOW))
            }
            val open = PendingIntent.getActivity(
                context, 0,
                context.packageManager.getLaunchIntentForPackage(context.packageName)?.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            return NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(context.getString(R.string.app_name))
                .setContentText(text)
                .setOngoing(true)
                .setSilent(true)
                .setContentIntent(open)
                .build()
        }
    }
}
