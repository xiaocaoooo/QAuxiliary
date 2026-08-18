package cc.ioctl.export

import com.tencent.qqnt.kernel.nativeinterface.CompleteRecentContactInfo
import com.tencent.qqnt.kernel.nativeinterface.IQQNTWrapperSession
import com.tencent.qqnt.kernel.nativeinterface.IKernelRecentContactService
import com.tencent.qqnt.kernel.nativeinterface.RecentContactInfo
import io.github.qauxv.bridge.AppRuntimeHelper
import io.github.qauxv.bridge.ntapi.ChatTypeConstants
import io.github.qauxv.bridge.ntapi.RelationNTUinAndUidApi
import io.github.qauxv.util.Initiator
import io.github.qauxv.util.Log
import java.lang.reflect.Method

object ConversationListLoader {

    /**
     * Load conversations (groups + friends) using NTQQ kernel API.
     * Falls back to legacy managers if kernel API is unavailable.
     * Returns a list of ChatConversationInfo.
     */
    fun loadConversations(): List<ChatConversationInfo> {
        // Try NTQQ kernel API first (getRecentContactListSync)
        try {
            val result = loadFromKernelRecentContacts()
            if (result.isNotEmpty()) return result
        } catch (e: Exception) {
            Log.e("ConversationListLoader: kernel recent contacts failed: ${e.message}")
        }

        // Fallback: try legacy managers
        val legacy = mutableListOf<ChatConversationInfo>()

        // Try groups via TroopManagerHelper
        try {
            val groups = cc.ioctl.util.TroopManagerHelper.getTroopInfoList()
            for (g in groups) {
                val uin = g.troopuin?.toLongOrNull() ?: 0L
                legacy.add(ChatConversationInfo(
                    chatType = ChatTypeConstants.GROUP,
                    peerUid = g.troopuin ?: "",
                    peerUin = uin,
                    peerName = g.troopname ?: g.troopuin ?: ""
                ))
            }
        } catch (e: Exception) {
            Log.e("ConversationListLoader: TroopManagerHelper failed: ${e.message}")
        }

        // Try friends via ExfriendManager
        try {
            val accountUin = AppRuntimeHelper.getLongAccountUin()
            if (accountUin > 0) {
                val exm = cc.ioctl.util.ExfriendManager.get(accountUin)
                val friends = exm.getFriendsRemark()
                for (f in friends) {
                    val uinStr = f.uin ?: ""
                    val uin = uinStr.toLongOrNull() ?: 0L
                    if (uin <= 0) continue
                    val uid = try {
                        RelationNTUinAndUidApi.getUidFromUin(uinStr)
                    } catch (e: Exception) {
                        continue
                    }
                    if (uid.isNullOrEmpty()) continue
                    legacy.add(ChatConversationInfo(
                        chatType = ChatTypeConstants.C2C,
                        peerUid = uid,
                        peerUin = uin,
                        peerName = f.nick ?: uinStr
                    ))
                }
            }
        } catch (e: Exception) {
            Log.e("ConversationListLoader: ExfriendManager failed: ${e.message}")
        }

        return legacy
    }

    /**
     * Load conversations from NTQQ kernel IKernelRecentContactService.getRecentContactListSync().
     * This returns all recent contacts (groups + C2C) that the user has chatted with.
     */
    private fun loadFromKernelRecentContacts(): List<ChatConversationInfo> {
        val app = AppRuntimeHelper.getAppRuntime()
            ?: throw IllegalStateException("AppRuntime is null")

        // Get IKernelService via runtime service, then IQQNTWrapperSession from it.
        val kIKernelService = Initiator.loadClass("com.tencent.qqnt.kernel.api.IKernelService")
        val runtimeService = app.javaClass.getMethod("getRuntimeService", Class::class.java, String::class.java)
            .invoke(app, kIKernelService, "")
            ?: throw IllegalStateException("IKernelService is null")

        // Get the session (IQQNTWrapperSession). Prefer getWrapperSession, fall back to reflection.
        val session: IQQNTWrapperSession = try {
            val getSessionMethod: Method = runtimeService.javaClass.getMethod("getWrapperSession")
            getSessionMethod.invoke(runtimeService) as? IQQNTWrapperSession
                ?: throw IllegalStateException("getWrapperSession returned null")
        } catch (e: NoSuchMethodException) {
            // Try alternative: query getMsgService() then getSession() if available.
            null
        } ?: try {
            val getMsgServiceMethod: Method = runtimeService.javaClass.getMethod("getMsgService")
            val msgService = getMsgServiceMethod.invoke(runtimeService)
            val getSessionMethod: Method? = msgService?.javaClass?.methods?.firstOrNull { it.name == "getSession" }
            getSessionMethod?.invoke(msgService) as? IQQNTWrapperSession
                ?: throw IllegalStateException("getSession returned null")
        } catch (e: Exception) {
            throw IllegalStateException("Cannot get IQQNTWrapperSession", e)
        }

        // Get IKernelRecentContactService from session
        val recentContactService: IKernelRecentContactService = session.recentContactService
            ?: throw IllegalStateException("IKernelRecentContactService is null")

        // Call getRecentContactListSync()
        val result: CompleteRecentContactInfo = recentContactService.recentContactListSync
            ?: throw IllegalStateException("getRecentContactListSync returned null")

        if (result.errCode != 0) {
            throw IllegalStateException("getRecentContactListSync error: ${result.errCode} ${result.errMsg}")
        }

        val contacts = result.changedList ?: return emptyList()
        val conversations = mutableListOf<ChatConversationInfo>()

        for (info in contacts) {
            val chatType = info.chatType
            // Only include C2C (1) and GROUP (2)
            if (chatType != ChatTypeConstants.C2C && chatType != ChatTypeConstants.GROUP) continue

            val peerUid = info.peerUid ?: ""
            if (peerUid.isEmpty()) continue

            val peerUin = info.peerUin
            val peerName = info.peerName?.takeIf { it.isNotEmpty() }
                ?: info.remark?.takeIf { it.isNotEmpty() }
                ?: peerUid

            conversations.add(ChatConversationInfo(
                chatType = chatType,
                peerUid = peerUid,
                peerUin = peerUin,
                peerName = peerName
            ))
        }

        return conversations
    }
}
