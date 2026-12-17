package com.locket.app.core.network

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.net.URLEncoder
import java.util.*
import com.locket.app.core.model.ChatMessage
import com.locket.app.core.model.Conversation
import com.locket.app.core.model.Friend
import com.locket.app.core.model.FriendRequest
import com.locket.app.core.nativebridge.RustLocketXCore
import com.locket.app.core.network.LocketXApiClient.LiveDelta

/**
 * Doc tro chuyen that cua Firestore: users/{uid}/conversations/{convId}.
 * Field da xac minh tu mapper doc->conversation trong bundle goc
 * (orig/evidence_goc/decompiled.js, ham _temp gan dong 1287225):
 * - uid: id cuoc tro chuyen
 * - latest_message: {body, created_at (Timestamp .seconds), sender,
 *   latest_reaction: {sender, emoji, created_at} | null}
 * - is_read: boolean — false = chua doc
 * - members: [uid, uid] — cac thanh vien
 *
 * KHONG co field unread_count nao trong doc (da grep toan bundle) nen
 * unreadCount = 1 khi is_read == false, 0 khi is_read == true.
 * Neu field is_read vang mat thi coi nhu da doc (khong dam bao chua doc
 * khi khong co bang chung).
 * timeAgo tinh tu latest_message.created_at that (truoc day hardcode "1d").
 */
internal fun LocketXApiClient.parseConversationDocument(doc: JsonObject, userUid: String): Conversation? =
    parseConversation(optString(doc, "name"), RestFields(asObj(doc, "fields")), userUid)

internal fun LocketXApiClient.parseConversation(name: String, fields: FirestoreFields, userUid: String): Conversation? {
    val convId = fields.text("uid").ifBlank { name.substringAfterLast('/') }
    if (convId.isBlank()) return null

    // Nguoi doi dien: members[] tru myUid (fallback: field user_id/other_user_id cu)
    val members = fields.strings("members")
    val otherUid = members.firstOrNull { it != userUid }
        ?: fields.text("user_id").ifBlank { fields.text("other_user_id") }

    // Tin cuoi: latest_message that; fallback field cu neu server con ghi
    val latestMsg = fields.map("latest_message")
    val lastMsg = latestMsg?.text("body").orEmpty()
    val lastMsgAtMs = latestMsg?.timestamp("created_at")?.toEpochMilli()
    val latestSender = latestMsg?.text("sender").orEmpty()
    val latestThumb = latestMsg?.text("thumbnail_url").orEmpty()
    val fallbackMsg = fields.text("last_message")
    val fallbackAtMs = fields.timestamp("last_message_date")?.toEpochMilli()

    // Preview that, theo thu tu uu tien:
    // 1. body that cua tin cuoi; 2. "Da gui khoanh khac" CHI khi tin cuoi
    // that su la 1 moment (co thumbnail, khong body) do chinh minh gui;
    // 3. field last_message cu (neu server con ghi); 4. de trong.
    // Khong bia chuoi chung cho moi hang khi khong co du lieu that.
    val finalMsg = when {
        lastMsg.isNotBlank() -> lastMsg
        latestThumb.isNotBlank() && latestSender == userUid -> "Đã gửi khoảnh khắc"
        fallbackMsg.isNotBlank() -> fallbackMsg
        else -> ""
    }
    val lastMessageAtMs = lastMsgAtMs ?: fallbackAtMs
    val timeAgo = lastMessageAtMs?.let { formatTimeAgo(it / 1000) } ?: ""

    // Chua doc: chi khi is_read == false ro rang
    val isRead = fields.boolean("is_read")
    val unread = if (isRead == false) 1 else 0


    return Conversation(
                    id = convId,
                    friend = Friend(uid = otherUid, username = otherUid, displayName = ""),
                    lastMessage = finalMsg,
                    timeAgo = timeAgo,
                    unreadCount = unread,
                    lastMessageAtMs = lastMessageAtMs,
                    otherLastReadAtMs = fields.timestamp("other_last_read_message_created_at")?.toEpochMilli(),
                    otherLastDeliveredAtMs = fields.timestamp("other_last_delivered_message_created_at")?.toEpochMilli(),
                    sendReadReceipt = fields.boolean("send_read_receipt")
                )
}

internal fun LocketXApiClient.listenConversations(account: String): kotlinx.coroutines.flow.Flow<LiveDelta<Conversation>> = kotlinx.coroutines.flow.flow {
    check(account == getUid() && ensureFreshToken()) { "Phiên đăng nhập không hợp lệ" }
    val db = "projects/locket-4252a/databases/(default)"
    realtime.listen(db, "$db/documents/users/$account", "conversations", "__name__", null, checkNotNull(getToken())).collect { event ->
        val records = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            event.documents.map {
                requireNotNull(parseConversation(it.name, ProtoFields(it.fieldsMap), account)) { "Missing realtime conversation id" }
            }
        }
        emit(LiveDelta(records, event.deletedIds + event.removedIds, event.ready))
    }
}

internal fun LocketXApiClient.listenInbox(account: String): kotlinx.coroutines.flow.Flow<LiveDelta<String>> = kotlinx.coroutines.flow.flow {
    check(account == getUid() && ensureFreshToken()) { "Phiên đăng nhập không hợp lệ" }
    val db = "projects/locket-4252a/databases/(default)"
    val documentToSender = mutableMapOf<String, String>()
    realtime.listen(db, "$db/documents/users/$account", "incoming_friend_requests", "__name__", null, checkNotNull(getToken())).collect { event ->
        if (event.ready) documentToSender.clear()
        val removed = (event.deletedIds + event.removedIds).map { documentToSender.remove(it) ?: it }.toSet()
        val added = event.documents.map { doc ->
            val docId = doc.name.substringAfterLast('/')
            val sender = ProtoFields(doc.fieldsMap).text("requesting_user").ifBlank { docId }
            documentToSender[docId] = sender
            sender
        }.filter { it.isNotBlank() }
        emit(LiveDelta(added, removed, event.ready))
    }
}

internal fun LocketXApiClient.listenFriends(account: String) = listenSocialDocumentIds(account, "friends")

internal fun LocketXApiClient.listenOutgoingFriendRequests(account: String) = listenSocialDocumentIds(account, FriendsApi.OUTGOING_COLLECTION)

internal suspend fun LocketXApiClient.fetchOutgoingFriendRequestIds(account: String): List<String> = withContext(Dispatchers.IO) {
    check(account == getUid() && ensureFreshToken() && account == getUid()) { "Phiên đăng nhập không hợp lệ" }
    FriendsApi.listOutgoingIds(client, gson, LocketXApiClient.FIRESTORE_BASE_URL, account, checkNotNull(getToken()))
}

internal suspend fun LocketXApiClient.resolveOutgoingFriendRequests(account: String, ids: List<String>): List<FriendRequest> = withContext(Dispatchers.IO) {
    check(account == getUid())
    val names = resolveUserNames(ids, needsUsername = true)
    check(account == getUid())
    ids.map { uid ->
        val name = names[uid]
        FriendRequest(uid, username = cachedName(uid)?.username.orEmpty(),
            displayName = name?.first ?: uid, avatarUrl = name?.second.orEmpty())
    }
}

internal fun LocketXApiClient.listenSocialDocumentIds(account: String, collection: String): kotlinx.coroutines.flow.Flow<LiveDelta<String>> = kotlinx.coroutines.flow.flow {
    check(account == getUid() && ensureFreshToken() && account == getUid()) { "Phiên đăng nhập không hợp lệ" }
    val db = "projects/locket-4252a/databases/(default)"
    realtime.listen(db, "$db/documents/users/$account", collection, "__name__", null, checkNotNull(getToken())).collect { event ->
        emit(LiveDelta(event.documents.map { it.name.substringAfterLast('/') }.filter { it.isNotBlank() }, event.deletedIds + event.removedIds, event.ready))
    }
}

internal suspend fun LocketXApiClient.fetchConversations(userUid: String, resolveNames: Boolean = true): Result<List<Conversation>> = withContext(Dispatchers.IO) {
    try {
        check(userUid == getUid() && ensureFreshToken() && userUid == getUid()) { "Chưa đăng nhập" }
        val token = checkNotNull(getToken())
        val url = "${LocketXApiClient.FIRESTORE_BASE_URL}/users/$userUid/conversations".toHttpUrl()
        val conversations = linkedMapOf<String, Conversation>()
        val seenTokens = hashSetOf<String>()
        var pageToken: String? = null
        do {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            check(userUid == getUid()) { "Phiên đăng nhập đã thay đổi" }
            val pageUrl = url.newBuilder().apply {
                pageToken?.let { addQueryParameter("pageToken", it) }
            }.build()
            val request = Request.Builder().url(pageUrl)
                .addHeader("Authorization", "Bearer $token").build()
            val page = awaitHttp(request, client) { response ->
                if (!response.isSuccessful) error(momentResponseDiagnostic("Firestore/conversations", response.code,
                    response.peekBody(16_384L).string(), "Không tải được dữ liệu"))
                gson.fromJson(response.body.string(), JsonObject::class.java)
                    ?: error("Phản hồi trò chuyện trống")
            }
            check(!page.has("error") && (page.size() == 0 || page.has("documents") || page.has("nextPageToken"))) {
                "Phản hồi trò chuyện không hợp lệ"
            }
            page.get("documents")?.asJsonArray?.forEach { entry ->
                val document = entry.asJsonObject
                require(asObj(document, "fields") != null) { "Tài liệu trò chuyện thiếu dữ liệu" }
                val conversation = requireNotNull(parseConversationDocument(document, userUid))
                conversations[conversation.id] = conversation
            }
            pageToken = page.get("nextPageToken")?.let { next ->
                require(next.isJsonPrimitive && next.asJsonPrimitive.isString)
                next.asString.takeIf { it.isNotBlank() }
            }
            check(pageToken == null || seenTokens.add(pageToken)) { "Con trỏ trò chuyện bị lặp" }
        } while (pageToken != null)
        val convList = conversations.values.toList()
        // Resolve ten that — khong gan uid lam ten nua.
        // Chuoi fallback: (b) fetchUsers (batch 10) -> (c) Firestore
        // users/{uid} doc (xem fetchUserProfileFromDoc) -> (d) UID that.
        // (a) Room friends cache do ViewModel overlay them sau khi goi ham nay.
        val names = if (resolveNames) resolveUserNames(convList.map { it.friend.uid }.distinct())
            else cachedUserNames(convList.map { it.friend.uid })
        val resolved = convList.map { c ->
            val resolvedName = names[c.friend.uid]
            if (resolvedName != null) {
                c.copy(friend = c.friend.copy(displayName = resolvedName.first, avatarUrl = resolvedName.second))
            } else {
                val docFriend = if (resolveNames) fetchUserProfileFromDoc(c.friend.uid) else null
                if (docFriend != null) {
                    c.copy(friend = docFriend)
                } else {
                    c.copy(friend = c.friend.copy(displayName = c.friend.uid))
                }
            }
        }

        Result.success(resolved.sortedWith(compareByDescending<Conversation> { it.lastMessageAtMs }.thenBy { it.id }))
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
}

/**
 * Lay tin nhan that cua 1 cuoc tro chuyen tu Firestore REST:
 * GET conversations/{conversationId}/messages (pageSize 100), sap xep
 * theo created_at giam dan o server — giong goc: onSnapshot tren
 * messagesCollection orderBy('created_at', 'desc').limit(N) (bundle
 * ~1732028); hien thi thi dao lai cu -> moi o client.
 * Field doc xem parseChatMessageJson.
 *
 * Phan trang tin cu: Firestore REST list tra `nextPageToken` trong
 * response khi con trang sau — truyen lai lam `pageToken` de lay tiep
 * 100 tin cu hon. Token nay la cursor theo document cuoi trang (ben
 * khi tin moi den trong luc polling), khong phai offset. Chon cach nay
 * thay vi cursor created_at nhu startAfter(Timestamp) cua goc (bundle
 * ~1732860: orderBy desc + limit + startAfter(Timestamp.fromMillis(
 * oldestCreatedAt))): REST list khong co startAfter, muon dung kieu
 * goc phai doi sang runQuery/structuredQuery nhu fetchHistoryPage,
 * trong khi nextPageToken cua list da du va dung chuan REST.
 * Het tin cu khi nextPageToken == null.
 */
data class ChatMessagesPage(val messages: List<ChatMessage>, val nextPageToken: String?)

internal suspend fun LocketXApiClient.fetchChatMessages(conversationId: String, pageToken: String? = null, pageSize: Int = 100): Result<ChatMessagesPage> = withContext(Dispatchers.IO) {
    val token = getToken()
    if (token.isNullOrBlank()) {
        return@withContext Result.failure(Exception("Chưa đăng nhập"))
    }
    val myUid = getUid() ?: ""
    try {
        val urlBuilder = StringBuilder("${LocketXApiClient.FIRESTORE_BASE_URL}/conversations/$conversationId/messages?pageSize=${pageSize.coerceIn(1, 100)}&orderBy=created_at%20desc")
        if (!pageToken.isNullOrBlank()) {
            urlBuilder.append("&pageToken=").append(URLEncoder.encode(pageToken, "UTF-8"))
        }
        val req = Request.Builder()
            .url(urlBuilder.toString())
            .addHeader("Authorization", "Bearer $token")
            .get()
            .build()
        val (code, responseBytes) = awaitHttpBytes(req)
        if (code !in 200..299) {
            return@withContext Result.failure(Exception(momentResponseDiagnostic("Firestore/messages", code,
                responseBytes.toString(Charsets.UTF_8), "Không tải được tin nhắn")))
        }
        if (RustLocketXCore.isAvailable) {
            val page = RustLocketXCore.parseChat(responseBytes, conversationId, myUid)
            return@withContext Result.success(ChatMessagesPage(page.messages, page.nextPageToken))
        }
        val json = gson.fromJson(responseBytes.toString(Charsets.UTF_8), JsonObject::class.java)
        val documents = json.getAsJsonArray("documents") ?: JsonArray()
        val messages = mutableListOf<ChatMessage>()
        for (docElem in documents) {
            val parsed = parseChatMessageJson(docElem.asJsonObject, conversationId, myUid)
            if (parsed != null) messages.add(parsed)
        }
        // Sap xep cu -> moi de hien thi; dedupe theo id that (khong sinh id gia)
        val deduped = messages.distinctBy { it.id }.sortedWith(compareBy<ChatMessage> { it.createdAtMs }.thenBy { it.id })
        val nextPageToken = json.get("nextPageToken")?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }
        Result.success(ChatMessagesPage(deduped, nextPageToken))
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
}

internal suspend fun LocketXApiClient.markConversationAsRead(conversationId: String, owner: String): Result<Boolean> =
    chatActions.markConversationAsRead(conversationId, owner)

internal suspend fun LocketXApiClient.sendChatMessageReaction(conversationId: String, messageId: String, emoji: String): Result<Boolean> =
    chatActions.sendChatMessageReaction(conversationId, messageId, emoji)

internal suspend fun LocketXApiClient.removeChatMessageReaction(conversationId: String, messageId: String, emoji: String): Result<Boolean> =
    chatActions.removeChatMessageReaction(conversationId, messageId, emoji)

internal suspend fun LocketXApiClient.deleteChatMessage(messageUid: String, conversationUid: String): Result<Boolean> =
    chatActions.deleteChatMessage(messageUid, conversationUid)

internal suspend fun LocketXApiClient.reportMessage(messageUid: String, conversationUid: String): Result<Boolean> =
    chatActions.reportMessage(messageUid, conversationUid)

internal suspend fun LocketXApiClient.sendChatMessage(
    receiverUid: String, message: String, momentUid: String?, clientToken: String, expectedUid: String
): Result<Boolean> = withContext(Dispatchers.IO) {
    try {
        val payload = RustLocketXCore.buildSendChatMessagePayload(receiverUid, message, momentUid, clientToken)
        check(getUid() == expectedUid) { "Phiên đăng nhập đã thay đổi" }
        if (!ensureFreshToken()) error("Phiên đăng nhập hết hạn hoặc không thể làm mới")
        // Preserve the actual callable error instead of masking every
        // network/server failure behind the same generic toast.
        var httpCode: Int? = null
        val bytes = callEndpointBytes("sendChatMessageV2", payload, propagateFailure = true, cancellable = true,
            expectedUid = expectedUid, onHttpCode = { httpCode = it })
            ?: error("Máy chủ không trả dữ liệu")
        val root = gson.fromJson(bytes.toString(Charsets.UTF_8), JsonObject::class.java)
            ?: error("Phản hồi gửi tin nhắn trống")
        val result = asObj(root, "result") ?: root
        val status = optString(result, "status").toIntOrNull()
        val callableError = asObj(root, "error")
        if (callableError == null && status != null && status in 200..299) {
            Result.success(true)
        } else {
            val errors = result.get("errors")?.takeIf { it.isJsonArray }?.asJsonArray
            val firstError = errors?.firstOrNull()
            val detail = when {
                firstError?.isJsonPrimitive == true -> firstError.asString
                firstError?.isJsonObject == true -> optString(firstError.asJsonObject, "message")
                else -> ""
            }.ifBlank { optString(result, "message") }
                .ifBlank { optString(callableError, "message") }
                .ifBlank { optString(callableError, "status") }
                .ifBlank { if (status != null) "Máy chủ trả mã $status" else "Phản hồi không có trạng thái xác nhận" }
            Result.failure(Exception(momentResponseDiagnostic("sendChatMessageV2", httpCode, bytes.toString(Charsets.UTF_8), detail)))
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
}

// ==========================================
// 5. UPLOAD & POST MOMENT
// ==========================================

/**
 * Parse 1 document tin nhan Firestore REST thanh ChatMessage.
 * Field da xac minh tu ham toMessage trong bundle goc (xem Models.kt).
 * Tra ve null neu doc khong co body/sender/created_at hop le.
 */
internal fun LocketXApiClient.parseChatMessageJson(doc: JsonObject, conversationId: String, myUid: String): ChatMessage? {
    val fields = asObj(doc, "fields") ?: return null
    val id = optString(doc, "name").substringAfterLast('/')
    return parseChatMessage(id, RestFields(fields), conversationId, myUid)
}
