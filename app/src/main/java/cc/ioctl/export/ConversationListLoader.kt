package cc.ioctl.export

import io.github.qauxv.bridge.AppRuntimeHelper
import io.github.qauxv.bridge.ntapi.ChatTypeConstants
import io.github.qauxv.bridge.ntapi.RelationNTUinAndUidApi
import io.github.qauxv.util.Initiator
import io.github.qauxv.util.Log

object ConversationListLoader {

    fun loadConversations(): List<ChatConversationInfo> {
        // Primary: NTQQ kernel IKernelService.getRecentContactService().a()
        // The runtime class is com.tencent.qqnt.kernel.api.impl.RecentContactService
        // Method a() returns List<RecentContactInfo> synchronously (200 recent contacts)
        try {
            val result = loadFromKernelRecentContacts()
            if (result.isNotEmpty()) return result
        } catch (e: Exception) {
            Log.e("ConversationListLoader: kernel recent contacts failed", e)
        }

        // Fallback: try legacy managers (may not work on NTQQ)
        val legacy = mutableListOf<ChatConversationInfo>()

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
            Log.e("ConversationListLoader: TroopManagerHelper failed", e)
        }

        try {
            val accountUin = AppRuntimeHelper.getLongAccountUin()
            if (accountUin > 0) {
                val exm = cc.ioctl.util.ExfriendManager.get(accountUin)
                val friends = exm.getFriendsRemark()
                for (f in friends) {
                    val uinStr = f.uin ?: ""
                    val uin = uinStr.toLongOrNull() ?: 0L
                    if (uin <= 0) continue
                    val uid = try { RelationNTUinAndUidApi.getUidFromUin(uinStr) } catch (e: Exception) { continue }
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
            Log.e("ConversationListLoader: ExfriendManager failed", e)
        }

        return legacy
    }

    private fun loadFromKernelRecentContacts(): List<ChatConversationInfo> {
        val app = AppRuntimeHelper.getAppRuntime()
            ?: throw IllegalStateException("AppRuntime is null")

        // Get IKernelService via runtime service
        val kIKernelService = Initiator.loadClass("com.tencent.qqnt.kernel.api.IKernelService")
        val getRuntimeServiceMethod = app.javaClass.getMethod("getRuntimeService", Class::class.java, String::class.java)
        val runtimeService = getRuntimeServiceMethod.invoke(app, kIKernelService, "")
            ?: throw IllegalStateException("IKernelService runtime service is null")

        // Get IKernelRecentContactService directly from IKernelService
        val getRecentContactServiceMethod = runtimeService.javaClass.getMethod("getRecentContactService")
        val recentContactService = getRecentContactServiceMethod.invoke(runtimeService)
            ?: throw IllegalStateException("IKernelRecentContactService is null")

        // Call method a() which returns List<RecentContactInfo> synchronously
        val methodA = recentContactService.javaClass.methods.firstOrNull {
            it.name == "a" && it.parameterTypes.isEmpty()
        } ?: throw IllegalStateException("Cannot find method a() on ${recentContactService.javaClass.name}")

        @Suppress("UNCHECKED_CAST")
        val contacts = methodA.invoke(recentContactService) as? List<*>
            ?: throw IllegalStateException("a() returned null")

        return parseContactList(contacts)
    }

    private fun parseContactList(contacts: List<*>): List<ChatConversationInfo> {
        val conversations = mutableListOf<ChatConversationInfo>()
        for (item in contacts) {
            if (item == null) continue
            val itemClass = item.javaClass

            val chatType: Int = try {
                val f = itemClass.getDeclaredField("chatType")
                f.isAccessible = true
                f.getInt(item)
            } catch (e: Exception) { continue }

            if (chatType != ChatTypeConstants.C2C && chatType != ChatTypeConstants.GROUP) continue

            val peerUid: String = try {
                val f = itemClass.getDeclaredField("peerUid")
                f.isAccessible = true
                f.get(item) as? String ?: ""
            } catch (e: Exception) { continue }

            if (peerUid.isEmpty()) continue

            val peerUin: Long = try {
                val f = itemClass.getDeclaredField("peerUin")
                f.isAccessible = true
                f.getLong(item)
            } catch (e: Exception) { 0L }

            val peerName: String = try {
                val f = itemClass.getDeclaredField("peerName")
                f.isAccessible = true
                (f.get(item) as? String)?.takeIf { it.isNotEmpty() } ?: peerUid
            } catch (e: Exception) {
                try {
                    val f = itemClass.getDeclaredField("remark")
                    f.isAccessible = true
                    (f.get(item) as? String)?.takeIf { it.isNotEmpty() } ?: peerUid
                } catch (e2: Exception) { peerUid }
            }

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
