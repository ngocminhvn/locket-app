package com.locket.app.core.network

import com.google.gson.JsonNull
import com.google.gson.JsonObject

/** The callable accepts an explicit JSON null to unregister this installation. */
internal fun notificationTokenPayload(token: String?, installationId: String): JsonObject {
    require((token == null || token.isNotBlank()) && installationId.isNotBlank())
    return JsonObject().apply {
        add("data", JsonObject().apply {
            if (token == null) add("notification_token", JsonNull.INSTANCE)
            else addProperty("notification_token", token)
            addProperty("installation_id", installationId)
        })
    }
}
