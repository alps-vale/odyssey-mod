package org.odyssey.mod.chat

import net.minecraft.SharedConstants
import net.minecraft.network.chat.ClickEvent
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.FormattedText
import net.minecraft.network.chat.HoverEvent
import net.minecraft.network.chat.Style
import net.minecraft.network.chat.contents.ObjectContents
import net.minecraft.network.chat.contents.PlainTextContents
import net.minecraft.network.chat.contents.objects.PlayerSprite
import net.minecraft.server.Bootstrap
import org.odyssey.mod.network.ChatAuthor
import org.odyssey.mod.network.ChatReply
import org.odyssey.mod.network.ChatSource
import org.odyssey.mod.network.PROTOCOL_VERSION
import org.odyssey.mod.network.ProtocolCodec
import org.odyssey.mod.network.ProtocolFrame
import org.odyssey.mod.network.RankColors
import org.odyssey.mod.network.RankPresentation
import org.odyssey.mod.network.ServerMessage
import java.util.Optional
import java.util.UUID
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BridgeReplyTest {
    private val brannoc = UUID.fromString("b7a22000-0000-4000-8000-00000000000b")
    private val channel = "https://discord.com/channels/910000000000000001/910000000000000010/"

    @BeforeTest
    fun setUp() {
        SharedConstants.tryDetectVersion()
        Bootstrap.bootStrap()
        BridgeChatRenderer.reset()
        RoleColorMotion.reset()
    }

    @Test
    fun `a reply quotes the in-game original above the Discord sender's line`() {
        val rendered = BridgeChatRenderer.component(frame("server_chat_discord_reply_wynn.json"))
        val (quote, reply) = rendered.string.split("\n")

        // The quote: the flag's bar at the edge, the reply arrow, the player's face, their name and what they said.
        assertTrue(quote.startsWith("\uF8FE\uF8FE\uF8FE\uF8FE\uF8F3\uF8F5"), quote)
        assertTrue(quote.endsWith("Brannoc anyone up for a raid at 9? we still need a healer"), quote)
        val faces = descendants(rendered).mapNotNull { (it.contents as? ObjectContents)?.contents() as? PlayerSprite }
        assertEquals(brannoc, faces.single().player().partialProfile().id())
        // The reply: the normal Discord line, with the sender and only the response.
        assertTrue(reply.startsWith("\uF8FE\uF8FE\uF8FE\uF8FE\uF8F2"), reply)
        assertTrue(reply.endsWith("Wren: I can heal! ping me when you're at the portal"), reply)
        assertTrue("Brannoc" !in reply)

        val layout = assertNotNull(BridgeChatRenderer.layout(rendered))
        assertEquals("anyone up for a raid at 9? we still need a healer", layout.quote?.excerpt)
        assertEquals(reply, layout.message?.string)
    }

    @Test
    fun `the quote and the reply open different Discord posts`() {
        val rendered = BridgeChatRenderer.component(frame("server_chat_discord_reply_wynn.json"))
        val links = linkedText(rendered)

        // The quote opens the bridge's webhook copy of Brannoc's in-game message...
        val quote = links.getValue("${channel}1578806116521869312")
        assertTrue("\uF8F5" in quote, quote)
        assertTrue(quote.endsWith("Brannoc anyone up for a raid at 9? we still need a healer"), quote)
        // ...and the header opens Wren's reply itself. The response text opens nothing.
        val header = links.getValue("${channel}1578806116521870001")
        assertTrue(header.contains('\uF8F2') && header.endsWith("Wren"), header)
        assertEquals(2, links.size)
        assertTrue(links.values.none { "I can heal" in it })

        val tooltips = tooltips(rendered)
        assertTrue(
            tooltips.contains(
                "Brannoc in guild chat\nanyone up for a raid at 9? we still need a healer\nClick to open the bridge's copy on Discord",
            ),
            tooltips.toString(),
        )
        assertTrue(tooltips.contains("Wren's reply on Discord\nClick to open the reply on Discord"), tooltips.toString())
    }

    @Test
    fun `a Discord original wears Discord's avatar and opens its own post`() {
        val rendered = BridgeChatRenderer.component(frame("server_chat_discord_reply_discord.json"))
        val quote = rendered.string.substringBefore("\n")
        // Discord's face without its flag: a quoted original, not a new Discord line.
        val afterSpine = quote.substringAfter('\uF8F5')
        assertTrue('\uF8F6' in afterSpine && '\uF8F2' !in afterSpine, quote)
        assertTrue(quote.endsWith("Wren I can heal! ping me when you're at the portal"), quote)
        assertTrue(descendants(rendered).none { it.contents is ObjectContents })
        assertTrue("${channel}1578806116521870001" in linkedText(rendered))
        assertTrue(tooltips(rendered).any { it.startsWith("Wren on Discord\n") && it.endsWith("Click to open the original on Discord") })
    }

    @Test
    fun `a missing original still reads as a reply but shows and links nothing of it`() {
        val rendered = BridgeChatRenderer.component(frame("server_chat_discord_reply_unavailable.json"))
        val (quote, reply) = rendered.string.split("\n")
        assertTrue(quote.endsWith("Original message not shown in game"), quote)
        assertEquals(true, descendants(rendered).single { it.string == "Original message not shown in game" }.style.isItalic)
        assertTrue(reply.endsWith("Wren: agreed"))
        // Only the reply's own post is linked.
        assertEquals(setOf("${channel}1578806116521870003"), linkedText(rendered).keys)
        assertNull(BridgeChatRenderer.layout(rendered)?.quote?.excerpt)
    }

    @Test
    fun `without verified posts nothing is clickable`() {
        val withoutLinks = frame("server_chat_discord_reply_wynn.json").let {
            it.copy(discordMessage = null, reply = it.reply?.copy(discordMessage = null))
        }
        val rendered = BridgeChatRenderer.component(withoutLinks)
        assertTrue(linkedText(rendered).isEmpty())
        // The quote still explains itself on hover, without promising a link.
        assertTrue(tooltips(rendered).any { it == "Brannoc in guild chat\nanyone up for a raid at 9? we still need a healer" })
    }

    @Test
    fun `an ordinary bridged Discord message links back to its post`() {
        val rendered = BridgeChatRenderer.component(frame("server_chat_discord_link.json"))
        assertEquals(setOf("${channel}1578806116521870004"), linkedText(rendered).keys)
        assertTrue(tooltips(rendered).contains("Alice on Discord\nClick to open this message on Discord"))
        assertNull(BridgeChatRenderer.layout(rendered)?.quote)
    }

    @Test
    fun `only the sender's gradient moves, never the quoted author or a solid role`() {
        val reply = BridgeChatRenderer.component(frame("server_chat_discord_reply_wynn.json"))
        val message = assertNotNull(assertNotNull(BridgeChatRenderer.layout(reply)).message)
        val spans = assertNotNull(RoleColorMotion.spans(message))
        // The sender's badge moves with the name.
        assertEquals(1, spans.filterIsInstance<BadgeSpan>().size)
        val span = spans.filterIsInstance<NameSpan>().single()
        assertEquals("Wren", message.string.codePoints().toArray().drop(span.start).take(span.length)
            .joinToString("") { String(Character.toChars(it)) })
        assertEquals(RankColors(0x5865F2, 0x9B84EE), span.colors)
        assertNull(RoleColorMotion.spans(reply), "the quote line is never animated")

        // Alice's Pathfinder role is solid: it stays still, in its own single colour.
        val solid = BridgeChatRenderer.component(frame("server_chat_discord_link.json"))
        assertNull(RoleColorMotion.spans(solid))
    }

    @Test
    fun `Discord's flag takes guild chat's flag place, and its bar and reply arrow share its blue`() {
        // At the edge, where Wynncraft sets its guild flag, drawn untinted (it carries its own colours)
        // and shadowed like Wynncraft's.
        val source = RankPillFactory.discordSource()
        assertEquals("\uF8FE\uF8FE\uF8FE\uF8FE\uF8F2\uF8FD\uF8FD", source.string)
        assertEquals(0xFFFFFF, source.style.color?.value)
        assertNull(source.style.shadowColor)
        assertEquals("\uF8F6", RankPillFactory.discordAvatar().string)
        assertEquals(RankPillFactory.DISCORD_FACE_COLOR, RankPillFactory.discordAvatar().style.color?.value)
        // Wrapped lines and later messages of a group get the flag's bar, in its blue, as guild chat's
        // wrapped lines get its aqua bar.
        val bar = RankPillFactory.discordSource(continuation = true)
        assertEquals("\uF8FE\uF8FE\uF8FE\uF8FE\uF8F3" + "\uF8FD".repeat(10), bar.string)
        assertEquals(RankPillFactory.DISCORD_COLOR, bar.style.color?.value)
        val rendered = BridgeChatRenderer.component(frame("server_chat_discord_reply_wynn.json"))
        assertEquals(RankPillFactory.DISCORD_COLOR, BridgeChatRenderer.layout(rendered)?.railColor)
        // A plain message is its layout's own key in a weak map, so the layout must not hold it.
        val plain = BridgeChatRenderer.component(frame("server_chat_discord.json"))
        assertNull(assertNotNull(BridgeChatRenderer.layout(plain)).message)
        // The arrow above a reply rises from that flag, in the same blue.
        val arrow = descendants(rendered).single { (it.contents as? PlainTextContents)?.text()?.contains('\uF8F5') == true }
        assertEquals(RankPillFactory.DISCORD_COLOR, arrow.style.color?.value)
    }

    @Test
    fun `another guild's lines start with its flag and initial instead of a bracketed name`() {
        val vale = RankPillFactory.guildSource("Vale")
        val back = "\uF8FE".repeat(12)
        val past = "\uF8FD".repeat(8)
        // The edge, flag 13, back 12, a 6-wide initial, on 8: text starts at column 11, like Discord's.
        assertEquals("\uF8FE\uF8FE\uF8FE\uF8FE\uF8F7$back\uE115$past", vale.string)
        assertEquals("\uF8FE\uF8FE\uF8FE\uF8FE\uF8F7$back\uE100$past", RankPillFactory.guildSource("alps").string)
        assertEquals("\uF8FE\uF8FE\uF8FE\uF8FE\uF8F7\uF8FD\uF8FD", RankPillFactory.guildSource("☆").string)
        assertEquals("Vale guild chat", (vale.style.hoverEvent as HoverEvent.ShowText).value.string)

        val line = BridgeChatRenderer.component(ServerMessage.Chat(
            PROTOCOL_VERSION, "88888888-8888-4888-8888-888888888888", ChatSource.WYNN,
            org.odyssey.mod.network.GuildRef("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa", "Vale"),
            ChatAuthor(minecraftUuid = "7e55a000-0000-4000-8000-00000000000d", displayName = "Thessaly", wynnRank = "CHIEF"),
            "vale is short a tank tonight too", "2026-12-05T18:00:00Z",
        ))
        assertTrue(line.string.startsWith(vale.string) && "[Vale]" !in line.string, line.string)
        // Its wrapped lines get its flag's bar, in the flag's colour.
        assertEquals(RankPillFactory.GUILD_FLAG_COLOR, BridgeChatRenderer.layout(line)?.railColor)
    }

    @Test
    fun `replies open their own group and later messages continue it`() {
        val plain = frame("server_chat_discord.json")
        val reply = frame("server_chat_discord_reply_wynn.json")
        assertTrue('\uF8F2' in BridgeChatRenderer.componentForDisplay(plain).string)
        // The reply's own line has its flag back, below the quote; the next message continues the group.
        val shownReply = BridgeChatRenderer.componentForDisplay(reply).string
        assertTrue(shownReply.substringAfter('\n').startsWith(RankPillFactory.discordSource().string), shownReply)
        val next = BridgeChatRenderer.componentForDisplay(plain).string
        assertTrue('\uF8F3' in next && '\uF8F2' !in next)
    }

    @Test
    fun `rank opt out keeps native colours and stills every name`() {
        val rendered = BridgeChatRenderer.component(frame("server_chat_discord_reply_wynn.json"), rankOverrides = false)
        assertEquals(0x00AAAA, descendants(rendered).first { it.string == "Brannoc" }.style.color?.value)
        assertNull(RoleColorMotion.spans(assertNotNull(assertNotNull(BridgeChatRenderer.layout(rendered)).message)))
    }

    @Test
    fun `an in-game original without a UUID shows its author without a face`() {
        val message = ServerMessage.Chat(
            PROTOCOL_VERSION,
            "44444444-4444-4444-8444-444444444444",
            ChatSource.DISCORD,
            null,
            ChatAuthor(discordId = "900000000000000101", displayName = "Wren",
                role = RankPresentation("Navigator", RankColors(0x5865F2))),
            "on my way",
            "2026-12-05T18:00:00Z",
            ChatReply(ChatSource.WYNN, ChatAuthor(discordId = "900000000000000103", displayName = "Brannoc"), "hello"),
        )
        val rendered = BridgeChatRenderer.component(message)
        assertTrue(descendants(rendered).none { it.contents is ObjectContents })
        assertTrue(rendered.string.substringBefore("\n").endsWith("Brannoc hello"))
    }

    private fun frame(name: String): ServerMessage.Chat = assertIs<ServerMessage.Chat>(
        ProtocolCodec.decodeServer(ProtocolFrame.Text(
            checkNotNull(javaClass.getResource("/protocol/v2/$name")).readText(),
        )),
    )

    /** Rendered text grouped by the URL a click on it opens, as chat resolves styles per glyph. */
    private fun linkedText(rendered: Component): Map<String, String> {
        val links = linkedMapOf<String, StringBuilder>()
        rendered.visit(FormattedText.StyledContentConsumer<Unit> { style, text ->
            (style.clickEvent as? ClickEvent.OpenUrl)?.let { links.getOrPut(it.uri.toString(), ::StringBuilder).append(text) }
            Optional.empty()
        }, Style.EMPTY)
        return links.mapValues { it.value.toString() }
    }

    private fun tooltips(rendered: Component): Set<String> {
        val shown = linkedSetOf<String>()
        rendered.visit(FormattedText.StyledContentConsumer<Unit> { style, _ ->
            (style.hoverEvent as? HoverEvent.ShowText)?.let { shown += it.value.string }
            Optional.empty()
        }, Style.EMPTY)
        return shown
    }

    private fun descendants(component: Component): List<Component> =
        listOf(component) + component.siblings.flatMap(::descendants)
}
