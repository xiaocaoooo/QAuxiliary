package cc.ioctl.export

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.core.app.NotificationCompat
import io.github.qauxv.R

class ChatExportNotificationHelper(private val context: Context) {

    companion object {
        private const val CHANNEL_ID = "chat_export"
        private const val NOTIFICATION_ID = 0x7E01
        const val ACTION_CANCEL = "io.github.qauxv.export.CANCEL"
    }

    private val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private val cancelReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, intent: Intent?) {
            if (intent?.action == ACTION_CANCEL) {
                isCancelled = true
            }
        }
    }

    private var receiverRegistered = false

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "聊天记录导出", NotificationManager.IMPORTANCE_LOW)
            notificationManager.createNotificationChannel(channel)
        }
    }

    @Volatile
    var isCancelled = false
        private set

    private fun ensureCancelReceiverRegistered() {
        if (!receiverRegistered) {
            val filter = IntentFilter(ACTION_CANCEL)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(cancelReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.registerReceiver(cancelReceiver, filter)
            }
            receiverRegistered = true
        }
    }

    fun showStartNotification(totalConversations: Int) {
        ensureCancelReceiverRegistered()
        val cancelIntent = Intent(ACTION_CANCEL).setPackage(context.packageName)
        val cancelPendingIntent = PendingIntent.getBroadcast(
            context, 0, cancelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle("正在导出聊天记录")
            .setContentText("准备中...")
            .setSmallIcon(R.drawable.icon)
            .setProgress(totalConversations, 0, false)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_delete, "取消", cancelPendingIntent)
            .build()
        notificationManager.notify(NOTIFICATION_ID, notification)
    }

    fun updateProgress(current: Int, total: Int, currentName: String, messageCount: Int) {
        val cancelIntent = Intent(ACTION_CANCEL).setPackage(context.packageName)
        val cancelPendingIntent = PendingIntent.getBroadcast(
            context, 0, cancelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle("正在导出聊天记录 ($current/$total)")
            .setContentText("$currentName - 已导出 $messageCount 条消息")
            .setSmallIcon(R.drawable.icon)
            .setProgress(total, current, false)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_delete, "取消", cancelPendingIntent)
            .build()
        notificationManager.notify(NOTIFICATION_ID, notification)
    }

    fun showSuccess(totalMessages: Int, conversationCount: Int) {
        unregisterCancelReceiver()
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle("导出完成")
            .setContentText("共导出 $conversationCount 个会话, $totalMessages 条消息")
            .setSmallIcon(R.drawable.icon)
            .setAutoCancel(true)
            .build()
        notificationManager.notify(NOTIFICATION_ID, notification)
    }

    fun showCancelled() {
        unregisterCancelReceiver()
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle("导出已取消")
            .setContentText("用户取消了导出操作")
            .setSmallIcon(R.drawable.icon)
            .setAutoCancel(true)
            .build()
        notificationManager.notify(NOTIFICATION_ID, notification)
    }

    fun showError(error: String) {
        unregisterCancelReceiver()
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle("导出失败")
            .setContentText(error)
            .setSmallIcon(R.drawable.icon)
            .setAutoCancel(true)
            .build()
        notificationManager.notify(NOTIFICATION_ID, notification)
    }

    fun cancel() {
        isCancelled = true
    }

    private fun unregisterCancelReceiver() {
        if (receiverRegistered) {
            try {
                context.unregisterReceiver(cancelReceiver)
            } catch (e: Exception) {
                // ignore
            }
            receiverRegistered = false
        }
    }

    fun cleanup() {
        unregisterCancelReceiver()
    }

    fun dismiss() {
        unregisterCancelReceiver()
        notificationManager.cancel(NOTIFICATION_ID)
    }
}

