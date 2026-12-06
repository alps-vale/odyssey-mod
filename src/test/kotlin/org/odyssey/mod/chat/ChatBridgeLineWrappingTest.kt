package org.odyssey.mod.chat

import net.minecraft.SharedConstants
import net.minecraft.client.StringSplitter
import net.minecraft.network.chat.FormattedText
import net.minecraft.network.chat.Style
import net.minecraft.server.Bootstrap
import net.minecraft.util.FormattedCharSequence
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class ChatBridgeLineWrappingTest {
    @Test
    fun `continuations reserve rail width without consuming literal leading spaces`() {
        val initial = listOf(sequence("first"), sequence(" second"))
        var requestedWidth = 0

        val result = ChatBridgeLineWrapping.addContinuationPrefixes(
            initial,
            maxWidth = 100,
            prefixWidth = 12,
            wrapAtWidth = { width ->
                requestedWidth = width
                listOf(sequence("first"), sequence(" second"), sequence(" third"))
            },
            prefix = sequence("| "),
        )

        assertEquals(88, requestedWidth)
        assertEquals(listOf("first", "|  second", "|  third"), result.map(::textOf))
    }

    @Test
    fun `single visual line skips the second wrapping pass`() {
        val initial = listOf(sequence("short"))

        val result = ChatBridgeLineWrapping.addContinuationPrefixes(
            initial,
            maxWidth = 100,
            prefixWidth = 12,
            wrapAtWidth = { error("single line must not be wrapped again") },
            prefix = sequence("| "),
        )

        assertSame(initial, result)
    }

    @Test
    fun `a soft wrap and a newline both continue beside the bar without vanilla's indent`() {
        SharedConstants.tryDetectVersion()
        Bootstrap.bootStrap()
        // Six pixels a character: "aaaa bbbb" needs 54, so at 40 it wraps after "aaaa", then breaks at
        // the newline. Vanilla would indent only "bbbb", so the two continuations would not line up.
        val splitter = StringSplitter { _, _ -> 6f }
        val text = FormattedText.of("aaaa bbbb\ncccc")
        val lines = ChatBridgeLineWrapping.split(text, 40, splitter, chatColors = true)
        assertEquals(listOf("aaaa", "bbbb", "cccc"), lines.map(::textOf))

        val result = ChatBridgeLineWrapping.addContinuationPrefixes(
            lines,
            maxWidth = 52,
            prefixWidth = 12,
            wrapAtWidth = { width -> ChatBridgeLineWrapping.split(text, width, splitter, chatColors = true) },
            prefix = sequence("| "),
        )
        assertEquals(listOf("aaaa", "| bbbb", "| cccc"), result.map(::textOf))

        // As in vanilla chat, a legacy colour code applies only while Chat Colors is on.
        val coded = FormattedText.of("\u00A7cred")
        assertEquals(0xFF5555, firstColor(ChatBridgeLineWrapping.split(coded, 100, splitter, chatColors = true).single()))
        val plain = ChatBridgeLineWrapping.split(coded, 100, splitter, chatColors = false).single()
        assertEquals("red", textOf(plain))
        assertNull(firstColor(plain))
    }

    private fun firstColor(sequence: FormattedCharSequence): Int? {
        var color: Int? = null
        sequence.accept { _, style, _ ->
            color = style.color?.value
            false
        }
        return color
    }

    private fun sequence(text: String): FormattedCharSequence =
        FormattedCharSequence.forward(text, Style.EMPTY)

    private fun textOf(sequence: FormattedCharSequence): String = buildString {
        sequence.accept { _, _, codePoint ->
            appendCodePoint(codePoint)
            true
        }
    }
}
