package org.odyssey.mod.chat

import net.minecraft.ChatFormatting
import net.minecraft.client.ComponentCollector
import net.minecraft.client.GuiMessage
import net.minecraft.client.Minecraft
import net.minecraft.client.StringSplitter
import net.minecraft.client.gui.Font
import net.minecraft.locale.Language
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.FormattedText
import net.minecraft.network.chat.Style
import net.minecraft.util.FormattedCharSequence
import java.util.Optional

/** Lays out bridge chat: continuation rails, reply quote lines, and moving sender names. */
internal object ChatBridgeLineWrapping {
    private const val ELLIPSIS = "…"

    /** Every chat message's visual lines pass through here; unknown messages are left as they are. */
    fun layout(initialLines: List<FormattedCharSequence>, message: GuiMessage, font: Font, maxWidth: Int): List<FormattedCharSequence> {
        val content = message.content()
        val bridge = BridgeChatRenderer.layout(content)
        val lines = when {
            bridge == null -> initialLines
            bridge.quote != null && bridge.message != null ->
                reply(bridge.message, bridge.quote, bridge.railColor, font, maxWidth)
            else -> wrap(initialLines, message, font, maxWidth, RankPillFactory.rail(bridge.railColor))
        }
        val names = RoleColorMotion.spans(bridge?.message ?: content) ?: return lines
        // The sender's header is the first line of the message itself, below any quote.
        val senderLine = if (bridge?.quote != null) 1 else 0
        return lines.mapIndexed { index, line -> if (index == senderLine) AnimatedNameLine(line, names) else line }
    }

    fun wrap(
        initialLines: List<FormattedCharSequence>,
        message: GuiMessage,
        font: Font,
        maxWidth: Int,
        continuationPrefix: Component,
    ): List<FormattedCharSequence> = addContinuationPrefixes(
        initialLines,
        maxWidth,
        font.width(continuationPrefix),
        { width -> split(message.content(), width, font.splitter, chatColors()) },
        continuationPrefix.visualOrderText,
    )

    /**
     * Vanilla's chat wrapping without the one-space indent it gives only soft-wrapped lines, so a
     * bridged message's text lines up at column 11 after a wrap or a newline alike, as Wynncraft's do.
     */
    fun split(text: FormattedText, width: Int, splitter: StringSplitter, chatColors: Boolean): List<FormattedCharSequence> {
        val lines = mutableListOf<FormattedCharSequence>()
        splitter.splitLines(chatText(text, chatColors), width, Style.EMPTY) { line, _ ->
            lines += Language.getInstance().getVisualOrder(line)
        }
        return lines.ifEmpty { listOf(FormattedCharSequence.EMPTY) }
    }

    /** The text as vanilla's chat shows it: legacy § codes are dropped when Chat Colors is off. */
    fun chatText(text: FormattedText, chatColors: Boolean): FormattedText {
        val collector = ComponentCollector()
        text.visit(FormattedText.StyledContentConsumer<Unit> { style, string ->
            collector.append(FormattedText.of(if (chatColors) string else ChatFormatting.stripFormatting(string) ?: "", style))
            Optional.empty()
        }, Style.EMPTY)
        return collector.resultOrEmpty
    }

    private fun chatColors(): Boolean = Minecraft.getInstance().options.chatColors().get()

    /** One quote line that never wraps, then the reply, its wrapped lines beside its flag's bar. */
    private fun reply(
        message: Component,
        quote: ReplyQuote,
        railColor: Int,
        font: Font,
        maxWidth: Int,
    ): List<FormattedCharSequence> {
        val line = Component.empty().withStyle(quote.style).append(quote.head)
        quote.excerpt?.let { excerpt ->
            val shown = fitExcerpt(excerpt, maxWidth - font.width(quote.head), font::width, font::plainSubstrByWidth)
            if (shown.isNotEmpty()) line.append(Component.literal(shown).withStyle(quote.excerptStyle))
        }
        val prefix = RankPillFactory.rail(railColor)
        val colors = chatColors()
        val wrapAt = { width: Int -> split(message, width, font.splitter, colors) }
        return listOf(Language.getInstance().getVisualOrder(chatText(line, colors))) +
            addContinuationPrefixes(wrapAt(maxWidth), maxWidth, font.width(prefix), wrapAt, prefix.visualOrderText)
    }

    /** As much of [excerpt] as fits [room], ending in an ellipsis when cut; empty if none fits. */
    fun fitExcerpt(excerpt: String, room: Int, width: (String) -> Int, cut: (String, Int) -> String): String {
        if (width(excerpt) <= room) return excerpt
        val kept = cut(excerpt, room - width(ELLIPSIS)).trimEnd()
        return if (kept.isEmpty()) "" else kept + ELLIPSIS
    }

    fun addContinuationPrefixes(
        initialLines: List<FormattedCharSequence>,
        maxWidth: Int,
        prefixWidth: Int,
        wrapAtWidth: (Int) -> List<FormattedCharSequence>,
        prefix: FormattedCharSequence,
    ): List<FormattedCharSequence> {
        if (initialLines.size <= 1) return initialLines

        return wrapAtWidth(maxOf(1, maxWidth - prefixWidth)).mapIndexed { index, line ->
            if (index == 0) {
                line
            } else {
                FormattedCharSequence.composite(prefix, line)
            }
        }
    }
}
