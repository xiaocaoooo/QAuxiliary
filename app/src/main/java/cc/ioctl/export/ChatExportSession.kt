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

class ChatExportSession(private val context: Context) {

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

        // check NTQQ availability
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
            notifier.showError("获取消息服务失败: ${e.message}")
            return
        }

        notifier.showStartNotification(selected.size)

        val startTime = config.getStartTimeSeconds()
        val endTime = config.getEndTimeSeconds()
        val includeBinary = config.includeBinaryFilePath

        var totalMessages = 0
        var conversationIndex = 0

        try {
            val pfd = SafUtils.openFileDescriptor(context, outputUri, "wt")
            pfd.use { fd ->
                val fos = FileOutputStream(fd.fileDescriptor)
                BufferedWriter(OutputStreamWriter(fos, StandardCharsets.UTF_8)).use { writer ->
                    // JSON header
                    val rootJson = JSONObject()
                    val meta = JSONObject()
                    meta.put("exportTime", System.currentTimeMillis() / 1000)
                    meta.put("account", AppRuntimeHelper.getAccount() ?: "")
                    meta.put("version", "1.0")
                    meta.put("totalConversations", selected.size)
                    rootJson.put("meta", meta)

                    // write header manually for streaming
                    writer.write("{\"meta\":")
                    writer.write(meta.toString())
                    writer.write(",\"conversations\":[")

                    var firstConv = true
                    for (conv in selected) {
                        if (isCancelled || notifier.isCancelled) break

                        conversationIndex++
                        notifier.updateProgress(conversationIndex, selected.size, conv.peerName, 0)

                        val contact = config.toContactCompat(conv)
                        val messages = mutableListOf<MsgRecord>()
                        var lastMsgId = 0L
                        var batchCount = 0

                        // paginate: getMsgs with msgId=0 first, then use last msg's msgId
                        while (!isCancelled && !notifier.isCancelled) {
                            val batch = getMessagesSync(msgService, contact, lastMsgId, 50)
                            if (batch.isEmpty()) break

                            // filter by time range and collect
                            var outOfRange = false
                            for (msg in batch) {
                                val msgTime = msg.msgTime
                                if (msgTime in startTime..endTime) {
                                    messages.add(msg)
                                }
                                if (msgTime < startTime) {
                                    outOfRange = true
                                }
                            }

                            // update lastMsgId for next page (oldest message in this batch)
                            lastMsgId = batch.last().msgId
                            batchCount++

                            // update notification periodically
                            if (batchCount % 5 == 0) {
                                notifier.updateProgress(conversationIndex, selected.size, conv.peerName, messages.size)
                            }

                            if (batch.size < 50 || outOfRange) break
                        }

                        totalMessages += messages.size

                        // write conversation JSON
                        if (!firstConv) writer.write(",")
                        firstConv = false

                        val convJson = JSONObject()
                        convJson.put("chatType", conv.chatType)
                        convJson.put("chatTypeStr", MessageJsonConverter.getChatTypeStr(conv.chatType))
                        convJson.put("peerUid", conv.peerUid)
                        convJson.put("peerUin", conv.peerUin)
                        convJson.put("peerName", conv.peerName)
                        convJson.put("messageCount", messages.size)

                        writer.write(convJson.toString())
                        writer.write(",\"messages\":[")

                        var firstMsg = true
                        for (msg in messages) {
                            if (!firstMsg) writer.write(",")
                            firstMsg = false
                            val msgJson = MessageJsonConverter.convertMsgRecord(msg, includeBinary)
                            writer.write(msgJson.toString())
                        }

                        writer.write("]}")
                    }

                    writer.write("]}")
                    writer.flush()
                }
            }

            if (isCancelled || notifier.isCancelled) {
                notifier.showCancelled()
                SyncUtils.runOnUiThread { Toasts.info(context, "导出已取消") }
            } else {
                notifier.showSuccess(totalMessages, if (isCancelled) conversationIndex - 1 else conversationIndex)
                SyncUtils.runOnUiThread { Toasts.success(context, "导出完成，共 $totalMessages 条消息") }
            }
        } catch (e: Exception) {
            Log.e(e)
            notifier.showError("导出失败: ${e.message}")
            SyncUtils.runOnUiThread { Toasts.error(context, "导出失败: ${e.message}") }
        }
    }

    private fun getMessagesSync(
        service: KernelMsgServiceCompat,
        contact: ContactCompat,
        msgId: Long,
        count: Int
    ): List<MsgRecord> {
        val result = mutableListOf<MsgRecord>()
        val latch = java.util.concurrent.CountDownLatch(1)
        var error: Throwable? = null

        try {
            service.getMsgs(contact, msgId, count, false) { resultCode, errMsg, msgList ->
                if (resultCode == 0 && msgList != null) {
                    result.addAll(msgList)
                } else if (resultCode != 0) {
                    Log.e("ChatExport: getMsgs failed, code=$resultCode, msg=$errMsg")
                }
                latch.countDown()
            }
        } catch (e: Throwable) {
            error = e
            latch.countDown()
        }

        try {
            latch.await(30, java.util.concurrent.TimeUnit.SECONDS)
        } catch (e: InterruptedException) {
            Log.e(e)
        }

        error?.let { Log.e(it) }
        return result
    }
}
