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

    internal val CHAT_TYPE_MAP = mapOf(
        0 to "UNKNOWN", 1 to "C2C", 2 to "GROUP", 3 to "DISC", 4 to "GUILD"
    )

    fun getChatTypeStr(chatType: Int): String = CHAT_TYPE_MAP[chatType] ?: "UNKNOWN"

    fun getMsgTypeStr(msgType: Int): String = MSG_TYPE_MAP[msgType] ?: "UNKNOWN"

    fun getElemTypeStr(elemType: Int): String = ELEM_TYPE_MAP[elemType] ?: "UNKNOWN"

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
        if (msg.fileGroupSize != null) {
            json.put("fileGroupSize", (msg.fileGroupSize as? Number)?.toInt() ?: 0)
        }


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
        // Each element getter may throw NoSuchMethodError on older QQ versions where
        // the stub has newer fields than the runtime class. Guard each branch so one
        // missing element type doesn't crash the entire export.
        fun tryPut(key: String, value: Any?) {
            if (value != null) {
                try {
                    json.put(key, value)
                } catch (e: Exception) {
                    // ignore conversion errors for this element
                }
            }
        }
        when (elem.elementType) {
            1 -> try { elem.textElement?.let { json.put("textElement", convertTextElement(it)) } } catch (_: Throwable) {}
            2 -> try { elem.picElement?.let { json.put("picElement", convertPicElement(it, includeBinary)) } } catch (_: Throwable) {}
            3 -> try { elem.fileElement?.let { json.put("fileElement", convertFileElement(it, includeBinary)) } } catch (_: Throwable) {}
            4 -> try { elem.pttElement?.let { json.put("pttElement", convertPttElement(it, includeBinary)) } } catch (_: Throwable) {}
            5 -> try { elem.videoElement?.let { json.put("videoElement", convertVideoElement(it, includeBinary)) } } catch (_: Throwable) {}
            6 -> try { elem.faceElement?.let { json.put("faceElement", convertFaceElement(it)) } } catch (_: Throwable) {}
            7 -> try { elem.replyElement?.let { json.put("replyElement", convertReplyElement(it)) } } catch (_: Throwable) {}
            8 -> try { elem.grayTipElement?.let { json.put("grayTipElement", convertGrayTipElement(it)) } } catch (_: Throwable) {}
            9 -> try { elem.walletElement?.let { json.put("walletElement", convertWalletElement(it)) } } catch (_: Throwable) {}
            10 -> try { elem.arkElement?.let { json.put("arkElement", convertArkElement(it)) } } catch (_: Throwable) {}
            11 -> try { elem.marketFaceElement?.let { json.put("marketFaceElement", convertMarketFaceElement(it)) } } catch (_: Throwable) {}
            12 -> try { elem.liveGiftElement?.let { json.put("liveGiftElement", convertLiveGiftElement(it)) } } catch (_: Throwable) {}
            13 -> try { elem.structLongMsgElement?.let { json.put("structLongMsgElement", convertStructLongMsgElement(it)) } } catch (_: Throwable) {}
            14 -> try { elem.markdownElement?.let { json.put("markdownElement", convertMarkdownElement(it)) } } catch (_: Throwable) {}
            15 -> try { elem.giphyElement?.let { json.put("giphyElement", convertGiphyElement(it)) } } catch (_: Throwable) {}
            16 -> try { elem.multiForwardMsgElement?.let { json.put("multiForwardMsgElement", convertMultiForwardMsgElement(it)) } } catch (_: Throwable) {}
            17 -> try { elem.inlineKeyboardElement?.let { json.put("inlineKeyboardElement", convertInlineKeyboardElement(it)) } } catch (_: Throwable) {}
            18 -> try { elem.textGiftElement?.let { json.put("textGiftElement", convertTextGiftElement(it)) } } catch (_: Throwable) {}
            19 -> try { elem.calendarElement?.let { json.put("calendarElement", convertCalendarElement(it)) } } catch (_: Throwable) {}
            20 -> try { elem.yoloGameResultElement?.let { json.put("yoloGameResultElement", convertYoloGameResultElement(it)) } } catch (_: Throwable) {}
            21 -> try { elem.avRecordElement?.let { json.put("avRecordElement", convertAVRecordElement(it)) } } catch (_: Throwable) {}
            22 -> try { elem.structMsgElement?.let { json.put("structMsgElement", convertStructMsgElement(it)) } } catch (_: Throwable) {}
            26 -> try { elem.tofuRecordElement?.let { json.put("tofuRecordElement", convertTofuRecordElement(it)) } } catch (_: Throwable) {}
            27 -> try { elem.faceBubbleElement?.let { json.put("faceBubbleElement", convertFaceBubbleElement(it)) } } catch (_: Throwable) {}
            28 -> try { elem.shareLocationElement?.let { json.put("shareLocationElement", convertShareLocationElement(it)) } } catch (_: Throwable) {}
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
        e.fileBizId?.let { json.put("fileBizId", it) }
        json.put("md5HexStr", e.md5HexStr ?: "")
        json.put("picWidth", e.picWidth)
        json.put("picHeight", e.picHeight)
        e.picType?.let { json.put("picType", it) }
        json.put("picSubType", e.picSubType)
        json.put("original", e.original)
        e.isFlashPic?.let { json.put("isFlashPic", it) }
        json.put("originImageMd5", e.originImageMd5 ?: "")
        e.originImageUrl?.let { json.put("originImageUrl", it) }
        json.put("sourcePath", e.sourcePath ?: "")
        json.put("summary", e.summary ?: "")
        json.put("thumbFileSize", e.thumbFileSize)
        e.transferStatus?.let { json.put("transferStatus", it) }
        e.progress?.let { json.put("progress", it) }
        e.invalidState?.let { json.put("invalidState", it) }
        json.put("downloadIndex", e.downloadIndex ?: "")
        e.emojiFrom?.let { json.put("emojiFrom", it) }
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
        e.fileBizId?.let { json.put("fileBizId", it) }
        e.fileId?.let { json.put("fileId", it) }
        json.put("md5HexStr", e.md5HexStr ?: "")
        json.put("duration", e.duration)
        json.put("formatType", e.formatType)
        json.put("voiceType", e.voiceType)
        json.put("voiceChangeType", e.voiceChangeType)
        json.put("autoConvertText", e.autoConvertText)
        json.put("canConvert2Text", e.canConvert2Text)
        json.put("text", e.text ?: "")
        e.playState?.let { json.put("playState", it) }
        e.progress?.let { json.put("progress", it) }
        e.transferStatus?.let { json.put("transferStatus", it) }
        e.translateStatus?.let { json.put("translateStatus", it) }
        e.invalidState?.let { json.put("invalidState", it) }
        if (includeBinary) { json.put("filePath", e.filePath ?: "") }
        return json
    }

    fun convertFileElement(e: FileElement, includeBinary: Boolean): JSONObject {
        val json = JSONObject()
        json.put("fileName", e.fileName ?: "")
        json.put("fileSize", e.fileSize)
        json.put("fileUuid", e.fileUuid ?: "")
        json.put("fileSubId", e.fileSubId ?: "")
        e.fileBizId?.let { json.put("fileBizId", it) }
        json.put("fileMd5", e.fileMd5 ?: "")
        json.put("file10MMd5", e.file10MMd5 ?: "")
        json.put("fileSha", e.fileSha ?: "")
        json.put("fileSha3", e.fileSha3 ?: "")
        e.fileTransType?.let { json.put("fileTransType", it) }
        e.fileGroupIndex?.let { json.put("fileGroupIndex", it) }
        json.put("folderId", e.folderId ?: "")
        e.subElementType?.let { json.put("subElementType", it) }
        json.put("thumbFileSize", e.thumbFileSize)
        json.put("thumbMd5", e.thumbMd5 ?: "")
        e.picWidth?.let { json.put("picWidth", it) }
        e.picHeight?.let { json.put("picHeight", it) }
        e.videoDuration?.let { json.put("videoDuration", it) }
        e.progress?.let { json.put("progress", it) }
        e.transferStatus?.let { json.put("transferStatus", it) }
        e.invalidState?.let { json.put("invalidState", it) }
        e.expireTime?.let { json.put("expireTime", it) }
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
        e.fileBizId?.let { json.put("fileBizId", it) }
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
        e.progress?.let { json.put("progress", it) }
        e.transferStatus?.let { json.put("transferStatus", it) }
        e.invalidState?.let { json.put("invalidState", it) }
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
        e.replayMsgRootCommentCnt?.let { json.put("replayMsgRootCommentCnt", it) }
        json.put("replayMsgRootSeq", e.replayMsgRootSeq)
        json.put("replyMsgTime", e.replyMsgTime)
        json.put("replyMsgRevokeType", e.replyMsgRevokeType)
        e.originalMsgState?.let { json.put("originalMsgState", it) }
        json.put("senderUid", e.senderUid)
        json.put("senderUidStr", e.senderUidStr ?: "")
        json.put("sourceMsgExpired", e.sourceMsgExpired)
        json.put("sourceMsgIsIncPic", e.sourceMsgIsIncPic)
        json.put("sourceMsgText", e.sourceMsgText ?: "")
        e.sourceMsgIdInRecords?.let { json.put("sourceMsgIdInRecords", it) }
        json.put("anonymousNickName", e.anonymousNickName ?: "")
        return json
    }

    fun convertFaceElement(e: FaceElement): JSONObject {
        val json = JSONObject()
        json.put("faceIndex", e.faceIndex)
        json.put("faceText", e.faceText ?: "")
        json.put("faceType", e.faceType)
        e.imageType?.let { json.put("imageType", it) }
        e.msgType?.let { json.put("msgType", it) }
        json.put("packId", e.packId ?: "")
        json.put("stickerId", e.stickerId ?: "")
        e.stickerType?.let { json.put("stickerType", it) }
        e.sourceType?.let { json.put("sourceType", it) }
        e.pokeType?.let { json.put("pokeType", it) }
        e.pokeFlag?.let { json.put("pokeFlag", it) }
        e.pokeStrength?.let { json.put("pokeStrength", it) }
        e.doubleHit?.let { json.put("doubleHit", it) }
        e.faceBubbleCount?.let { json.put("faceBubbleCount", it) }
        e.randomType?.let { json.put("randomType", it) }
        json.put("oldVersionStr", e.oldVersionStr ?: "")
        json.put("resultId", e.resultId ?: "")
        json.put("spokeSummary", e.spokeSummary ?: "")
        json.put("surpriseId", e.surpriseId ?: "")
        e.vaspokeId?.let { json.put("vaspokeId", it) }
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
        e.subElementType?.let { json.put("subElementType", it) }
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
        e.emojiType?.let { json.put("emojiType", it) }
        json.put("emojiPackageId", e.emojiPackageId)
        json.put("imageWidth", e.imageWidth)
        json.put("imageHeight", e.imageHeight)
        e.startTime?.let { json.put("startTime", it) }
        e.endTime?.let { json.put("endTime", it) }
        e.hasIpProduct?.let { json.put("hasIpProduct", it) }
        e.sourceType?.let { json.put("sourceType", it) }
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
        json.put("kUInt64GiftId", e.getKUInt64GiftId())
        json.put("kUInt64GiftNum", e.getKUInt64GiftNum())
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
}
