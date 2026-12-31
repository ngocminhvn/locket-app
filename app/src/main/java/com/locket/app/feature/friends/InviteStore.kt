package com.locket.app.feature.friends

import android.content.Context
import com.locket.app.core.network.InviteLink
import com.locket.app.core.network.PendingInvite
import kotlinx.coroutines.flow.MutableStateFlow

/** All changes are serialized on the main thread, including intent delivery. */
internal object InviteStore {
    val current = MutableStateFlow<PendingInvite?>(null)
    private fun prefs(context: Context) = context.getSharedPreferences("pending_invite", Context.MODE_PRIVATE)

    fun restore(context: Context, owner: String) {
        val p = prefs(context)
        val link = InviteLink.parse(p.getString("url", null).orEmpty())
        val saved = link?.let {
            PendingInvite(it, p.getString("source", "").orEmpty(), p.getLong("received", 0),
                p.getString("owner", "").orEmpty(), p.getString("version", "").orEmpty())
        }
        save(context, saved?.forAccount(owner, System.currentTimeMillis()))
    }

    fun receive(context: Context, link: InviteLink, owner: String, source: String) {
        val next = PendingInvite(link, source, System.currentTimeMillis(), owner)
        save(context, current.value?.replace(next) ?: next)
    }

    fun dismiss(context: Context, version: String) = save(context, current.value?.dismiss(version))

    private fun save(context: Context, item: PendingInvite?) {
        val editor = prefs(context).edit().clear()
        if (item != null) {
            editor.putString("url", item.link.url).putString("source", item.source)
                .putLong("received", item.received).putString("owner", item.owner)
                .putString("version", item.version)
        }
        editor.apply()
        current.value = item
    }
}
