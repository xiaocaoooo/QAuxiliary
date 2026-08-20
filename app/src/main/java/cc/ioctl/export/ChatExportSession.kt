package cc.ioctl.export

import android.content.Context
import android.net.Uri
import com.tencent.qqnt.kernel.nativeinterface.MsgRecord
import io.github.qauxv.bridge.AppRuntimeHelper
import io.github.qauxv.bridge.kernelcompat.ContactCompat
import io.github.qauxv.bridge.kernelcompat.KernelMsgServiceCompat
import io.github.qauxv.bridge.ntapi.MsgServiceHelper
import io.github.qauxv.bridge.ntapi.RelationNTUinAndUidApi
import io.github.qauxv.util.Log
import io.github.qauxv.util.SafUtils
import io.github.qauxv.util.SyncUtils
import io.github.qauxv.util.Toasts
import org.json.JSONObject
import java.io.BufferedWriter
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ChatExportSession(private val context: Context) {

    companion object {
        private const val TAG = "ChatExport"
        private const val PAGE_SIZE = 50
    }

    private var notificationHelper: ChatExportNotificationHelper? = null
    @Volatile private var isCancelled = false

    fun startExport(config: ChatExportConfig, outputUri: Uri) {
        isCancelled = false
        notificationHelper = ChatExportNotificationHelper(context)
        SyncUtils.async {
            doExport(config, outputUri)
        }
    }

    fun cancel() {
        isCancelled = true
        notificationHelper?.cancel()
    }

    private fun doExport(config: ChatExportConfig, outputUri: Uri) {
        val notifier = notificationHelper ?: return
        val selected = config.getSelectedConversations()
        if (selected.isEmpty()) {
            SyncUtils.runOnUiThread { Toasts.error(context, "没有选择要导出的会话") }
            return
        }

        if (!RelationNTUinAndUidApi.isAvailable()) {
            notifier.showError("NTQQ 内核不可用")
            SyncUtils.runOnUiThread { Toasts.error(context, "NTQQ 内核不可用，无法导出") }
            return
        }

        val app = AppRuntimeHelper.getAppRuntime() ?: run {
            notifier.showError("无法获取 AppRuntime")
            SyncUtils.runOnUiThread { Toasts.error(context, "无法获取 AppRuntime") }
            return
        }
        val msgService: KernelMsgServiceCompat
        try {
            msgService = MsgServiceHelper.getKernelMsgService(app)
                ?: run {
                    notifier.showError("无法获取消息服务")
                    return
                }
        } catch (e: Exception) {
            Log.e(e)
            notifier.showError("获取消息服务失败: ${e.message ?: "未知错误"}")
            return
        }

        notifier.showStartNotification(selected.size)

        val startTime = config.getStartTimeSeconds()
        val endTime = config.getEndTimeSeconds()
        val includeBinary = config.includeBinaryFilePath

        Log.i("doExport: ${selected.size} conversations, startTime=$startTime (${java.util.Date(startTime * 1000)}), endTime=$endTime (${java.util.Date(endTime * 1000)}), includeBinary=$includeBinary")

        var totalMessages = 0
        var conversationIndex = 0

        try {
            try {
                SafUtils.clearCache()
            } catch (t: Throwable) {
                Log.e(t)
            }

            val pfd = SafUtils.openFileDescriptor(context, outputUri, "wt")
            if (pfd == null) {
                notifier.showError("无法打开保存文件，请尝试更换路径")
                SyncUtils.runOnUiThread { Toasts.error(context, "无法打开保存文件，请尝试更换路径") }
                return
            }

            pfd.use { fd ->
                FileOutputStream(fd.fileDescriptor).use { fos ->
                    BufferedWriter(OutputStreamWriter(fos, StandardCharsets.UTF_8)).use { writer ->
                        val meta = JSONObject()
                        meta.put("exportTime", System.currentTimeMillis() / 1000)
                        meta.put("account", AppRuntimeHelper.getAccount() ?: "")
                        meta.put("version", "1.0")
                        meta.put("totalConversations", selected.size)

                        writer.write("{\"meta\":")
                        writer.write(meta.toString())
                        writer.write(",\"conversations\":[")

                        var firstConv = true
                        for (conv in selected) {
                            if (isCancelled || notifier.isCancelled) break

                            conversationIndex++
                            notifier.updateProgress(conversationIndex, selected.size, conv.peerName, 0)

                            val contact = config.toContactCompat(conv)
                            Log.i("Exporting conversation: chatType=${conv.chatType}, peerUid=${conv.peerUid}, peerUin=${conv.peerUin}, peerName=${conv.peerName}")

                            if (!firstConv) writer.write(",")
                            firstConv = false

                            val convHeader = JSONObject()
                            convHeader.put("chatType", conv.chatType)
                            convHeader.put("chatTypeStr", MessageJsonConverter.getChatTypeStr(conv.chatType))
                            convHeader.put("peerUid", conv.peerUid)
                            convHeader.put("peerUin", conv.peerUin)
                            convHeader.put("peerName", conv.peerName)

                            writer.write(convHeader.toString())
                            writer.write(",\"messages\":[")

                            var lastMsgId = 0L
                            var batchCount = 0
                            var convMsgCount = 0
                            var firstMsg = true

                            while (!isCancelled && !notifier.isCancelled) {
                                val batch = getMessagesSync(msgService, contact, lastMsgId, PAGE_SIZE, true)
                                if (batch.isEmpty()) {
                                    Log.i("  Batch $batchCount: empty, stopping")
                                    break
                                }

                                // The NTQQ kernel re-includes the anchor msgId in the result.
                                // Filter out the anchor to avoid infinite loops.
                                val filtered = if (lastMsgId != 0L) {
                                    batch.filter { it.msgId != lastMsgId }
                                } else {
                                    batch
                                }
                                if (filtered.isEmpty()) {
                                    Log.i("  Batch $batchCount: all messages filtered as anchor (lastMsgId=$lastMsgId), stopping")
                                    break
                                }

                                // Log batch details for diagnostics
                                val firstInBatch = filtered.first()
                                val lastInBatch = filtered.last()
                                Log.i("  Batch $batchCount: batch.size=${batch.size}, filtered.size=${filtered.size}, " +
                                        "first.msgId=${firstInBatch.msgId}, first.msgSeq=${firstInBatch.msgSeq}, first.msgTime=${firstInBatch.msgTime} (${java.util.Date(firstInBatch.msgTime * 1000)}), " +
                                        "last.msgId=${lastInBatch.msgId}, last.msgSeq=${lastInBatch.msgSeq}, last.msgTime=${lastInBatch.msgTime} (${java.util.Date(lastInBatch.msgTime * 1000)})")

                                // queryOrder=true returns messages in ASCENDING order (oldest first, newest last).
                                // Process messages in the time range [startTime, endTime].
                                for (msg in filtered) {
                                    val msgTime = msg.msgTime
                                    if (msgTime in startTime..endTime) {
                                        if (!firstMsg) writer.write(",")
                                        firstMsg = false
                                        val msgJson = MessageJsonConverter.convertMsgRecord(msg, includeBinary)
                                        writer.write(msgJson.toString())
                                        convMsgCount++
                                    }
                                }

                                // With ascending order, use the OLDEST message's msgId (filtered.first())
                                // as the next anchor so getMsgs returns the next page of older messages.
                                lastMsgId = firstInBatch.msgId
                                batchCount++

                                if (batchCount % 5 == 0) {
                                    notifier.updateProgress(conversationIndex, selected.size, conv.peerName, convMsgCount)
                                }

                                if (batch.size < PAGE_SIZE) {
                                    Log.i("  Batch $batchCount: batch.size < $PAGE_SIZE, stopping (end of history)")
                                    break
                                }
                                // With ascending order, if the newest message in this batch is older
                                // than startTime, all subsequent batches will also be older - stop.
                                if (lastInBatch.msgTime < startTime) {
                                    Log.i("  Batch $batchCount: lastInBatch.msgTime=${lastInBatch.msgTime} < startTime=$startTime, stopping (all older)")
                                    break
                                }
                            }

                            writer.write("]}")
                            totalMessages += convMsgCount
                            Log.i("Conversation ${conv.peerName}: exported $convMsgCount messages in $batchCount batches")
                        }

                        writer.write("]}")
                        writer.flush()
                    }
                }
            }

            if (isCancelled || notifier.isCancelled) {
                notifier.showCancelled()
                SyncUtils.runOnUiThread { Toasts.info(context, "导出已取消") }
            } else {
                notifier.showSuccess(totalMessages, conversationIndex)
                SyncUtils.runOnUiThread { Toasts.success(context, "导出完成，共 $totalMessages 条消息") }
                Log.i("Export complete: $totalMessages messages from $conversationIndex conversations")
            }
        } catch (e: Exception) {
            Log.e(e)
            Log.e("Export failed: uri=$outputUri, conversations=${selected.size}, startTime=$startTime, endTime=$endTime, includeBinary=$includeBinary")
            val errorMsg = e.message ?: "未知错误"
            notifier.showError("导出失败: $errorMsg")
            SyncUtils.runOnUiThread { Toasts.error(context, "导出失败: $errorMsg") }
        } finally {
            notificationHelper?.cleanup()
        }
    }

    private fun getMessagesSync(
        service: KernelMsgServiceCompat,
        contact: ContactCompat,
        msgId: Long,
        count: Int,
        queryOrder: Boolean = true
    ): List<MsgRecord> {
        val result = mutableListOf<MsgRecord>()
        val latch = CountDownLatch(1)
        var error: Throwable? = null

        try {
            service.getMsgs(contact, msgId, count, queryOrder) { resultCode, errMsg, msgList ->
                if (resultCode == 0 && msgList != null) {
                    result.addAll(msgList)
                } else if (resultCode != 0) {
                    Log.e("getMsgs failed: code=$resultCode, msg=$errMsg, msgId=$msgId, count=$count, queryOrder=$queryOrder")
                }
                latch.countDown()
            }
        } catch (e: Throwable) {
            error = e
            latch.countDown()
        }

        try {
            val awaitSuccess = latch.await(30, TimeUnit.SECONDS)
            if (!awaitSuccess) {
                Log.e("getMsgs timed out after 30s: msgId=$msgId, count=$count, queryOrder=$queryOrder, contact=$contact")
            }
        } catch (e: InterruptedException) {
            Log.e(e)
        }

        error?.let { Log.e("getMsgs exception", it) }
        return result
    }
}
