package com.locket.app.core.network

import com.google.gson.Gson
import com.google.gson.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

internal object FriendsApi {
    const val OUTGOING_COLLECTION = "outgoing_friend_requests"

    fun listOutgoingIds(client: OkHttpClient, gson: Gson, base: String, account: String, token: String): List<String> {
        val collection = base.toHttpUrl().newBuilder()
            .addPathSegments("users").addPathSegment(account).addPathSegment(OUTGOING_COLLECTION).build()
        val ids = linkedSetOf<String>()
        val usedPageTokens = hashSetOf<String>()
        var pageToken: String? = null
        do {
            val url = collection.newBuilder().apply {
                pageToken?.let { addQueryParameter("pageToken", it) }
            }.build()
            val request = Request.Builder().url(url).header("Authorization", "Bearer $token").build()
            val page = client.newCall(request).execute().use { response ->
                check(response.isSuccessful) { momentResponseDiagnostic("Firestore/outgoing_friend_requests", response.code,
                    response.peekBody(16_384L).string(), "Không tải được lời mời đã gửi") }
                checkNotNull(gson.fromJson(response.body.string(), JsonObject::class.java))
            }
            page.getAsJsonArray("documents")?.forEach { document ->
                val uid = document.asJsonObject.get("name").asString.substringAfterLast('/')
                check(uid.isNotBlank())
                ids.add(uid)
            }
            pageToken = page.get("nextPageToken")?.asString?.takeIf { it.isNotBlank() }
            check(pageToken == null || usedPageTokens.add(pageToken))
        } while (pageToken != null)
        return ids.toList()
    }
}
