package com.locket.app.core.network

import com.google.firestore.v1.FirestoreGrpc
import com.google.firestore.v1.ListenRequest
import com.google.firestore.v1.ListenResponse
import com.google.firestore.v1.StructuredQuery
import com.google.firestore.v1.Target
import com.google.firestore.v1.TargetChange
import com.google.firestore.v1.Document
import com.google.firestore.v1.Value
import io.grpc.Context
import io.grpc.Metadata
import io.grpc.ManagedChannel
import io.grpc.Status
import io.grpc.okhttp.OkHttpChannelBuilder
import io.grpc.stub.MetadataUtils
import io.grpc.stub.StreamObserver
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.buffer

/** Only controlled stage/reason strings and numeric status codes may reach logcat. */
internal class ListenFailure(val reason: String, val status: Int? = null, val detail: String? = null) : IllegalStateException(reason)

// Never print raw server descriptions: they can include document paths and IDs.
internal fun classifyListenDescription(message: String?): String {
    val value = message.orEmpty().lowercase(java.util.Locale.ROOT)
    return when {
        value.isBlank() -> "empty"
        "index" in value && ("build" in value || "not ready" in value) -> "index_not_ready"
        "index" in value && ("require" in value || "missing" in value || "not found" in value || "disabled" in value) -> "index_required_or_disabled"
        "realtime" in value || "real-time" in value || "listen" in value && "not supported" in value -> "realtime_restriction"
        "app check" in value || "appcheck" in value -> "app_check"
        "database" in value && ("not found" in value || "does not exist" in value || "not enabled" in value || "disabled" in value || "mode" in value) -> "database_configuration"
        "permission" in value || "security rules" in value -> "permission"
        "order" in value || "sort" in value -> "query_order"
        "query" in value -> "query_constraint"
        else -> "other"
    }
}

internal fun buildListenQuery(collection: String, orderField: String, limit: Int?): StructuredQuery =
    StructuredQuery.newBuilder()
        .addFrom(StructuredQuery.CollectionSelector.newBuilder().setCollectionId(collection))
        .apply {
            // Whole collections do not need descending document-ID ordering.
            // Firestore defaults to ascending __name__ for an unordered collection.
            if (orderField != "__name__" || limit != null) {
                addOrderBy(StructuredQuery.Order.newBuilder().setField(StructuredQuery.FieldReference.newBuilder().setFieldPath(orderField))
                    .setDirection(StructuredQuery.Direction.DESCENDING))
                if (orderField != "__name__") addOrderBy(StructuredQuery.Order.newBuilder()
                    .setField(StructuredQuery.FieldReference.newBuilder().setFieldPath("__name__"))
                    .setDirection(StructuredQuery.Direction.DESCENDING))
            }
            if (limit != null) setLimit(com.google.protobuf.Int32Value.of(limit))
        }.build()

/** Avoid retry storms on permission/index/configuration failures. */
internal fun slowListenRetry(error: Throwable): Boolean {
    val causes = generateSequence(error) { it.cause?.takeIf { cause -> cause !== it } }.take(8).toList()
    if (causes.any { it is LinkageError }) return true
    val failure = causes.filterIsInstance<ListenFailure>().firstOrNull()
    if (failure?.reason == "transport_disabled_after_linkage_error") return true
    val code = failure?.status?.let { Status.fromCodeValue(it).code }
        ?: Status.fromThrowable(error).code
    return code in setOf(Status.Code.PERMISSION_DENIED, Status.Code.FAILED_PRECONDITION,
        Status.Code.INVALID_ARGUMENT, Status.Code.NOT_FOUND, Status.Code.UNIMPLEMENTED,
        Status.Code.UNAUTHENTICATED, Status.Code.RESOURCE_EXHAUSTED)
}

internal fun listenDiagnostic(error: Throwable): String {
    val causes = generateSequence(error) { it.cause?.takeIf { cause -> cause !== it } }.take(8).toList()
    val known = causes.filterIsInstance<ListenFailure>().firstOrNull()
    val grpc = causes.firstOrNull { it is io.grpc.StatusException || it is io.grpc.StatusRuntimeException }
    val code = known?.status?.let { Status.fromCodeValue(it).code.name }
        ?: grpc?.let { Status.fromThrowable(it).code.name }
    val detail = known?.detail ?: grpc?.let { classifyListenDescription(Status.fromThrowable(it).description) }
    val origin = causes.last().stackTrace.firstOrNull()?.let {
        "${it.className}.${it.methodName}:${it.lineNumber}"
    } ?: "unknown"
    return "reason=${known?.reason ?: "unclassified"}; grpc=${code ?: "none"}; detail=${detail ?: "none"}; " +
        "classes=${causes.joinToString(" -> ") { it.javaClass.simpleName }}; at=$origin"
}

/** Firestore bidirectional Listen RPC, authenticated by the existing ID token.
 * Query removals (window eviction) are not document deletes. */
internal class FirestoreListen {
    // Share the HTTP/2 transport, not authentication or per-query state.
    private val channelLock = Any()
    private var sharedChannel: ManagedChannel? = null
    private var channelUsers = 0

    private fun acquireChannel(): ManagedChannel = synchronized(channelLock) {
        val channel = sharedChannel ?: OkHttpChannelBuilder.forAddress("firestore.googleapis.com", 443)
            .useTransportSecurity().build().also { sharedChannel = it }
        channelUsers++
        channel
    }

    private fun releaseChannel(channel: ManagedChannel) = synchronized(channelLock) {
        check(sharedChannel === channel && channelUsers > 0)
        channelUsers--
        if (channelUsers == 0) {
            sharedChannel = null
            channel.shutdownNow()
        }
        Unit
    }

    data class Delta(
        val documents: List<Document> = emptyList(),
        val deletedIds: Set<String> = emptySet(),
        val ready: Boolean = false,
        val removedIds: Set<String> = emptySet()
    )

    fun listen(database: String, parent: String, collection: String, orderField: String, limit: Int?, token: String) = callbackFlow {
        val channel = acquireChannel()
        val rpcContext = Context.current().withCancellation()
        val headers = Metadata().apply {
            put(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER), "Bearer $token")
            put(Metadata.Key.of("google-cloud-resource-prefix", Metadata.ASCII_STRING_MARSHALLER), database)
        }
        val snapshot = FirestoreListenState(bounded = limit != null)
        val observer = object : StreamObserver<ListenResponse> {
            override fun onNext(value: ListenResponse) {
                try {
                    val delta = snapshot.accept(value)
                    if (delta != null && trySend(delta).isFailure) {
                        close(ListenFailure("listener_buffer_closed"))
                    }
                } catch (e: Exception) { close(e) }
                catch (e: LinkageError) { close(e) }
                catch (e: AssertionError) { close(IllegalStateException("Firestore response processing failed", e)) }
            }
            override fun onError(t: Throwable) {
                if (!rpcContext.isCancelled) android.util.Log.w("LocketXListen", "RPC $collection: " + listenDiagnostic(t))
                close(t)
            }
            override fun onCompleted() { close(ListenFailure("rpc_completed")) }
        }
        var stage = "query_build"
        try {
            val query = buildListenQuery(collection, orderField, limit)
            val request = ListenRequest.newBuilder().setDatabase(database)
                .setAddTarget(Target.newBuilder().setTargetId(LISTEN_TARGET_ID)
                    .setQuery(Target.QueryTarget.newBuilder().setParent(parent).setStructuredQuery(query))).build()
            // Initialize descriptor accessors on the caller before entering gRPC's
            // asynchronous executor. The request is real, not fabricated data.
            stage = "descriptor_init"
            request.allFields
            Target.getDefaultInstance().allFields
            StructuredQuery.getDefaultInstance().allFields
            ListenResponse.getDefaultInstance().allFields
            Document.getDefaultInstance().allFields
            Value.getDefaultInstance().allFields
            TargetChange.getDefaultInstance().allFields
            FirestoreGrpc.getListenMethod()
            stage = "rpc_start"
            rpcContext.run {
                val stream = FirestoreGrpc.newStub(channel)
                    .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers))
                    .withDeadlineAfter(50, java.util.concurrent.TimeUnit.MINUTES).listen(observer)
                stream.onNext(request)
            }
            stage = "rpc_wait"
            awaitClose()
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) {
            android.util.Log.w("LocketXListen", "Setup $collection stage=$stage: " + listenDiagnostic(e))
            close(e)
        }
        catch (e: LinkageError) {
            android.util.Log.w("LocketXListen", "Setup $collection stage=$stage: " + listenDiagnostic(e))
            close(e)
        }
        catch (e: AssertionError) {
            android.util.Log.w("LocketXListen", "Setup $collection stage=$stage: " + listenDiagnostic(e))
            close(IllegalStateException("Firestore transport initialization failed", e))
        }
        finally { rpcContext.cancel(null); releaseChannel(channel) }
    }.buffer(256)

}

private const val LISTEN_TARGET_ID = 1

/** State belongs to one RPC and is discarded on disconnect. */
internal class FirestoreListenState(private val bounded: Boolean) {
    private val initial = linkedMapOf<String, Document>()
    private val active = mutableMapOf<String, String>()
    private var current = false

    fun accept(value: ListenResponse): FirestoreListen.Delta? = when (value.responseTypeCase) {
        ListenResponse.ResponseTypeCase.DOCUMENT_CHANGE -> {
            val change = value.documentChange
            val doc = change.document
            when (LISTEN_TARGET_ID) {
                in change.targetIdsList -> {
                    val id = doc.fieldsMap["canonical_uid"]?.stringValue?.takeIf { it.isNotBlank() }
                        ?: doc.name.substringAfterLast('/')
                    active[doc.name] = id
                    if (!current) initial[doc.name] = doc
                    if (current) FirestoreListen.Delta(documents = listOf(doc)) else null
                }
                in change.removedTargetIdsList -> remove(doc.name, deleted = false)
                else -> null
            }
        }
        ListenResponse.ResponseTypeCase.DOCUMENT_DELETE ->
            remove(value.documentDelete.document, deleted = true)
        ListenResponse.ResponseTypeCase.DOCUMENT_REMOVE ->
            remove(value.documentRemove.document, deleted = false)
        ListenResponse.ResponseTypeCase.TARGET_CHANGE -> targetChange(value.targetChange)
        ListenResponse.ResponseTypeCase.FILTER -> {
            val filter = value.filter
            if (filter.targetId == LISTEN_TARGET_ID && filter.count != active.size) {
                throw ListenFailure("existence_filter_mismatch")
            }
            null
        }
        else -> null
    }

    private fun remove(name: String, deleted: Boolean): FirestoreListen.Delta? {
        initial.remove(name)
        val id = active.remove(name) ?: name.substringAfterLast('/')
        if (!current) return null
        return when {
            deleted -> FirestoreListen.Delta(deletedIds = setOf(id))
            !bounded -> FirestoreListen.Delta(removedIds = setOf(id))
            else -> null
        }
    }

    private fun targetChange(change: TargetChange): FirestoreListen.Delta? {
        if (change.targetIdsCount != 0 && LISTEN_TARGET_ID !in change.targetIdsList) return null
        return when (change.targetChangeType) {
            TargetChange.TargetChangeType.CURRENT -> {
                if (current) null else {
                    current = true
                    FirestoreListen.Delta(documents = initial.values.toList(), ready = true).also { initial.clear() }
                }
            }
            TargetChange.TargetChangeType.RESET -> {
                current = false
                initial.clear()
                active.clear()
                null
            }
            TargetChange.TargetChangeType.REMOVE -> throw ListenFailure("target_removed", if (change.hasCause()) change.cause.code else null,
                classifyListenDescription(if (change.hasCause()) change.cause.message else null))
            else -> null
        }
    }
}
