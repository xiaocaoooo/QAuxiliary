package cc.ioctl.fragment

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
import io.github.qauxv.bridge.AppRuntimeHelper
import io.github.qauxv.bridge.ntapi.ChatTypeConstants
import io.github.qauxv.bridge.ntapi.RelationNTUinAndUidApi
import io.github.qauxv.fragment.BaseRootLayoutFragment
import io.github.qauxv.util.Log
import io.github.qauxv.util.SyncUtils.runOnUiThread
import io.github.qauxv.util.Toasts
import java.util.concurrent.CopyOnWriteArrayList

class ChatExportSelectFragment : BaseRootLayoutFragment() {

    private val allConversations = CopyOnWriteArrayList<ChatConversationInfo>()
    private val filteredConversations = mutableListOf<ChatConversationInfo>()
    private val selectedSet = mutableSetOf<String>()
    private var currentTab = 0
    private var searchQuery = ""
    private var adapter: ConversationAdapter? = null
    private var loadingText: TextView? = null

    override fun doOnCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        title = "选择会话"

        arguments?.getStringArrayList(ARG_SELECTED)?.forEach { key ->
            selectedSet.add(key)
        }

        val ctx = inflater.context
        val mar = (12 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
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

        // Loading indicator
        loadingText = TextView(ctx).apply {
            text = "正在加载会话列表..."
            setPadding(24, 16, 24, 16)
            visibility = View.VISIBLE
        }
        root.addView(loadingText)

        // RecyclerView with weight=1 so it fills remaining space in the vertical LinearLayout
        val recyclerView = RecyclerView(ctx).apply {
            layoutManager = LinearLayoutManager(ctx)
        }
        adapter = ConversationAdapter()
        recyclerView.adapter = adapter
        val rvParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            0
        ).apply { weight = 1f }
        root.addView(recyclerView, rvParams)

        loadConversations()

        rootLayoutView = root
        return root
    }

    private fun loadConversations() {
        Thread {
            var groupError: String? = null
            var friendError: String? = null

            // Load groups via legacy TroopManager (works on NTQQ via reflection)
            try {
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
                Log.e(e)
                groupError = e.message ?: e.toString()
            }

            // Load friends via ExfriendManager
            try {
                val accountUin = AppRuntimeHelper.getLongAccountUin()
                if (accountUin > 0) {
                    val exm = ExfriendManager.get(accountUin)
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
                        val key = "1:$uid"
                        allConversations.add(ChatConversationInfo(
                            chatType = ChatTypeConstants.C2C,
                            peerUid = uid,
                            peerUin = uin,
                            peerName = f.nick ?: uinStr,
                            isSelected = selectedSet.contains(key)
                        ))
                    }
                }
            } catch (e: Exception) {
                Log.e(e)
                friendError = e.message ?: e.toString()
            }

            runOnUiThread {
                loadingText?.visibility = View.GONE
                if (allConversations.isEmpty()) {
                    val msg = buildString {
                        append("未加载到任何会话")
                        groupError?.let { append("\n群列表错误: $it") }
                        friendError?.let { append("\n好友列表错误: $it") }
                    }
                    loadingText?.text = msg
                    loadingText?.visibility = View.VISIBLE
                    context?.let { Toasts.error(it, msg) }
                } else {
                    val msg = buildString {
                        append("已加载 ${allConversations.size} 个会话")
                        groupError?.let { append("\n群列表错误: $it") }
                        friendError?.let { append("\n好友列表错误: $it") }
                    }
                    if (groupError != null || friendError != null) {
                        context?.let { Toasts.info(it, msg) }
                    }
                }
                refreshList()
            }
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
        const val ARG_SELECTED = "selected_conversations"

        @Volatile
        var selectedResult: ArrayList<String>? = null
    }
}
