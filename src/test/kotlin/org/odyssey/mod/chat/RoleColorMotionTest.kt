package org.odyssey.mod.chat

import net.minecraft.SharedConstants
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.Style
import net.minecraft.server.Bootstrap
import net.minecraft.util.FormattedCharSequence
import org.odyssey.mod.network.RankColors
import org.odyssey.mod.network.RankPresentation
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RoleColorMotionTest {
    private val gradient = RankColors(0x5865F2, 0x9B84EE)
    // Discord's own holographic enhanced-role colours.
    private val holographic = RankColors(0xA9C9FF, 0xFFBBEC, 0xFFC3A0)
    private val solid = RankColors(0xEB459E)

    @AfterTest
    fun restoreMotion() {
        RoleColorMotion.enabled = true
    }

    @Test
    fun `at rest the moving palette is exactly the static name gradient`() {
        for (colors in listOf(gradient, holographic, solid)) {
            val name = "Wavecrest"
            val static = RankPillFactory.gradientText(name, colors).siblings.map { it.style.color?.value }
            val rest = name.indices.map { RoleColorMotion.color(colors, it, name.length, 0) }
            assertEquals(static, rest, "palette $colors")
            // One full period later the name is back where it started.
            assertEquals(rest, name.indices.map { RoleColorMotion.color(colors, it, name.length, RoleColorMotion.PERIOD_MILLIS) })
        }
    }

    @Test
    fun `solid roles never move and gain no colours`() {
        assertFalse(RoleColorMotion.animates(solid))
        val seen = (0 until 40).flatMap { tick -> (0 until 6).map { RoleColorMotion.color(solid, it, 6, tick * 97L) } }.toSet()
        assertEquals(setOf(0xEB459E), seen)
    }

    @Test
    fun `gradients only ever blend Discord's own stops`() {
        assertTrue(RoleColorMotion.animates(gradient) && RoleColorMotion.animates(holographic))
        for (colors in listOf(gradient, holographic)) {
            val stops = listOfNotNull(colors.primary, colors.secondary, colors.tertiary)
            for (tick in 0 until 72) {
                for (index in 0 until 8) {
                    val color = RoleColorMotion.color(colors, index, 8, tick * RoleColorMotion.PERIOD_MILLIS / 72)
                    for (shift in listOf(16, 8, 0)) {
                        val channel = color shr shift and 0xFF
                        val range = stops.map { it shr shift and 0xFF }
                        assertTrue(channel in range.min()..range.max(), "channel $shift of ${color.toString(16)} outside $colors")
                    }
                }
            }
        }
    }

    @Test
    fun `a holographic name passes through all three of Discord's colours`() {
        val firstLetter = (0 until 360).map { RoleColorMotion.color(holographic, 0, 9, it * RoleColorMotion.PERIOD_MILLIS / 360) }.toSet()
        assertTrue(firstLetter.containsAll(listOf(0xA9C9FF, 0xFFBBEC, 0xFFC3A0)))
    }

    @Test
    fun `colours travel from left to right`() {
        // After one step's worth of time, each letter shows what the letter to its left just had.
        val count = 13
        val step = RoleColorMotion.PERIOD_MILLIS / 2 / (count - 1)
        for (index in 1 until count) {
            assertEquals(
                RoleColorMotion.color(gradient, index - 1, count, 1_000),
                RoleColorMotion.color(gradient, index, count, 1_000 + step),
            )
        }
    }

    @Test
    fun `an animated line recolours only its names and respects the toggle`() {
        val line = FormattedCharSequence.composite(
            FormattedCharSequence.forward("ab", Style.EMPTY.withColor(0x111111)),
            FormattedCharSequence.forward("Wren", Style.EMPTY.withColor(0x5865F2)),
            FormattedCharSequence.forward(": hi", Style.EMPTY.withColor(0x55FFFF)),
        )
        var now = RoleColorMotion.PERIOD_MILLIS / 3
        val animated = AnimatedNameLine(line, listOf(NameSpan(2, 4, gradient))) { now }
        fun colors(sequence: FormattedCharSequence): List<Int?> = buildList {
            sequence.accept { _, style, _ -> add(style.color?.value); true }
        }

        val moving = colors(animated)
        assertEquals(listOf(0x111111, 0x111111), moving.take(2))
        assertEquals(List(4) { 0x55FFFF }, moving.takeLast(4))
        assertEquals((0 until 4).map { RoleColorMotion.color(gradient, it, 4, now) }, moving.subList(2, 6))
        now += 400
        assertNotEquals(moving, colors(animated), "the name moves between frames")

        RoleColorMotion.enabled = false
        assertEquals(colors(line), colors(animated), "off leaves the static palette untouched")
    }

    @Test
    fun `a gradient badge moves with its name and keeps its label still`() {
        SharedConstants.tryDetectVersion()
        Bootstrap.bootStrap()
        for (colors in listOf(gradient, holographic)) {
            val badge = RankPillFactory.badge(RankPresentation("Navigator", colors))
            val line = badge.component.visualOrderText
            var now = 0L
            val animated = AnimatedNameLine(line, listOf(badge.span(0))) { now }
            fun colors(sequence: FormattedCharSequence): List<Int?> = buildList {
                sequence.accept { _, style, _ -> add(style.color?.value); true }
            }
            val still = colors(line)
            // At rest the badge is drawn exactly as built; later its background has moved on.
            assertEquals(still, colors(animated), "palette $colors")
            now = RoleColorMotion.PERIOD_MILLIS / 3
            val moving = colors(animated)
            assertNotEquals(still, moving, "palette $colors")
            // The label letters keep their dark ink, and nothing uncoloured gains a colour.
            for ((index, color) in still.withIndex()) {
                if (color == null || color == 0x1F2126) assertEquals(color, moving[index], "code point $index")
            }
        }
        // A solid role's badge never moves.
        val solidBadge = RankPillFactory.badge(RankPresentation("Envoy", solid))
        val component = Component.literal("solid")
        RoleColorMotion.register(component, solidBadge.span(0))
        assertNull(RoleColorMotion.spans(component))
    }

    @Test
    fun `quote excerpts are trimmed to the chat width with an ellipsis`() {
        val width = { text: String -> text.length * 6 }
        val cut = { text: String, room: Int -> text.take(maxOf(0, room) / 6) }
        assertEquals("short", ChatBridgeLineWrapping.fitExcerpt("short", 60, width, cut))
        assertEquals("anyone up…", ChatBridgeLineWrapping.fitExcerpt("anyone up for a raid", 60, width, cut))
        assertEquals("anyone…", ChatBridgeLineWrapping.fitExcerpt("anyone  up", 48, width, cut))
        assertEquals("", ChatBridgeLineWrapping.fitExcerpt("anyone", 6, width, cut))
    }
}
