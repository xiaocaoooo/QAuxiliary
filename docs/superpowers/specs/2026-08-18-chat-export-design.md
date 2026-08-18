# 聊天记录导出功能设计文档

## 概述

为 QAuxiliary 添加导出 NTQQ 聊天记录功能。用户可选择要导出的群/私聊会话、时间范围，以详细 JSON 格式导出到用户通过 SAF（Storage Access Framework）选择的位置。导出过程在后台线程运行，通过带进度条的通知实时更新状态。

## 用户需求

1. **聊天选择**：复选框列表展示所有群和好友，支持全选
2. **时间范围**：快捷预设（全部、最近7天、30天、90天）+ 自定义日期选择器
3. **JSON 详细度**：提取所有元素类型的完整原始信息；二进制文件（图片/语音/视频/文件）的本地路径引用可选导出
4. **异步处理**：后台线程运行，带进度条的通知实时更新（当前会话/总进度、消息数），支持取消
5. **文件输出**：SAF 对话框选择保存位置，无需存储权限

## 约束

- **NTQQ 专用**：仅支持 NTQQ 内核（需 `RelationNTUinAndUidApi.isAvailable()` 为 true）
- 运行在 QQ 主进程中
- 使用项目现有的 `SyncUtils.async()` 线程池，不需要 Foreground Service
- 通知需要 `POST_NOTIFICATIONS` 权限（Android 13+），运行时检查
- JSON 使用 `org.json.JSONObject`/`JSONArray`（与项目现有 Java 代码一致）

## 架构

### 数据流

```
用户配置界面 → 选择会话 + 时间范围 + 选项
    ↓
SAF 选择保存文件 → 获取 Uri
    ↓
ChatExportSession (后台线程)
    ├─ 遍历选中会话
    │   ├─ KernelMsgServiceCompat.getMsgs(peer, msgId=0, cnt=50, queryOrder=false) 分页获取
    │   ├─ 按时间范围过滤消息
    │   ├─ MessageJsonConverter 转换 MsgRecord → JSONObject
    │   └─ 写入 OutputStream (分会话流式写入)
    └─ 更新通知进度
    ↓
完成通知 / 错误通知
```

### 消息获取策略

使用 `IKernelMsgService.getMsgs(Contact, long msgId, int cnt, boolean queryOrder, IMsgOperateCallback)`:
- `msgId = 0`：从最新消息开始
- `cnt = 50`：每批获取 50 条
- `queryOrder = false`：按时间倒序获取（最新优先）
- 回调返回 `ArrayList<MsgRecord>`，取最后一条消息的 `msgId` 作为下一批的 `msgId` 继续向前翻页
- 当返回列表为空或 size < cnt 时停止
- 每批检查消息时间戳，早于时间范围下限则停止该会话的获取

### JSON 输出格式

```json
{
  "meta": {
    "exportTime": 1723891200,
    "account": "123456789",
    "version": "1.0",
    "totalConversations": 3,
    "totalMessages": 1520
  },
  "conversations": [
    {
      "chatType": 2,
      "chatTypeStr": "GROUP",
      "peerUid": "987654321",
      "peerUin": 987654321,
      "peerName": "群名称",
      "messageCount": 500,
      "messages": [
        {
          "msgId": 1234567890,
          "msgRandom": 987654321,
          "msgSeq": 100,
          "cntSeq": 99,
          "msgTime": 1723891200,
          "timeStamp": 1723891200,
          "msgType": 2,
          "msgTypeStr": "MIX",
          "subMsgType": 0,
          "chatType": 2,
          "sendType": 0,
          "sendStatus": 2,
          "senderUid": "u_xxx",
          "senderUin": 111111,
          "peerUid": "987654321",
          "peerUin": 987654321,
          "peerName": "群名称",
          "sendNickName": "昵称",
          "sendMemberName": "群名片",
          "sendRemarkName": "备注名",
          "atType": 0,
          "roleType": 0,
          "recallTime": 0,
          "isOnlineMsg": true,
          "isImportMsg": false,
          "nameType": 0,
          "commentCnt": 0,
          "emojiLikesList": [],
          "elements": [
            {
              "elementType": 1,
              "elementTypeStr": "TEXT",
              "elementId": 0,
              "textElement": {
                "content": "你好世界",
                "atType": 0,
                "atUid": 0,
                "atNtUid": null,
                "atTinyId": 0,
                "atRoleId": null,
                "atRoleName": null,
                "atRoleColor": null,
                "atChannelId": null,
                "subElementType": null,
                "needNotify": null,
                "linkInfo": null
              }
            },
            {
              "elementType": 2,
              "elementTypeStr": "PIC",
              "picElement": {
                "fileName": "xxx.jpg",
                "fileSize": 12345,
                "fileUuid": "xxx-xxx-xxx",
                "md5HexStr": "abcdef1234567890",
                "picWidth": 1080,
                "picHeight": 1920,
                "picType": 1000,
                "picSubType": 0,
                "original": true,
                "isFlashPic": false,
                "originImageMd5": "abcdef1234567890",
                "originImageUrl": null,
                "sourcePath": "/data/.../xxx.jpg",
                "summary": "[图片]",
                "thumbFileSize": 0,
                "thumbPath": {},
                "transferStatus": null,
                "progress": null,
                "invalidState": null,
                "downloadIndex": null,
                "fileBizId": null,
                "fileSubId": null,
                "emojiAd": null,
                "emojiMall": null,
                "emojiWebUrl": null,
                "emojiZplan": null,
                "emojiFrom": null,
                "importRichMediaContext": null
              }
            }
          ]
        }
      ]
    }
  ]
}
```

### 各消息元素 JSON 字段映射

#### MsgRecord → JSON 字段（完整）

| MsgRecord 字段 | JSON 键 | 类型 | 说明 |
|---|---|---|---|
| msgId | msgId | long | 消息 ID |
| msgRandom | msgRandom | long | 消息随机数 |
| msgSeq | msgSeq | long | 消息序列号 |
| cntSeq | cntSeq | long | 计数序列号 |
| msgTime | msgTime | long | 消息时间（秒） |
| timeStamp | timeStamp | long | 时间戳 |
| msgType | msgType | int | 消息类型 |
| - | msgTypeStr | String | 消息类型名称 |
| subMsgType | subMsgType | int | 子消息类型 |
| chatType | chatType | int | 会话类型 |
| sendType | sendType | int | 发送类型 (0=接收,1=发送) |
| sendStatus | sendStatus | int | 发送状态 |
| senderUid | senderUid | String | 发送者 UID |
| senderUin | senderUin | long | 发送者 UIN |
| peerUid | peerUid | String | 对端 UID |
| peerUin | peerUin | long | 对端 UIN |
| peerName | peerName | String | 对端名称 |
| sendNickName | sendNickName | String | 发送者昵称 |
| sendMemberName | sendMemberName | String | 群名片 |
| sendRemarkName | sendRemarkName | String | 备注名 |
| atType | atType | int | @类型 |
| roleType | roleType | int | 角色类型 |
| nameType | nameType | int | 名称类型 |
| recallTime | recallTime | long | 撤回时间 |
| isOnlineMsg | isOnlineMsg | boolean | 是否在线消息 |
| isImportMsg | isImportMsg | boolean | 是否导入消息 |
| commentCnt | commentCnt | long | 评论数 |
| fromAppid | fromAppid | long | 来源 AppID |
| fromUid | fromUid | long | 来源 UID |
| clientSeq | clientSeq | long | 客户端序列号 |
| avatarFlag | avatarFlag | int | 头像标志 |
| categoryManage | categoryManage | int | 分类管理 |
| guildId | guildId | String | 频道 ID |
| guildName | guildName | String | 频道名 |
| channelId | channelId | String | 子频道 ID |
| channelName | channelName | String | 子频道名 |
| guildCode | guildCode | long | 频道码 |
| roleId | roleId | long | 角色 ID |
| directMsgFlag | directMsgFlag | int | 直连消息标志 |
| editable | editable | boolean | 是否可编辑 |
| feedId | feedId | String | Feed ID |
| fileGroupSize | fileGroupSize | Integer | 文件组大小 |
| emojiLikesList | emojiLikesList | Array | 表情点赞列表 |
| elements | elements | Array | 消息元素列表 |
| msgMeta | msgMeta | String(base64) | 消息元数据（仅当 includeBinary=true） |
| generalFlags | generalFlags | String(base64) | 通用标志（仅当 includeBinary=true） |
| extInfoForUI | extInfoForUI | String(base64) | UI 扩展信息（仅当 includeBinary=true） |
| msgAttrs | msgAttrs | Object | 消息属性（仅当 includeBinary=true） |
| anonymousExtInfo | anonymousExtInfo | Object | 匿名信息（仅当不为 null） |
| foldingInfo | foldingInfo | Object | 折叠信息（仅当不为 null） |
| freqLimitInfo | freqLimitInfo | Object | 频率限制信息（仅当不为 null） |
| records | records | Array | 嵌套消息记录（合并转发等，仅当不为空） |

#### MsgElement → JSON 字段

每个 element 对象包含：
- `elementType` (int): 元素类型
- `elementTypeStr` (String): 元素类型名称字符串
- `elementId` (long): 元素 ID
- 根据 elementType，附加对应子对象（见下）

#### 元素类型映射

| 常量 | 值 | 字符串名称 | 子对象键 |
|---|---|---|---|
| ELEM_TYPE_TEXT | 1 | TEXT | textElement |
| ELEM_TYPE_PIC | 2 | PIC | picElement |
| ELEM_TYPE_FILE | 3 | FILE | fileElement |
| ELEM_TYPE_PTT | 4 | PTT | pttElement |
| ELEM_TYPE_VIDEO | 5 | VIDEO | videoElement |
| ELEM_TYPE_FACE | 6 | FACE | faceElement |
| ELEM_TYPE_REPLY | 7 | REPLY | replyElement |
| ELEM_TYPE_GRAY_TIP | 8 | GRAY_TIP | grayTipElement |
| ELEM_TYPE_WALLET | 9 | WALLET | walletElement |
| ELEM_TYPE_ARK_STRUCT | 10 | ARK_STRUCT | arkElement |
| ELEM_TYPE_MARKET_FACE | 11 | MARKET_FACE | marketFaceElement |
| ELEM_TYPE_LIVE_GIFT | 12 | LIVE_GIFT | liveGiftElement |
| ELEM_TYPE_STRUCT_LONG_MSG | 13 | STRUCT_LONG_MSG | structLongMsgElement |
| ELEM_TYPE_MARKDOWN | 14 | MARKDOWN | markdownElement |
| ELEM_TYPE_GIPHY | 15 | GIPHY | giphyElement |
| ELEM_TYPE_MULTI_FORWARD | 16 | MULTI_FORWARD | multiForwardMsgElement |
| ELEM_TYPE_INLINE_KEYBOARD | 17 | INLINE_KEYBOARD | inlineKeyboardElement |
| ELEM_TYPE_IN_TEXT_GIFT | 18 | IN_TEXT_GIFT | textGiftElement |
| ELEM_TYPE_CALENDAR | 19 | CALENDAR | calendarElement |
| ELEM_TYPE_YOLO_GAME_RESULT | 20 | YOLO_GAME_RESULT | yoloGameResultElement |
| ELEM_TYPE_AV_RECORD | 21 | AV_RECORD | avRecordElement |
| ELEM_TYPE_STRUCT_MSG | 22(实际) | STRUCT_MSG | structMsgElement |
| ELEM_TYPE_FACE_BUBBLE | 27 | FACE_BUBBLE | faceBubbleElement |
| ELEM_TYPE_SHARE_LOCATION | 28 | SHARE_LOCATION | shareLocationElement |
| ELEM_TYPE_TOFU | 26 | TOFU | tofuRecordElement |
| ELEM_TYPE_TASK_TOP_MSG | 29 | TASK_TOP_MSG | - |
| ELEM_TYPE_ACTIVITY | 25 | ACTIVITY | - |
| ELEM_TYPE_FEED | 22 | FEED | - |
| ELEM_TYPE_ONLINE_FILE | 23 | ONLINE_FILE | - |

#### 消息类型映射 (msgType)

| 常量 | 值 | 字符串名称 |
|---|---|---|
| MSG_TYPE_UNKNOWN | 0 | UNKNOWN |
| MSG_TYPE_NULL | 1 | NULL |
| MSG_TYPE_MIX | 2 | MIX |
| MSG_TYPE_FILE | 3 | FILE |
| MSG_TYPE_STRUCT | 4 | STRUCT |
| MSG_TYPE_GRAY_TIPS | 5 | GRAY_TIPS |
| MSG_TYPE_PTT | 6 | PTT |
| MSG_TYPE_VIDEO | 7 | VIDEO |
| MSG_TYPE_MULTI_MSG_FORWARD | 8 | MULTI_MSG_FORWARD |
| MSG_TYPE_REPLY | 9 | REPLY |
| MSG_TYPE_WALLET | 10 | WALLET |
| MSG_TYPE_ARK_STRUCT | 11 | ARK_STRUCT |
| MSG_TYPE_STRUCT_LONG_MSG | 12 | STRUCT_LONG_MSG |
| MSG_TYPE_GIPHY | 13 | GIPHY |
| MSG_TYPE_GIFT | 14 | GIFT |
| MSG_TYPE_TEXT_GIFT | 15 | TEXT_GIFT |
| MSG_TYPE_MARKET_FACE | 17 | MARKET_FACE |
| MSG_TYPE_AV_RECORD | 19 | AV_RECORD |
| MSG_TYPE_ONLINE_FILE | 21 | ONLINE_FILE |
| MSG_TYPE_FACE_BUBBLE | 24 | FACE_BUBBLE |
| MSG_TYPE_SHARE_LOCATION | 25 | SHARE_LOCATION |

#### 会话类型映射 (chatType)

| 常量 | 值 | 字符串名称 |
|---|---|---|
| UNKNOWN | 0 | UNKNOWN |
| C2C | 1 | C2C |
| GROUP | 2 | GROUP |
| DISC | 3 | DISC |
| GUILD | 4 | GUILD |

#### 二进制文件路径导出

当 `includeBinaryFilePath = true` 时，以下字段会被导出：
- PicElement: `sourcePath`, `thumbPath`
- PttElement: `filePath`
- FileElement: `filePath`
- VideoElement: `filePath`, `thumbPath`

当 `includeBinaryFilePath = false` 时，这些路径字段被省略（设为 null）。

### 文件结构

| 文件 | 职责 |
|------|------|
| `cc/ioctl/export/ChatExportConfig.kt` | 导出配置数据类 |
| `cc/ioctl/export/MessageJsonConverter.kt` | MsgRecord → JSONObject 转换器 |
| `cc/ioctl/export/ChatExportSession.kt` | 导出会话协调器（消息获取、过滤、进度通知、取消） |
| `cc/ioctl/export/ChatExportNotificationHelper.kt` | 通知进度管理 |
| `cc/ioctl/fragment/ChatExportConfigFragment.kt` | 导出配置界面 Fragment |
| `cc/ioctl/fragment/ChatExportSelectFragment.kt` | 聊天选择列表 Fragment（群+好友复选框，全选） |
| `cc/ioctl/export/ChatExportEntry.kt` | UI 入口注册 |

### UI 设计

#### 配置界面 (`ChatExportConfigFragment`)

继承 `BaseRootLayoutFragment`，代码构建布局：

1. **已选会话摘要**：显示已选 N 个群、M 个好友，点击打开选择界面
2. **时间范围**：RadioGroup（全部时间 / 最近7天 / 最近30天 / 最近90天 / 自定义）
3. **自定义日期**：当选中"自定义"时显示两个日期选择按钮（开始日期、结束日期）
4. **导出选项**：
   - CheckBox: 导出二进制文件本地路径
5. **开始导出按钮**：点击后验证配置 → SAF 保存文件对话框 → 启动导出

#### 选择界面 (`ChatExportSelectFragment`)

继承 `BaseRootLayoutFragment`，使用 RecyclerView + 自定义 Adapter：

1. **Tab 切换**：群聊 / 好友
2. **全选/取消全选**按钮
3. **搜索框**：按名称过滤
4. **列表项**：头像占位 + 名称 + UIN + CheckBox

### 通知设计

- 通知 ID: 固定值 `0x7E01`
- 通知渠道: `chat_export`，名称"聊天记录导出"
- 内容: "正在导出聊天记录 (2/5) - 群名称" + 进度条
- 取消操作: 点击通知取消
- 完成通知: "导出完成，共 N 条消息" 或 "导出已取消" 或 "导出失败：原因"

### 错误处理

- NTQQ 不可用：配置界面显示提示，不可操作
- 消息获取失败：记录错误，跳过该会话，继续下一个
- 文件写入失败：停止导出，通知用户
- 用户取消：设置取消标志，当前批次完成后停止

## 自检

- [x] 所有 MsgRecord 字段已映射到 JSON
- [x] 所有 MsgElement 子类型已覆盖
- [x] 二进制路径可选导出已设计
- [x] 时间范围过滤策略已定义
- [x] 分页获取策略已定义
- [x] 通知进度更新已设计
- [x] 取消支持已设计
- [x] SAF 文件输出已设计
- [x] UI 选择界面（复选框+全选）已设计
