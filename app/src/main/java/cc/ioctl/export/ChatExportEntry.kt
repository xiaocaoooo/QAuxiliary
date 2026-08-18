package cc.ioctl.export

import android.app.Activity
import android.view.View
import io.github.qauxv.base.IEntityAgent
import io.github.qauxv.base.annotation.UiItemAgentEntry
import io.github.qauxv.activity.SettingsUiFragmentHostActivity
import io.github.qauxv.dsl.FunctionEntryRouter
import io.github.qauxv.hook.CommonClickableStaticFunctionItem
import cc.ioctl.fragment.ChatExportConfigFragment

@UiItemAgentEntry
object ChatExportEntry : CommonClickableStaticFunctionItem() {
    override val titleProvider: (IEntityAgent) -> String = { "导出聊天记录" }
    override val summaryProvider: ((IEntityAgent, android.content.Context) -> CharSequence?)? = { _, _ -> "导出 NTQQ 聊天记录为详细 JSON 格式" }
    override val extraSearchKeywordProvider: ((io.github.qauxv.base.IUiItemAgent, android.content.Context) -> Array<String>?)? =
        { _, _ -> arrayOf("export", "chat", "消息", "聊天", "导出") }
    override val uiItemLocation: Array<String> = FunctionEntryRouter.Locations.Auxiliary.MESSAGE_CATEGORY
    override val onClickListener: ((io.github.qauxv.base.IUiItemAgent, Activity, View) -> Unit) = { _, activity, _ ->
        SettingsUiFragmentHostActivity.startFragmentWithContext(
            activity,
            ChatExportConfigFragment::class.java
        )
    }
}
