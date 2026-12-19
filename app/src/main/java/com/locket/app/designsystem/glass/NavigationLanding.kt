package com.locket.app.designsystem.glass

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

/** Distances are in tab widths, velocity is in tabs per second (V3, medium). */
internal fun navigationLanding(
    origin: Float, position: Float, velocity: Float, last: Int
): Int {
    val start = origin.roundToInt()
    val delta = position - origin
    val speed = velocity.coerceIn(-14f, 14f).takeIf { abs(it) >= 0.85f } ?: 0f
    var target = (position + speed * 0.13f).roundToInt()
    if (abs(speed) > 1.65f && abs(target - position) < 0.42f &&
        (target - position).sign != speed.sign) {
        target += speed.sign.toInt()
    }
    if (abs(delta) > 0.26f && target == start && speed * delta > 0f) {
        target += delta.sign.toInt()
    }
    if (abs(target - start) >= 2 && abs(delta) < 1.25f && abs(speed) < 7.4f) {
        target = start + (target - start).sign
    }
    return target.coerceIn(0, last)
}
