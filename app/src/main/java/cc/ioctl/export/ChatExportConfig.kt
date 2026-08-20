package cc.ioctl.export

import io.github.qauxv.bridge.kernelcompat.ContactCompat

enum class TimeRangePreset(val displayName: String) {
    ALL("全部时间"),
    LAST_7_DAYS("最近7天"),
    LAST_30_DAYS("最近30天"),
    LAST_90_DAYS("最近90天"),
    CUSTOM("自定义")
}

enum class OutputFormat(val displayName: String, val fileExtension: String) {
    JSON("JSON (结构化)", "json"),
    JSONL("JSONL (每行一条)", "jsonl")
}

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
    val includeBinaryFilePath: Boolean = false,
    val outputFormat: OutputFormat = OutputFormat.JSON,
    val exportFields: Set<String>? = null,
    val threadCount: Int = 1
) {
    fun getStartTimeSeconds(): Long {
        return when (timeRangePreset) {
            TimeRangePreset.ALL -> 0
            TimeRangePreset.LAST_7_DAYS -> System.currentTimeMillis() / 1000 - 7L * 24 * 3600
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
        return conversations
    }

    fun toContactCompat(info: ChatConversationInfo): ContactCompat {
        return ContactCompat(info.chatType, info.peerUid, "")
    }
}
