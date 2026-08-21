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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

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
        val outputFormat = config.outputFormat
        val exportFields = config.exportFields

        Log.i("doExport: ${selected.size} conversations, startTime=$startTime, endTime=$endTime, includeBinary=$includeBinary, format=$outputFormat, threads=${config.threadCount}")

        var totalMessages = 0
        var conversationCount = 0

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
                        val (msgs, convs) = when (outputFormat) {
                            OutputFormat.JSON -> writeJsonFormat(writer, config, selected, msgService, notifier, startTime, endTime, includeBinary, exportFields)
                            OutputFormat.JSONL -> writeJsonlFormat(writer, config, selected, msgService, notifier, startTime, endTime, includeBinary, exportFields)
                        }
                        totalMessages = msgs
                        conversationCount = convs
                    }
                }
            }

            if (isCancelled || notifier.isCancelled) {
                notifier.showCancelled()
                SyncUtils.runOnUiThread { Toasts.info(context, "导出已取消") }
            } else {
                notifier.showSuccess(totalMessages, conversationCount)
                SyncUtils.runOnUiThread { Toasts.success(context, "导出完成，共 $totalMessages 条消息") }
                Log.i("Export complete: $totalMessages messages from $conversationCount conversations")
            }
        } catch (e: Exception) {
            Log.e(e)
            Log.e("Export failed: uri=$outputUri, conversations=${selected.size}, startTime=$startTime, endTime=$endTime, includeBinary=$includeBinary, format=$outputFormat")
            val errorMsg = e.message ?: "未知错误"
            notifier.showError("导出失败: $errorMsg")
            SyncUtils.runOnUiThread { Toasts.error(context, "导出失败: $errorMsg") }
        } finally {
            notificationHelper?.cleanup()
        }
    }

    private fun writeJsonFormat(
        writer: java.io.Writer,
        config: ChatExportConfig,
        selected: List<ChatConversationInfo>,
        msgService: KernelMsgServiceCompat,
        notifier: ChatExportNotificationHelper,
        startTime: Long,
        endTime: Long,
        includeBinary: Boolean,
        exportFields: Set<String>?
    ): Pair<Int, Int> {
        val threadCount = if (config.threadCount > 0) config.threadCount else 1
        val totalMessages = AtomicInteger(0)
        val conversationIndex = AtomicInteger(0)

        val meta = JSONObject()
        meta.put("exportTime", System.currentTimeMillis() / 1000)
        meta.put("account", AppRuntimeHelper.getAccount() ?: "")
        meta.put("version", "1.0")
        meta.put("totalConversations", selected.size)

        writer.write("{\"meta\":")
        writer.write(meta.toString())
        writer.write(",\"conversations\":[")

        val executor = Executors.newFixedThreadPool(threadCount)
        val latch = CountDownLatch(selected.size)
        val conversationResults = ConcurrentHashMap<Int, Pair<String, Int>>()

        for ((index, conv) in selected.withIndex()) {
            if (isCancelled || notifier.isCancelled) {
                latch.countDown()
                continue
            }
            executor.submit {
                try {
                    val idx = index
                    val result = exportConversationJson(msgService, config.toContactCompat(conv), conv, startTime, endTime, includeBinary, exportFields, notifier)
                    conversationResults[idx] = result
                    totalMessages.addAndGet(result.second)
                    conversationIndex.incrementAndGet()
                    notifier.updateProgress(conversationIndex.get(), selected.size, conv.peerName, result.second)
                } catch (e: Exception) {
                    Log.e("writeJsonFormat: error exporting conversation ${conv.peerName}", e)
                } finally {
                    latch.countDown()
                }
            }
        }

        try {
            latch.await()
        } catch (e: InterruptedException) {
            Log.e(e)
        }
        executor.shutdown()

        var firstWritten = true
        for (i in selected.indices) {
            val result = conversationResults[i] ?: continue
            if (!firstWritten) writer.write(",")
            firstWritten = false
            writer.write(result.first)
        }

        writer.write("]}")
        writer.flush()
        return Pair(totalMessages.get(), conversationIndex.get())
    }

    private fun exportConversationJson(
        msgService: KernelMsgServiceCompat,
        contact: ContactCompat,
        conv: ChatConversationInfo,
        startTime: Long,
        endTime: Long,
        includeBinary: Boolean,
        exportFields: Set<String>?,
        notifier: ChatExportNotificationHelper
    ): Pair<String, Int> {
        val convHeader = JSONObject()
        convHeader.put("chatType", conv.chatType)
        convHeader.put("chatTypeStr", MessageJsonConverter.getChatTypeStr(conv.chatType))
        convHeader.put("peerUid", conv.peerUid)
        convHeader.put("peerUin", conv.peerUin)
        convHeader.put("peerName", conv.peerName)

        val msgList = mutableListOf<String>()
        var lastMsgId = 0L
        var batchCount = 0
        var convMsgCount = 0

        while (!isCancelled && !notifier.isCancelled) {
            val batch = getMessagesSync(msgService, contact, lastMsgId, PAGE_SIZE, true)
            if (batch.isEmpty()) {
                Log.i("  Batch $batchCount: empty, stopping")
                break
            }

            val filtered = if (lastMsgId != 0L) {
                batch.filter { it.msgId != lastMsgId }
            } else {
                batch
            }
            if (filtered.isEmpty()) {
                Log.i("  Batch $batchCount: all messages filtered as anchor (lastMsgId=$lastMsgId), stopping")
                break
            }

            val firstInBatch = filtered.first()
            val lastInBatch = filtered.last()
            Log.i("  Batch $batchCount: batch.size=${batch.size}, filtered.size=${filtered.size}, " +
                    "first.msgId=${firstInBatch.msgId}, first.msgTime=${firstInBatch.msgTime}, " +
                    "last.msgId=${lastInBatch.msgId}, last.msgTime=${lastInBatch.msgTime}")

            for (msg in filtered) {
                val msgTime = msg.msgTime
                if (msgTime in startTime..endTime) {
                    val msgJson = MessageJsonConverter.convertMsgRecord(msg, includeBinary, exportFields)
                    msgList.add(msgJson.toString())
                    convMsgCount++
                }
            }

            lastMsgId = firstInBatch.msgId
            batchCount++

            if (batch.size < PAGE_SIZE) {
                Log.i("  Batch $batchCount: batch.size < $PAGE_SIZE, stopping (end of history)")
                break
            }
            if (lastInBatch.msgTime < startTime) {
                Log.i("  Batch $batchCount: lastInBatch.msgTime=${lastInBatch.msgTime} < startTime=$startTime, stopping")
                break
            }
        }

        val sb = StringBuilder()
        sb.append(convHeader.toString())
        sb.append(",\"messages\":[")
        for ((i, msgJson) in msgList.withIndex()) {
            if (i > 0) sb.append(",")
            sb.append(msgJson)
        }
        sb.append("]}")
        Log.i("Conversation ${conv.peerName}: exported $convMsgCount messages in $batchCount batches")
        return Pair(sb.toString(), convMsgCount)
    }

    private fun writeJsonlFormat(
        writer: java.io.Writer,
        config: ChatExportConfig,
        selected: List<ChatConversationInfo>,
        msgService: KernelMsgServiceCompat,
        notifier: ChatExportNotificationHelper,
        startTime: Long,
        endTime: Long,
        includeBinary: Boolean,
        exportFields: Set<String>?
    ): Pair<Int, Int> {
        val threadCount = if (config.threadCount > 0) config.threadCount else 1
        val totalMessages = AtomicInteger(0)
        val conversationIndex = AtomicInteger(0)
        val writerLock = Any()

        val executor = Executors.newFixedThreadPool(threadCount)
        val latch = CountDownLatch(selected.size)

        for ((index, conv) in selected.withIndex()) {
            if (isCancelled || notifier.isCancelled) {
                latch.countDown()
                continue
            }
            executor.submit {
                try {
                    val result = exportConversationJsonl(writer, writerLock, msgService, config.toContactCompat(conv), conv, startTime, endTime, includeBinary, exportFields, notifier)
                    totalMessages.addAndGet(result)
                    conversationIndex.incrementAndGet()
                    notifier.updateProgress(conversationIndex.get(), selected.size, conv.peerName, result)
                } catch (e: Exception) {
                    Log.e("writeJsonlFormat: error exporting conversation ${conv.peerName}", e)
                } finally {
                    latch.countDown()
                }
            }
        }

        try {
            latch.await()
        } catch (e: InterruptedException) {
            Log.e(e)
        }
        executor.shutdown()
        writer.flush()
        return Pair(totalMessages.get(), conversationIndex.get())
    }

    private fun exportConversationJsonl(
        writer: java.io.Writer,
        writerLock: Any,
        msgService: KernelMsgServiceCompat,
        contact: ContactCompat,
        conv: ChatConversationInfo,
        startTime: Long,
        endTime: Long,
        includeBinary: Boolean,
        exportFields: Set<String>?,
        notifier: ChatExportNotificationHelper
    ): Int {
        var lastMsgId = 0L
        var batchCount = 0
        var convMsgCount = 0

        while (!isCancelled && !notifier.isCancelled) {
            val batch = getMessagesSync(msgService, contact, lastMsgId, PAGE_SIZE, true)
            if (batch.isEmpty()) {
                Log.i("  Batch $batchCount: empty, stopping")
                break
            }

            val filtered = if (lastMsgId != 0L) {
                batch.filter { it.msgId != lastMsgId }
            } else {
                batch
            }
            if (filtered.isEmpty()) {
                Log.i("  Batch $batchCount: all messages filtered as anchor (lastMsgId=$lastMsgId), stopping")
                break
            }

            val firstInBatch = filtered.first()
            val lastInBatch = filtered.last()
            Log.i("  Batch $batchCount: batch.size=${batch.size}, filtered.size=${filtered.size}, " +
                    "first.msgId=${firstInBatch.msgId}, first.msgTime=${firstInBatch.msgTime}, " +
                    "last.msgId=${lastInBatch.msgId}, last.msgTime=${lastInBatch.msgTime}")

            for (msg in filtered) {
                val msgTime = msg.msgTime
                if (msgTime in startTime..endTime) {
                    val msgJson = MessageJsonConverter.convertMsgRecord(msg, includeBinary, exportFields)
                    if (exportFields == null || exportFields.contains("chatType")) {
                        msgJson.put("chatType", conv.chatType)
                    }
                    if (exportFields == null || exportFields.contains("chatTypeStr")) {
                        msgJson.put("chatTypeStr", MessageJsonConverter.getChatTypeStr(conv.chatType))
                    }
                    if (exportFields == null || exportFields.contains("peerUid")) {
                        msgJson.put("peerUid", conv.peerUid)
                    }
                    if (exportFields == null || exportFields.contains("peerUin")) {
                        msgJson.put("peerUin", conv.peerUin)
                    }
                    if (exportFields == null || exportFields.contains("peerName")) {
                        msgJson.put("peerName", conv.peerName)
                    }
                    val line = msgJson.toString()
                    synchronized(writerLock) {
                        writer.write(line)
                        writer.write("\n")
                    }
                    convMsgCount++
                }
            }

            lastMsgId = firstInBatch.msgId
            batchCount++

            if (batch.size < PAGE_SIZE) {
                Log.i("  Batch $batchCount: batch.size < $PAGE_SIZE, stopping (end of history)")
                break
            }
            if (lastInBatch.msgTime < startTime) {
                Log.i("  Batch $batchCount: lastInBatch.msgTime=${lastInBatch.msgTime} < startTime=$startTime, stopping")
                break
            }
        }

        Log.i("Conversation ${conv.peerName}: exported $convMsgCount messages in $batchCount batches")
        return convMsgCount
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
