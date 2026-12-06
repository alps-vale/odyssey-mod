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
 * Discord's enhanced role styles as moving sender names and rank badges. Only colours Discord
 * supplies are used: a gradient role (primary and secondary) or a holographic role (with tertiary)
 * flows through exactly those stops, and a solid role never moves.
 */
internal object RoleColorMotion {
    /** One full trip of the palette through a name. */
    const val PERIOD_MILLIS = 3_600L

    /** The player's `animatedRoleColors` setting; off leaves the static gradient. */
    @Volatile
    var enabled: Boolean = true

    private val names = Collections.synchronizedMap(WeakHashMap<Component, List<MovingSpan>>())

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

    /** Marks the sender's badge and name in a chat component's first visual line as animated. */
    fun register(component: Component, vararg spans: MovingSpan) {
        val moving = spans.filter { animates(it.colors) }
        if (moving.isNotEmpty()) names[component] = moving
    }

    fun spans(component: Component): List<MovingSpan>? = names[component]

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

/** Part of one visual chat line that moves with a role's colours, by code-point position on that line. */
internal sealed interface MovingSpan {
    val colors: RankColors

    /** The colour of the code point at [position] at [timeMillis], or null if it is not part of this span. */
    fun color(position: Int, timeMillis: Long): Int?
}

/** A sender name: each character takes its place along the role's palette. */
internal data class NameSpan(val start: Int, val length: Int, override val colors: RankColors) : MovingSpan {
    operator fun contains(position: Int): Boolean = position - start in 0 until length

    override fun color(position: Int, timeMillis: Long): Int? =
        if (position in this) RoleColorMotion.color(colors, position - start, length, timeMillis) else null
}

/**
 * A sender's rank badge: its background moves pixel by pixel in step with the name, and its
 * label keeps its own colour. [pixels] gives, for each of the badge's code points from [start],
 * the background pixel it draws, or -1 for the label and spacing.
 */
internal class BadgeSpan(
    private val start: Int,
    private val pixels: IntArray,
    private val width: Int,
    override val colors: RankColors,
) : MovingSpan {
    override fun color(position: Int, timeMillis: Long): Int? {
        val pixel = pixels.getOrNull(position - start)?.takeIf { it >= 0 } ?: return null
        return RoleColorMotion.color(colors, pixel, width, timeMillis)
    }
}

/**
 * A chat line that re-colours its sender's badge and name whenever it is drawn, so they move
 * without rebuilding chat. With motion off it draws the line unchanged, in its static colours.
 */
internal class AnimatedNameLine(
    private val line: FormattedCharSequence,
    private val names: List<MovingSpan>,
    private val clock: () -> Long = Util::getMillis,
) : FormattedCharSequence {
    override fun accept(sink: FormattedCharSink): Boolean {
        if (!RoleColorMotion.enabled) return line.accept(sink)
        val now = clock()
        var position = 0
        return line.accept { index, style, codePoint ->
            val color = names.firstNotNullOfOrNull { it.color(position, now) }
            val shown = color?.let(style::withColor) ?: style
            position++
            sink.accept(index, shown, codePoint)
        }
    }
}
