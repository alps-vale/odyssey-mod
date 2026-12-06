package org.odyssey.mod.chat

import net.minecraft.client.GuiMessageTag
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.FormattedText
import net.minecraft.network.chat.MutableComponent
import net.minecraft.network.chat.Style
import org.odyssey.mod.network.RankColors
import org.odyssey.mod.network.RankPresentation
import org.odyssey.mod.network.PresentationRepository
import java.util.Optional

internal object GuildChatDecorator {
    @Volatile
    var enabled: Boolean = true

    private data class DisplayHeader(val original: Component, val parsed: ParsedGuildChat, val prefix: String) {
        fun displayedName(component: Component): String? {
            val name = component.string.removePrefix(prefix)
            if (name == component.string) return null
            return listOf("${parsed.authorUsername}/${parsed.visibleName}", parsed.authorUsername, parsed.visibleName)
                .filter { name.startsWith("$it:") }
                .maxByOrNull(String::length)
        }
    }
    private var activeHeader: DisplayHeader? = null

    // Scope the validated server header to this delivery, before other mods rewrite its tree.
    fun withGuildMessage(original: Component, display: () -> Unit) {
        val previous = activeHeader
        activeHeader = if (enabled) GuildChatParser.parse(original)?.let {
            DisplayHeader(original, it, original.siblings.take(it.nameIndex).joinToString("") { part -> part.string })
        } else null
        try {
            display()
        } finally {
            activeHeader = previous
        }
    }

    /**
     * Every guild-channel line starts with Wynncraft's guild bar at the window's edge. Vanilla marks
     * server messages with a grey "System" indicator over the left half of it, so guild lines go
     * without one, as bridged lines do.
     */
    fun tag(component: Component, tag: GuiMessageTag?): GuiMessageTag? {
        if (tag != GuiMessageTag.system()) return tag
        val text = component.string
        val guild = text.startsWith(GuildEventParser.GUILD_BADGE) || text.startsWith(GuildEventParser.CONTINUATION)
        return if (guild) null else tag
    }

    fun decorate(component: Component): Component {
        if (BridgeChatRenderer.observeDisplayed(component)) return component
        if (!enabled) return component
        val direct = GuildChatParser.parse(component)
        val header = if (direct == null) activeHeader else null
        val displayedName = header?.displayedName(component)
        if (direct == null && displayedName == null) return component
        val parsed = direct ?: header?.parsed ?: return component
        val matches = PresentationRepository.snapshot().entries.values
            .filter { it.minecraftUsername == parsed.authorUsername }
        if (matches.size != 1) return component
        val presentation = matches.single()
        if (header != null && displayedName != null) return decorateRewritten(component, header, displayedName, presentation.role)
        val decorated = component.copy()
        val siblings = decorated.siblings
        val originalName = siblings[parsed.nameIndex]
        val badge = RankPillFactory.badge(presentation.role)
        siblings[parsed.rankIndex] = badge.component
        siblings[parsed.nameIndex] = decorateName(originalName, parsed.visibleName, presentation.role.colors)
        val badgeStart = siblings.take(parsed.rankIndex).sumOf { it.string.codePointLength() }
        val nameStart = siblings.take(parsed.nameIndex).sumOf { it.string.codePointLength() }
        RoleColorMotion.register(
            decorated,
            badge.span(badgeStart),
            NameSpan(nameStart, parsed.visibleName.codePointLength(), presentation.role.colors),
        )
        return decorated
    }

    private fun decorateRewritten(component: Component, header: DisplayHeader, displayedName: String, role: RankPresentation): Component {
        val siblings = header.original.siblings
        val rankStart = siblings.take(header.parsed.rankIndex).sumOf { it.string.length }
        val rankEnd = rankStart + siblings[header.parsed.rankIndex].string.length
        val nameStart = siblings.take(header.parsed.nameIndex).sumOf { it.string.length }
        val badge = RankPillFactory.badge(role)
        val beforeRank = Component.empty().appendRange(component, 0, rankStart)
        val badgeStart = beforeRank.string.codePointLength()
        val beforeName = beforeRank
            .append(badge.component)
            .appendRange(component, rankEnd, nameStart)
        val namePosition = beforeName.string.codePointLength()
        val decorated = beforeName
            .append(decorateName(siblings[header.parsed.nameIndex], displayedName, role.colors))
            .appendRange(component, header.prefix.length + displayedName.length + 1, Int.MAX_VALUE)
        RoleColorMotion.register(decorated, badge.span(badgeStart), NameSpan(namePosition, displayedName.codePointLength(), role.colors))
        return decorated
    }

    private fun String.codePointLength(): Int = codePointCount(0, length)

    private fun MutableComponent.appendRange(source: Component, start: Int, end: Int): MutableComponent {
        var offset = 0
        source.visit(FormattedText.StyledContentConsumer<Unit> { style, text ->
            val from = (start - offset).coerceAtLeast(0)
            val to = (end - offset).coerceAtMost(text.length)
            if (from < to) append(Component.literal(text.substring(from, to)).withStyle(style))
            offset += text.length
            Optional.empty()
        }, Style.EMPTY)
        return this
    }

    private fun decorateName(original: Component, visibleName: String, colors: RankColors): Component {
        val decorated = Component.empty().withStyle(original.style)
        val visibleStyle = original.siblings.firstOrNull()?.style ?: original.style
        decorated.append(RankPillFactory.gradientText(visibleName, colors, visibleStyle))
        decorated.append(original.siblings.getOrNull(1)?.copy() ?: Component.literal(":"))
        return decorated
    }

}
