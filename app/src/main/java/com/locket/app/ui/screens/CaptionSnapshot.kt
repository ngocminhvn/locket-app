package com.locket.app.ui.screens

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.locket.app.model.CaptionOverlays

/** UI-confined snapshot shared by preview and upload; callers never mutate its overlay. */
internal class CaptionSnapshot(val overlay: JsonObject?) {
    val preview by lazy(LazyThreadSafetyMode.NONE) { CaptionOverlays.decode(overlay) }
    val wireJson by lazy(LazyThreadSafetyMode.NONE) {
        JsonArray().apply { overlay?.let { add(it) } }.toString()
    }
}
