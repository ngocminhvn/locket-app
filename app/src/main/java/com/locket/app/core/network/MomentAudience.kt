package com.locket.app.core.network

import com.google.gson.JsonArray
import com.google.gson.JsonObject

/** Private posts use empty recipients with an explicit self-only flag; never drop that flag. */
internal object MomentAudience {
    fun validate(owner: String, recipients: List<String>, selfOnly: Boolean, groupId: String? = null) {
        require(owner.isNotBlank()) { "Thiếu tài khoản gửi" }
        if (groupId != null) {
            require(groupId.isNotBlank() && !selfOnly && recipients.isEmpty()) { "Chỉ được chọn một nhóm, không gửi kèm người nhận khác" }
        }
        if (selfOnly) {
            require(recipients.isEmpty()) { "Khoảnh khắc riêng tư phải có danh sách người nhận rỗng" }
        } else {
            require(owner !in recipients) { "Danh sách gửi thường không được chứa chính bạn" }
        }
    }

    fun write(payload: JsonObject, owner: String, recipients: List<String>, selfOnly: Boolean, groupId: String? = null) {
        validate(owner, recipients, selfOnly, groupId)
        payload.add("recipients", JsonArray().apply { recipients.forEach { add(it) } })
        if (selfOnly) payload.addProperty("sent_to_self_only", true)
        else payload.remove("sent_to_self_only")
        if (groupId != null) payload.add("group", JsonObject().apply {
            addProperty("id", groupId)
            addProperty("message_client_token", "")
        }) else payload.remove("group")
    }
}
