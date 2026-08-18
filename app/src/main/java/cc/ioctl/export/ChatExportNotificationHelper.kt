package cc.ioctl.export

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import io.github.qauxv.R

class ChatExportNotificationHelper(private val context: Context) {

    companion object {
        private const val CHANNEL_ID = "chat_export"
        private const val NOTIFICATION_ID = 0x7E01
    }

    private val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "聊天记录导出", NotificationManager.IMPORTANCE_LOW)
            notificationManager.createNotificationChannel(channel)
        }
    }

    @Volatile
    var isCancelled = false
        private set

    fun showStartNotification(totalConversations: Int) {
        val cancelIntent = Intent("io.github.qauxv.export.CANCEL").setPackage(context.packageName)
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
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle("正在导出聊天记录 ($current/$total)")
            .setContentText("$currentName - 已导出 $messageCount 条消息")
            .setSmallIcon(R.drawable.icon)
            .setProgress(total, current, false)
            .setOngoing(true)
            .build()
        notificationManager.notify(NOTIFICATION_ID, notification)
    }

    fun showSuccess(totalMessages: Int, conversationCount: Int) {
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle("导出完成")
            .setContentText("共导出 $conversationCount 个会话, $totalMessages 条消息")
            .setSmallIcon(R.drawable.icon)
            .setAutoCancel(true)
            .build()
        notificationManager.notify(NOTIFICATION_ID, notification)
    }

    fun showCancelled() {
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle("导出已取消")
            .setContentText("用户取消了导出操作")
            .setSmallIcon(R.drawable.icon)
            .setAutoCancel(true)
            .build()
        notificationManager.notify(NOTIFICATION_ID, notification)
    }

    fun showError(error: String) {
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

    fun dismiss() {
        notificationManager.cancel(NOTIFICATION_ID)
    }
}
