package org.odyssey.mod.chat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.minecraft.SharedConstants
import net.minecraft.server.Bootstrap
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Minecraft drops a whole font when one provider is invalid, which turns every Odyssey mark into a
 * missing-glyph box. Check the same rules it enforces before anything reaches a game.
 */
class OdysseyFontsTest {
    private val assets = File("src/main/resources/assets/odyssey")

    @Test
    fun `every bitmap provider loads the way Minecraft requires`() {
        val fonts = File(assets, "font").listFiles { file -> file.extension == "json" }.orEmpty()
        assertTrue(fonts.isNotEmpty())
        for (font in fonts) {
            val seen = mutableSetOf<Int>()
            val providers = Json.parseToJsonElement(font.readText()).jsonObject.getValue("providers").jsonArray
            for (provider in providers.map { it.jsonObject }) {
                if (provider.string("type") != "bitmap") continue
                val where = "${font.name}: ${provider.string("file")}"
                val height = provider["height"]?.jsonPrimitive?.int ?: 8
                val ascent = provider.getValue("ascent").jsonPrimitive.int
                assertTrue(ascent <= height, "$where: ascent $ascent higher than height $height")

                val image = ImageIO.read(File(assets, "textures/" + provider.string("file").substringAfter(':')))
                val rows = provider.getValue("chars").jsonArray.map { row -> row.jsonPrimitive.content.codePoints().toArray() }
                assertTrue(rows.all { it.size == rows.first().size }, "$where: rows differ in length")
                assertEquals(0, image.width % rows.first().size, "$where: columns don't divide the texture")
                assertEquals(0, image.height % rows.size, "$where: rows don't divide the texture")
                for (codePoint in rows.flatMap { it.toList() }.filter { it != 0 }) {
                    assertTrue(seen.add(codePoint), "$where: U+${codePoint.toString(16)} is defined twice")
                }
            }
        }
    }

    @Test
    fun `guild initials all advance the same so text keeps its column`() {
        val image = ImageIO.read(File(assets, "textures/font/guild_initials.png"))
        for (cell in 0 until 36) {
            val left = (cell % 18) * 5
            val top = (cell / 18) * 6
            val used = (0 until 5).filter { x -> (0 until 6).any { y -> image.getRGB(left + x, top + y) ushr 24 != 0 } }
            assertEquals(listOf(0, 4), listOf(used.first(), used.last()), "initial $cell must span all five columns")
            assertTrue((0 until 5).none { x -> image.getRGB(left + x, top + 5) ushr 24 != 0 }, "initial $cell sixth row must be empty")
        }
    }

    @Test
    fun `bridged flags take Wynncraft's guild flag place and their bar runs down wrapped lines`() {
        SharedConstants.tryDetectVersion()
        Bootstrap.bootStrap()
        val font = BridgeFont(File(assets, "font/discord_bridge.json"))
        // Chat text starts four pixels in from the window's edge, so the edge is at x = -4. Wynncraft
        // sets a guild message's flag there, and its text starts at column 11.
        val marks = mapOf(
            "Discord flag" to RankPillFactory.discordSource(),
            "Vale flag" to RankPillFactory.guildSource("Vale"),
            "reply arrow" to RankPillFactory.replySpine(0xFFFFFF),
            "Odyssey notice" to RankPillFactory.systemSource(),
        )
        for ((name, mark) in marks) {
            val (glyphs, end) = font.place(mark.string)
            assertEquals(-4, glyphs.first().x, "$name starts at the edge")
            assertEquals(11, end, "$name text column")
            assertTrue(glyphs.all { it.x + it.width <= 8 }, "$name leaves three clear pixels before its text")
        }
        // Wrapped lines and later messages of a Discord group get the bar alone, four pixels wide at the
        // edge, and their text lines up under the text above, as on Wynncraft's own wrapped lines.
        val (rail, railEnd) = font.place(RankPillFactory.rail(0xFFFFFF).string)
        assertEquals(Placed(-4, 4), rail.single())
        assertEquals(11, railEnd)

        // The bar fills its four columns on every row and hangs flush from the flag's left edge, so
        // a message's flag and bar read as one bracket, as Wynncraft's do.
        val bar = setOf(0, 1, 2, 3)
        assertTrue((0..8).all { font.opaqueColumns('\uF8F3', it..it) == bar })
        // A reply's quote line starts with the same bar, so the bracket runs unbroken from the quote
        // through the flag below. The arrow follows one clear pixel after the bar and lands on the flag.
        val (quote, _) = font.place(RankPillFactory.replySpine(0xFFFFFF).string)
        assertEquals(Placed(-4, 4), quote[0])
        val arrow = font.opaqueColumns('\uF8F5', 5..8).map { it + quote[1].x }.toSet()
        assertEquals(2, arrow.size)
        assertTrue(arrow.min() >= 1, "the arrow leaves a clear pixel after the bar")
        for (flag in listOf('\uF8F2', '\uF8F7')) {
            assertTrue(font.opaqueColumns(flag, 8..8).containsAll(bar), "flag U+${flag.code.toString(16)} meets its bar")
            assertTrue(font.opaqueColumns(flag, 0..0).containsAll(bar), "the quote row's bar meets flag U+${flag.code.toString(16)}")
            val top = font.opaqueColumns(flag, 0..0).map { it - 4 }
            assertTrue(top.containsAll(arrow), "flag U+${flag.code.toString(16)} carries the arrow")
        }
    }

    private data class Placed(val x: Int, val width: Int)

    /** Lays out glyphs the way Minecraft does: a bitmap advances one past its last opaque column. */
    private inner class BridgeFont(file: File) {
        private val cells = mutableMapOf<Int, BufferedImage>()
        private val spaces = mutableMapOf<Int, Int>()

        init {
            val providers = Json.parseToJsonElement(file.readText()).jsonObject.getValue("providers").jsonArray
            for (provider in providers.map { it.jsonObject }) {
                if (provider.string("type") == "space") {
                    provider.getValue("advances").jsonObject.forEach { (char, advance) ->
                        spaces[char.codePointAt(0)] = advance.jsonPrimitive.int
                    }
                    continue
                }
                val image = ImageIO.read(File(assets, "textures/" + provider.string("file").substringAfter(':')))
                val rows = provider.getValue("chars").jsonArray.map { it.jsonPrimitive.content.codePoints().toArray() }
                val width = image.width / rows.first().size
                val height = image.height / rows.size
                rows.forEachIndexed { y, row ->
                    row.forEachIndexed { x, codePoint -> cells[codePoint] = image.getSubimage(x * width, y * height, width, height) }
                }
            }
        }

        fun place(text: String): Pair<List<Placed>, Int> {
            var pen = 0
            val glyphs = mutableListOf<Placed>()
            for (codePoint in text.codePoints()) {
                spaces[codePoint]?.let { pen += it } ?: run {
                    val width = opaqueColumns(codePoint.toChar(), 0 until cell(codePoint).height).maxOf { it + 1 }
                    glyphs += Placed(pen, width)
                    pen += width + 1
                }
            }
            return glyphs to pen
        }

        fun opaqueColumns(glyph: Char, rows: IntRange): Set<Int> {
            val cell = cell(glyph.code)
            return (0 until cell.width).filter { x -> rows.any { y -> cell.getRGB(x, y) ushr 24 != 0 } }.toSet()
        }

        private fun cell(codePoint: Int): BufferedImage = cells[codePoint] ?: error("U+${codePoint.toString(16)} has no glyph")
    }

    private fun JsonObject.string(key: String): String = getValue(key).jsonPrimitive.content
}
