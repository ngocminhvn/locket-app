package com.locket.app.core.network

import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Chat mutations only. All HTTP, authentication and deletion verification remain owned by LocketXApiClient. */
internal class ChatActionsApi(
    private val callEndpoint: suspend (String, JsonObject, String?) -> JsonObject?,
    private val describeFailure: (JsonObject?, String) -> String,
    private val confirmDeletion: suspend (String, JsonObject, String, String, DeleteConfirmation.Policy) -> Result<Boolean>
) {
    /** Danh dau 1 cuoc tro chuyen la da doc: callable markAsRead {conversation_uid}. */
    suspend fun markConversationAsRead(conversationId: String, owner: String): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val payload = JsonObject().apply {
                add("data", JsonObject().apply {
                    addProperty("conversation_uid", conversationId)
                })
            }
            val resp = callEndpoint("markAsRead", payload, owner)
            if (resp != null && resp.get("status")?.asInt in 200..299) {
                Result.success(true)
            } else {
                val err = describeFailure(resp, "Lỗi markAsRead")
                Result.failure(Exception(err))
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /** Reaction len 1 tin nhan chat: callable sendChatMessageReaction {conversation_id, message_id, emoji}. */
    suspend fun sendChatMessageReaction(conversationId: String, messageId: String, emoji: String): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val payload = JsonObject().apply {
                add("data", JsonObject().apply {
                    addProperty("conversation_id", conversationId)
                    addProperty("message_id", messageId)
                    addProperty("emoji", emoji)
                })
            }
            val resp = callEndpoint("sendChatMessageReaction", payload, null)
            if (resp != null && resp.get("status")?.asInt in 200..299) {
                Result.success(true)
            } else {
                val err = describeFailure(resp, "Lỗi gửi reaction")
                Result.failure(Exception(err))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Go reaction khoi 1 tin nhan chat: callable removeChatMessageReaction
     * {conversation_id, message_id, emoji}. Cung 1 doan code voi
     * sendChatMessageReaction trong bundle goc, chon send/remove theo flag
     * (decompiled.js ~1733500: tim reaction co sender == myUid, bam dung
     * emoji cu thi go, bam emoji khac thi gui moi).
     */
    suspend fun removeChatMessageReaction(conversationId: String, messageId: String, emoji: String): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val payload = JsonObject().apply {
                add("data", JsonObject().apply {
                    addProperty("conversation_id", conversationId)
                    addProperty("message_id", messageId)
                    addProperty("emoji", emoji)
                })
            }
            confirmDeletion("removeChatMessageReaction", payload, messageId, "Lỗi gỡ reaction", DeleteConfirmation.Policy.STATUS_2XX)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Thu hoi (unsend) 1 tin nhan chat: callable deleteChatMessage
     * {message_uid, conversation_uid}. Goc goi la "unsend" (decompiled.js
     * ~1733206: hop thoai xac nhan unsend_message_confirmation_title/body,
     * nut "unsend", toast unsend_message_toast_error; chi goi status 200
     * moi coi la xong) — thu hoi la thao tac tren tin do chinh minh gui,
     * nen app chi hien muc nay voi tin cua minh.
     */
    suspend fun deleteChatMessage(messageUid: String, conversationUid: String): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val payload = JsonObject().apply {
                add("data", JsonObject().apply {
                    addProperty("message_uid", messageUid)
                    addProperty("conversation_uid", conversationUid)
                })
            }
            confirmDeletion("deleteChatMessage", payload, messageUid, "Lỗi xóa tin nhắn", DeleteConfirmation.Policy.STATUS_200)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Bao cao 1 tin nhan chat cua nguoi khac: callable reportMessage
     * {message_uid, conversation_uid}. Goc co hop thoai xac nhan rieng
     * (report_message_confirmation_title/body, nut "report" destructive,
     * decompiled.js ~1733030), nen app cung hoi xac nhan truoc khi gui.
     */
    suspend fun reportMessage(messageUid: String, conversationUid: String): Result<Boolean> = withContext(Dispatchers.IO) {
        try {
            val payload = JsonObject().apply {
                add("data", JsonObject().apply {
                    addProperty("message_uid", messageUid)
                    addProperty("conversation_uid", conversationUid)
                })
            }
            val resp = callEndpoint("reportMessage", payload, null)
            if (resp != null && resp.get("status")?.asInt in 200..299) {
                Result.success(true)
            } else {
                val err = describeFailure(resp, "Lỗi báo cáo tin nhắn")
                Result.failure(Exception(err))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

}
