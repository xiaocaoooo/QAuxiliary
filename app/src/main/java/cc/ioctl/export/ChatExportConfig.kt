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
