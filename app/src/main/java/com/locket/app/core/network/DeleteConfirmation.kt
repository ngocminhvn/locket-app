package com.locket.app.core.network

import com.google.gson.JsonElement
import com.google.gson.JsonObject

/** Endpoint-specific acknowledgement rules. Transport must already be HTTP 2xx. */
internal object DeleteConfirmation {
    enum class Policy {
        MOMENT_UID, MOMENT_MUTATION, STATUS_200, STATUS_2XX, REMOVE_FRIEND, MUTATION_ACK, FRIEND_REQUEST_ACK
    }

    fun confirms(root: JsonElement?, expectedId: String, policy: Policy): Boolean {
        if (root?.isJsonObject != true || expectedId.isBlank()) return false
        val envelope = root.asJsonObject
        val result = envelope.get("result")
        // Firebase callable wraps its application response in result.
        // Reject malformed envelopes rather than treating them as a successful mutation.
        if (result != null && !result.isJsonObject) return false
        val response = result?.asJsonObject ?: envelope
        val layers = if (response === envelope) listOf(envelope) else listOf(envelope, response)
        if (layers.any(::hasError)) return false
        val dataObject = response.get("data")?.takeIf { it.isJsonObject }?.asJsonObject
        if (policy == Policy.MUTATION_ACK && dataObject?.let(::hasError) == true) return false
        return when (policy) {
            Policy.MOMENT_UID, Policy.MOMENT_MUTATION -> {
                val data = response.get("data")
                (policy != Policy.MOMENT_MUTATION || layers.all { layer ->
                    !layer.has("errors") && (!layer.has("status") || status(layer) == 200)
                }) && data?.isJsonArray == true &&
                    data.asJsonArray.all { it.isJsonPrimitive && it.asJsonPrimitive.isString } &&
                    data.asJsonArray.any { it.asString == expectedId }
            }
            Policy.STATUS_200 -> status(response) == 200
            Policy.STATUS_2XX -> status(response)?.let { it in 200..299 } == true
            // Missing status is acceptable only with an explicit boolean acknowledgement.
            Policy.MUTATION_ACK -> status(response)?.let { it in 200..299 } == true ||
                explicitSuccess(response) || (dataObject?.let(::explicitSuccess) == true)
            // Live deleteFriendRequest returns HTTP 200 with an empty result.
            // Keep this exception isolated to that endpoint.
            Policy.FRIEND_REQUEST_ACK -> (result?.isJsonObject == true && response.size() == 0) ||
                (dataObject?.let(::hasError) != true && (
                    status(response)?.let { it in 200..299 } == true ||
                    explicitSuccess(response) || dataObject?.let(::explicitSuccess) == true
                ))
            // Original removeFriend call site checks errors and status 401, not
            // the contents of data. HTTP failures are already rejected by transport.
            Policy.REMOVE_FRIEND -> result != null || response.has("status") ||
                response.has("data") || response.has("success") || response.has("errors")
        }
    }

    private fun explicitSuccess(obj: JsonObject): Boolean = obj.get("success")?.let {
        it.isJsonPrimitive && it.asJsonPrimitive.isBoolean && it.asBoolean
    } == true

    private fun status(obj: JsonObject): Int? =
        obj.get("status")?.takeUnless { it.isJsonNull }?.let {
            runCatching { it.asString.toInt() }.getOrNull()
        }

    private fun hasError(obj: JsonObject): Boolean {
        val statusField = obj.get("status")
        if (statusField != null && !statusField.isJsonNull &&
            status(obj)?.let { it in 200..299 } != true) return true
        if (obj.get("error")?.let { !it.isJsonNull } == true) return true
        val errors = obj.get("errors")
        if (errors != null && !errors.isJsonNull &&
            (!errors.isJsonArray || errors.asJsonArray.size() > 0)) return true
        val success = obj.get("success")
        return success != null && !success.isJsonNull &&
            (!success.isJsonPrimitive || !success.asJsonPrimitive.isBoolean || !success.asBoolean)
    }
}
