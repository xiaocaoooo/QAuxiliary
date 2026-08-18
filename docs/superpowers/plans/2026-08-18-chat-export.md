# 聊天记录导出功能实现计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 为 QAuxiliary 添加导出 NTQQ 聊天记录功能，支持选择会话/时间范围，以详细 JSON 格式导出到 SAF 选择的位置，后台运行带进度通知。

**Architecture:** 通过 `IKernelMsgService.getMsgs()` 分页异步获取消息，`MessageJsonConverter` 将 `MsgRecord` 转换为详细 JSON，流式写入 SAF Uri 的 OutputStream。导出在 `SyncUtils.async()` 线程池运行，通过 `NotificationCompat` 进度通知实时更新。

**Tech Stack:** Kotlin, AndroidX, org.json (JSONObject/JSONArray), NTQQ kernel API (IKernelMsgService)

**Spec:** `docs/superpowers/specs/2026-08-18-chat-export-design.md`

## Global Constraints

- 包名空间: `cc.ioctl.export` 和 `cc.ioctl.fragment`
- JSON 库: 使用 `org.json.JSONObject` / `org.json.JSONArray`
- 线程: 使用 `io.github.qauxv.util.SyncUtils.async()` 和 `SyncUtils.runOnUiThread()`
- Toast: 使用 `io.github.qauxv.util.Toasts`
- Fragment 基类: `io.github.qauxv.fragment.BaseRootLayoutFragment`
- UI 入口注册: `@UiItemAgentEntry` 注解 + `CommonClickableStaticFunctionItem` 基类
- 位置: `FunctionEntryRouter.Locations.Auxiliary.MESSAGE_CATEGORY`
- 仅支持 NTQQ: 需检查 `RelationNTUinAndUidApi.isAvailable()`

---

## File Structure

| 文件 | 职责 |
|------|------|
| `app/src/main/java/cc/ioctl/export/ChatExportConfig.kt` | 导出配置数据类 |
| `app/src/main/java/cc/ioctl/export/MessageJsonConverter.kt` | MsgRecord → JSONObject 转换器 |
| `app/src/main/java/cc/ioctl/export/ChatExportNotificationHelper.kt` | 通知进度管理 |
| `app/src/main/java/cc/ioctl/export/ChatExportSession.kt` | 导出会话协调器 |
| `app/src/main/java/cc/ioctl/fragment/ChatExportSelectFragment.kt` | 聊天选择列表 Fragment |
| `app/src/main/java/cc/ioctl/fragment/ChatExportConfigFragment.kt` | 导出配置界面 Fragment |
| `app/src/main/java/cc/ioctl/export/ChatExportEntry.kt` | UI 入口注册 |

---

### Task 1: 导出配置数据类

**Files:**
- Create: `app/src/main/java/cc/ioctl/export/ChatExportConfig.kt`

**Interfaces:**
- Produces: `ChatExportConfig`, `ChatConversationInfo`, `TimeRangePreset`

- [ ] **Step 1: 创建数据类文件**

```kotlin
package cc.ioctl.export

import io.github.qauxv.bridge.kernelcompat.ContactCompat

enum class TimeRangePreset(val displayName: String) {
    ALL("全部时间"),
    LAST_7_DAYS("最近7天"),
    LAST_30_DAYS("最近30天"),
    LAST_90_DAYS("最近90天"),
    CUSTOM("自定义")
}

data class ChatConversationInfo(
    val chatType: Int,
    val peerUid: String,
    val peerUin: Long,
    val peerName: String,
    val isSelected: Boolean = false
)

data class ChatExportConfig(
    val conversations: List<ChatConversationInfo>,
    val timeRangePreset: TimeRangePreset = TimeRangePreset.ALL,
    val customStartTime: Long = 0,
    val customEndTime: Long = 0,
    val includeBinaryFilePath: Boolean = false
) {
    fun getStartTimeSeconds(): Long {
        return when (timeRangePreset) {
            TimeRangePreset.ALL -> 0
            TimeRangePreset.LAST_7_DAYS -> System.currentTimeMillis() / 1000 - 7 * 24 * 3600
            TimeRangePreset.LAST_30_DAYS -> System.currentTimeMillis() / 1000 - 30L * 24 * 3600
            TimeRangePreset.LAST_90_DAYS -> System.currentTimeMillis() / 1000 - 90L * 24 * 3600
            TimeRangePreset.CUSTOM -> customStartTime / 1000
        }
    }

    fun getEndTimeSeconds(): Long {
        return when (timeRangePreset) {
            TimeRangePreset.ALL -> Long.MAX_VALUE
            TimeRangePreset.LAST_7_DAYS,
            TimeRangePreset.LAST_30_DAYS,
            TimeRangePreset.LAST_90_DAYS -> System.currentTimeMillis() / 1000
            TimeRangePreset.CUSTOM -> customEndTime / 1000
        }
    }

    fun getSelectedConversations(): List<ChatConversationInfo> {
        return conversations.filter { it.isSelected }
    }

    fun toContactCompat(info: ChatConversationInfo): ContactCompat {
        return ContactCompat(info.chatType, info.peerUid, "")
    }
}
```

- [ ] **Step 2: 验证编译**

Run: `./gradlew :app:compileDebugKotlin`
Expected: 编译成功

- [ ] **Step 3: Commit**

```bash
git add app/src/main/java/cc/ioctl/export/ChatExportConfig.kt
git commit -m "feat(export): add ChatExportConfig data classes"
```

---

### Task 2: MessageJsonConverter — 核心结构与前6种元素

**Files:**
- Create: `app/src/main/java/cc/ioctl/export/MessageJsonConverter.kt`

**Interfaces:**
- Consumes: `MsgRecord`, `MsgElement` 及子元素类型
- Produces: `MessageJsonConverter` object，方法 `convertMsgRecord(msg, includeBinary): JSONObject`

**Note:** 文件较大，分两个 Task。本 Task 实现 MsgRecord 核心 + Text/Pic/Ptt/File/Video/Reply 元素。Task 3 补充剩余元素（Face/GrayTip/Ark/Markdown/MarketFace/StructMsg/InlineKeyboard/Wallet/LiveGift/MultiForward/StructLongMsg/Giphy/TextGift/Calendar/ShareLocation/FaceBubble/Tofu/YoloGame/AVRecord）。

- [ ] **Step 1: 创建转换器文件**

```kotlin
package cc.ioctl.export

import android.util.Base64
import com.tencent.qqnt.kernel.nativeinterface.*
import org.json.JSONArray
import org.json.JSONObject

object MessageJsonConverter {

    private val MSG_TYPE_MAP = mapOf(
        0 to "UNKNOWN", 1 to "NULL", 2 to "MIX", 3 to "FILE", 4 to "STRUCT",
        5 to "GRAY_TIPS", 6 to "PTT", 7 to "VIDEO", 8 to "MULTI_MSG_FORWARD",
        9 to "REPLY", 10 to "WALLET", 11 to "ARK_STRUCT", 12 to "STRUCT_LONG_MSG",
        13 to "GIPHY", 14 to "GIFT", 15 to "TEXT_GIFT", 17 to "MARKET_FACE",
        19 to "AV_RECORD", 21 to "ONLINE_FILE", 24 to "FACE_BUBBLE", 25 to "SHARE_LOCATION"
    )

    private val ELEM_TYPE_MAP = mapOf(
        1 to "TEXT", 2 to "PIC", 3 to "FILE", 4 to "PTT", 5 to "VIDEO",
        6 to "FACE", 7 to "REPLY", 8 to "GRAY_TIP", 9 to "WALLET",
        10 to "ARK_STRUCT", 11 to "MARKET_FACE", 12 to "LIVE_GIFT",
        13 to "STRUCT_LONG_MSG", 14 to "MARKDOWN", 15 to "GIPHY",
        16 to "MULTI_FORWARD", 17 to "INLINE_KEYBOARD", 18 to "IN_TEXT_GIFT",
        19 to "CALENDAR", 20 to "YOLO_GAME_RESULT", 21 to "AV_RECORD",
        22 to "FEED", 23 to "ONLINE_FILE", 25 to "ACTIVITY", 26 to "TOFU",
        27 to "FACE_BUBBLE", 28 to "SHARE_LOCATION", 29 to "TASK_TOP_MSG"
    )

    private val CHAT_TYPE_MAP = mapOf(
        0 to "UNKNOWN", 1 to "C2C", 2 to "GROUP", 3 to "DISC", 4 to "GUILD"
    )

    fun convertMsgRecord(msg: MsgRecord, includeBinary: Boolean): JSONObject {
        val json = JSONObject()
        json.put("msgId", msg.msgId)
        json.put("msgRandom", msg.msgRandom)
        json.put("msgSeq", msg.msgSeq)
        json.put("cntSeq", msg.cntSeq)
        json.put("msgTime", msg.msgTime)
        json.put("timeStamp", msg.timeStamp)
        json.put("msgType", msg.msgType)
        json.put("msgTypeStr", MSG_TYPE_MAP[msg.msgType] ?: "UNKNOWN")
        json.put("subMsgType", msg.subMsgType)
        json.put("chatType", msg.chatType)
        json.put("chatTypeStr", CHAT_TYPE_MAP[msg.chatType] ?: "UNKNOWN")
        json.put("sendType", msg.sendType)
        json.put("sendStatus", msg.sendStatus)
        json.put("senderUid", msg.senderUid ?: "")
        json.put("senderUin", msg.senderUin)
        json.put("peerUid", msg.peerUid ?: "")
        json.put("peerUin", msg.peerUin)
        json.put("peerName", msg.peerName ?: "")
        json.put("sendNickName", msg.sendNickName ?: "")
        json.put("sendMemberName", msg.sendMemberName ?: "")
        json.put("sendRemarkName", msg.sendRemarkName ?: "")
        json.put("atType", msg.atType)
        json.put("roleType", msg.roleType)
        json.put("nameType", msg.nameType)
        json.put("recallTime", msg.recallTime)
        json.put("isOnlineMsg", msg.isOnlineMsg)
        json.put("isImportMsg", msg.isImportMsg)
        json.put("commentCnt", msg.commentCnt)
        json.put("fromAppid", msg.fromAppid)
        json.put("fromUid", msg.fromUid)
        json.put("clientSeq", msg.clientSeq)
        json.put("avatarFlag", msg.avatarFlag)
        json.put("categoryManage", msg.categoryManage)
        json.put("guildId", msg.guildId ?: "")
        json.put("guildName", msg.guildName ?: "")
        json.put("channelId", msg.channelId ?: "")
        json.put("channelName", msg.channelName ?: "")
        json.put("guildCode", msg.guildCode)
        json.put("roleId", msg.roleId)
        json.put("directMsgFlag", msg.directMsgFlag)
        json.put("editable", msg.editable)
        json.put("feedId", msg.feedId ?: "")
        if (msg.fileGroupSize != null) json.put("fileGroupSize", msg.fileGroupSize as Int)

        val emojiLikes = msg.emojiLikesList
        if (emojiLikes != null && emojiLikes.isNotEmpty()) {
            val arr = JSONArray()
            for (e in emojiLikes) { arr.put(convertEmojiLikes(e)) }
            json.put("emojiLikesList", arr)
        } else {
            json.put("emojiLikesList", JSONArray())
        }

        val elements = msg.elements
        if (elements != null) {
            val elemArr = JSONArray()
            for (elem in elements) { elemArr.put(convertElement(elem, includeBinary)) }
            json.put("elements", elemArr)
        } else {
            json.put("elements", JSONArray())
        }

        if (includeBinary) {
            msg.msgMeta?.takeIf { it.isNotEmpty() }?.let {
                json.put("msgMeta", Base64.encodeToString(it, Base64.NO_WRAP))
            }
            msg.generalFlags?.takeIf { it.isNotEmpty() }?.let {
                json.put("generalFlags", Base64.encodeToString(it, Base64.NO_WRAP))
            }
            msg.extInfoForUI?.takeIf { it.isNotEmpty() }?.let {
                json.put("extInfoForUI", Base64.encodeToString(it, Base64.NO_WRAP))
            }
        }

        msg.anonymousExtInfo?.let { json.put("anonymousExtInfo", convertAnonymousExtInfo(it)) }
        msg.foldingInfo?.let { json.put("foldingInfo", convertFoldingInfo(it)) }
        msg.freqLimitInfo?.let { json.put("freqLimitInfo", convertFreqLimitInfo(it)) }
        return json
    }

    private fun convertEmojiLikes(e: MsgEmojiLikes): JSONObject {
        val json = JSONObject()
        json.put("emojiId", e.emojiId ?: "")
        json.put("emojiType", e.emojiType)
        json.put("isClicked", e.isClicked)
        json.put("likesCnt", e.likesCnt)
        return json
    }

    private fun convertAnonymousExtInfo(info: AnonymousExtInfo): JSONObject {
        val json = JSONObject()
        json.put("anonymousFlag", info.anonymousFlag)
        info.anonymousId?.takeIf { it.isNotEmpty() }?.let {
            json.put("anonymousId", Base64.encodeToString(it, Base64.NO_WRAP))
        }
        json.put("anonymousNick", info.anonymousNick ?: "")
        json.put("bubbleId", info.bubbleId)
        json.put("expireTime", info.expireTime)
        json.put("headPicIndex", info.headPicIndex)
        json.put("rankColor", info.rankColor ?: "")
        return json
    }

    private fun convertFoldingInfo(info: FoldingInfo): JSONObject {
        val json = JSONObject()
        json.put("beatType", info.beatType?.toString() ?: "")
        json.put("greyPrompt", info.greyPrompt ?: "")
        json.put("toast", info.toast ?: "")
        return json
    }

    private fun convertFreqLimitInfo(info: FreqLimitInfo): JSONObject {
        val json = JSONObject()
        json.put("isLimited", info.isLimited)
        json.put("leftCount", info.leftCount)
        json.put("limitTimestamp", info.limitTimestamp)
        return json
    }

    private fun convertElement(elem: MsgElement, includeBinary: Boolean): JSONObject {
        val json = JSONObject()
        json.put("elementType", elem.elementType)
        json.put("elementTypeStr", ELEM_TYPE_MAP[elem.elementType] ?: "UNKNOWN")
        json.put("elementId", elem.elementId)
        when (elem.elementType) {
            1 -> elem.textElement?.let { json.put("textElement", convertTextElement(it)) }
            2 -> elem.picElement?.let { json.put("picElement", convertPicElement(it, includeBinary)) }
            3 -> elem.fileElement?.let { json.put("fileElement", convertFileElement(it, includeBinary)) }
            4 -> elem.pttElement?.let { json.put("pttElement", convertPttElement(it, includeBinary)) }
            5 -> elem.videoElement?.let { json.put("videoElement", convertVideoElement(it, includeBinary)) }
            6 -> elem.faceElement?.let { json.put("faceElement", convertFaceElement(it)) }
            7 -> elem.replyElement?.let { json.put("replyElement", convertReplyElement(it)) }
            8 -> elem.grayTipElement?.let { json.put("grayTipElement", convertGrayTipElement(it)) }
            9 -> elem.walletElement?.let { json.put("walletElement", convertWalletElement(it)) }
            10 -> elem.arkElement?.let { json.put("arkElement", convertArkElement(it)) }
            11 -> elem.marketFaceElement?.let { json.put("marketFaceElement", convertMarketFaceElement(it)) }
            12 -> elem.liveGiftElement?.let { json.put("liveGiftElement", convertLiveGiftElement(it)) }
            13 -> elem.structLongMsgElement?.let { json.put("structLongMsgElement", convertStructLongMsgElement(it)) }
            14 -> elem.markdownElement?.let { json.put("markdownElement", convertMarkdownElement(it)) }
            15 -> elem.giphyElement?.let { json.put("giphyElement", convertGiphyElement(it)) }
            16 -> elem.multiForwardMsgElement?.let { json.put("multiForwardMsgElement", convertMultiForwardMsgElement(it)) }
            17 -> elem.inlineKeyboardElement?.let { json.put("inlineKeyboardElement", convertInlineKeyboardElement(it)) }
            18 -> elem.textGiftElement?.let { json.put("textGiftElement", convertTextGiftElement(it)) }
            19 -> elem.calendarElement?.let { json.put("calendarElement", convertCalendarElement(it)) }
            20 -> elem.yoloGameResultElement?.let { json.put("yoloGameResultElement", convertYoloGameResultElement(it)) }
            21 -> elem.avRecordElement?.let { json.put("avRecordElement", convertAVRecordElement(it)) }
            22 -> elem.structMsgElement?.let { json.put("structMsgElement", convertStructMsgElement(it)) }
            26 -> elem.tofuRecordElement?.let { json.put("tofuRecordElement", convertTofuRecordElement(it)) }
            27 -> elem.faceBubbleElement?.let { json.put("faceBubbleElement", convertFaceBubbleElement(it)) }
            28 -> elem.shareLocationElement?.let { json.put("shareLocationElement", convertShareLocationElement(it)) }
        }
        return json
    }

    fun convertTextElement(e: TextElement): JSONObject {
        val json = JSONObject()
        json.put("content", e.content ?: "")
        json.put("atType", e.atType)
        json.put("atUid", e.atUid)
        json.put("atNtUid", e.atNtUid)
        json.put("atTinyId", e.atTinyId)
        json.put("atRoleId", e.atRoleId)
        json.put("atRoleName", e.atRoleName)
        json.put("atRoleColor", e.atRoleColor)
        json.put("atChannelId", e.atChannelId)
        json.put("subElementType", e.subElementType)
        json.put("needNotify", e.needNotify)
        e.linkInfo?.let { json.put("linkInfo", convertLinkInfo(it)) }
        return json
    }

    private fun convertLinkInfo(info: LinkInfo): JSONObject {
        val json = JSONObject()
        json.put("icon", info.icon ?: "")
        json.put("title", info.title ?: "")
        json.put("tencentDocType", info.tencentDocType)
        return json
    }

    fun convertPicElement(e: PicElement, includeBinary: Boolean): JSONObject {
        val json = JSONObject()
        json.put("fileName", e.fileName ?: "")
        json.put("fileSize", e.fileSize)
        json.put("fileUuid", e.fileUuid ?: "")
        json.put("fileSubId", e.fileSubId ?: "")
        json.put("fileBizId", e.fileBizId)
        json.put("md5HexStr", e.md5HexStr ?: "")
        json.put("picWidth", e.picWidth)
        json.put("picHeight", e.picHeight)
        json.put("picType", e.picType)
        json.put("picSubType", e.picSubType)
        json.put("original", e.original)
        json.put("isFlashPic", e.isFlashPic)
        json.put("originImageMd5", e.originImageMd5 ?: "")
        json.put("originImageUrl", e.originImageUrl)
        json.put("sourcePath", e.sourcePath ?: "")
        json.put("summary", e.summary ?: "")
        json.put("thumbFileSize", e.thumbFileSize)
        json.put("transferStatus", e.transferStatus)
        json.put("progress", e.progress)
        json.put("invalidState", e.invalidState)
        json.put("downloadIndex", e.downloadIndex ?: "")
        json.put("emojiFrom", e.emojiFrom)
        if (includeBinary) {
            e.thumbPath?.let { tp ->
                val tpJson = JSONObject()
                for ((k, v) in tp) { tpJson.put(k.toString(), v ?: "") }
                json.put("thumbPath", tpJson)
            }
        }
        return json
    }

    fun convertPttElement(e: PttElement, includeBinary: Boolean): JSONObject {
        val json = JSONObject()
        json.put("fileName", e.fileName ?: "")
        json.put("fileSize", e.fileSize)
        json.put("fileUuid", e.fileUuid ?: "")
        json.put("fileSubId", e.fileSubId ?: "")
        json.put("fileBizId", e.fileBizId)
        json.put("fileId", e.fileId)
        json.put("md5HexStr", e.md5HexStr ?: "")
        json.put("duration", e.duration)
        json.put("formatType", e.formatType)
        json.put("voiceType", e.voiceType)
        json.put("voiceChangeType", e.voiceChangeType)
        json.put("autoConvertText", e.autoConvertText)
        json.put("canConvert2Text", e.canConvert2Text)
        json.put("text", e.text ?: "")
        json.put("playState", e.playState)
        json.put("progress", e.progress)
        json.put("transferStatus", e.transferStatus)
        json.put("translateStatus", e.translateStatus)
        json.put("invalidState", e.invalidState)
        if (includeBinary) { json.put("filePath", e.filePath ?: "") }
        return json
    }

    fun convertFileElement(e: FileElement, includeBinary: Boolean): JSONObject {
        val json = JSONObject()
        json.put("fileName", e.fileName ?: "")
        json.put("fileSize", e.fileSize)
        json.put("fileUuid", e.fileUuid ?: "")
        json.put("fileSubId", e.fileSubId ?: "")
        json.put("fileBizId", e.fileBizId)
        json.put("fileMd5", e.fileMd5 ?: "")
        json.put("file10MMd5", e.file10MMd5 ?: "")
        json.put("fileSha", e.fileSha ?: "")
        json.put("fileSha3", e.fileSha3 ?: "")
        json.put("fileTransType", e.fileTransType)
        json.put("fileGroupIndex", e.fileGroupIndex)
        json.put("folderId", e.folderId ?: "")
        json.put("subElementType", e.subElementType)
        json.put("thumbFileSize", e.thumbFileSize)
        json.put("thumbMd5", e.thumbMd5 ?: "")
        json.put("picWidth", e.picWidth)
        json.put("picHeight", e.picHeight)
        json.put("videoDuration", e.videoDuration)
        json.put("progress", e.progress)
        json.put("transferStatus", e.transferStatus)
        json.put("invalidState", e.invalidState)
        json.put("expireTime", e.expireTime)
        if (includeBinary) {
            json.put("filePath", e.filePath ?: "")
            e.picThumbPath?.let { tp ->
                val tpJson = JSONObject()
                for ((k, v) in tp) { tpJson.put(k.toString(), v ?: "") }
                json.put("picThumbPath", tpJson)
            }
        }
        return json
    }

    fun convertVideoElement(e: VideoElement, includeBinary: Boolean): JSONObject {
        val json = JSONObject()
        json.put("fileName", e.fileName ?: "")
        json.put("fileSize", e.fileSize)
        json.put("fileUuid", e.fileUuid ?: "")
        json.put("fileSubId", e.fileSubId ?: "")
        json.put("fileBizId", e.fileBizId)
        json.put("fileTime", e.fileTime)
        json.put("fileFormat", e.fileFormat)
        json.put("busiType", e.busiType)
        json.put("subBusiType", e.subBusiType)
        json.put("videoMd5", e.videoMd5 ?: "")
        json.put("originVideoMd5", e.originVideoMd5 ?: "")
        json.put("thumbMd5", e.thumbMd5 ?: "")
        json.put("thumbWidth", e.thumbWidth)
        json.put("thumbHeight", e.thumbHeight)
        json.put("thumbSize", e.thumbSize)
        json.put("progress", e.progress)
        json.put("transferStatus", e.transferStatus)
        json.put("invalidState", e.invalidState)
        if (includeBinary) {
            json.put("filePath", e.filePath ?: "")
            e.thumbPath?.let { tp ->
                val tpJson = JSONObject()
                for ((k, v) in tp) { tpJson.put(k.toString(), v ?: "") }
                json.put("thumbPath", tpJson)
            }
        }
        return json
    }

    fun convertReplyElement(e: ReplyElement): JSONObject {
        val json = JSONObject()
        json.put("replayMsgId", e.replayMsgId)
        json.put("replyMsgClientSeq", e.replyMsgClientSeq)
        json.put("replayMsgSeq", e.replayMsgSeq)
        json.put("replayMsgRootMsgId", e.replayMsgRootMsgId)
        json.put("replayMsgRootSeq", e.replayMsgRootSeq)
        json.put("replayMsgRootCommentCnt", e.replayMsgRootCommentCnt)
        json.put("replyMsgTime", e.replyMsgTime)
        json.put("replyMsgRevokeType", e.replyMsgRevokeType)
        json.put("originalMsgState", e.originalMsgState)
        json.put("senderUid", e.senderUid)
        json.put("senderUidStr", e.senderUidStr ?: "")
        json.put("sourceMsgExpired", e.sourceMsgExpired)
        json.put("sourceMsgIsIncPic", e.sourceMsgIsIncPic)
        json.put("sourceMsgText", e.sourceMsgText ?: "")
        json.put("sourceMsgIdInRecords", e.sourceMsgIdInRecords)
        json.put("anonymousNickName", e.anonymousNickName ?: "")
        return json
    }

    // === 以下方法在 Task 3 实现 ===
    fun convertFaceElement(e: FaceElement): JSONObject = TODO("Task 3")
    fun convertGrayTipElement(e: GrayTipElement): JSONObject = TODO("Task 3")
    fun convertArkElement(e: ArkElement): JSONObject = TODO("Task 3")
    fun convertMarkdownElement(e: MarkdownElement): JSONObject = TODO("Task 3")
    fun convertMarketFaceElement(e: MarketFaceElement): JSONObject = TODO("Task 3")
    fun convertStructMsgElement(e: StructMsgElement): JSONObject = TODO("Task 3")
    fun convertInlineKeyboardElement(e: InlineKeyboardElement): JSONObject = TODO("Task 3")
    fun convertWalletElement(e: WalletElement): JSONObject = TODO("Task 3")
    fun convertLiveGiftElement(e: LiveGiftElement): JSONObject = TODO("Task 3")
    fun convertMultiForwardMsgElement(e: MultiForwardMsgElement): JSONObject = TODO("Task 3")
    fun convertStructLongMsgElement(e: StructLongMsgElement): JSONObject = TODO("Task 3")
    fun convertGiphyElement(e: GiphyElement): JSONObject = TODO("Task 3")
    fun convertTextGiftElement(e: TextGiftElement): JSONObject = TODO("Task 3")
    fun convertCalendarElement(e: CalendarElement): JSONObject = TODO("Task 3")
    fun convertShareLocationElement(e: ShareLocationElement): JSONObject = TODO("Task 3")
    fun convertFaceBubbleElement(e: FaceBubbleElement): JSONObject = TODO("Task 3")
    fun convertTofuRecordElement(e: TofuRecordElement): JSONObject = TODO("Task 3")
    fun convertYoloGameResultElement(e: YoloGameResultElement): JSONObject = TODO("Task 3")
    fun convertAVRecordElement(e: AVRecordElement): JSONObject = TODO("Task 3")
}
```

- [ ] **Step 2: 验证编译**

Run: `./gradlew :app:compileDebugKotlin`
Expected: 编译成功

- [ ] **Step 3: Commit**

```bash
git add app/src/main/java/cc/ioctl/export/MessageJsonConverter.kt
git commit -m "feat(export): add MessageJsonConverter core + text/pic/ptt/file/video/reply"
```

---

### Task 3: MessageJsonConverter — 剩余元素转换器

**Files:**
- Modify: `app/src/main/java/cc/ioctl/export/MessageJsonConverter.kt`

**Interfaces:**
- Produces: 完整的 `MessageJsonConverter` object

- [ ] **Step 1: 替换所有 TODO 方法为完整实现**

将文件中 `// === 以下方法在 Task 3 实现 ===` 之后的所有 `TODO("Task 3")` 方法替换为：

```kotlin
    fun convertFaceElement(e: FaceElement): JSONObject {
        val json = JSONObject()
        json.put("faceIndex", e.faceIndex)
        json.put("faceText", e.faceText ?: "")
        json.put("faceType", e.faceType)
        json.put("imageType", e.imageType)
        json.put("msgType", e.msgType)
        json.put("packId", e.packId ?: "")
        json.put("stickerId", e.stickerId ?: "")
        json.put("stickerType", e.stickerType)
        json.put("sourceType", e.sourceType)
        json.put("pokeType", e.pokeType)
        json.put("pokeFlag", e.pokeFlag)
        json.put("pokeStrength", e.pokeStrength)
        json.put("doubleHit", e.doubleHit)
        json.put("faceBubbleCount", e.faceBubbleCount)
        json.put("randomType", e.randomType)
        json.put("oldVersionStr", e.oldVersionStr ?: "")
        json.put("resultId", e.resultId ?: "")
        json.put("spokeSummary", e.spokeSummary ?: "")
        json.put("surpriseId", e.surpriseId ?: "")
        json.put("vaspokeId", e.vaspokeId)
        json.put("vaspokeName", e.vaspokeName ?: "")
        json.put("vaspokeMinver", e.vaspokeMinver ?: "")
        return json
    }

    fun convertGrayTipElement(e: GrayTipElement): JSONObject {
        val json = JSONObject()
        json.put("subElementType", e.subElementType)
        e.revokeElement?.let { rev ->
            val r = JSONObject()
            r.put("operatorUid", rev.operatorUid ?: "")
            r.put("operatorTinyId", rev.operatorTinyId)
            r.put("operatorNick", rev.operatorNick ?: "")
            r.put("operatorRemark", rev.operatorRemark ?: "")
            r.put("operatorMemRemark", rev.operatorMemRemark ?: "")
            r.put("operatorRole", rev.operatorRole)
            r.put("isSelfOperate", rev.isSelfOperate)
            r.put("origMsgSenderUid", rev.origMsgSenderUid ?: "")
            r.put("wording", rev.wording ?: "")
            json.put("revokeElement", r)
        }
        e.jsonGrayTipElement?.let { jge ->
            val r = JSONObject()
            r.put("busiId", jge.busiId)
            r.put("isServer", jge.isServer)
            r.put("jsonStr", jge.jsonStr ?: "")
            r.put("recentAbstract", jge.recentAbstract ?: "")
            json.put("jsonGrayTipElement", r)
        }
        e.localGrayTipElement?.let { lgte ->
            val r = JSONObject()
            r.put("type", lgte.type)
            r.put("extraJson", lgte.extraJson ?: "")
            json.put("localGrayTipElement", r)
        }
        e.aioOpGrayTipElement?.let { aio ->
            val r = JSONObject()
            r.put("operateType", aio.operateType)
            r.put("peerUid", aio.peerUid ?: "")
            r.put("fromGrpCodeOfTmpChat", aio.fromGrpCodeOfTmpChat ?: "")
            json.put("aioOpGrayTipElement", r)
        }
        e.blockGrayTipElement?.let { blk ->
            val r = JSONObject()
            r.put("peerUid", blk.peerUid ?: "")
            r.put("isBuddy", blk.isBuddy)
            r.put("block", blk.block)
            json.put("blockGrayTipElement", r)
        }
        e.emojiReplyElement?.let { er ->
            val r = JSONObject()
            r.put("emojiId", er.emojiId)
            r.put("emojiType", er.emojiType)
            r.put("msgId", er.msgId)
            r.put("msgSeq", er.msgSeq)
            r.put("tinyId", er.tinyId)
            json.put("emojiReplyElement", r)
        }
        e.essenceElement?.let { ess ->
            val r = JSONObject()
            r.put("tinyId", ess.tinyId)
            r.put("msgSeq", ess.msgSeq)
            r.put("isSetEssence", ess.isSetEssence)
            json.put("essenceElement", r)
        }
        return json
    }

    fun convertArkElement(e: ArkElement): JSONObject {
        val json = JSONObject()
        json.put("bytesData", e.bytesData ?: "")
        json.put("subElementType", e.subElementType)
        e.linkInfo?.let { json.put("linkInfo", convertLinkInfo(it)) }
        return json
    }

    fun convertMarkdownElement(e: MarkdownElement): JSONObject {
        val json = JSONObject()
        json.put("content", e.content ?: "")
        return json
    }

    fun convertMarketFaceElement(e: MarketFaceElement): JSONObject {
        val json = JSONObject()
        json.put("faceName", e.faceName ?: "")
        json.put("itemType", e.itemType)
        json.put("subType", e.subType)
        json.put("mediaType", e.mediaType)
        json.put("faceInfo", e.faceInfo)
        json.put("emojiType", e.emojiType)
        json.put("emojiPackageId", e.emojiPackageId)
        json.put("imageWidth", e.imageWidth)
        json.put("imageHeight", e.imageHeight)
        json.put("startTime", e.startTime)
        json.put("endTime", e.endTime)
        json.put("hasIpProduct", e.hasIpProduct)
        json.put("sourceType", e.sourceType)
        json.put("sourceName", e.sourceName ?: "")
        json.put("sourceTypeName", e.sourceTypeName ?: "")
        json.put("sourceJumpUrl", e.sourceJumpUrl ?: "")
        json.put("backColor", e.backColor ?: "")
        json.put("volumeColor", e.volumeColor ?: "")
        json.put("staticFacePath", e.staticFacePath ?: "")
        json.put("dynamicFacePath", e.dynamicFacePath ?: "")
        return json
    }

    fun convertStructMsgElement(e: StructMsgElement): JSONObject {
        val json = JSONObject()
        json.put("xmlContent", e.xmlContent ?: "")
        return json
    }

    fun convertInlineKeyboardElement(e: InlineKeyboardElement): JSONObject {
        val json = JSONObject()
        json.put("botAppid", e.botAppid)
        e.rows?.let { rows ->
            val arr = JSONArray()
            for (row in rows) { arr.put(row.toString()) }
            json.put("rows", arr)
        }
        return json
    }

    fun convertWalletElement(e: WalletElement): JSONObject {
        val json = JSONObject()
        json.put("channelId", e.channelId)
        json.put("confType", e.confType)
        json.put("envelopeId", e.envelopeId)
        json.put("grabState", e.grabState)
        json.put("grabbedAmount", e.grabbedAmount)
        json.put("msgFrom", e.msgFrom)
        json.put("msgPriority", e.msgPriority)
        json.put("msgType", e.msgType)
        json.put("name", e.name ?: "")
        json.put("redChannel", e.redChannel)
        json.put("redType", e.redType)
        json.put("resend", e.resend)
        json.put("sendUin", e.sendUin)
        json.put("sessiontype", e.sessiontype)
        json.put("templateId", e.templateId)
        return json
    }

    fun convertLiveGiftElement(e: LiveGiftElement): JSONObject {
        val json = JSONObject()
        json.put("kStrGiftName", e.kStrGiftName ?: "")
        json.put("kStrReceiverTinyId", e.kStrReceiverTinyId ?: "")
        json.put("kUInt64GiftId", e.kUInt64GiftId)
        json.put("kUInt64GiftNum", e.kUInt64GiftNum)
        return json
    }

    fun convertMultiForwardMsgElement(e: MultiForwardMsgElement): JSONObject {
        val json = JSONObject()
        json.put("fileName", e.fileName ?: "")
        json.put("resId", e.resId ?: "")
        json.put("xmlContent", e.xmlContent ?: "")
        return json
    }

    fun convertStructLongMsgElement(e: StructLongMsgElement): JSONObject {
        val json = JSONObject()
        json.put("resId", e.resId ?: "")
        json.put("xmlContent", e.xmlContent ?: "")
        return json
    }

    fun convertGiphyElement(e: GiphyElement): JSONObject {
        val json = JSONObject()
        json.put("id", e.id ?: "")
        json.put("width", e.width)
        json.put("height", e.height)
        json.put("isClip", e.isClip)
        return json
    }

    fun convertTextGiftElement(e: TextGiftElement): JSONObject {
        val json = JSONObject()
        json.put("bgImageUrl", e.bgImageUrl ?: "")
        json.put("charmValue", e.charmValue)
        json.put("giftId", e.giftId)
        json.put("giftName", e.giftName ?: "")
        json.put("level", e.level)
        json.put("needPlayAnimation", e.needPlayAnimation)
        json.put("orderId", e.orderId ?: "")
        json.put("paddingTop", e.paddingTop ?: "")
        json.put("price", e.price)
        json.put("receiverNick", e.receiverNick ?: "")
        json.put("receiverUin", e.receiverUin)
        json.put("sendType", e.sendType)
        json.put("senderNick", e.senderNick ?: "")
        json.put("senderUin", e.senderUin)
        json.put("tianquanId", e.tianquanId)
        return json
    }

    fun convertCalendarElement(e: CalendarElement): JSONObject {
        val json = JSONObject()
        json.put("expireTimeMs", e.expireTimeMs)
        json.put("msg", e.msg ?: "")
        json.put("schema", e.schema ?: "")
        json.put("schemaType", e.schemaType)
        json.put("summary", e.summary ?: "")
        return json
    }

    fun convertShareLocationElement(e: ShareLocationElement): JSONObject {
        val json = JSONObject()
        json.put("ext", e.ext ?: "")
        json.put("text", e.text ?: "")
        return json
    }

    fun convertFaceBubbleElement(e: FaceBubbleElement): JSONObject {
        val json = JSONObject()
        json.put("content", e.content ?: "")
        json.put("faceCount", e.faceCount)
        json.put("faceFlag", e.faceFlag)
        json.put("faceSummary", e.faceSummary ?: "")
        json.put("faceType", e.faceType)
        json.put("oldVersionStr", e.oldVersionStr ?: "")
        json.put("others", e.others ?: "")
        json.put("yellowFaceInfo", e.yellowFaceInfo?.toString() ?: "")
        return json
    }

    fun convertTofuRecordElement(e: TofuRecordElement): JSONObject {
        val json = JSONObject()
        json.put("background", e.background ?: "")
        json.put("beancurstyle", e.beancurstyle)
        json.put("busiExtra", e.busiExtra ?: "")
        json.put("busiid", e.busiid)
        json.put("busiuuid", e.busiuuid ?: "")
        json.put("dependedmsgid", e.dependedmsgid)
        json.put("icon", e.icon ?: "")
        json.put("msgtime", e.msgtime)
        json.put("onscreennotify", e.onscreennotify)
        json.put("type", e.type)
        json.put("updateTime", e.updateTime)
        return json
    }

    fun convertYoloGameResultElement(e: YoloGameResultElement): JSONObject {
        val json = JSONObject()
        e.userInfo?.let { list ->
            val arr = JSONArray()
            for (u in list) { arr.put(u.toString()) }
            json.put("userInfo", arr)
        }
        return json
    }

    fun convertAVRecordElement(e: AVRecordElement): JSONObject {
        val json = JSONObject()
        json.put("extraType", e.extraType)
        json.put("hasRead", e.hasRead)
        json.put("mainType", e.mainType)
        json.put("text", e.text ?: "")
        json.put("time", e.time)
        json.put("type", e.type)
        return json
    }
```

- [ ] **Step 2: 验证编译**

Run: `./gradlew :app:compileDebugKotlin`
Expected: 编译成功，无 TODO 残留

- [ ] **Step 3: Commit**

```bash
git add app/src/main/java/cc/ioctl/export/MessageJsonConverter.kt
git commit -m "feat(export): add remaining element converters to MessageJsonConverter"
```

---

### Task 4: 通知进度管理 Helper

**Files:**
- Create: `app/src/main/java/cc/ioctl/export/ChatExportNotificationHelper.kt`

**Interfaces:**
- Produces: `ChatExportNotificationHelper` class

- [ ] **Step 1: 创建通知 Helper**

```kotlin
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
```

- [ ] **Step 2: 验证编译**

Run: `./gradlew :app:compileDebugKotlin`
Expected: 编译成功

- [ ] **Step 3: Commit**

```bash
git add app/src/main/java/cc/ioctl/export/ChatExportNotificationHelper.kt
git commit -m "feat(export): add ChatExportNotificationHelper"
```

---

### Task 5: 导出会话协调器

**Files:**
- Create: `app/src/main/java/cc/ioctl/export/ChatExportSession.kt`

**Interfaces:**
- Consumes: `ChatExportConfig`, `MessageJsonConverter`, `KernelMsgServiceCompat`, `ChatExportNotificationHelper`
- Produces: `ChatExportSession` class，方法 `startExport(config, uri)` 和 `cancel()`

- [ ] **Step 1: 创建导出会话协调器**

```kotlin
package cc.ioctl.export

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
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
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedWriter
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets

class ChatExportSession(private val context: Context) {

    private var notificationHelper: ChatExportNotificationHelper? = null
    @Volatile private var isCancelled = false

    fun startExport(config: ChatExportConfig, outputUri: Uri) {
        isCancelled = false
        notificationHelper = ChatExportNotificationHelper(context).also { it.isCancelled = false }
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

        val app = AppRuntimeHelper.getAppRuntime()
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
                        convJson.put("chatTypeStr", MessageJsonConverter.run {
                            CHAT_TYPE_MAP[conv.chatType] ?: "UNKNOWN"
                        })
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

    private val CHAT_TYPE_MAP = mapOf(
        0 to "UNKNOWN", 1 to "C2C", 2 to "GROUP", 3 to "DISC", 4 to "GUILD"
    )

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
```

- [ ] **Step 2: 验证编译**

Run: `./gradlew :app:compileDebugKotlin`
Expected: 编译成功

- [ ] **Step 3: Commit**

```bash
git add app/src/main/java/cc/ioctl/export/ChatExportSession.kt
git commit -m "feat(export): add ChatExportSession coordinator"
```

---

### Task 6: 聊天选择列表 Fragment

**Files:**
- Create: `app/src/main/java/cc/ioctl/fragment/ChatExportSelectFragment.kt`

**Interfaces:**
- Consumes: `TroopManagerHelper.getTroopInfoList()`, `ExfriendManager.getFriendsRemark()`, `RelationNTUinAndUidApi`
- Produces: `ChatExportSelectFragment` class，返回选中的 `ArrayList<ChatConversationInfo>`

- [ ] **Step 1: 创建聊天选择 Fragment**

```kotlin
package cc.ioctl.fragment

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import cc.ioctl.export.ChatConversationInfo
import cc.ioctl.util.ExfriendManager
import cc.ioctl.util.TroopManagerHelper
import io.github.qauxv.R
import io.github.qauxv.bridge.ntapi.ChatTypeConstants
import io.github.qauxv.bridge.ntapi.RelationNTUinAndUidApi
import io.github.qauxv.fragment.BaseRootLayoutFragment
import io.github.qauxv.util.Toasts
import java.util.concurrent.CopyOnWriteArrayList

class ChatExportSelectFragment : BaseRootLayoutFragment() {

    companion object {
        const val ARG_SELECTED = "selected_conversations"
    }

    private val allConversations = CopyOnWriteArrayList<ChatConversationInfo>()
    private val filteredConversations = mutableListOf<ChatConversationInfo>()
    private val selectedSet = mutableSetOf<String>() // key = chatType:peerUid
    private var currentTab = 0 // 0=all, 1=group, 2=friend
    private var searchQuery = ""
    private var adapter: ConversationAdapter? = null

    override fun doOnCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        title = "选择会话"

        // load selected from args
        arguments?.getStringArrayList(ARG_SELECTED)?.forEach { key ->
            selectedSet.add(key)
        }

        val ctx = inflater.context
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val mar = (12 * resources.displayMetrics.density).toInt()
            setPadding(mar, mar, mar, mar)
        }

        // Tab bar
        val tabBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val tabAll = TextView(ctx).apply {
            text = "全部"
            setPadding(24, 16, 24, 16)
            setOnClickListener { currentTab = 0; refreshList() }
            id = 0x7E10
        }
        val tabGroup = TextView(ctx).apply {
            text = "群聊"
            setPadding(24, 16, 24, 16)
            setOnClickListener { currentTab = 1; refreshList() }
            id = 0x7E11
        }
        val tabFriend = TextView(ctx).apply {
            text = "好友"
            setPadding(24, 16, 24, 16)
            setOnClickListener { currentTab = 2; refreshList() }
            id = 0x7E12
        }
        tabBar.addView(tabAll)
        tabBar.addView(tabGroup)
        tabBar.addView(tabFriend)
        root.addView(tabBar)

        // Search bar
        val searchBox = EditText(ctx).apply {
            hint = "搜索会话..."
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    searchQuery = s?.toString() ?: ""
                    refreshList()
                }
            })
        }
        root.addView(searchBox)

        // Select all button
        val selectAllBtn = TextView(ctx).apply {
            text = "全选/取消全选"
            setPadding(24, 16, 24, 16)
            setOnClickListener { toggleSelectAll() }
        }
        root.addView(selectAllBtn)

        // RecyclerView
        val recyclerView = RecyclerView(ctx).apply {
            layoutManager = LinearLayoutManager(ctx)
        }
        adapter = ConversationAdapter()
        recyclerView.adapter = adapter
        root.addView(recyclerView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))

        loadConversations()

        rootLayoutView = root
        return root
    }

    private fun loadConversations() {
        Thread {
            try {
                // Load groups
                val groups = TroopManagerHelper.getTroopInfoList()
                for (g in groups) {
                    val uin = g.troopuin?.toLongOrNull() ?: 0L
                    val key = "2:${g.troopuin}"
                    allConversations.add(ChatConversationInfo(
                        chatType = ChatTypeConstants.GROUP,
                        peerUid = g.troopuin ?: "",
                        peerUin = uin,
                        peerName = g.troopname ?: g.troopuin ?: "",
                        isSelected = selectedSet.contains(key)
                    ))
                }
            } catch (e: Exception) {
                io.github.qauxv.util.Log.e(e)
            }

            try {
                // Load friends
                val exm = ExfriendManager.getCurrent()
                val friends = exm.friendsRemark
                for (f in friends) {
                    val uin = f.uin
                    val uid = try { RelationNTUinAndUidApi.getUidFromUin(uin.toString()) } catch (e: Exception) { continue }
                    val key = "1:$uid"
                    allConversations.add(ChatConversationInfo(
                        chatType = ChatTypeConstants.C2C,
                        peerUid = uid,
                        peerUin = uin,
                        peerName = f.nick ?: f.uin.toString(),
                        isSelected = selectedSet.contains(key)
                    ))
                }
            } catch (e: Exception) {
                io.github.qauxv.util.Log.e(e)
            }

            activity?.runOnUiThread { refreshList() }
        }.start()
    }

    private fun refreshList() {
        filteredConversations.clear()
        for (c in allConversations) {
            if (currentTab == 1 && c.chatType != ChatTypeConstants.GROUP) continue
            if (currentTab == 2 && c.chatType != ChatTypeConstants.C2C) continue
            if (searchQuery.isNotEmpty() && !c.peerName.contains(searchQuery, true)) continue
            filteredConversations.add(c)
        }
        adapter?.notifyDataSetChanged()
    }

    private fun toggleSelectAll() {
        val allSelected = filteredConversations.all { selectedSet.contains("${it.chatType}:${it.peerUid}") }
        for (c in filteredConversations) {
            val key = "${c.chatType}:${c.peerUid}"
            if (allSelected) {
                selectedSet.remove(key)
            } else {
                selectedSet.add(key)
            }
        }
        adapter?.notifyDataSetChanged()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        // return selection result
        val result = ArrayList<String>()
        for (key in selectedSet) {
            val parts = key.split(":", limit = 2)
            if (parts.size == 2) {
                val chatType = parts[0].toInt()
                val peerUid = parts[1]
                val conv = allConversations.find { it.chatType == chatType && it.peerUid == peerUid }
                if (conv != null) {
                    result.add("${conv.chatType}|${conv.peerUid}|${conv.peerUin}|${conv.peerName}")
                }
            }
        }
        // pass back via target fragment or shared static
        ChatExportSelectFragment.selectedResult = result
    }

    inner class ConversationAdapter : RecyclerView.Adapter<ConversationAdapter.VH>() {
        inner class VH(val checkBox: CheckBox) : RecyclerView.ViewHolder(checkBox)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val cb = CheckBox(parent.context)
            cb.layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            return VH(cb)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val conv = filteredConversations[position]
            val typePrefix = if (conv.chatType == 2) "[群]" else "[好友]"
            holder.checkBox.text = "$typePrefix ${conv.peerName} (${conv.peerUin})"
            val key = "${conv.chatType}:${conv.peerUid}"
            holder.checkBox.setOnCheckedChangeListener(null)
            holder.checkBox.isChecked = selectedSet.contains(key)
            holder.checkBox.setOnCheckedChangeListener { _, isChecked ->
                if (isChecked) selectedSet.add(key) else selectedSet.remove(key)
            }
        }

        override fun getItemCount() = filteredConversations.size
    }

    companion object {
        @Volatile
        var selectedResult: ArrayList<String>? = null
    }
}
```

- [ ] **Step 2: 验证编译**

Run: `./gradlew :app:compileDebugKotlin`
Expected: 编译成功

- [ ] **Step 3: Commit**

```bash
git add app/src/main/java/cc/ioctl/fragment/ChatExportSelectFragment.kt
git commit -m "feat(export): add ChatExportSelectFragment for conversation selection"
```

---

### Task 7: 导出配置界面 Fragment

**Files:**
- Create: `app/src/main/java/cc/ioctl/fragment/ChatExportConfigFragment.kt`

**Interfaces:**
- Consumes: `ChatExportConfig`, `ChatExportSession`, `ChatExportSelectFragment`, `SafUtils`, `TroopManagerHelper`, `ExfriendManager`
- Produces: `ChatExportConfigFragment` class

- [ ] **Step 1: 创建导出配置 Fragment**

```kotlin
package cc.ioctl.fragment

import android.app.DatePickerDialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import cc.ioctl.export.ChatConversationInfo
import cc.ioctl.export.ChatExportConfig
import cc.ioctl.export.ChatExportSession
import cc.ioctl.export.TimeRangePreset
import cc.ioctl.util.ExfriendManager
import cc.ioctl.util.TroopManagerHelper
import io.github.qauxv.R
import io.github.qauxv.activity.SettingsUiFragmentHostActivity
import io.github.qauxv.bridge.ntapi.ChatTypeConstants
import io.github.qauxv.bridge.ntapi.RelationNTUinAndUidApi
import io.github.qauxv.fragment.BaseRootLayoutFragment
import io.github.qauxv.util.SafUtils
import io.github.qauxv.util.Toasts
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class ChatExportConfigFragment : BaseRootLayoutFragment() {

    private val selectedConversations = mutableListOf<ChatConversationInfo>()
    private var customStartTime: Long = 0
    private var customEndTime: Long = 0
    private var exportSession: ChatExportSession? = null

    private var tvSelectedSummary: TextView? = null
    private var radioGroupTime: RadioGroup? = null
    private var btnStartDate: Button? = null
    private var btnEndDate: Button? = null
    private var cbBinary: CheckBox? = null

    override fun doOnCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        title = "导出聊天记录"
        val ctx = inflater.context
        val firstTextColor = ResourcesCompat.getColor(ctx.resources, R.color.firstTextColor, ctx.theme)
        val mar = (12 * resources.displayMetrics.density).toInt()

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(mar, mar, mar, mar)
        }

        // NTQQ availability check
        if (!RelationNTUinAndUidApi.isAvailable()) {
            val tvWarn = TextView(ctx).apply {
                text = "当前 QQ 版本不支持 NTQQ 内核，无法使用此功能"
                setTextColor(0xFFFF0000.toInt())
                setPadding(0, mar, 0, mar)
            }
            root.addView(tvWarn)
            rootLayoutView = root
            return root
        }

        // 1. Conversation selection
        val tvConvLabel = TextView(ctx).apply {
            text = "已选会话"
            setTextColor(firstTextColor)
            textSize = 16f
        }
        root.addView(tvConvLabel)

        tvSelectedSummary = TextView(ctx).apply {
            text = "点击选择要导出的会话"
            setTextColor(firstTextColor)
            setPadding(0, mar / 2, 0, mar)
            setOnClickListener {
                ChatExportSelectFragment.selectedResult = null
                SettingsUiFragmentHostActivity.startFragmentWithContext(
                    requireActivity(),
                    ChatExportSelectFragment::class.java
                )
            }
        }
        root.addView(tvSelectedSummary)

        // 2. Time range
        val tvTimeLabel = TextView(ctx).apply {
            text = "时间范围"
            setTextColor(firstTextColor)
            textSize = 16f
        }
        root.addView(tvTimeLabel)

        radioGroupTime = RadioGroup(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        for (preset in TimeRangePreset.values()) {
            val rb = android.widget.RadioButton(ctx).apply {
                text = preset.displayName
                setTextColor(firstTextColor)
                id = preset.ordinal
            }
            radioGroupTime!!.addView(rb)
        }
        (radioGroupTime!!.getChildAt(0) as android.widget.RadioButton).isChecked = true
        root.addView(radioGroupTime!!)

        // Custom date pickers (hidden by default)
        val dateContainer = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
        }
        btnStartDate = Button(ctx).apply {
            text = "开始日期"
            setOnClickListener { showDatePicker(true) }
        }
        btnEndDate = Button(ctx).apply {
            text = "结束日期"
            setOnClickListener { showDatePicker(false) }
        }
        dateContainer.addView(btnStartDate)
        dateContainer.addView(btnEndDate)
        root.addView(dateContainer)

        radioGroupTime!!.setOnCheckedChangeListener { _, checkedId ->
            val visible = TimeRangePreset.values()[checkedId] == TimeRangePreset.CUSTOM
            dateContainer.visibility = if (visible) View.VISIBLE else View.GONE
        }

        // 3. Binary file paths
        cbBinary = CheckBox(ctx).apply {
            text = "导出二进制文件本地路径（图片/语音/视频等）"
            setTextColor(firstTextColor)
        }
        root.addView(cbBinary!!)

        // 4. Export button
        val btnExport = Button(ctx).apply {
            text = "开始导出"
            setOnClickListener { startExport() }
        }
        root.addView(btnExport)

        rootLayoutView = root
        return root
    }

    override fun onResume() {
        super.onResume()
        // load selection result from ChatExportSelectFragment
        val result = ChatExportSelectFragment.selectedResult
        if (result != null) {
            selectedConversations.clear()
            for (item in result) {
                val parts = item.split("|", limit = 4)
                if (parts.size == 4) {
                    selectedConversations.add(ChatConversationInfo(
                        chatType = parts[0].toInt(),
                        peerUid = parts[1],
                        peerUin = parts[2].toLongOrNull() ?: 0L,
                        peerName = parts[3],
                        isSelected = true
                    ))
                }
            }
            val groupCount = selectedConversations.count { it.chatType == ChatTypeConstants.GROUP }
            val friendCount = selectedConversations.count { it.chatType == ChatTypeConstants.C2C }
            tvSelectedSummary?.text = "已选 $groupCount 个群, $friendCount 个好友"
            ChatExportSelectFragment.selectedResult = null
        }
    }

    private fun showDatePicker(isStart: Boolean) {
        val cal = Calendar.getInstance()
        DatePickerDialog(requireContext(), { _, year, month, day ->
            cal.set(year, month, day, 0, 0, 0)
            val time = cal.timeInMillis
            if (isStart) {
                customStartTime = time
                btnStartDate?.text = "开始: ${SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(time))}"
            } else {
                customEndTime = time
                btnEndDate?.text = "结束: ${SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(time))}"
            }
        }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show()
    }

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

        val config = ChatExportConfig(
            conversations = selectedConversations.toList(),
            timeRangePreset = preset,
            customStartTime = customStartTime,
            customEndTime = customEndTime,
            includeBinaryFilePath = cbBinary!!.isChecked
        )

        // SAF save file
        val sdf = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.ROOT)
        val fileName = "qauxv_chat_export_${sdf.format(Date())}.json"
        SafUtils.requestSaveFile(ctx)
            .setDefaultFileName(fileName)
            .setMimeType("application/json")
            .onResult { uri ->
                exportSession = ChatExportSession(ctx)
                exportSession!!.startExport(config, uri)
            }
            .onCancel {
                Toasts.info(ctx, "已取消选择保存位置")
            }
            .commit()
    }

    override fun onDestroy() {
        super.onDestroy()
        exportSession = null
    }
}
```

- [ ] **Step 2: 验证编译**

Run: `./gradlew :app:compileDebugKotlin`
Expected: 编译成功

- [ ] **Step 3: Commit**

```bash
git add app/src/main/java/cc/ioctl/fragment/ChatExportConfigFragment.kt
git commit -m "feat(export): add ChatExportConfigFragment configuration UI"
```

---

### Task 8: UI 入口注册

**Files:**
- Create: `app/src/main/java/cc/ioctl/export/ChatExportEntry.kt`

**Interfaces:**
- Consumes: `CommonClickableStaticFunctionItem`, `FunctionEntryRouter.Locations.Auxiliary.MESSAGE_CATEGORY`, `ChatExportConfigFragment`
- Produces: `ChatExportEntry` with `@UiItemAgentEntry` annotation

- [ ] **Step 1: 创建 UI 入口**

```kotlin
package cc.ioctl.export

import android.app.Activity
import android.content.Context
import android.view.View
import io.github.qauxv.base.IEntityAgent
import io.github.qauxv.base.IUiItemAgent
import io.github.qauxv.base.ISwitchCellAgent
import io.github.qauxv.base.annotation.UiItemAgentEntry
import io.github.qauxv.dsl.FunctionEntryRouter
import io.github.qauxv.activity.SettingsUiFragmentHostActivity
import io.github.qauxv.fragment.ChatExportConfigFragment
import io.github.qauxv.hook.CommonClickableStaticFunctionItem
import cc.ioctl.fragment.ChatExportConfigFragment as LegacyChatExportConfigFragment
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.Unit
import kotlin.jvm.functions.Function1
import kotlin.jvm.functions.Function2
import kotlin.jvm.functions.Function3

@UiItemAgentEntry
class ChatExportEntry : CommonClickableStaticFunctionItem() {

    companion object {
        @JvmField
        val INSTANCE = ChatExportEntry()
    }

    override fun getUiItemAgent(): IUiItemAgent = this

    override fun getUiItemLocation(): Array<String> =
        FunctionEntryRouter.Locations.Auxiliary.MESSAGE_CATEGORY

    override fun getItemAgentProviderUniqueIdentifier(): String = javaClass.name

    override fun getTitleProvider(): Function1<IEntityAgent, String> =
        Function1 { _ -> "导出聊天记录" }

    override fun getSummaryProvider(): Function2<IEntityAgent, Context, CharSequence?>? =
        Function2 { _, _ -> "导出 NTQQ 聊天记录为详细 JSON 格式" }

    override fun getValueState(): MutableStateFlow<String?>? = null

    override fun getValidator(): Function1<IUiItemAgent, Boolean>? = null

    override fun getSwitchProvider(): ISwitchCellAgent? = null

    override fun getOnClickListener(): Function3<IUiItemAgent, Activity, View, Unit>? =
        Function3 { _, activity, _ ->
            SettingsUiFragmentHostActivity.startFragmentWithContext(
                activity,
                ChatExportConfigFragment::class.java
            )
            Unit
        }

    override fun getExtraSearchKeywordProvider(): Function2<IUiItemAgent, Context, Array<String>?>? =
        Function2 { _, _ -> arrayOf("export", "chat", "消息", "聊天", "导出") }
}
```

**Note:** `ChatExportConfigFragment` is in package `cc.ioctl.fragment`, so the import `io.github.qauxv.fragment.ChatExportConfigFragment` should be `cc.ioctl.fragment.ChatExportConfigFragment`. Remove the unused `LegacyChatExportConfigFragment` import. The correct import is:

```kotlin
import cc.ioctl.fragment.ChatExportConfigFragment
```

- [ ] **Step 2: 验证编译**

Run: `./gradlew :app:compileDebugKotlin`
Expected: 编译成功，KSP 自动检测 `@UiItemAgentEntry` 注解

- [ ] **Step 3: Commit**

```bash
git add app/src/main/java/cc/ioctl/export/ChatExportEntry.kt
git commit -m "feat(export): add ChatExportEntry UI entry point"
```

---

### Task 9: AndroidManifest 权限声明

**Files:**
- Modify: `app/src/main/AndroidManifest.xml`

**Interfaces:**
- Adds `POST_NOTIFICATIONS` permission for Android 13+

- [ ] **Step 1: 添加通知权限**

在 `<manifest>` 标签内、`<application>` 标签之前添加：

```xml
    <uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
```

具体位置：在 `</queries>` 之前（即 `</application>` 之后）添加上述 `<uses-permission>` 声明。

- [ ] **Step 2: 验证编译**

Run: `./gradlew :app:assembleDebug`
Expected: 编译成功

- [ ] **Step 3: Commit**

```bash
git add app/src/main/AndroidManifest.xml
git commit -m "feat(export): add POST_NOTIFICATIONS permission for export progress"
```

---

### Task 10: 整体编译验证

**Files:**
- 无新文件，验证整体编译

- [ ] **Step 1: 编译项目**

Run: `./gradlew :app:assembleDebug`
Expected: 编译成功，无错误

- [ ] **Step 2: 检查 KSP 生成**

确认 `@UiItemAgentEntry` 注解被正确处理：
- 检查 `app/build/generated/ksp/debug/` 下生成的文件中是否包含 `ChatExportEntry`

- [ ] **Step 3: 最终 Commit（如有修复）**

```bash
git add -A
git commit -m "fix(export): resolve compilation issues"
```

---

## 自检

### Spec 覆盖

- [x] 聊天选择（复选框列表，支持全选）→ Task 6
- [x] 时间范围（快捷预设 + 自定义日期选择器）→ Task 7
- [x] JSON 详细格式（完整 MsgRecord + 所有 MsgElement 子类型）→ Task 2+3
- [x] 二进制文件路径可选导出 → Task 2（includeBinary 参数）
- [x] 后台线程运行 + 进度通知 → Task 4+5
- [x] SAF 文件输出 → Task 7（SafUtils.requestSaveFile）
- [x] NTQQ 专用检查 → Task 7（RelationNTUinAndUidApi.isAvailable()）
- [x] 消息分页获取 → Task 5（getMsgs 分页）
- [x] 时间范围过滤 → Task 5（startTime/endTime 过滤）
- [x] 取消支持 → Task 4+5（isCancelled 标志）

### 类型一致性

- `ChatExportConfig` 在 Task 1 定义，Task 5 和 Task 7 使用 — 一致
- `ChatConversationInfo` 在 Task 1 定义，Task 6 和 Task 7 使用 — 一致
- `MessageJsonConverter.convertMsgRecord(msg, includeBinary)` 在 Task 2 定义，Task 5 调用 — 一致
- `ChatExportSession.startExport(config, uri)` 在 Task 5 定义，Task 7 调用 — 一致
- `ChatExportNotificationHelper` 在 Task 4 定义，Task 5 使用 — 一致

### 无占位符

- 所有代码块均包含完整实现
- 无 TBD / TODO（Task 2 的 TODO 在 Task 3 中替换为完整实现）
- 无 "类似 Task N" 的引用
