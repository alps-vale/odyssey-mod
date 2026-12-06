package org.odyssey.mod.chat

import net.minecraft.util.Util
import net.minecraft.network.chat.Component
import net.minecraft.util.FormattedCharSequence
import net.minecraft.util.FormattedCharSink
import org.odyssey.mod.network.RankColors
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Discord's enhanced role styles as moving sender names. Only colours Discord supplies are used:
 * a gradient role (primary and secondary) or a holographic role (with tertiary) flows through
 * exactly those stops, and a solid role never moves.
 */
internal object RoleColorMotion {
    /** One full trip of the palette through a name. */
    const val PERIOD_MILLIS = 3_600L

    /** The player's `animatedRoleColors` setting; off leaves the static gradient. */
    @Volatile
    var enabled: Boolean = true

    private val names = Collections.synchronizedMap(WeakHashMap<Component, List<NameSpan>>())

    fun animates(colors: RankColors): Boolean = colors.secondary != null

    /**
     * The colour of a name's character [index] of [count] at [timeMillis]. The palette is a cycle
     * through Discord's stops, and a name spans the same part of it as the static gradient, so at
     * phase zero this is exactly [static] and motion only shifts it along.
     */
    fun color(colors: RankColors, index: Int, count: Int, timeMillis: Long): Int {
        val stops = listOfNotNull(colors.primary, colors.secondary, colors.tertiary)
        if (stops.size == 1) return colors.primary
        val span = (stops.size - 1).toDouble() / stops.size
        val phase = Math.floorMod(timeMillis, PERIOD_MILLIS).toDouble() / PERIOD_MILLIS
        val along = if (count <= 1) 0.0 else index.toDouble() / (count - 1)
        // Subtracting the phase makes the colours travel left to right.
        val position = (along * span - phase).let { it - floor(it) } * stops.size
        val stop = position.toInt().coerceAtMost(stops.size - 1)
        return interpolate(stops[stop], stops[(stop + 1) % stops.size], position - stop)
    }

    /** The resting gradient, identical to [color] at phase zero. */
    fun static(colors: RankColors, index: Int, count: Int): Int = color(colors, index, count, 0)

    /** Marks the sender name in a chat component's first visual line as animated. */
    fun register(component: Component, span: NameSpan) {
        if (animates(span.colors)) names[component] = listOf(span)
    }

    fun spans(component: Component): List<NameSpan>? = names[component]

    fun reset() = names.clear()

    internal fun interpolate(start: Int, end: Int, amount: Double): Int {
        fun channel(shift: Int): Int {
            val from = start shr shift and 0xFF
            val to = end shr shift and 0xFF
            return (from + (to - from) * amount).roundToInt().coerceIn(0, 255)
        }
        return channel(16) shl 16 or (channel(8) shl 8) or channel(0)
    }
}

/** A sender name inside one visual chat line, by code-point position on that line. */
internal data class NameSpan(val start: Int, val length: Int, val colors: RankColors) {
    operator fun contains(position: Int): Boolean = position - start in 0 until length
}

/**
 * A chat line that re-colours its sender names whenever it is drawn, so names move without
 * rebuilding chat. With motion off it draws the line unchanged, in its static colours.
 */
internal class AnimatedNameLine(
    private val line: FormattedCharSequence,
    private val names: List<NameSpan>,
    private val clock: () -> Long = Util::getMillis,
) : FormattedCharSequence {
    override fun accept(sink: FormattedCharSink): Boolean {
        if (!RoleColorMotion.enabled) return line.accept(sink)
        val now = clock()
        var position = 0
        return line.accept { index, style, codePoint ->
            val name = names.firstOrNull { position in it }
            val shown = name?.let {
                style.withColor(RoleColorMotion.color(it.colors, position - it.start, it.length, now))
            } ?: style
            position++
            sink.accept(index, shown, codePoint)
        }
    }
}
