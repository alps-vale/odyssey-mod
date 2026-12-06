package org.odyssey.mod.chat

import net.minecraft.client.Minecraft
import net.minecraft.network.chat.ClickEvent
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.HoverEvent
import net.minecraft.network.chat.MutableComponent
import net.minecraft.network.chat.Style
import org.odyssey.mod.network.ChatAuthor
import org.odyssey.mod.network.ChatReply
import org.odyssey.mod.network.ChatSource
import org.odyssey.mod.network.DiscordMessageRef
import org.odyssey.mod.network.RankColors
import org.odyssey.mod.network.RankPresentation
import org.odyssey.mod.network.ServerMessage
import java.util.Collections
import java.util.UUID
import java.util.WeakHashMap

/**
 * How a bridge message is laid out: the colour of its source flag (its bar and a reply's arrow share
 * it) and, for a reply, its quote line and the reply's own [message] below it. A plain message is the
 * layout's own key, so it is not held here, or the weak map would never let it go.
 */
internal data class BridgeLayout(val railColor: Int, val quote: ReplyQuote? = null, val message: Component? = null)

/**
 * The quoted original above a reply: [head] (spine, avatar and author) never shrinks, and the
 * [excerpt] is trimmed to the chat width when the line is laid out. [style] carries its link.
 */
internal data class ReplyQuote(val head: Component, val excerpt: String?, val excerptStyle: Style, val style: Style)

internal object BridgeChatRenderer {
    private const val WYNN_AQUA = 0x55FFFF
    private const val WYNN_NAME = 0x00AAAA
    private const val NEUTRAL = 0xA0A0A0
    private const val QUOTE_TEXT = 0x9CC3C5
    private const val QUIET = 0x8A97A8
    private val layouts = Collections.synchronizedMap(WeakHashMap<Component, BridgeLayout>())
    private var bridgeSequenceOpen = false

    fun render(message: ServerMessage.Chat, rankOverrides: Boolean) {
        // Without a tag, vanilla draws no "System" indicator bar over the source mark in the margin.
        Minecraft.getInstance().gui.chat.addMessage(componentForDisplay(message, rankOverrides), null, null)
    }

    internal fun componentForDisplay(message: ServerMessage.Chat, rankOverrides: Boolean = true): Component {
        val isDiscord = message.source == ChatSource.DISCORD
        // A reply quotes what it answers, so it always opens its own group with the full source mark.
        val rendered = component(message, isDiscord && bridgeSequenceOpen && message.reply == null, rankOverrides)
        bridgeSequenceOpen = isDiscord
        return rendered
    }

    fun component(message: ServerMessage.Chat, rankOverrides: Boolean = true): Component =
        component(message, false, rankOverrides)

    private fun component(message: ServerMessage.Chat, continuation: Boolean, rankOverrides: Boolean): Component {
        val role = if (rankOverrides) {
            message.author.role ?: RankPresentation(message.author.wynnRank ?: "UNRANKED", RankColors(NEUTRAL))
        } else {
            message.author.wynnRank?.let { RankPresentation(it, RankColors(WYNN_AQUA)) }
        }
        val (source, railColor) = when (message.source) {
            ChatSource.DISCORD -> RankPillFactory.discordSource(continuation) to RankPillFactory.DISCORD_COLOR
            ChatSource.WYNN ->
                RankPillFactory.guildSource(requireNotNull(message.originGuild).prefix) to RankPillFactory.GUILD_FLAG_COLOR
        }
        val header = Component.empty().append(source)
        val badge = role?.let {
            val badge = RankPillFactory.badge(it)
            val start = header.string.codePointCount(0, header.string.length)
            header.append(badge.component).append(Component.literal(" "))
            badge.span(start)
        }
        val nameStart = header.string.codePointCount(0, header.string.length)
        val gradient = rankOverrides && role != null
        val name = if (gradient) RankPillFactory.gradientText(message.author.displayName, requireNotNull(role).colors)
        else Component.literal(message.author.displayName).withStyle(Style.EMPTY.withColor(WYNN_NAME))
        header.append(name)
        message.discordMessage?.let { header.withStyle(senderLink(it, name, message.reply != null)) }

        val result = Component.empty().append(header)
            .append(Component.literal(": ").withStyle(Style.EMPTY.withColor(WYNN_AQUA)))
            .append(Component.literal(message.content).withStyle(Style.EMPTY.withColor(WYNN_AQUA)))
        if (gradient) {
            val length = message.author.displayName.codePointCount(0, message.author.displayName.length)
            val name = NameSpan(nameStart, length, requireNotNull(role).colors)
            RoleColorMotion.register(result, *listOfNotNull(badge, name).toTypedArray())
        }
        val reply = message.reply ?: return result.also { layouts[it] = BridgeLayout(railColor) }
        val quote = quote(reply, rankOverrides, railColor)
        // The quote comes first, so the pair still reads in order if another mod lays out chat itself.
        // Its link lives on its own component so the reply below never inherits it.
        val quoted = Component.empty().withStyle(quote.style).append(quote.head)
        quote.excerpt?.let { quoted.append(Component.literal(it).withStyle(quote.excerptStyle)) }
        val shown = Component.empty().append(quoted).append(Component.literal("\n")).append(result)
        layouts[shown] = BridgeLayout(railColor, quote, result)
        return shown
    }

    /** The reply header opens the Discord post it came from: this message, not what it quotes. */
    private fun senderLink(post: DiscordMessageRef, name: Component, reply: Boolean): Style {
        val tooltip = Component.empty().append(name.copy())
            .append(quiet(if (reply) "'s reply on Discord" else " on Discord"))
            .append(Component.literal("\n"))
            .append(quiet(if (reply) "Click to open the reply on Discord" else "Click to open this message on Discord"))
        return Style.EMPTY.withHoverEvent(HoverEvent.ShowText(tooltip)).withClickEvent(ClickEvent.OpenUrl(post.url()))
    }

    /**
     * The original a reply answers, as its author and an excerpt. An in-game original wears the
     * player's face and opens the bridge's copy of it; a Discord original wears Discord's avatar.
     * A missing or unverified original shows neither author nor text, and has no link.
     */
    private fun quote(reply: ChatReply, rankOverrides: Boolean, color: Int): ReplyQuote {
        val spine = Component.empty().append(RankPillFactory.replySpine(color))
        val author = reply.author
        val content = reply.content
        if (author == null || content == null) {
            val head = spine.append(
                Component.literal("Original message not shown in game")
                    .withStyle(Style.EMPTY.withColor(QUIET).withItalic(true)),
            )
            val why = quiet("It was deleted, or it never reached guild chat.")
            return ReplyQuote(head, null, Style.EMPTY, Style.EMPTY.withHoverEvent(HoverEvent.ShowText(why)))
        }
        val inGame = reply.source == ChatSource.WYNN
        val avatar = if (inGame) author.minecraftUuid?.let { RankPillFactory.playerFace(UUID.fromString(it)) }
        else RankPillFactory.discordAvatar()
        avatar?.let { spine.append(it).append(RankPillFactory.gap(2)) }
        val name = authorName(author, inGame, rankOverrides)
        val head = spine.append(name).append(Component.literal(" "))
        val tooltip = Component.empty().append(name.copy())
            .append(quiet(if (inGame) " in guild chat" else " on Discord"))
            .append(Component.literal("\n"))
            .append(Component.literal(content).withStyle(Style.EMPTY.withColor(WYNN_AQUA)))
        reply.discordMessage?.let {
            tooltip.append(Component.literal("\n"))
                .append(quiet(if (inGame) "Click to open the bridge's copy on Discord" else "Click to open the original on Discord"))
        }
        var style = Style.EMPTY.withHoverEvent(HoverEvent.ShowText(tooltip))
        reply.discordMessage?.let { style = style.withClickEvent(ClickEvent.OpenUrl(it.url())) }
        return ReplyQuote(head, content, Style.EMPTY.withColor(QUOTE_TEXT), style)
    }

    /** The quoted author keeps their usual colours but stays still, unlike the sender below. */
    private fun authorName(author: ChatAuthor, inGame: Boolean, rankOverrides: Boolean): MutableComponent {
        val role = author.role
        return when {
            rankOverrides && role != null -> RankPillFactory.gradientText(author.displayName, role.colors)
            rankOverrides && !inGame -> Component.literal(author.displayName).withStyle(Style.EMPTY.withColor(NEUTRAL))
            else -> Component.literal(author.displayName).withStyle(Style.EMPTY.withColor(WYNN_NAME))
        }
    }

    private fun quiet(text: String): MutableComponent = Component.literal(text).withStyle(Style.EMPTY.withColor(QUIET))

    fun layout(component: Component): BridgeLayout? = layouts[component]

    fun observeDisplayed(component: Component): Boolean {
        val isBridgeMessage = layouts.containsKey(component)
        if (!isBridgeMessage) {
            bridgeSequenceOpen = false
        }
        return isBridgeMessage
    }

    fun reset() {
        layouts.clear()
        bridgeSequenceOpen = false
    }
}
