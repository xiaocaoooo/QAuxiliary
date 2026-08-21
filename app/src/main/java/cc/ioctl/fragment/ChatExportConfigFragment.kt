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
import cc.ioctl.export.EXPORTABLE_FIELDS
import cc.ioctl.export.OutputFormat
import cc.ioctl.export.TimeRangePreset
import io.github.qauxv.R
import io.github.qauxv.activity.SettingsUiFragmentHostActivity
import io.github.qauxv.bridge.ntapi.ChatTypeConstants
import io.github.qauxv.bridge.ntapi.RelationNTUinAndUidApi
import io.github.qauxv.fragment.BaseRootLayoutFragment
import io.github.qauxv.util.SafUtils
import io.github.qauxv.util.Toasts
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
    private var radioGroupFormat: RadioGroup? = null
    private var cbExportFields: CheckBox? = null
    private var btnSelectFields: Button? = null
    private var tvSelectedFields: TextView? = null
    private var etThreadCount: android.widget.EditText? = null
    private val selectedFields = mutableSetOf<String>()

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
                val selectedKeys = selectedConversations.map { "${it.chatType}:${it.peerUid}" }
                val bundle = android.os.Bundle().apply {
                    putStringArrayList(ChatExportSelectFragment.ARG_SELECTED, ArrayList(selectedKeys))
                }
                SettingsUiFragmentHostActivity.startFragmentWithContext(
                    requireActivity(),
                    ChatExportSelectFragment::class.java,
                    bundle
                )
            }
        }
        root.addView(tvSelectedSummary!!)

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

        cbBinary = CheckBox(ctx).apply {
            text = "导出二进制文件本地路径（图片/语音/视频等）"
            setTextColor(firstTextColor)
        }
        root.addView(cbBinary!!)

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

        val btnExport = Button(ctx).apply {
            text = "开始导出"
            setOnClickListener { startExport() }
        }
        root.addView(btnExport)

        rootLayoutView = root
        return root
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        parentFragmentManager.setFragmentResultListener("export_selection", this) { _, bundle ->
            val result = bundle.getStringArrayList("selected_convs")
            handleSelectionResult(result)
        }
    }

    private fun handleSelectionResult(result: ArrayList<String>?) {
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
        }
    }

    override fun onResume() {
        super.onResume()
        // Legacy support for old versions
        val result = ChatExportSelectFragment.selectedResult
        if (result != null) {
            handleSelectionResult(result)
            ChatExportSelectFragment.selectedResult = null
        }
    }

    private fun showDatePicker(isStart: Boolean) {
        val cal = Calendar.getInstance()
        DatePickerDialog(requireContext(), { _, year, month, day ->
            if (isStart) {
                cal.set(year, month, day, 0, 0, 0)
                cal.set(Calendar.MILLISECOND, 0)
                val time = cal.timeInMillis
                customStartTime = time
                btnStartDate?.text = "开始: ${SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(time))}"
            } else {
                cal.set(year, month, day, 23, 59, 59)
                cal.set(Calendar.MILLISECOND, 999)
                val time = cal.timeInMillis
                customEndTime = time
                btnEndDate?.text = "结束: ${SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(time))}"
            }
        }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show()
    }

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

    override fun onDestroy() {
        super.onDestroy()
        exportSession = null
    }
}
