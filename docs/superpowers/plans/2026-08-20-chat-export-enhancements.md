# 聊天记录导出增强 — JSON/JSONL 格式 + 可配置键导出 + 并发提速

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在现有聊天记录导出功能基础上，添加 JSONL 输出格式、可配置导出键选择、以及可配置线程数的并发导出能力。

**Architecture:** 在 `ChatExportConfig` 中新增 `outputFormat`（JSON/JSONL）、`exportFields`（选择导出哪些字段）和 `threadCount`（并发线程数）三个配置项。`MessageJsonConverter` 新增按字段集合过滤的功能。`ChatExportSession` 根据输出格式选择写入策略：JSON 格式在内存中收集后顺序写入；JSONL 格式使用同步锁逐行写入。并发使用固定线程池（`Executors.newFixedThreadPool`），会话级别并行。

**Tech Stack:** Kotlin, Android SDK (`org.json`), `java.util.concurrent.Executors`/`CountDownLatch`, 无 Kotlin 协程

**Spec:** 用户需求：1. 同时支持 JSON 和 JSONL 输出格式；2. 支持配置导出哪些键值对；3. 添加并发提速（用户配置线程数，JSONL 同步写，JSON 收集后写）。

## Global Constraints

- **日志**: `Log` 类只有 `Log.i(String)`、`Log.e(String)`、`Log.e(String, Throwable)` 三个重载，tag 必须嵌入在消息字符串中。
- **NPE 防护**: `org.json.JSONObject.put(key, null)` 会抛 NPE；所有可空字段必须用 `?.let { json.put(...) }` 模式。
- **NoSuchMethodError 防护**: `convertElement` 中的每个 `when` 分支已被 `try/catch(_: Throwable)` 包裹，不要破坏这个模式。
- **线程模型**: 项目无 Kotlin 协程；`SyncUtils.async` 分发到单个后台线程；导出在 `SyncUtils.async` 内启动，内部使用 `Executors.newFixedThreadPool` 并发。
- **UI**: `ChatExportConfigFragment` 使用纯代码 UI（无 XML 布局文件），新控件也必须用代码创建。
- **分页**: `queryOrder=true` 返回升序消息；使用 `firstInBatch.msgId` 作为下一批锚点；停止条件 `lastInBatch.msgTime < startTime`。
- **并发安全**: JSON 格式 — 每个会话在内存中收集 `JSONObject`，全部完成后顺序写入文件；JSONL 格式 — 使用 `synchronized(writer)` 逐行写入。
- **文件命名**: JSON 格式后缀 `.json`，JSONL 格式后缀 `.jsonl`。
- **向后兼容**: 默认导出所有字段（等价于当前行为），`exportFields` 为空或 null 时导出全部字段。

---

## File Structure

| File | Action | Responsibility |
|------|--------|----------------|
| `app/src/main/java/cc/ioctl/export/ChatExportConfig.kt` | Modify | 添加 `OutputFormat` 枚举、`EXPORTABLE_FIELDS` 常量、`exportFields` 字段、`outputFormat` 字段、`threadCount` 字段 |
| `app/src/main/java/cc/ioctl/export/MessageJsonConverter.kt` | Modify | 新增 `convertMsgRecord(msg, includeBinary, exportFields)` 重载，按字段集合过滤输出 |
| `app/src/main/java/cc/ioctl/export/ChatExportSession.kt` | Modify | 根据 `outputFormat` 选择 JSON/JSONL 写入策略；按 `threadCount` 使用固定线程池并发处理会话 |
| `app/src/main/java/cc/ioctl/fragment/ChatExportConfigFragment.kt` | Modify | 添加输出格式选择（RadioGroup）、字段选择入口（复选框/新 Fragment）、并发线程数输入框 |

---

## Task 1: 在 ChatExportConfig 中添加 OutputFormat 枚举和新配置字段

**Files:**
- Modify: `app/src/main/java/cc/ioctl/export/ChatExportConfig.kt`

**Interfaces:**
- Produces: `enum class OutputFormat { JSON, JSONL }`，`ChatExportConfig` 新增 `outputFormat: OutputFormat = OutputFormat.JSON`、`exportFields: Set<String>? = null`、`threadCount: Int = 1` 三个字段

- [ ] **Step 1: 添加 OutputFormat 枚举**

在 `ChatExportConfig.kt` 中 `TimeRangePreset` 枚举之后添加 `OutputFormat` 枚举：

```kotlin
enum class OutputFormat(val displayName: String, val fileExtension: String) {
    JSON("JSON (结构化)", "json"),
    JSONL("JSONL (每行一条)", "jsonl")
}
```

- [ ] **Step 2: 添加 EXPORTABLE_FIELDS 常量和字段描述**

在 `ChatExportConfig.kt` 中 `OutputFormat` 枚举之后添加可导出字段定义。这是 `convertMsgRecord` 中所有顶层键的完整列表，用于 UI 字段选择：

```kotlin
/**
 * 可导出的消息字段列表。key 为字段名，value 为中文显示名。
 * null 表示导出全部字段。
 */
val EXPORTABLE_FIELDS: List<Pair<String, String>> = listOf(
    "msgId" to "消息ID",
    "msgRandom" to "随机数",
    "msgSeq" to "消息序号",
    "cntSeq" to "计数序号",
    "msgTime" to "消息时间",
    "timeStamp" to "时间戳",
    "msgType" to "消息类型",
    "msgTypeStr" to "消息类型名",
    "subMsgType" to "子消息类型",
    "chatType" to "会话类型",
    "chatTypeStr" to "会话类型名",
    "sendType" to "发送类型",
    "sendStatus" to "发送状态",
    "senderUid" to "发送者UID",
    "senderUin" to "发送者UIN",
    "peerUid" to "对方UID",
    "peerUin" to "对方UIN",
    "peerName" to "对方名称",
    "sendNickName" to "发送者昵称",
    "sendMemberName" to "成员昵称",
    "sendRemarkName" to "备注名",
    "atType" to "AT类型",
    "roleType" to "角色类型",
    "nameType" to "名称类型",
    "recallTime" to "撤回时间",
    "isOnlineMsg" to "是否在线消息",
    "isImportMsg" to "是否导入消息",
    "commentCnt" to "评论数",
    "fromAppid" to "来源AppID",
    "fromUid" to "来源UID",
    "clientSeq" to "客户端序号",
    "avatarFlag" to "头像标志",
    "categoryManage" to "分类管理",
    "guildId" to "频道ID",
    "guildName" to "频道名",
    "channelId" to "子频道ID",
    "channelName" to "子频道名",
    "guildCode" to "频道代码",
    "roleId" to "角色ID",
    "directMsgFlag" to "直消息标志",
    "editable" to "可编辑",
    "feedId" to "FeedID",
    "fileGroupSize" to "文件组大小",
    "emojiLikesList" to "表情点赞列表",
    "elements" to "消息元素列表",
    "msgMeta" to "消息元数据(二进制)",
    "generalFlags" to "通用标志(二进制)",
    "extInfoForUI" to "UI扩展信息(二进制)",
    "anonymousExtInfo" to "匿名扩展信息",
    "foldingInfo" to "折叠信息",
    "freqLimitInfo" to "频率限制信息"
)
```

- [ ] **Step 3: 在 ChatExportConfig data class 中添加新字段**

修改 `ChatExportConfig` data class，添加三个新字段：

```kotlin
data class ChatExportConfig(
    val conversations: List<ChatConversationInfo>,
    val timeRangePreset: TimeRangePreset = TimeRangePreset.ALL,
    val customStartTime: Long = 0,
    val customEndTime: Long = 0,
    val includeBinaryFilePath: Boolean = false,
    val outputFormat: OutputFormat = OutputFormat.JSON,
    val exportFields: Set<String>? = null,
    val threadCount: Int = 1
) {
    // ... 现有方法保持不变 ...
}
```

- [ ] **Step 4: 验证编译**

Run: `./gradlew :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL（或至少无本文件相关错误）

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/cc/ioctl/export/ChatExportConfig.kt
git commit -m "feat(export): add OutputFormat enum, EXPORTABLE_FIELDS, and new config fields"
```

---

## Task 2: MessageJsonConverter 支持按字段集合过滤

**Files:**
- Modify: `app/src/main/java/cc/ioctl/export/MessageJsonConverter.kt`

**Interfaces:**
- Consumes: `ChatExportConfig.exportFields: Set<String>?` — null 表示导出全部字段；非空集合表示只导出指定的顶层字段
- Produces: `convertMsgRecord(msg: MsgRecord, includeBinary: Boolean, exportFields: Set<String>?): JSONObject` — 新增重载方法

- [ ] **Step 1: 添加新的 convertMsgRecord 重载方法**

在 `MessageJsonConverter.kt` 中，现有 `convertMsgRecord(msg: MsgRecord, includeBinary: Boolean)` 方法之前添加一个重载：

```kotlin
fun convertMsgRecord(msg: MsgRecord, includeBinary: Boolean, exportFields: Set<String>?): JSONObject {
    val json = convertMsgRecord(msg, includeBinary)
    if (exportFields == null || exportFields.isEmpty()) {
        return json
    }
    val filtered = JSONObject()
    for (key in exportFields) {
        if (json.has(key)) {
            filtered.put(key, json.get(key))
        }
    }
    return filtered
}
```

这个方法先调用现有的完整 `convertMsgRecord(msg, includeBinary)` 生成完整 JSON，然后按 `exportFields` 过滤保留指定键。这保持了向后兼容性，也避免了在所有 `convertXxx` 方法中散布过滤逻辑。

- [ ] **Step 2: 验证编译**

Run: `./gradlew :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL

- [ ] **Step 3: Commit**

```bash
git add app/src/main/java/cc/ioctl/export/MessageJsonConverter.kt
git commit -m "feat(export): add convertMsgRecord overload with field filtering"
```

---

## Task 3: ChatExportSession 支持 JSONL 输出格式

**Files:**
- Modify: `app/src/main/java/cc/ioctl/export/ChatExportSession.kt`

**Interfaces:**
- Consumes: `ChatExportConfig.outputFormat`，`ChatExportConfig.exportFields`
- Produces: 根据 `outputFormat` 选择 JSON 或 JSONL 写入方式

**JSON 格式输出结构（保持不变）：**
```json
{"meta":{...},"conversations":[{"chatType":...,"chatTypeStr":...,"peerUid":...,"peerUin":...,"peerName":...,"messages":[{msg1},{msg2},...]}]}
```

**JSONL 格式输出结构（每行一个完整消息对象）：**
```jsonl
{"msgId":...,"msgTime":...,"chatType":...,"chatTypeStr":...,"peerUid":...,"peerUin":...,"peerName":...,"elements":[...]}
```
每行是一个独立的 JSON 对象，包含会话头信息 + 该消息的全部导出字段。不包含 `meta` 顶层对象。

- [ ] **Step 1: 修改 doExport 方法签名，添加 outputFormat 和 exportFields 变量**

在 `ChatExportSession.kt` 的 `doExport` 方法中，在 `val includeBinary = config.includeBinaryFilePath` 之后添加：

```kotlin
val outputFormat = config.outputFormat
val exportFields = config.exportFields
```

- [ ] **Step 2: 重写 doExport 方法的文件写入部分以支持两种格式**

将 `ChatExportSession.kt` 中 `doExport` 方法的文件写入部分（从 `pfd.use { fd ->` 到 `}` 结束的整个 try 块）替换为以下代码。注意保持分页循环逻辑不变，只改写入方式：

```kotlin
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
                when (outputFormat) {
                    OutputFormat.JSON -> writeJsonFormat(writer, config, selected, msgService, notifier, startTime, endTime, includeBinary, exportFields)
                    OutputFormat.JSONL -> writeJsonlFormat(writer, config, selected, msgService, notifier, startTime, endTime, includeBinary, exportFields)
                }
            }
        }
    }

    if (isCancelled || notifier.isCancelled) {
        notifier.showCancelled()
        SyncUtils.runOnUiThread { Toasts.info(context, "导出已取消") }
    } else {
        notifier.showSuccess(totalMessages.get(), conversationIndex.get())
        SyncUtils.runOnUiThread { Toasts.success(context, "导出完成，共 ${totalMessages.get()} 条消息") }
        Log.i("Export complete: ${totalMessages.get()} messages from ${conversationIndex.get()} conversations")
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
```

- [ ] **Step 3: 添加 writeJsonFormat 方法**

在 `ChatExportSession.kt` 中 `doExport` 方法之后添加。这个方法使用并发线程池处理会话，每个会话在内存中收集消息 JSON 字符串，然后按顺序写入文件：

```kotlin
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
    val totalMessages = java.util.concurrent.atomic.AtomicInteger(0)
    val conversationIndex = java.util.concurrent.atomic.AtomicInteger(0)

    val meta = JSONObject()
    meta.put("exportTime", System.currentTimeMillis() / 1000)
    meta.put("account", AppRuntimeHelper.getAccount() ?: "")
    meta.put("version", "1.0")
    meta.put("totalConversations", selected.size)

    writer.write("{\"meta\":")
    writer.write(meta.toString())
    writer.write(",\"conversations\":[")

    val executor = java.util.concurrent.Executors.newFixedThreadPool(threadCount)
    val latch = java.util.concurrent.CountDownLatch(selected.size)
    val conversationResults = java.util.concurrent.ConcurrentHashMap<Int, Pair<String, Int>>()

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

    for (i in selected.indices) {
        val result = conversationResults[i] ?: continue
        if (i > 0) writer.write(",")
        writer.write(result.first)
    }

    writer.write("]}")
    writer.flush()
    return Pair(totalMessages.get(), conversationIndex.get())
}
```

- [ ] **Step 4: 添加 exportConversationJson 方法**

这个方法处理单个会话，返回会话头 + 消息数组的 JSON 字符串和消息计数：

```kotlin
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
```

- [ ] **Step 5: 添加 writeJsonlFormat 方法**

这个方法使用并发线程池处理会话，每个消息一行，使用 `synchronized(writer)` 同步写入：

```kotlin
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
    val totalMessages = java.util.concurrent.atomic.AtomicInteger(0)
    val conversationIndex = java.util.concurrent.atomic.AtomicInteger(0)
    val writerLock = Any()

    val executor = java.util.concurrent.Executors.newFixedThreadPool(threadCount)
    val latch = java.util.concurrent.CountDownLatch(selected.size)

    for ((index, conv) in selected.withIndex()) {
        if (isCancelled || notifier.isCancelled) {
            latch.countDown()
            continue
        }
        executor.submit {
            try {
                exportConversationJsonl(writer, writerLock, msgService, config.toContactCompat(conv), conv, startTime, endTime, includeBinary, exportFields, notifier)
                conversationIndex.incrementAndGet()
                notifier.updateProgress(conversationIndex.get(), selected.size, conv.peerName, 0)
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
```

- [ ] **Step 6: 添加 exportConversationJsonl 方法**

这个方法处理单个会话的 JSONL 输出。每条消息是一个独立的 JSON 行，包含会话头信息：

```kotlin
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
                msgJson.put("chatType", conv.chatType)
                msgJson.put("chatTypeStr", MessageJsonConverter.getChatTypeStr(conv.chatType))
                msgJson.put("peerUid", conv.peerUid)
                msgJson.put("peerUin", conv.peerUin)
                msgJson.put("peerName", conv.peerName)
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
```

- [ ] **Step 7: 修改 doExport 中的 totalMessages 和 conversationIndex 为 AtomicInteger**

由于现在并发处理会话，`totalMessages` 和 `conversationIndex` 需要改为线程安全的 `AtomicInteger`。在 `writeJsonFormat` 和 `writeJsonlFormat` 方法内部已经使用了 `AtomicInteger`，但 `doExport` 方法中原来的 `var totalMessages = 0` 和 `var conversationIndex = 0` 以及 `notifier.showStartNotification(selected.size)` 调用之前的部分需要调整。

实际上，在 Step 2 的替换代码中已经使用了 `totalMessages.get()` 和 `conversationIndex.get()`，这是因为 `writeJsonFormat` 和 `writeJsonlFormat` 返回 `Pair<Int, Int>`，但需要调整 `doExport` 让它使用返回值。

重新审视：`writeJsonFormat` 和 `writeJsonlFormat` 内部维护了 `AtomicInteger` 并返回 `Pair`。`doExport` 中的成功/取消检查需要访问这些值。修改 `doExport` 的成功部分：

删除 `doExport` 方法体中原来的 `var totalMessages = 0` 和 `var conversationIndex = 0` 变量声明（它们已被移入 `writeJsonFormat`/`writeJsonlFormat` 内部）。`doExport` 的成功/取消部分改为使用返回值：

```kotlin
val (totalMessages, conversationCount) = when (outputFormat) {
    OutputFormat.JSON -> writeJsonFormat(writer, ...)
    OutputFormat.JSONL -> writeJsonlFormat(writer, ...)
}
```

但由于 `writer` 在 `pfd.use` 块内部，需要将返回值传递出来。请确保 `doExport` 的逻辑改为：

1. 在 `BufferedWriter.use { writer -> ... }` 块内调用 `writeJsonFormat` 或 `writeJsonlFormat`，获取返回的 `Pair<Int, Int>`
2. 将 `totalMessages` 和 `conversationCount` 保存到局部变量
3. 在 `pfd.use` 块外使用这些变量做成功/取消检查

- [ ] **Step 8: 修复 doExport 中的变量引用**

确保 `doExport` 方法中不再有对旧的 `var totalMessages = 0` 和 `var conversationIndex = 0` 的引用。成功/取消通知部分使用 `writeJsonFormat`/`writeJsonlFormat` 返回的值。

将整个 `doExport` 方法体重写为（从 `val notifier = notificationHelper ?: return` 开始）：

```kotlin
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
```

- [ ] **Step 9: 添加 OutputFormat import**

确保 `ChatExportSession.kt` 顶部有 `import cc.ioctl.export.OutputFormat`（如果不在同一个包中则需要；但 `ChatExportSession` 和 `OutputFormat` 都在 `cc.ioctl.export` 包，所以不需要额外 import）。

- [ ] **Step 10: 验证编译**

Run: `./gradlew :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL

- [ ] **Step 11: Commit**

```bash
git add app/src/main/java/cc/ioctl/export/ChatExportSession.kt
git commit -m "feat(export): add JSONL format support and concurrent conversation processing"
```

---

## Task 4: ChatExportConfigFragment 添加输出格式选择、字段选择和并发线程数 UI

**Files:**
- Modify: `app/src/main/java/cc/ioctl/fragment/ChatExportConfigFragment.kt`

**Interfaces:**
- Consumes: `OutputFormat` 枚举，`EXPORTABLE_FIELDS` 列表，`ChatExportConfig` 的新字段 `outputFormat`、`exportFields`、`threadCount`
- Produces: 用户通过 UI 选择输出格式、导出字段、并发线程数，构建到 `ChatExportConfig` 中

- [ ] **Step 1: 添加 UI 字段声明**

在 `ChatExportConfigFragment` 类中，在 `private var cbBinary: CheckBox? = null` 之后添加：

```kotlin
private var radioGroupFormat: RadioGroup? = null
private var cbExportFields: CheckBox? = null
private var btnSelectFields: Button? = null
private var tvSelectedFields: TextView? = null
private var etThreadCount: android.widget.EditText? = null
private val selectedFields = mutableSetOf<String>()
```

- [ ] **Step 2: 在 doOnCreateView 中添加输出格式 RadioGroup**

在 `cbBinary` 创建之前（即 `val cbBinary = ...` 之前），添加输出格式选择 UI：

```kotlin
val tvFormatLabel = TextView(ctx).apply {
    text = "输出格式"
    setTextColor(firstTextColor)
    textSize = 16f
}
root.addView(tvFormatLabel)

radioGroupFormat = RadioGroup(ctx).apply {
    orientation = LinearLayout.VERTICAL
}
for (format in OutputFormat.values()) {
    val rb = android.widget.RadioButton(ctx).apply {
        text = format.displayName
        setTextColor(firstTextColor)
        id = format.ordinal
    }
    radioGroupFormat!!.addView(rb)
}
(radioGroupFormat!!.getChildAt(0) as android.widget.RadioButton).isChecked = true
root.addView(radioGroupFormat!!)
```

- [ ] **Step 3: 添加字段选择 UI**

在输出格式 RadioGroup 之后、`cbBinary` 之前，添加字段选择 UI：

```kotlin
cbExportFields = CheckBox(ctx).apply {
    text = "自定义导出字段（不勾选则导出全部字段）"
    setTextColor(firstTextColor)
    setOnCheckedChangeListener { _, isChecked ->
        btnSelectFields?.visibility = if (isChecked) View.VISIBLE else View.GONE
        tvSelectedFields?.visibility = if (isChecked) View.VISIBLE else View.GONE
    }
}
root.addView(cbExportFields!!)

btnSelectFields = Button(ctx).apply {
    text = "选择导出字段"
    visibility = View.GONE
    setOnClickListener {
        showFieldSelectionDialog()
    }
}
root.addView(btnSelectFields!!)

tvSelectedFields = TextView(ctx).apply {
    text = "已选 0 个字段"
    setTextColor(firstTextColor)
    visibility = View.GONE
    setPadding(0, mar / 2, 0, mar)
}
root.addView(tvSelectedFields!!)
```

- [ ] **Step 4: 添加并发线程数输入框**

在 `cbBinary` 之后添加并发线程数 UI：

```kotlin
val tvThreadLabel = TextView(ctx).apply {
    text = "并发线程数（1-8，1 为单线程）"
    setTextColor(firstTextColor)
    textSize = 16f
}
root.addView(tvThreadLabel)

etThreadCount = android.widget.EditText(ctx).apply {
    inputType = android.text.InputType.TYPE_CLASS_NUMBER
    hint = "1"
    setText("1")
    setTextColor(firstTextColor)
}
root.addView(etThreadCount!!)
```

- [ ] **Step 5: 添加 showFieldSelectionDialog 方法**

在 `ChatExportConfigFragment` 类中添加此方法。使用 `AlertDialog` 多选对话框让用户选择要导出的字段：

```kotlin
private fun showFieldSelectionDialog() {
    val ctx = requireContext()
    val fields = EXPORTABLE_FIELDS
    val checkedItems = BooleanArray(fields.size) { i -> fields[i].first in selectedFields }
    val displayNames = fields.map { it.second }.toTypedArray()

    android.app.AlertDialog.Builder(ctx)
        .setTitle("选择导出字段")
        .setMultiChoiceItems(displayNames, checkedItems) { _, which, isChecked ->
            val fieldName = fields[which].first
            if (isChecked) {
                selectedFields.add(fieldName)
            } else {
                selectedFields.remove(fieldName)
            }
        }
        .setPositiveButton("确定") { _, _ ->
            tvSelectedFields?.text = "已选 ${selectedFields.size} 个字段"
        }
        .setNegativeButton("取消", null)
        .show()
}
```

- [ ] **Step 6: 修改 startExport 方法构建新的 ChatExportConfig**

修改 `startExport()` 方法中构建 `ChatExportConfig` 的部分，添加新字段。同时修改文件名后缀以匹配选择的格式：

```kotlin
private fun startExport() {
    val ctx = requireContext()
    if (selectedConversations.isEmpty()) {
        Toasts.error(ctx, "请先选择要导出的会话")
        return
    }

    val preset = TimeRangePreset.values()[radioGroupTime!!.checkedRadioButtonId]
    if (preset == TimeRangePreset.CUSTOM) {
        if (customStartTime == 0L || customEndTime == 0L) {
            Toasts.error(ctx, "请选择开始和结束日期")
            return
        }
        if (customStartTime > customEndTime) {
            Toasts.error(ctx, "开始日期不能晚于结束日期")
            return
        }
    }

    val outputFormat = OutputFormat.values()[radioGroupFormat!!.checkedRadioButtonId]
    val exportFields = if (cbExportFields!!.isChecked) selectedFields.toSet() else null
    val threadCount = etThreadCount!!.text.toString().toIntOrNull() ?: 1
    val safeThreadCount = threadCount.coerceIn(1, 8)

    val config = ChatExportConfig(
        conversations = selectedConversations.toList(),
        timeRangePreset = preset,
        customStartTime = customStartTime,
        customEndTime = customEndTime,
        includeBinaryFilePath = cbBinary!!.isChecked,
        outputFormat = outputFormat,
        exportFields = exportFields,
        threadCount = safeThreadCount
    )

    val sdf = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.ROOT)
    val fileName = "qauxv_chat_export_${sdf.format(Date())}.${outputFormat.fileExtension}"
    SafUtils.requestSaveFile(ctx)
        .setDefaultFileName(fileName)
        .setMimeType("application/${outputFormat.fileExtension}")
        .onResult { uri ->
            exportSession = ChatExportSession(ctx)
            exportSession!!.startExport(config, uri)
        }
        .onCancel {
            Toasts.info(ctx, "已取消选择保存位置")
        }
        .commit()
}
```

- [ ] **Step 7: 添加必要的 import**

确保 `ChatExportConfigFragment.kt` 顶部有以下 import（如果还没有的话）：

```kotlin
import cc.ioctl.export.OutputFormat
import cc.ioctl.export.EXPORTABLE_FIELDS
```

（这两个在同一包 `cc.ioctl.export` 下，`ChatExportConfigFragment` 在 `cc.ioctl.fragment` 包，所以需要显式 import。）

- [ ] **Step 8: 验证编译**

Run: `./gradlew :app:compileDebugKotlin`
Expected: BUILD SUCCESSFUL

- [ ] **Step 9: Commit**

```bash
git add app/src/main/java/cc/ioctl/fragment/ChatExportConfigFragment.kt
git commit -m "feat(export): add output format, field selection, and thread count UI to config fragment"
```

---

## Task 5: 完整集成测试和构建验证

**Files:**
- None (verification only)

- [ ] **Step 1: 完整构建**

Run: `./gradlew :app:assembleDebug`
Expected: BUILD SUCCESSFUL

- [ ] **Step 2: 检查没有遗漏的引用或编译错误**

Run: `./gradlew :app:compileDebugKotlin :app:lintDebug`
Expected: 编译成功，无新增 lint 错误

- [ ] **Step 3: Commit (if any fixups needed)**

如果有修复：

```bash
git add -A
git commit -m "fix: address compilation and lint issues from export feature"
```

---

## Self-Review

### 1. Spec coverage

- **同时支持 JSON 和 JSONL 输出格式**: ✅ Task 1 添加 `OutputFormat` 枚举；Task 3 在 `ChatExportSession` 中实现两种写入策略；Task 4 在 UI 中添加格式选择 RadioGroup。
- **支持配置导出哪些键值对**: ✅ Task 1 添加 `EXPORTABLE_FIELDS` 常量和 `exportFields` 字段；Task 2 在 `MessageJsonConverter` 中添加按字段过滤的重载；Task 4 在 UI 中添加字段选择对话框。
- **并发提速**: ✅ Task 1 添加 `threadCount` 字段；Task 3 在 `writeJsonFormat` 和 `writeJsonlFormat` 中使用 `Executors.newFixedThreadPool` 并发处理会话；Task 4 在 UI 中添加线程数输入框。JSON 格式使用收集后写入策略，JSONL 格式使用 `synchronized(writerLock)` 同步写入。

### 2. Placeholder scan

无 TBD/TODO 等占位符。所有步骤都包含具体代码。

### 3. Type consistency

- `OutputFormat` 枚举: Task 1 定义 → Task 3 使用 → Task 4 使用 ✅
- `EXPORTABLE_FIELDS`: Task 1 定义 → Task 4 使用 ✅
- `exportFields: Set<String>?`: Task 1 定义 → Task 2 使用 → Task 3 使用 → Task 4 构建 ✅
- `threadCount: Int`: Task 1 定义 → Task 3 使用 → Task 4 构建 ✅
- `writeJsonFormat` / `writeJsonlFormat`: Task 3 定义并在 `doExport` 中调用 ✅
- `exportConversationJson` / `exportConversationJsonl`: Task 3 定义并在 `writeJsonFormat` / `writeJsonlFormat` 中调用 ✅
- `convertMsgRecord(msg, includeBinary, exportFields)`: Task 2 定义 → Task 3 调用 ✅
- `OutputFormat.fileExtension`: Task 1 定义 → Task 4 使用（文件名后缀）✅
