package org.odyssey.mod.chat

import net.minecraft.network.chat.Component
import net.minecraft.network.chat.FontDescription
import net.minecraft.network.chat.HoverEvent
import net.minecraft.network.chat.MutableComponent
import net.minecraft.network.chat.Style
import net.minecraft.network.chat.contents.objects.PlayerSprite
import net.minecraft.resources.Identifier
import net.minecraft.world.item.component.ResolvableProfile
import org.odyssey.mod.network.RankColors
import org.odyssey.mod.network.RankPresentation
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

internal object RankPillFactory {
    private const val LEFT = "\uE010\u2064"
    private const val RIGHT = "\uE011\u2064"
    private const val BACKGROUND = "\uE00F"
    private const val SMOOTH_BACKGROUND = "\uE005\uE020"
    private const val SMOOTH_CELL_END = "\uE010"
    private const val FOREGROUND = "\uE012"
    private const val DISCORD_MARK = '\uF8F2'
    private const val SYSTEM_MARK = '\uF8F4'
    private const val CONTINUATION_RAIL = '\uF8F3'
    private const val REPLY_SPINE = '\uF8F5'
    private const val DISCORD_FACE = '\uF8F6'
    private const val GUILD_FLAG = '\uF8F7'
    private const val GUILD_INITIALS = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
    private const val FIRST_INITIAL = 0xE100
    private const val ONE_PIXEL = '\uF8FD'
    /**
     * Back from the text column (four pixels in) to the window's edge, where Wynncraft starts each
     * guild line's mark: its flag on a message's first line, its bar on the lines below.
     */
    private const val SOURCE_PULL = "\uF8FE\uF8FE\uF8FE\uF8FE"
    /** A flag's tip ends at column 7; text starts at 11, Wynncraft's own guild text column. */
    private const val MARKER_PAD = "\uF8FD\uF8FD"
    private const val BACK_TO_FLAG = "\uF8FE\uF8FE\uF8FE\uF8FE\uF8FE\uF8FE\uF8FE\uF8FE\uF8FE\uF8FE\uF8FE\uF8FE"
    private const val PAST_INITIAL = "\uF8FD\uF8FD\uF8FD\uF8FD\uF8FD\uF8FD\uF8FD\uF8FD"
    /** From the bar (it advances to column 1) on to the text column. */
    private const val RAIL_PAD = 10
    /** Wynncraft's guild-chat aqua, which carries another guild's initial on its flag. */
    const val GUILD_AQUA = 0x55FFFF
    /** The Discord flag's deep, quiet blurple, which its bar and a reply's arrow share. */
    const val DISCORD_COLOR = 0x454E8F
    /** Discord's face, the same soft ink as on the flag, marking a quoted Discord original. */
    const val DISCORD_FACE_COLOR = 0xAEB4DF
    /** Another guild's flag: dark, with its initial in Wynncraft's guild-chat aqua. */
    const val GUILD_FLAG_COLOR = 0x24484D
    private const val PILL_LABEL_COLOR = 0x1F2126
    private const val PILL_CELL_WIDTH = 6
    private val pillFont =
        FontDescription.Resource(Identifier.fromNamespaceAndPath("odyssey", "pill"))
    private val discordFont =
        FontDescription.Resource(Identifier.fromNamespaceAndPath("odyssey", "discord_bridge"))

    fun rank(role: RankPresentation): MutableComponent = badge(role).component

    /** A sender's rank badge, with what a moving role colour needs to shift its background. */
    fun badge(role: RankPresentation): Badge = pill(boundedLabel(role.label), role.colors)

    fun label(label: String, colors: RankColors): MutableComponent =
        pill(boundedLabel(label), colors).component

    /**
     * A rank badge, and for each of its code points the background pixel it draws, or -1 for the
     * label and spacing, out of [width] gradient pixels.
     */
    class Badge(val component: MutableComponent, private val pixels: IntArray, private val width: Int, private val colors: RankColors) {
        /** The badge's moving background when it starts at code point [start] of its line. */
        fun span(start: Int): BadgeSpan = BadgeSpan(start, pixels, width, colors)
    }

    /**
     * Discord's flag at the window's edge, where Wynncraft sets its own guild flag. A message
     * continuing a group of Discord messages gets the flag's bar instead, as a wrapped line does.
     */
    fun discordSource(continuation: Boolean = false): MutableComponent =
        if (continuation) rail(DISCORD_COLOR)
        else Component.literal(SOURCE_PULL + DISCORD_MARK + MARKER_PAD)
            .withStyle(Style.EMPTY.withFont(discordFont).withColor(0xFFFFFF))

    fun systemSource(): MutableComponent =
        Component.literal(SOURCE_PULL + SYSTEM_MARK + MARKER_PAD)
            .withStyle(Style.EMPTY.withFont(discordFont).withColor(0xFFFFFF).withoutShadow())


    /**
     * Another guild's flag, the same tab and footprint as Discord's, carrying the guild's initial,
     * so its text starts in the same column. The full name is on hover.
     */
    fun guildSource(prefix: String): MutableComponent {
        val flag = Component.literal(SOURCE_PULL + GUILD_FLAG)
            .withStyle(Style.EMPTY.withFont(discordFont).withColor(GUILD_FLAG_COLOR))
        val index = prefix.firstOrNull()?.uppercaseChar()?.let(GUILD_INITIALS::indexOf) ?: -1
        // The flag advances 13; step back 12 to set a 6-wide initial on it, then on 8 to Discord's text column.
        val rest = if (index < 0) MARKER_PAD
        else BACK_TO_FLAG + (FIRST_INITIAL + index).toChar() + PAST_INITIAL
        val initial = Component.literal(rest)
            .withStyle(Style.EMPTY.withFont(discordFont).withColor(GUILD_AQUA).withoutShadow())
        return flag.append(initial).withStyle(
            Style.EMPTY.withHoverEvent(HoverEvent.ShowText(Component.literal("$prefix guild chat"))),
        )
    }

    /**
     * The start of a reply's quote line, in its flag's colour: the flag's bar at the edge, so the
     * bracket runs unbroken from the quote through the flag and its wrapped lines, then the reply
     * arrow, which rises from the flag, as Discord's rises from an avatar, and turns toward the quote.
     */
    fun replySpine(color: Int): MutableComponent =
        Component.literal(SOURCE_PULL + CONTINUATION_RAIL + REPLY_SPINE + MARKER_PAD)
            .withStyle(Style.EMPTY.withFont(discordFont).withColor(color).withoutShadow())

    /** Discord's face without its flag, marking a quoted original as written on Discord. */
    fun discordAvatar(): MutableComponent =
        Component.literal(DISCORD_FACE.toString())
            .withStyle(Style.EMPTY.withFont(discordFont).withColor(DISCORD_FACE_COLOR))

    /** The player's own face, marking a replied-to message as written in game. */
    fun playerFace(uuid: UUID): MutableComponent =
        Component.`object`(PlayerSprite(ResolvableProfile.createUnresolved(uuid), true))

    /** Exact horizontal spacing in pixels, independent of the surrounding font. */
    fun gap(pixels: Int): MutableComponent =
        Component.literal(ONE_PIXEL.toString().repeat(pixels)).withStyle(Style.EMPTY.withFont(discordFont))

    /**
     * The bar under a flag, in the flag's colour, as Wynncraft runs its aqua bar down a guild
     * message's wrapped lines: four pixels wide at the window's edge, then on to column 11. A later
     * message of a Discord group starts with it too.
     */
    fun rail(color: Int): MutableComponent =
        Component.literal(SOURCE_PULL + CONTINUATION_RAIL)
            .withStyle(Style.EMPTY.withFont(discordFont).withColor(color).withoutShadow())
            .append(gap(RAIL_PAD))

    fun gradientText(text: String, colors: RankColors, baseStyle: Style = Style.EMPTY): MutableComponent {
        val result = Component.empty()
        val codePoints = text.codePoints().toArray()
        codePoints.forEachIndexed { index, codePoint ->
            val color = gradientColor(colors, index, codePoints.size)
            result.append(
                Component.literal(String(Character.toChars(codePoint)))
                    .withStyle(baseStyle.withColor(color)),
            )
        }
        return result
    }

    fun boundedLabel(label: String): String {
        val upper = label.uppercase(Locale.ROOT)
        val points = upper.codePoints().toArray()
        return String(points.take(16).toIntArray(), 0, minOf(points.size, 16))
    }


    private fun pill(label: String, colors: RankColors): Badge {
        val codePoints = label.codePoints().toArray()
        val gradientPixels = codePoints.size * PILL_CELL_WIDTH
        val result = Component.empty()
        val pixels = mutableListOf<Int>()
        // Each piece records, per code point, the background pixel it draws (-1 for none).
        val add = { text: String, style: Style, pixel: Int ->
            result.append(Component.literal(text).withStyle(style))
            repeat(text.codePointCount(0, text.length)) { pixels += pixel }
        }
        add(LEFT, Style.EMPTY.withColor(gradientColor(colors, 0, gradientPixels)), 0)
        codePoints.forEachIndexed { index, codePoint ->
            appendBackground(colors, index * PILL_CELL_WIDTH, gradientPixels, add)
            wynnGlyph(codePoint)?.let { glyph ->
                add(FOREGROUND + glyph, Style.EMPTY.withColor(PILL_LABEL_COLOR).withoutShadow(), -1)
            }
        }
        val last = (gradientPixels - 1).coerceAtLeast(0)
        add(RIGHT, Style.EMPTY.withColor(gradientColor(colors, last, gradientPixels)), last)
        return Badge(result, pixels.toIntArray(), gradientPixels, colors)
    }

    private fun appendBackground(
        colors: RankColors,
        firstPixel: Int,
        totalPixels: Int,
        add: (String, Style, Int) -> Unit,
    ) {
        if (colors.secondary == null) {
            add(BACKGROUND, Style.EMPTY.withColor(colors.primary), -1)
            return
        }
        repeat(PILL_CELL_WIDTH) { offset ->
            val pixel = firstPixel + offset
            add(SMOOTH_BACKGROUND, Style.EMPTY.withFont(pillFont).withColor(gradientColor(colors, pixel, totalPixels)), pixel)
        }
        add(SMOOTH_CELL_END, Style.EMPTY.withFont(pillFont), -1)
    }

    private fun wynnGlyph(codePoint: Int): String? {
        val lower = Character.toLowerCase(codePoint)
        val mapped = when (lower) {
            in 'a'.code..'z'.code -> 0xE040 + lower - 'a'.code
            in '0'.code..'9'.code -> 0xE060 + lower - '0'.code
            else -> return null
        }
        return String(Character.toChars(mapped))
    }

    private fun gradientColor(colors: RankColors, index: Int, count: Int): Int {
        val secondary = colors.secondary ?: return colors.primary
        if (count <= 1) return colors.primary
        val position = index.toDouble() / (count - 1)
        val tertiary = colors.tertiary
        return if (tertiary == null) {
            interpolate(colors.primary, secondary, position)
        } else if (position <= 0.5) {
            interpolate(colors.primary, secondary, position * 2)
        } else {
            interpolate(secondary, tertiary, (position - 0.5) * 2)
        }
    }

    private fun interpolate(start: Int, end: Int, amount: Double): Int {
        fun channel(shift: Int): Int {
            val from = start shr shift and 0xFF
            val to = end shr shift and 0xFF
            return (from + (to - from) * amount).roundToInt().coerceIn(0, 255)
        }
        return channel(16) shl 16 or (channel(8) shl 8) or channel(0)
    }
}
