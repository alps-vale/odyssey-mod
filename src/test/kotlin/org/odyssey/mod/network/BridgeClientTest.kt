package org.odyssey.mod.network

import com.google.gson.JsonParser
import com.mojang.serialization.JsonOps
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.minecraft.SharedConstants
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.ComponentSerialization
import net.minecraft.network.chat.HoverEvent
import net.minecraft.server.Bootstrap

import org.odyssey.mod.chat.GuildChatParser
import org.odyssey.mod.chat.GuildEventActors
import org.odyssey.mod.chat.GuildEventParser
import org.odyssey.mod.config.OdysseyConfig
import org.odyssey.mod.item.OrderedItemPreviews
import java.io.IOException
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class BridgeClientTest {
    @Test
    fun `item text waits for an active observer when a world is loading`() = connected { client, transport, _ ->
        val address = BridgeClient.WYNNCRAFT_ADDRESS
        val origin = client.chatOrigin(address)
        val previews = OrderedItemPreviews { }
        val share = ItemShare(ItemShareKind.WYNNCRAFT, "[Bow]", "Bow", 0xabcdef)
        val finish = previews.begin(listOf(share)) { client.observe(origin, "Alice", "my [Bow]", it) }
        client.updateEnvironment(address, false)
        previews.flush()
        runCurrent()
        assertTrue(transport.sockets.first().chats().isEmpty())
        finish(listOf(share.copy(png = "AAAA")))
        client.updateEnvironment(address, true)
        runCurrent()
        assertEquals(listOf(share), transport.sockets.first().chats().single().itemShares)
    }

    @Test
    fun `a membership notice waits for the player instead of disappearing during loading`() = connected { client, transport, game ->
        client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, false)
        transport.close(0, 4403, "not_in_odyssey")
        runCurrent()
        assertFalse(game.statuses.contains(BridgeStatus.GuildPaused))
        client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
        runCurrent()
        assertEquals(1, game.statuses.count { it == BridgeStatus.GuildPaused })
    }

    @Test
    fun `a newer departure beats a queued welcome and a scheduled replay`() = connected { client, transport, _ ->
        repeat(15) { client.observeOnWynncraft("Alice", "before $it") }
        runCurrent()
        assertEquals(10, transport.sockets.first().chats().size)
        client.guildChanged("Hearthbound")
        runCurrent()
        transport.sendWelcome(1, guild = GuildRef("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb", "Vale"))
        client.guildChanged(null)
        advanceTimeBy(2_000)
        assertFalse(client.acceptsObservations(client.chatOrigin(BridgeClient.WYNNCRAFT_ADDRESS)))
        assertTrue(transport.sockets[1].chats().isEmpty())
        assertEquals(10, transport.sockets.first().chats().size)
    }

    @Test
    fun `a busy replay respects both sliding windows and live chat stays in order`() = connected { client, transport, _ ->
        transport.close(0, 1013, "busy")
        repeat(64) { client.observeOnWynncraft("Alice", "line $it") }
        advanceTimeBy(1_000)
        runCurrent()
        transport.sendWelcome(1)
        client.observeOnWynncraft("Alice", "line 64")
        runCurrent()
        val socket = transport.sockets[1]
        assertTrue(socket.chats().size in 1..10)
        advanceTimeBy(999)
        assertTrue(socket.chats().size <= 10)
        advanceTimeBy(15_000)
        assertEquals(60, socket.chats().size)
        repeat(3) {
            transport.ping(1)
            advanceTimeBy(16_000)
        }
        assertEquals((0..64).map { "line $it" }, socket.chats().map { it.content })
    }

    @Test
    fun `a rate limit keeps unconfirmed IDs and reuses the session`() = connected { client, transport, _ ->
        client.observeOnWynncraft("Alice", "first")
        client.observeOnWynncraft("Alice", "second")
        runCurrent()
        val original = transport.sockets.first().chats()
        assertEquals(2, original.size)
        transport.send(0, ServerMessage.ObservationResult(
            PROTOCOL_VERSION, original.first().id, ObservationStatus.REJECTED, reason = "rate_limited",
        ))
        transport.send(0, ServerMessage.Error(PROTOCOL_VERSION, "rate_limited", "Busy", retryable = true))
        transport.close(0, 4429, "rate_limited")
        advanceTimeBy(2_000)
        runCurrent()
        transport.sendWelcome(1)
        runCurrent()
        assertEquals(1, transport.challengeCalls.get())
        assertEquals(original, transport.sockets.last().chats())
    }

    @Test
    fun `expired session signs in again and replays the original ID`() = connected { client, transport, _ ->
        client.observeOnWynncraft("Alice", "first")
        runCurrent()
        transport.close(0, 4401, "token_invalid")
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(2, transport.challengeCalls.get())
        transport.sendWelcome(1)
        runCurrent()
        assertEquals(transport.sockets.first().chats().single(), transport.sockets.last().chats().single())
    }

    @Test
    fun `membership refusal backs off quietly and resumes after confirmation`() = connected { client, transport, game ->
        for ((index, wait) in listOf(30_000L, 60_000L, 120_000L).withIndex()) {
            transport.close(index, 4403, "not_in_odyssey")
            runCurrent()
            assertFalse(client.acceptsObservations(client.chatOrigin(BridgeClient.WYNNCRAFT_ADDRESS)))
            client.observeOnWynncraft("Alice", "while refused")
            advanceTimeBy(wait - 1)
            assertEquals(index + 1, transport.sockets.size)
            advanceTimeBy(1)
            runCurrent()
            assertEquals(index + 2, transport.sockets.size)
        }
        assertEquals(1, game.statuses.count { it == BridgeStatus.GuildPaused })
        transport.sendWelcome(3)
        runCurrent()
        client.observeOnWynncraft("Alice", "back")
        runCurrent()
        assertEquals(listOf("back"), transport.sockets.last().chats().map { it.content })
    }

    @Test
    fun `silence times out only the current socket after its last frame`() = connected { _, transport, _ ->
        advanceTimeBy(50_000)
        transport.ping(0)
        advanceTimeBy(59_999)
        assertFalse(transport.sockets.first().closed)
        advanceTimeBy(1_001)
        runCurrent()
        assertTrue(transport.sockets.first().closed)
        assertEquals(2, transport.sockets.size)
        advanceTimeBy(50_000)
        transport.ping(0)
        advanceTimeBy(12_000)
        runCurrent()
        assertEquals(3, transport.sockets.size)
    }

    private fun FakeSocket.chats() = sent.map { ProtocolCodec.decodeClient(ProtocolFrame.Text(it)) }
        .filterIsInstance<ClientMessage.GuildObservation>()

    private fun connected(block: suspend TestScope.(BridgeClient, FakeTransport, FakeGame) -> Unit) = runTest {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        val client = BridgeClient(transport, game, OdysseyConfig(), ReconnectPolicy { it },
            scope = CoroutineScope(coroutineContext + SupervisorJob()),
            nowMillis = { testScheduler.currentTime },
        )
        try {
            client.joinGame(BridgeClient.WYNNCRAFT_ADDRESS)
            runCurrent()
            transport.sendWelcome(0)
            runCurrent()
            block(client, transport, game)
        } finally {
            client.stop()
            runCurrent()
        }
    }

    @Test
    fun `personal departure pauses capture immediately and a foreign guild stays paused across rejoin`() = runTest {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        val client = BridgeClient(transport, game, OdysseyConfig(), scope = CoroutineScope(coroutineContext + SupervisorJob()))
        val address = BridgeClient.WYNNCRAFT_ADDRESS
        val capabilities = listOf("guild_events", "guild_management_events")
        try {
            client.joinGame(address)
            runCurrent()
            transport.sendWelcome(0, capabilities = capabilities)
            runCurrent()
            val before = client.chatOrigin(address)
            client.observe(before, "Alice", "home")
            client.observeEventOnWynncraft(GuildEvent.MemberInvited("Bob", "Carol"))
            runCurrent()
            assertTrue(transport.sockets.first().sent.any { it.contains("home") })
            assertEquals(1, transport.sockets.first().sent.decodedEvents().size)

            client.guildChanged(null)
            assertFalse(client.acceptsObservations(client.chatOrigin(address)))
            client.observeOnWynncraft("Alice", "on the way out")
            client.reconnect()
            runCurrent()
            assertFalse(client.acceptsObservations(client.chatOrigin(address)))
            assertTrue(transport.sockets.first().closed)
            assertEquals(1, transport.sockets.size)
            client.guildChanged("River Lodge")
            client.observeOnWynncraft("Alice", "foreign self chat")
            client.observeEventOnWynncraft(GuildEvent.BankDeposit("Alice", 5, "Paper"))
            runCurrent()
            assertFalse(client.acceptsObservations(client.chatOrigin(address)))
            assertEquals(1, transport.sockets.size)
            val away = client.chatOrigin(address)
            client.observe(away, "Bob", "foreign third party chat")
            client.leaveGame()
            client.joinGame(address)
            runCurrent()
            assertEquals(1, transport.sockets.size)
            assertFalse(client.acceptsObservations(client.chatOrigin(address)))
            client.guildChanged("Northbound")
            runCurrent()
            transport.sendWelcome(1, capabilities = capabilities)
            runCurrent()
            assertEquals(BridgeStatus.Connected("Alice", "Alps"), client.status())
            client.observe(before, "Alice", "delayed item")
            client.observe(away, "Alice", "delayed foreign item")
            client.observeOnWynncraft("Alice", "returned")
            runCurrent()
            assertEquals(1, transport.sockets.drop(1).flatMap { it.sent }.count { it.contains("guild_observation") })
            assertTrue(transport.sockets.drop(1).flatMap { it.sent }.decodedEvents().isEmpty())
            assertTrue(transport.sockets.last().sent.any { it.contains("returned") })
            assertTrue(transport.sockets.first().sent.none { it.contains("way out") })
        } finally {
            client.stop()
            runCurrent()
        }
    }

    @Test
    fun `a join without a leave waits for the matching roster across retries and item capture`() = runTest {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        val client = BridgeClient(transport, game, OdysseyConfig(), scope = CoroutineScope(coroutineContext + SupervisorJob()))
        val address = BridgeClient.WYNNCRAFT_ADDRESS
        try {
            client.joinGame(address)
            runCurrent()
            transport.sendWelcome(0)
            runCurrent()
            val original = client.chatOrigin(address)
            client.guildChanged("Hearthbound")
            runCurrent()
            assertEquals(2, transport.sockets.size)
            transport.sendWelcome(1)
            runCurrent()
            assertTrue(transport.sockets[1].closed)
            assertFalse(client.acceptsObservations(client.chatOrigin(address)))
            advanceTimeBy(30_000)
            runCurrent()
            transport.close(2, 4403, "not_in_odyssey")
            runCurrent()
            assertFalse(client.acceptsObservations(client.chatOrigin(address)))
            advanceTimeBy(60_000)
            runCurrent()
            val during = client.chatOrigin(address)
            transport.sendWelcome(3, guild = GuildRef("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb", "Vale"))
            runCurrent()
            val item = ItemShare(ItemShareKind.WYNNCRAFT, "[Bow]", "Bow", 0xffffff, "iVBORw0KGgo=")
            client.observe(original, "Alice", "before [Bow]", listOf(item))
            client.observe(during, "Alice", "during [Bow]", listOf(item))
            client.observeOnWynncraft("Alice", "now in Vale")
            runCurrent()
            assertEquals(BridgeStatus.Connected("Alice", "Vale"), client.status())
            val sent = transport.sockets.flatMap { it.sent }
            assertTrue(sent.none { it.contains("Bow") })
            assertTrue(sent.any { it.contains("now in Vale") })
        } finally {
            client.stop()
            runCurrent()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `explicitly enabling auto connect retries after a terminal rejection`() = runTest {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }.also {
            it.completeFailure = TransportException("protocol_invalid", false, "Update required")
        }
        val client = BridgeClient(transport, game, OdysseyConfig(),
            scope = CoroutineScope(coroutineContext + SupervisorJob()))
        try {
            client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
            runCurrent()
            assertTrue(client.status() is BridgeStatus.Terminal)
            transport.completeFailure = null
            client.updateConfig(OdysseyConfig(autoConnect = false))
            runCurrent()
            assertEquals(BridgeStatus.Idle, client.status())
            client.updateConfig(OdysseyConfig())
            runCurrent()
            assertEquals(1, transport.sockets.size)
            transport.sendWelcome(0)
            runCurrent()
            assertTrue(client.status() is BridgeStatus.Connected)
        } finally {
            client.stop()
            runCurrent()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `settings reconnect and hide chat without a game restart`() = runTest {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        val client = BridgeClient(transport, game, OdysseyConfig(autoConnect = false),
            scope = CoroutineScope(coroutineContext + SupervisorJob()))
        try {
            client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
            runCurrent()
            assertTrue(transport.sockets.isEmpty())
            client.updateConfig(OdysseyConfig())
            runCurrent()
            assertEquals(1, transport.sockets.size)
            transport.sendWelcome(0)
            runCurrent()

            fun message(id: String) = ServerMessage.Chat(PROTOCOL_VERSION, id, ChatSource.DISCORD,
                author = ChatAuthor(discordId = "10", displayName = "Alice"),
                content = "hello", sentAt = "2026-11-01T12:00:00Z")
            client.updateConfig(OdysseyConfig(bridgeVisible = false))
            transport.send(0, message("11111111-1111-4111-8111-111111111111"))
            runCurrent()
            assertTrue(game.rendered.isEmpty())
            assertFalse(transport.sockets.single().closed, "hiding chat keeps the bridge connected")
            client.updateConfig(OdysseyConfig())
            transport.send(0, message("22222222-2222-4222-8222-222222222222"))
            runCurrent()
            assertEquals(1, game.rendered.size)
            assertEquals(1, transport.sockets.size)

            client.observe(client.chatOrigin(BridgeClient.WYNNCRAFT_ADDRESS), "Alice", "queued before disabling")
            runCurrent()
            val observation = transport.sockets.single().sent.map { ProtocolCodec.decodeClient(ProtocolFrame.Text(it)) }
                .filterIsInstance<ClientMessage.GuildObservation>().single()
            client.updateConfig(OdysseyConfig(autoConnect = false))
            runCurrent()
            assertTrue(transport.sockets.single().closed)
            assertEquals(BridgeStatus.Idle, client.status())
            assertFalse(client.acceptsObservations(client.chatOrigin(BridgeClient.WYNNCRAFT_ADDRESS)))
            client.updateConfig(OdysseyConfig())
            runCurrent()
            assertEquals(2, transport.sockets.size)
            transport.sendWelcome(1)
            runCurrent()
            assertFalse(transport.sockets[1].sent.any { it.contains(observation.id) },
                "explicitly disabling the bridge discards its pending observations")
        } finally {
            client.stop()
            runCurrent()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `backend cannot choose the hash authorized by the game`() = runTest {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        val client = BridgeClient(transport, game, OdysseyConfig(),
            scope = CoroutineScope(coroutineContext + SupervisorJob()))
        try {
            client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
            runCurrent()
            assertEquals(1, game.joined.size)
            kotlin.test.assertNotEquals("a".repeat(40), game.joined.single())
            assertEquals(1, transport.completedNonces.size)
            assertEquals(
                MinecraftSessionProof.derive(transport.origin,
                    "ICEiIyQlJicoKSorLC0uLzAxMjM0NTY3ODk6Ozw9Pj8",
                    "a".repeat(40), transport.completedNonces.single()),
                game.joined.single(),
            )
        } finally {
            client.stop()
            runCurrent()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `legacy backend cannot trigger a game join or completion`() = runTest {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }.also { it.proofVersion = 0 }
        val client = BridgeClient(transport, game, OdysseyConfig(),
            scope = CoroutineScope(coroutineContext + SupervisorJob()))
        try {
            client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
            runCurrent()
            assertEquals(1, transport.challengeCalls.get())
            assertTrue(game.joined.isEmpty())
            assertTrue(transport.completedNonces.isEmpty())
        } finally {
            client.stop()
            runCurrent()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `link rejection on a live connection closes it before polling`() = runTest {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        val client = BridgeClient(
            transport, game, OdysseyConfig(), ReconnectPolicy { it },
            scope = CoroutineScope(coroutineContext + SupervisorJob()),
        )
        try {
            client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
            runCurrent()
            transport.sendWelcome(0)
            runCurrent()
            transport.onlineFailure = TransportException("identity_not_linked", false, "Not linked")
            client.online { }
            runCurrent()
            assertTrue(transport.sockets[0].closed, "A stale socket must not block relinking")
            assertTrue(client.status() is BridgeStatus.WaitingForLink)
            advanceTimeBy(30_000)
            runCurrent()
            assertEquals(2, transport.sockets.size)
            transport.sendWelcome(1)
            runCurrent()
            assertEquals(BridgeStatus.Connected("Alice", "Alps"), client.status())
        } finally {
            client.stop()
            runCurrent()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `linking restores normal socket retries after authentication succeeds`() = runTest {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        transport.completeFailure = TransportException("identity_not_linked", false, "Not linked")
        val client = BridgeClient(
            transport, game, OdysseyConfig(), ReconnectPolicy { it },
            scope = CoroutineScope(coroutineContext + SupervisorJob()),
        )
        try {
            client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
            runCurrent()
            transport.completeFailure = null
            transport.openSocketFailure = IOException("Socket temporarily unavailable")
            advanceTimeBy(30_000)
            runCurrent()
            val retry = client.status() as BridgeStatus.Retrying
            assertTrue(retry.delayMillis < 30_000)
            assertTrue(game.statuses.contains(BridgeStatus.Progress(BridgeStage.CONNECTING)))
            transport.openSocketFailure = null
            advanceTimeBy(retry.delayMillis)
            runCurrent()
            assertEquals(2, transport.challengeCalls.get(), "Reuse the newly authenticated session")
            transport.sendWelcome(0)
            runCurrent()
            assertEquals(BridgeStatus.Connected("Alice", "Alps"), client.status())
        } finally {
            client.stop()
            runCurrent()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `link setup notice survives world loading without repeating`() = runTest {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        transport.completeFailure = TransportException("identity_not_linked", false, "Not linked")
        val client = BridgeClient(
            transport, game, OdysseyConfig(), ReconnectPolicy { it },
            scope = CoroutineScope(coroutineContext + SupervisorJob()),
        )
        try {
            client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, false)
            runCurrent()
            advanceTimeBy(30_000)
            runCurrent()
            assertEquals(2, (client.status() as BridgeStatus.WaitingForLink).attempt)
            assertTrue(game.statuses.none { it is BridgeStatus.WaitingForLink })
            client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
            runCurrent()
            assertEquals(
                listOf(BridgeStatus.WaitingForLink(1, 30_000)),
                game.statuses.filterIsInstance<BridgeStatus.WaitingForLink>(),
            )
            client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, false)
            client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
            runCurrent()
            assertEquals(1, game.statuses.count { it is BridgeStatus.WaitingForLink })
        } finally {
            client.stop()
            runCurrent()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `link setup notice retries when rendering loses the player`() = runTest {
        val game = FakeGame().apply { dropLinkNotice = true }
        val transport = FakeTransport { game.identity }
        transport.completeFailure = TransportException("identity_not_linked", false, "Not linked")
        val client = BridgeClient(
            transport, game, OdysseyConfig(), ReconnectPolicy { it },
            scope = CoroutineScope(coroutineContext + SupervisorJob()),
        )
        try {
            client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
            runCurrent()
            assertTrue(game.statuses.none { it is BridgeStatus.WaitingForLink })
            client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, false)
            runCurrent()
            game.dropLinkNotice = false
            client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
            runCurrent()
            assertEquals(1, game.statuses.count { it is BridgeStatus.WaitingForLink })
            client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, false)
            client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
            runCurrent()
            assertEquals(1, game.statuses.count { it is BridgeStatus.WaitingForLink })
        } finally {
            client.stop()
            runCurrent()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `waiting link checks are bounded and stop when leaving Wynncraft`() = runTest {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        transport.completeFailure = TransportException("identity_not_linked", false, "Not linked")
        val client = BridgeClient(
            transport, game, OdysseyConfig(), ReconnectPolicy { it },
            scope = CoroutineScope(coroutineContext + SupervisorJob()),
        )
        try {
            client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
            runCurrent()
            repeat(8) { index ->
                val status = client.status() as BridgeStatus.WaitingForLink
                assertEquals(index + 1, status.attempt)
                assertTrue(status.delayMillis in 30_000L..60_000L)
                transport.completeFailure = if (index == 0) IOException("Temporary network error")
                else TransportException("identity_not_linked", false, "Not linked")
                client.observeOnWynncraft("Alice", "unlinked chat")
                client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
                runCurrent()
                advanceTimeBy(status.delayMillis - 1)
                runCurrent()
                assertEquals(index + 1, transport.challengeCalls.get())
                advanceTimeBy(1)
                runCurrent()
            }
            val attempts = transport.challengeCalls.get()
            client.updateEnvironment(null, false)
            runCurrent()
            transport.completeFailure = null
            advanceTimeBy(120_000)
            runCurrent()
            assertEquals(BridgeStatus.Idle, client.status())
            assertEquals(attempts, transport.challengeCalls.get())
            assertTrue(transport.sockets.isEmpty())
        } finally {
            client.stop()
            runCurrent()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `manual reconnect remains immediate while waiting for a link`() = runTest {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        transport.completeFailure = TransportException("identity_not_linked", false, "Not linked")
        val client = BridgeClient(
            transport, game, OdysseyConfig(), ReconnectPolicy { it },
            scope = CoroutineScope(coroutineContext + SupervisorJob()),
        )
        try {
            client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
            runCurrent()
            transport.completeFailure = null
            client.reconnect()
            runCurrent()
            assertEquals(1, transport.sockets.size)
            transport.sendWelcome(0)
            runCurrent()
            advanceTimeBy(60_000)
            runCurrent()
            assertEquals(BridgeStatus.Connected("Alice", "Alps"), client.status())
            assertEquals(2, transport.challengeCalls.get())
        } finally {
            client.stop()
            runCurrent()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `only incompatible authentication protocols stay terminal`() = runTest {
        for (code in listOf("identity_conflict", "not_in_odyssey", "token_invalid", "protocol_invalid", "invalid_request", "session_proof_required")) {
            val game = FakeGame()
            val transport = FakeTransport { game.identity }
            transport.completeFailure = TransportException(code, false, "Denied")
            val client = BridgeClient(
                transport, game, OdysseyConfig(), ReconnectPolicy { it },
                scope = CoroutineScope(coroutineContext + SupervisorJob()),
            )
            try {
                client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
                runCurrent()
                val incompatible = code == "protocol_invalid" || code == "session_proof_required"
                assertEquals(incompatible, client.status() is BridgeStatus.Terminal, code)
                advanceTimeBy(120_000)
                runCurrent()
                assertEquals(incompatible, transport.challengeCalls.get() == 1, code)
                assertTrue(transport.sockets.isEmpty())
            } finally {
                client.stop()
                runCurrent()
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `linking while playing connects automatically without replaying unlinked chat`() = runTest {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        transport.completeFailure = TransportException("identity_not_linked", false, "Not linked")
        val client = BridgeClient(
            transport, game, OdysseyConfig(), ReconnectPolicy { it },
            scope = CoroutineScope(coroutineContext + SupervisorJob()),
        )
        try {
            client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
            runCurrent()
            assertEquals(1, transport.challengeCalls.get())
            client.observeOnWynncraft("Alice", "sent before linking")
            // Frequent environment and chat updates must not bypass the link-check delay.
            repeat(20) { client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true) }
            runCurrent()
            advanceTimeBy(29_999)
            runCurrent()
            assertEquals(1, transport.challengeCalls.get())

            transport.completeFailure = null
            advanceTimeBy(1)
            runCurrent()
            assertEquals(1, transport.sockets.size, "Linking should not require a reconnect command")
            transport.sendWelcome(0)
            runCurrent()
            assertEquals(BridgeStatus.Connected("Alice", "Alps"), client.status())
            assertFalse(transport.sockets[0].sent.any { it.contains("sent before linking") })
        } finally {
            client.stop()
            runCurrent()
        }
    }

    @Test
    fun `rejected activity bearer triggers fresh authentication instead of reusing expired session`() {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        val client = BridgeClient(transport, game, OdysseyConfig(), ReconnectPolicy { 0 })
        try {
            client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
            eventually { transport.sockets.size == 1 }
            transport.sendWelcome(0)
            eventually { client.status() is BridgeStatus.Connected }
            transport.onlineFailure = TransportException("token_invalid", false, "Token expired")
            client.online { error("Rejected bearer must not return a misleading temporary failure") }
            eventually { transport.challengeCalls.get() == 2 && transport.sockets.size == 2 }
            transport.onlineFailure = null
            transport.sendWelcome(1)
            eventually { client.status() is BridgeStatus.Connected }
            val results = CopyOnWriteArrayList<Result<GuildOnlineSnapshot>>()
            client.online(results::add)
            eventually { results.size == 1 }
            assertTrue(results.single().isSuccess)
        } finally {
            client.stop()
        }
    }

    @Test
    fun `queued game thread online result is discarded after a manual reconnect`() {
        val game = FakeGame()
        val queued = CopyOnWriteArrayList<() -> Unit>()
        val delayedGame = object : GameAccess by game {
            override fun execute(action: () -> Unit) { queued.add(action) }
        }
        val transport = FakeTransport { game.identity }
        val client = BridgeClient(transport, delayedGame, OdysseyConfig(), ReconnectPolicy { 0 })
        val results = CopyOnWriteArrayList<Result<GuildOnlineSnapshot>>()
        try {
            client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
            eventually { transport.sockets.size == 1 }
            transport.sendWelcome(0)
            eventually { client.status() is BridgeStatus.Connected }
            client.online(results::add)
            eventually { queued.isNotEmpty() }
            client.reconnect()
            queued.forEach { it() }
            assertTrue(results.isEmpty(), "The report belonged to the socket before reconnect")
        } finally {
            client.stop()
        }
    }

    @Test
    fun `online report requires a welcomed connection and network failure does not disconnect`() {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        val client = BridgeClient(transport, game, OdysseyConfig(), ReconnectPolicy { 0 })
        val results = CopyOnWriteArrayList<Result<GuildOnlineSnapshot>>()
        try {
            client.online(results::add)
            eventually { results.size == 1 }
            assertTrue(results[0].isFailure)
            assertEquals(0, transport.onlineCalls.get())
            client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
            eventually { transport.sockets.size == 1 }
            transport.sendWelcome(0)
            eventually { client.status() is BridgeStatus.Connected }
            client.online(results::add)
            eventually { results.size == 2 }
            assertEquals("2026-10-10T12:00:00Z", results[1].getOrThrow().refreshedAt)
            transport.onlineFailure = IOException("private remote detail")
            client.online(results::add)
            eventually { results.size == 3 }
            assertEquals("Guild activity is unavailable. Try again shortly.", results[2].exceptionOrNull()?.message)
            assertTrue(client.status() is BridgeStatus.Connected)
            assertTrue(game.executeCalls.get() >= 3)
        } finally {
            client.stop()
        }
    }

    @Test
    fun `online requests are bounded and leaving the server cancels their result`() {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        val client = BridgeClient(transport, game, OdysseyConfig(), ReconnectPolicy { 0 })
        val results = CopyOnWriteArrayList<Result<GuildOnlineSnapshot>>()
        try {
            client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
            eventually { transport.sockets.size == 1 }
            transport.sendWelcome(0)
            eventually { client.status() is BridgeStatus.Connected }
            val gate = CompletableDeferred<Unit>()
            transport.onlineGate = gate
            client.online(results::add)
            eventually { transport.onlineCalls.get() == 1 }
            client.online(results::add)
            eventually { results.size == 1 }
            assertEquals("Guild activity is already loading.", results[0].exceptionOrNull()?.message)
            assertEquals(1, transport.onlineCalls.get())
            client.updateEnvironment(null, false)
            eventually { client.status() == BridgeStatus.Idle }
            gate.complete(Unit)
            Thread.sleep(50)
            assertEquals(1, results.size, "No completed report should leak into another connection")
        } finally {
            client.stop()
        }
    }

    @Test
    fun `replays same observation ids reconnects transiently and stops terminally`() {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        val client = BridgeClient(
            transport,
            game,
            OdysseyConfig(),
            ReconnectPolicy { 0 },
        )
        client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
        eventually { transport.sockets.size == 1 }
        client.observeOnWynncraft("Alice", "hello")
        transport.sendWelcome(0)
        eventually { transport.sockets[0].sent.any { it.contains("guild_observation") } }
        val observation = transport.sockets[0].sent
            .mapNotNull { runCatching { ProtocolCodec.decodeClient(ProtocolFrame.Text(it)) }.getOrNull() }
            .filterIsInstance<ClientMessage.GuildObservation>()
            .single()

        transport.close(0, 1013, "temporary")
        eventually { transport.sockets.size == 2 }
        assertEquals(1, transport.challengeCalls.get(), "transient reconnect reuses in-memory bearer")
        assertEquals(1, PresentationRepository.snapshot().revision)
        transport.sendWelcome(1)
        eventually {
            transport.sockets[1].sent.any { encoded ->
                encoded.contains(observation.id) && encoded.contains("guild_observation")
            }
        }

        transport.send(
            1,
            ServerMessage.ObservationResult(
                PROTOCOL_VERSION,
                observation.id,
                ObservationStatus.ACCEPTED,
                "99999999-9999-4999-8999-999999999999",
            ),
        )
        transport.close(1, 1013, "temporary")
        eventually { transport.sockets.size == 3 }
        transport.sendWelcome(2)
        Thread.sleep(50)
        assertFalse(transport.sockets[2].sent.any { it.contains(observation.id) })

        game.identity = LauncherIdentity("22222222-2222-4222-8222-222222222222", "Bob")
        client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
        eventually { transport.challengeCalls.get() == 2 }
        eventually { transport.sockets.size == 4 }
        transport.sendWelcome(3)
        eventually { client.status() == BridgeStatus.Connected("Bob", "Alps") }

        val chat = ServerMessage.Chat(
            PROTOCOL_VERSION,
            "88888888-8888-4888-8888-888888888888",
            ChatSource.DISCORD,
            author = ChatAuthor(discordId = "10", displayName = "Discord Alice"),
            content = "chat body",
            sentAt = "2026-08-15T12:00:00Z",
        )
        transport.send(3, chat)
        eventually { game.rendered.size == 1 }
        assertTrue(game.executeCalls.get() > 0, "chat rendering is dispatched through game access")

        assertTrue(PresentationRepository.snapshot().revision > 0)
        transport.close(3, 4406, "protocol_invalid")
        Thread.sleep(100)
        assertEquals(4, transport.sockets.size)
        eventually { PresentationRepository.snapshot() == PresentationSnapshot() }
        assertEquals(
            BridgeStatus.Terminal("protocol_invalid", "Backend protocol is incompatible"),
            client.status(),
        )
        client.stop()
    }

    @Test
    fun `guild events need the backend capability and replay until acknowledged`() {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        val client = BridgeClient(transport, game, OdysseyConfig(), ReconnectPolicy { 0 })
        client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
        eventually { transport.sockets.size == 1 }
        client.observeEventOnWynncraft(GuildEvent.MemberJoined("Alice"))
        transport.sendWelcome(0)
        eventually { client.status() is BridgeStatus.Connected }
        client.observeEventOnWynncraft(GuildEvent.MemberLeft("Alice"))
        client.observeOnWynncraft("Alice", "chat still flows")
        eventually { transport.sockets[0].sent.any { it.contains("chat still flows") } }
        assertFalse(transport.sockets[0].sent.any { it.contains("guild_event") }, "older backends never see the frame")

        transport.close(0, 1013, "temporary")
        eventually { transport.sockets.size == 2 }
        transport.sendWelcome(1, capabilities = listOf("guild_observation", "presentation", "guild_events"))
        eventually { client.status() is BridgeStatus.Connected }
        val kicked = GuildEvent.MemberKicked("Bob", "Alice")
        client.observeEventOnWynncraft(kicked)
        eventually { transport.sockets[1].sent.any { it.contains("guild_event") } }
        val sent = transport.sockets[1].sent.decodedEvents().single()
        assertEquals(kicked, sent.event, "events queued for an incapable backend are discarded")

        transport.close(1, 1013, "temporary")
        eventually { transport.sockets.size == 3 }
        transport.sendWelcome(2, capabilities = listOf("guild_events"))
        eventually { transport.sockets[2].sent.decodedEvents().map { it.id } == listOf(sent.id) }
        transport.send(
            2,
            ServerMessage.ObservationResult(
                PROTOCOL_VERSION,
                sent.id,
                ObservationStatus.ACCEPTED,
                "99999999-9999-4999-8999-999999999999",
            ),
        )
        transport.close(2, 1013, "temporary")
        eventually { transport.sockets.size == 4 }
        transport.sendWelcome(3, capabilities = listOf("guild_events"))
        eventually { client.status() is BridgeStatus.Connected }
        Thread.sleep(50)
        assertTrue(transport.sockets[3].sent.decodedEvents().isEmpty(), "acknowledged events are not replayed")
        client.stop()
    }

    private fun List<String>.decodedEvents() =
        mapNotNull { runCatching { ProtocolCodec.decodeClient(ProtocolFrame.Text(it)) }.getOrNull() }
            .filterIsInstance<ClientMessage.GuildEventObservation>()

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `management capability is checked before presentation completes without evicting chat`() = runTest {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        val client = BridgeClient(
            transport, game, OdysseyConfig(), ReconnectPolicy { it },
            scope = CoroutineScope(coroutineContext + SupervisorJob()),
        )
        val gift = GuildEvent.ResourceGifted("Avicia", 1, GuildResource.FISH, "Northbound")
        try {
            client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
            runCurrent()
            transport.sendWelcome(0, capabilities = listOf("guild_events", "guild_management_events"))
            runCurrent()
            client.observeEventOnWynncraft(gift)
            runCurrent()
            assertEquals(listOf(gift), transport.sockets[0].sent.decodedEvents().map { it.event })

            transport.close(0, 1013, "temporary")
            runCurrent()
            advanceTimeBy((client.status() as BridgeStatus.Retrying).delayMillis)
            runCurrent()
            transport.sendWelcomeHeader(1, revision = 2, capabilities = listOf("guild_events"))
            runCurrent()
            client.observeOnWynncraft("Alice", "ordinary chat survives")
            repeat(110) { client.observeEventOnWynncraft(gift) }
            runCurrent()
            transport.completeSnapshot(1, revision = 2)
            runCurrent()
            assertTrue(transport.sockets[1].sent.decodedEvents().isEmpty(), "basic backends never see management frames")
            assertTrue(transport.sockets[1].sent.any { it.contains("ordinary chat survives") })
            client.observeEventOnWynncraft(GuildEvent.MemberJoined("NewMember"))
            runCurrent()
            assertEquals(listOf(GuildEvent.MemberJoined("NewMember")), transport.sockets[1].sent.decodedEvents().map { it.event })
        } finally {
            client.stop()
            runCurrent()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `unknown management capability before reconnect welcome cannot evict pending chat`() = runTest {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        val client = BridgeClient(
            transport, game, OdysseyConfig(), ReconnectPolicy { it },
            scope = CoroutineScope(coroutineContext + SupervisorJob()),
        )
        val gift = GuildEvent.ResourceGifted("Avicia", 1, GuildResource.FISH, "Northbound")
        val joined = GuildEvent.MemberJoined("NewMember")
        try {
            client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
            runCurrent()
            transport.sendWelcome(0, capabilities = listOf("guild_events", "guild_management_events"))
            runCurrent()
            client.observeOnWynncraft("Alice", "pending ordinary chat survives")
            runCurrent()
            assertTrue(transport.sockets[0].sent.any { it.contains("pending ordinary chat survives") })

            transport.close(0, 1013, "temporary")
            runCurrent()
            repeat(110) { client.observeEventOnWynncraft(gift) }
            runCurrent()
            advanceTimeBy((client.status() as BridgeStatus.Retrying).delayMillis)
            runCurrent()
            client.observeEventOnWynncraft(joined)
            repeat(110) { client.observeEventOnWynncraft(gift) }
            runCurrent()
            transport.sendWelcome(1, revision = 2, capabilities = listOf("guild_events"))
            runCurrent()

            assertTrue(transport.sockets[1].sent.any { it.contains("pending ordinary chat survives") })
            assertEquals(listOf(joined), transport.sockets[1].sent.decodedEvents().map { it.event })
        } finally {
            client.stop()
            runCurrent()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `invalid previews fall back to one replayable chat without weakening validation`() = runTest {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        val client = BridgeClient(
            transport, game, OdysseyConfig(), ReconnectPolicy { it },
            scope = CoroutineScope(coroutineContext + SupervisorJob()),
        )
        fun chats(index: Int) = transport.sockets[index].sent
            .map { ProtocolCodec.decodeClient(ProtocolFrame.Text(it)) }
            .filterIsInstance<ClientMessage.GuildObservation>()
        try {
            client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
            runCurrent()
            transport.sendWelcome(0)
            runCurrent()
            val share = ItemShare(ItemShareKind.WYNNTILS, "[Bow]", "Bow", 0xffffff, null)
            client.observeOnWynncraft("Alice", "first [Bow]", listOf(share))
            client.observeOnWynncraft("Bob", "second [Bow]", listOf(share, share))
            client.observeOnWynncraft("Bob", "invalid\n[Bow]", listOf(share, share))
            runCurrent()
            val sent = chats(0)
            assertEquals(listOf("first [Bow]", "second [Bow]"), sent.map { it.content })
            assertEquals(listOf(listOf(share), emptyList()), sent.map { it.itemShares })
            assertEquals("Bob", sent.last().authorUsername)
            assertEquals(1, game.warnings.count { it.code == "observation_rejected" })

            transport.close(0, 1013, "temporary")
            runCurrent()
            advanceTimeBy((client.status() as BridgeStatus.Retrying).delayMillis)
            runCurrent()
            transport.sendWelcome(1)
            runCurrent()
            assertEquals(sent, chats(1))
        } finally {
            client.stop()
            runCurrent()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `chat and item images outside Wynncraft are never queued for a later connection`() = runTest {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        val client = BridgeClient(
            transport, game, OdysseyConfig(), ReconnectPolicy { it },
            scope = CoroutineScope(coroutineContext + SupervisorJob()),
        )
        try {
            client.updateEnvironment("other.example.com", true)
            runCurrent()
            val offServer = client.chatOrigin("other.example.com")
            assertFalse(client.acceptsObservations(offServer))
            val forged = ItemShare(ItemShareKind.WYNNCRAFT, "[Bow]", "Bow", 0xffffff, "iVBORw0KGgo=")
            client.observe(offServer, "Alice", "forged guild chat [Bow]", listOf(forged))
            runCurrent()
            client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
            runCurrent()
            assertTrue(client.acceptsObservations(client.chatOrigin(BridgeClient.WYNNCRAFT_ADDRESS)))
            transport.sendWelcome(0)
            runCurrent()
            client.observeOnWynncraft("Alice", "real guild chat")
            runCurrent()
            assertTrue(transport.sockets[0].sent.none { it.contains("forged guild chat") })
            assertTrue(transport.sockets[0].sent.any { it.contains("real guild chat") })
        } finally {
            client.stop()
            runCurrent()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `queued chat never replays into another guild after reconnect`() = runTest {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        val client = BridgeClient(
            transport, game, OdysseyConfig(), ReconnectPolicy { it },
            scope = CoroutineScope(coroutineContext + SupervisorJob()),
        )
        try {
            client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
            runCurrent()
            transport.sendWelcome(0)
            runCurrent()
            transport.close(0, 1013, "temporary")
            runCurrent()
            client.observeOnWynncraft("Alice", "queued in Alps")
            runCurrent()
            advanceTimeBy((client.status() as BridgeStatus.Retrying).delayMillis)
            runCurrent()
            transport.sendWelcome(1, guild = GuildRef("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb", "Vale"))
            runCurrent()
            assertEquals(BridgeStatus.Connected("Alice", "Vale"), client.status())
            assertTrue(transport.sockets[1].sent.none { it.contains("queued in Alps") })
        } finally {
            client.stop()
            runCurrent()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `delayed item capture never reaches a new guild on the same connection`() = runTest {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        val client = BridgeClient(
            transport, game, OdysseyConfig(), ReconnectPolicy { it },
            scope = CoroutineScope(coroutineContext + SupervisorJob()),
        )
        try {
            client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
            runCurrent()
            transport.sendWelcome(0)
            runCurrent()
            val seenInAlps = client.chatOrigin(BridgeClient.WYNNCRAFT_ADDRESS)
            transport.close(0, 1013, "temporary")
            runCurrent()
            advanceTimeBy((client.status() as BridgeStatus.Retrying).delayMillis)
            runCurrent()
            transport.sendWelcome(1, guild = GuildRef("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb", "Vale"))
            runCurrent()
            val share = ItemShare(ItemShareKind.WYNNCRAFT, "[Bow]", "Bow", 0xffffff, "iVBORw0KGgo=")
            client.observe(seenInAlps, "Alice", "delayed Alps item [Bow]", listOf(share))
            client.observeOnWynncraft("Alice", "seen in Vale")
            runCurrent()
            assertTrue(transport.sockets[1].sent.none { it.contains("delayed Alps item") })
            assertTrue(transport.sockets[1].sent.any { it.contains("seen in Vale") })
        } finally {
            client.stop()
            runCurrent()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `packet-time origin keeps early Wynncraft chat in either command order`() = runTest {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        val client = BridgeClient(
            transport, game, OdysseyConfig(), ReconnectPolicy { it },
            scope = CoroutineScope(coroutineContext + SupervisorJob()),
        )
        try {
            client.updateEnvironment("other.example.com", true)
            runCurrent()
            // The guild packet is handled before the end-of-tick environment update reaches the actor.
            client.observeOnWynncraft("Alice", "chat before environment")
            client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
            client.observeOnWynncraft("Alice", "chat after environment")
            runCurrent()
            transport.sendWelcome(0)
            runCurrent()
            assertTrue(transport.sockets[0].sent.any { it.contains("chat before environment") })
            assertTrue(transport.sockets[0].sent.any { it.contains("chat after environment") })
        } finally {
            client.stop()
            runCurrent()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `off-server chat is refused while the actor still records Wynncraft`() = runTest {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        val client = BridgeClient(
            transport, game, OdysseyConfig(), ReconnectPolicy { it },
            scope = CoroutineScope(coroutineContext + SupervisorJob()),
        )
        try {
            client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
            runCurrent()
            transport.sendWelcome(0)
            runCurrent()
            client.observe(client.chatOrigin("other.example.com"), "Alice", "seen after leaving")
            client.updateEnvironment("other.example.com", true)
            runCurrent()
            client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
            runCurrent()
            transport.sendWelcome(1)
            runCurrent()
            assertTrue(transport.sockets.none { socket -> socket.sent.any { it.contains("seen after leaving") } })
        } finally {
            client.stop()
            runCurrent()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `event actor hints wait for the backend capability and keep the raw event`() = runTest {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        val client = BridgeClient(
            transport, game, OdysseyConfig(), ReconnectPolicy { it },
            scope = CoroutineScope(coroutineContext + SupervisorJob()),
        )
        val left = GuildEvent.MemberLeft("Wall of Cheese")
        try {
            client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
            runCurrent()
            transport.sendWelcome(0, capabilities = listOf("guild_events"))
            runCurrent()
            client.observeEventOnWynncraft(left, "Colossal_Rat")
            runCurrent()
            assertEquals(listOf(left), transport.sockets[0].sent.decodedEvents().map { it.event })
            assertTrue(transport.sockets[0].sent.none { it.contains("actor_username") })

            transport.close(0, 1013, "temporary")
            runCurrent()
            advanceTimeBy((client.status() as BridgeStatus.Retrying).delayMillis)
            runCurrent()
            transport.sendWelcome(1, capabilities = listOf("guild_events", "guild_event_actors"))
            runCurrent()
            client.observeEventOnWynncraft(left, "Colossal_Rat")
            runCurrent()
            // The unacknowledged first report replays under its original ID, now with its hint.
            val replayed = transport.sockets[1].sent.decodedEvents()
            assertEquals(transport.sockets[0].sent.decodedEvents().single().id, replayed.first().id)
            assertEquals(listOf("Colossal_Rat", "Colossal_Rat"), replayed.map { it.actorUsername })
        } finally {
            client.stop()
            runCurrent()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a delayed event hint never reaches a new guild on the same connection`() = runTest {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        val client = BridgeClient(
            transport, game, OdysseyConfig(), ReconnectPolicy { it },
            scope = CoroutineScope(coroutineContext + SupervisorJob()),
        )
        try {
            client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
            runCurrent()
            transport.sendWelcome(0, capabilities = listOf("guild_events", "guild_event_actors"))
            runCurrent()
            val seenInAlps = client.chatOrigin(BridgeClient.WYNNCRAFT_ADDRESS)
            transport.close(0, 1013, "temporary")
            runCurrent()
            advanceTimeBy((client.status() as BridgeStatus.Retrying).delayMillis)
            runCurrent()
            transport.sendWelcome(
                1,
                capabilities = listOf("guild_events", "guild_event_actors"),
                guild = GuildRef("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb", "Vale"),
            )
            runCurrent()
            client.observeEvent(seenInAlps, GuildEvent.MemberLeft("Wall of Cheese"), "Colossal_Rat")
            client.observeEventOnWynncraft(GuildEvent.MemberJoined("ValeMember"))
            runCurrent()
            assertEquals(
                listOf(GuildEvent.MemberJoined("ValeMember")),
                transport.sockets[1].sent.decodedEvents().map { it.event },
            )
        } finally {
            client.stop()
            runCurrent()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `cached nicknames never stand in for contradictory or guild-capable event actors`() = runTest {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        val client = BridgeClient(
            transport, game, OdysseyConfig(), ReconnectPolicy { it },
            scope = CoroutineScope(coroutineContext + SupervisorJob()),
        )
        val actors = GuildEventActors()
        // The client-thread path from a received packet to the bridge.
        fun receive(packet: Component) {
            val origin = client.chatOrigin(BridgeClient.WYNNCRAFT_ADDRESS)
            assertTrue(client.acceptsObservations(origin))
            val chat = GuildChatParser.parse(packet)
            if (chat != null) return actors.learn(origin, chat.visibleName, chat.authorUsername)
            val event = assertNotNull(GuildEventParser.parse(packet), packet.string)
            client.observeEvent(origin, event, actors.actorFor(origin, packet, event))
        }
        val realName = "Wall of Cheese's real name is Colossal_Rat"
        try {
            client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
            runCurrent()
            transport.sendWelcome(0, capabilities = listOf("guild_events", "guild_management_events", "guild_event_actors"))
            runCurrent()
            // Verified guild chat caches Wall of Cheese as Colossal_Rat.
            receive(chatFixture("guild_nickname.json"))
            receive(guildEventPacket(actorSpan("Wall of Cheese", hover = realName, insertion = "Other_Rat"), " has left the guild"))
            receive(guildEventPacket(actorSpan("Wall of Cheese"), " has kicked Alice from the guild"))
            receive(guildEventPacket(actorSpan("Wall of Cheese"), " formed an alliance with Silk Road"))
            receive(guildEventPacket(actorSpan("Wall of Cheese", hover = realName), " revoked the alliance with Silk Road"))
            // A guild's own name can be inserted without naming a player.
            receive(guildEventPacket(actorSpan("Avicia", insertion = "Avicia"), " formed an alliance with Silk Road"))
            runCurrent()
            val sent = transport.sockets[0].sent.decodedEvents()
            assertEquals(
                listOf(
                    GuildEvent.MemberLeft("Wall of Cheese"),
                    GuildEvent.MemberKicked("Wall of Cheese", "Alice"),
                    GuildEvent.AllianceFormed("Wall of Cheese", "Silk Road"),
                    GuildEvent.AllianceRevoked("Wall of Cheese", "Silk Road"),
                    GuildEvent.AllianceFormed("Avicia", "Silk Road"),
                ),
                sent.map { it.event },
            )
            // Conflicting evidence, and a name that may be a guild's, get no hint. Absent evidence
            // on a player-only event uses the cache, and a real-name hover always counts.
            assertEquals(listOf(null, "Colossal_Rat", null, "Colossal_Rat", null), sent.map { it.actorUsername })
        } finally {
            client.stop()
            runCurrent()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a delayed capture never crosses into a new game connection`() = runTest {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        val client = BridgeClient(
            transport, game, OdysseyConfig(), ReconnectPolicy { it },
            scope = CoroutineScope(coroutineContext + SupervisorJob()),
        )
        val capabilities = listOf("guild_events", "guild_event_actors")
        try {
            client.joinGame(BridgeClient.WYNNCRAFT_ADDRESS)
            runCurrent()
            transport.sendWelcome(0, capabilities = capabilities)
            runCurrent()
            val firstJoin = client.chatOrigin(BridgeClient.WYNNCRAFT_ADDRESS)
            // Rejoining the same Wynncraft address is still another game connection.
            client.leaveGame()
            client.joinGame(BridgeClient.WYNNCRAFT_ADDRESS)
            runCurrent()
            transport.sendWelcome(1, capabilities = capabilities)
            runCurrent()
            client.observeEvent(firstJoin, GuildEvent.MemberLeft("Wall of Cheese"), "Colossal_Rat")
            client.observe(firstJoin, "Alice", "delayed from the first join")
            val secondJoin = client.chatOrigin(BridgeClient.WYNNCRAFT_ADDRESS)
            // Through another server and back.
            client.leaveGame()
            client.joinGame("other.example.com")
            client.leaveGame()
            client.joinGame(BridgeClient.WYNNCRAFT_ADDRESS)
            runCurrent()
            transport.sendWelcome(2, capabilities = capabilities)
            runCurrent()
            client.observeEvent(secondJoin, GuildEvent.MemberJoined("Late"), "Late_Rat")
            client.observe(secondJoin, "Alice", "delayed from the second join")
            client.observeEventOnWynncraft(GuildEvent.MemberJoined("Current"), "Current_Rat")
            runCurrent()
            val sent = transport.sockets.flatMap { it.sent }
            assertTrue(sent.none { it.contains("delayed from the") })
            assertEquals(
                listOf(GuildEvent.MemberJoined("Current") to "Current_Rat"),
                sent.decodedEvents().map { it.event to it.actorUsername },
            )
        } finally {
            client.stop()
            runCurrent()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `queued event hints end with their game connection but the raw event replays`() = runTest {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        val client = BridgeClient(
            transport, game, OdysseyConfig(), ReconnectPolicy { it },
            scope = CoroutineScope(coroutineContext + SupervisorJob()),
        )
        val capabilities = listOf("guild_events", "guild_event_actors")
        val left = GuildEvent.MemberLeft("Wall of Cheese")
        val kicked = GuildEvent.MemberKicked("Wall of Cheese", "Alice")
        try {
            client.joinGame(BridgeClient.WYNNCRAFT_ADDRESS)
            runCurrent()
            transport.sendWelcome(0, capabilities = capabilities)
            runCurrent()
            client.observeEventOnWynncraft(left, "Colossal_Rat")
            runCurrent()
            val first = transport.sockets[0].sent.decodedEvents().single()
            assertEquals("Colossal_Rat", first.actorUsername)
            // Seen just before leaving: queued in order, before the change.
            client.observeEventOnWynncraft(kicked, "Colossal_Rat")
            client.leaveGame()
            client.joinGame("other.example.com")
            client.leaveGame()
            client.joinGame(BridgeClient.WYNNCRAFT_ADDRESS)
            runCurrent()
            transport.sendWelcome(1, capabilities = capabilities)
            runCurrent()
            val replayed = transport.sockets[1].sent.decodedEvents()
            assertEquals(listOf(left, kicked), replayed.map { it.event })
            assertEquals(first.id, replayed.first().id)
            assertEquals(listOf(null, null), replayed.map { it.actorUsername })
        } finally {
            client.stop()
            runCurrent()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `events outside Wynncraft are never queued for a later connection`() = runTest {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        val client = BridgeClient(
            transport, game, OdysseyConfig(), ReconnectPolicy { it },
            scope = CoroutineScope(coroutineContext + SupervisorJob()),
        )
        try {
            client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
            runCurrent()
            transport.sendWelcome(0, capabilities = listOf("guild_events"))
            runCurrent()
            client.updateEnvironment("other.example.com", true)
            runCurrent()
            val offServer = client.chatOrigin("other.example.com")
            repeat(110) { client.observeEvent(offServer, GuildEvent.MemberJoined("Spoofed")) }
            runCurrent()
            client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
            runCurrent()
            transport.sendWelcome(1, capabilities = listOf("guild_events"))
            runCurrent()
            assertTrue(transport.sockets[1].sent.decodedEvents().isEmpty())
            client.observeEventOnWynncraft(GuildEvent.MemberJoined("RealMember"))
            runCurrent()
            assertEquals(listOf(GuildEvent.MemberJoined("RealMember")), transport.sockets[1].sent.decodedEvents().map { it.event })
        } finally {
            client.stop()
            runCurrent()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `known unsupported events cannot evict chat during presentation synchronization`() = runTest {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        val client = BridgeClient(
            transport, game, OdysseyConfig(), ReconnectPolicy { it },
            scope = CoroutineScope(coroutineContext + SupervisorJob()),
        )
        try {
            client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
            runCurrent()
            transport.sendWelcomeHeader(0, revision = 1)
            runCurrent()
            client.observeOnWynncraft("Alice", "retain this chat")
            repeat(110) { client.observeEventOnWynncraft(GuildEvent.MemberJoined("Unsupported")) }
            runCurrent()
            transport.completeSnapshot(0, revision = 1)
            runCurrent()
            assertTrue(transport.sockets[0].sent.any { it.contains("retain this chat") })
            assertTrue(transport.sockets[0].sent.decodedEvents().isEmpty())
        } finally {
            client.stop()
            runCurrent()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `guild event backlog never crosses guilds after reconnect`() = runTest {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        val client = BridgeClient(
            transport, game, OdysseyConfig(), ReconnectPolicy { it },
            scope = CoroutineScope(coroutineContext + SupervisorJob()),
        )
        try {
            client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
            runCurrent()
            client.observeEventOnWynncraft(GuildEvent.MemberJoined("BeforeWelcome"))
            transport.sendWelcome(0, capabilities = listOf("guild_events"))
            runCurrent()
            assertTrue(transport.sockets[0].sent.decodedEvents().isEmpty())
            client.observeEventOnWynncraft(GuildEvent.MemberLeft("AlpsMember"))
            runCurrent()
            assertEquals(1, transport.sockets[0].sent.decodedEvents().size)

            transport.close(0, 1013, "temporary")
            runCurrent()
            client.observeEventOnWynncraft(GuildEvent.MemberJoined("QueuedInAlps"))
            runCurrent()
            advanceTimeBy((client.status() as BridgeStatus.Retrying).delayMillis)
            runCurrent()
            transport.sendWelcome(
                1,
                capabilities = listOf("guild_events"),
                guild = GuildRef("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb", "Vale"),
            )
            runCurrent()
            assertEquals(BridgeStatus.Connected("Alice", "Vale"), client.status())
            assertTrue(transport.sockets[1].sent.decodedEvents().isEmpty(), "Alps events must not replay in Vale")
            client.observeEventOnWynncraft(GuildEvent.MemberJoined("ValeMember"))
            runCurrent()
            assertEquals(
                listOf(GuildEvent.MemberJoined("ValeMember")),
                transport.sockets[1].sent.decodedEvents().map { it.event },
            )
        } finally {
            client.stop()
            runCurrent()
        }
    }

    @Test
    fun `reports typed lifecycle warnings and terminal state without overwriting connection`() {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        val client = BridgeClient(transport, game, OdysseyConfig(), ReconnectPolicy { 0 })

        client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
        eventually { transport.sockets.size == 1 }
        transport.sendWelcomeHeader(0, revision = 1)
        eventually {
            game.statuses.lastOrNull() ==
                BridgeStatus.Progress(BridgeStage.SYNCHRONIZING_PRESENTATION)
        }
        val rank = RankPresentation("Sentinel", RankColors(0x112233, 0x445566, 0x778899))
        transport.sendSnapshotEntry(
            0,
            revision = 1,
            PresentationEntry(game.identity.uuid, game.identity.username, rank),
        )
        transport.completeSnapshot(0, revision = 1)
        val connected = BridgeStatus.Connected("Alice", "Alps", rank)
        eventually { client.status() == connected }
        assertEquals(
            listOf(
                BridgeStatus.Progress(BridgeStage.AUTHENTICATING),
                BridgeStatus.Progress(BridgeStage.CONNECTING),
                BridgeStatus.Progress(BridgeStage.SYNCHRONIZING_PRESENTATION),
                connected,
            ),
            game.statuses.toList(),
        )

        client.observeOnWynncraft("Alice", "")
        eventually { game.warnings.size == 1 }
        assertEquals(
            BridgeWarning(
                "observation_rejected",
                "Odyssey could not send one observed guild message. Check the Minecraft log.",
            ),
            game.warnings.single(),
        )
        assertEquals(connected, client.status())

        val retryableWarning = BridgeWarning("server_busy", "Try again later")
        transport.send(
            0,
            ServerMessage.Error(
                PROTOCOL_VERSION,
                retryableWarning.code,
                retryableWarning.message,
                retryable = true,
            ),
        )
        eventually { game.warnings.size == 2 }
        assertEquals(retryableWarning, game.warnings.last())
        assertEquals(connected, client.status())

        transport.send(
            0,
            ServerMessage.Error(
                PROTOCOL_VERSION,
                "protocol_invalid",
                "Update required",
                retryable = false,
            ),
        )
        eventually {
            client.status() == BridgeStatus.Terminal("protocol_invalid", "Update required")
        }
        client.stop()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `retry backoff resets only after a stable server ping`() = runTest {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        val bridgeScope = CoroutineScope(coroutineContext + SupervisorJob())
        val client = BridgeClient(
            transport,
            game,
            OdysseyConfig(),
            ReconnectPolicy { it },
            scope = bridgeScope,
        )
        client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
        runCurrent()
        transport.sendWelcome(0)
        runCurrent()

        transport.close(0, 1013, "first")
        runCurrent()
        assertEquals(
            BridgeStatus.Retrying("connection closed (1013)", attempt = 1, delayMillis = 1_000),
            client.status(),
        )

        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(2, transport.sockets.size)
        transport.sendWelcome(1)
        runCurrent()
        transport.close(1, 1013, "second")
        runCurrent()
        assertEquals(
            BridgeStatus.Retrying("connection closed (1013)", attempt = 2, delayMillis = 2_000),
            client.status(),
        )

        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(3, transport.sockets.size)
        transport.sendWelcome(2)
        transport.ping(2)
        runCurrent()
        transport.close(2, 1013, "after ping")
        runCurrent()
        assertEquals(
            BridgeStatus.Retrying("connection closed (1013)", attempt = 1, delayMillis = 1_000),
            client.status(),
        )

        client.stop()
        runCurrent()
    }

    @Test
    fun `terminal state discards observations before manual reconnect`() {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        val client = BridgeClient(transport, game, OdysseyConfig(), ReconnectPolicy { 0 })
        client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
        eventually { transport.sockets.size == 1 }
        transport.sendWelcome(0)
        eventually { client.status() == BridgeStatus.Connected("Alice", "Alps") }

        client.observeOnWynncraft("Alice", "queued before terminal")
        eventually { transport.sockets[0].sent.count { it.contains("guild_observation") } == 1 }
        transport.close(0, 4406, "protocol_invalid")
        eventually { client.status() is BridgeStatus.Terminal }
        client.observeOnWynncraft("Alice", "seen while terminal")
        client.reconnect()
        eventually { transport.sockets.size == 2 }
        transport.sendWelcome(1)
        eventually { client.status() == BridgeStatus.Connected("Alice", "Alps") }
        Thread.sleep(50)

        assertFalse(
            transport.sockets[1].sent
                .mapNotNull { runCatching { ProtocolCodec.decodeClient(ProtocolFrame.Text(it)) }.getOrNull() }
                .any { it is ClientMessage.GuildObservation },
        )
        client.stop()
    }

    @Test
    fun `a launcher failure retries after the launcher recovers`() = runTest {
        val game = FakeGame().also { it.identityFailure = IllegalStateException("launcher unavailable") }
        val transport = FakeTransport { game.identity }
        val client = BridgeClient(transport, game, OdysseyConfig(), ReconnectPolicy { it },
            scope = CoroutineScope(coroutineContext + SupervisorJob()))
        try {
            client.joinGame(BridgeClient.WYNNCRAFT_ADDRESS)
            runCurrent()
            assertTrue(client.status() is BridgeStatus.Retrying)
            assertEquals(0, transport.challengeCalls.get())
            game.identityFailure = null
            advanceTimeBy(1_000)
            runCurrent()
            transport.sendWelcome(0)
            runCurrent()
            assertEquals(BridgeStatus.Connected("Alice", "Alps"), client.status())
        } finally {
            client.stop()
            runCurrent()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `leaving during socket open cannot resurrect the stale socket`() = runTest {
        val game = FakeGame()
        val gate = CompletableDeferred<Unit>()
        val transport = FakeTransport { game.identity }.also {
            it.openSocketGate = gate
        }
        val bridgeJob = SupervisorJob()
        val client = BridgeClient(
            transport,
            game,
            OdysseyConfig(),
            ReconnectPolicy { 0 },
            scope = CoroutineScope(coroutineContext + bridgeJob),
        )

        client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
        runCurrent()
        assertEquals(1, transport.openSocketCalls.get())
        client.updateEnvironment(null, false)
        runCurrent()
        assertEquals(BridgeStatus.Idle, client.status())
        assertTrue(transport.sockets.isEmpty())

        gate.complete(Unit)
        client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
        runCurrent()
        assertEquals(1, transport.sockets.size)
        client.stop()
        runCurrent()
        assertTrue(bridgeJob.isCancelled)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `stop cancels a blocked socket open without waiting for it`() = runTest {
        val game = FakeGame()
        val gate = CompletableDeferred<Unit>()
        val transport = FakeTransport { game.identity }.also {
            it.openSocketGate = gate
        }
        val bridgeJob = SupervisorJob()
        val bridgeScope = CoroutineScope(coroutineContext + bridgeJob)
        val client = BridgeClient(
            transport,
            game,
            OdysseyConfig(),
            ReconnectPolicy { 0 },
            scope = bridgeScope,
        )
        client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
        runCurrent()
        assertEquals(1, transport.openSocketCalls.get())

        client.stop()
        runCurrent()

        assertTrue(bridgeJob.isCancelled)
        assertTrue(transport.sockets.isEmpty())
    }

    @Test
    fun `socket failure before connection handoff cannot install a dead socket`() {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }.also {
            it.failureBeforeOpenReturns = IOException("failed during handoff")
        }
        val client = BridgeClient(transport, game, OdysseyConfig(), ReconnectPolicy { 0 })

        client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
        eventually { transport.sockets.size == 2 }
        assertTrue(transport.sockets[0].closed)
        transport.sendWelcome(1)

        eventually { client.status() == BridgeStatus.Connected("Alice", "Alps") }
        client.stop()
    }

    @Test
    fun `socket failure discards an incomplete frame before reconnecting`() {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        val client = BridgeClient(transport, game, OdysseyConfig(), ReconnectPolicy { 0 })
        client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
        eventually { transport.sockets.size == 1 }

        transport.fragment(0, "{", last = false)
        transport.fail(0, IOException("link dropped"))
        eventually { transport.sockets.size == 2 }
        transport.sendWelcome(1)

        eventually { client.status() == BridgeStatus.Connected("Alice", "Alps") }
        client.stop()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `manual reconnect invalidates an older retry timer`() = runTest {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        val bridgeScope = CoroutineScope(coroutineContext + SupervisorJob())
        val client = BridgeClient(
            transport,
            game,
            OdysseyConfig(),
            ReconnectPolicy { 1_000 },
            scope = bridgeScope,
        )
        client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
        runCurrent()
        assertEquals(1, transport.sockets.size)

        transport.close(0, 1013, "first")
        runCurrent()
        advanceTimeBy(250)
        client.reconnect()
        runCurrent()
        assertEquals(2, transport.sockets.size)

        transport.close(1, 1013, "second")
        runCurrent()
        advanceTimeBy(750)
        runCurrent()
        assertEquals(2, transport.sockets.size, "the first connection's timer must be inert")

        advanceTimeBy(250)
        runCurrent()
        assertEquals(3, transport.sockets.size)
        client.stop()
        runCurrent()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `leaving Wynncraft starts a fresh retry cycle after rejoining`() = runTest {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        val bridgeScope = CoroutineScope(coroutineContext + SupervisorJob())
        val client = BridgeClient(
            transport,
            game,
            OdysseyConfig(),
            ReconnectPolicy { 1_000 },
            scope = bridgeScope,
        )
        client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
        runCurrent()

        transport.close(0, 1013, "first")
        runCurrent()
        assertEquals(1, (client.status() as BridgeStatus.Retrying).attempt)

        client.updateEnvironment(null, false)
        client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
        runCurrent()
        assertEquals(2, transport.sockets.size)

        transport.close(1, 1013, "second")
        runCurrent()
        val retry = client.status() as BridgeStatus.Retrying
        assertEquals(1, retry.attempt)
        assertEquals(1_000L, retry.delayMillis)

        client.stop()
        runCurrent()
    }

    @Test
    fun `pending buffer is bounded and keeps replacement ids`() {
        val pending = PendingObservations(100)
        repeat(101) { index ->
            pending.add(observation(index.toString()))
        }
        assertEquals(100, pending.size())
        assertFalse(pending.values().any { it.id == "0" })
        pending.add(observation("100", content = "replacement"))
        assertEquals(100, pending.size())
        assertEquals("replacement", pending.chats().last { it.id == "100" }.content)
        pending.acknowledge(
            ServerMessage.ObservationResult(
                PROTOCOL_VERSION,
                "100",
                ObservationStatus.PENDING,
            ),
        )
        assertEquals(100, pending.size())
        pending.acknowledge(
            ServerMessage.ObservationResult(
                PROTOCOL_VERSION,
                "100",
                ObservationStatus.REJECTED,
                reason = "not_corroborated",
            ),
        )
        assertEquals(99, pending.size())
    }

    @Test
    fun `pending image budget preserves chat and labels when previews are evicted`() {
        val pending = PendingObservations(100, imageBudget = 12)
        val share = ItemShare(ItemShareKind.WYNNTILS, "item", "Test item", 0xaa00aa, "AAAAAAAA")
        pending.add(observation("1").copy(itemShares = listOf(share)))
        pending.add(observation("2").copy(itemShares = listOf(share)))
        assertEquals(2, pending.size())
        assertEquals(listOf(share.copy(png = null)), pending.chats()[0].itemShares)
        assertEquals(listOf(share), pending.chats()[1].itemShares)
        assertEquals(observation("1").content, pending.chats()[0].content)
        pending.acknowledge(ServerMessage.ObservationResult(PROTOCOL_VERSION, "2", ObservationStatus.ACCEPTED))
        pending.add(observation("3").copy(itemShares = listOf(share)))
        assertEquals(listOf(share), pending.chats().last().itemShares)
    }

    @Test
    fun `Wynncraft address matching accepts normalized subdomains with a strict domain boundary`() {
        listOf(
            "play.wynncraft.com",
            "PLAY.WYNNCRAFT.COM:25565",
            " play.wynncraft.com.:443 ",
            "lobby.wynncraft.com",
            "LOBBY.WYNNCRAFT.COM:25565",
            " lobby.wynncraft.com.:443 ",
            "eu.wynncraft.com",
            "AS.WYNNCRAFT.COM:25565",
            "node.play.wynncraft.com.",
            "node.lobby.wynncraft.com",
            "region-2.wynncraft.com",
        ).forEach { address -> assertTrue(BridgeClient.isWynncraftAddress(address), address) }
        listOf(
            null,
            "",
            "wynncraft.com",
            ".wynncraft.com",
            "node..wynncraft.com",
            "-node.wynncraft.com",
            "node-.wynncraft.com",
            "node_name.wynncraft.com",
            "https://play.wynncraft.com",
            "user@play.wynncraft.com",
            "${"a".repeat(64)}.wynncraft.com",
            "${"a".repeat(63)}.${"b".repeat(63)}.${"c".repeat(63)}.${"d".repeat(63)}.wynncraft.com",
            "wynncraft.com.evil.example",
            "notwynncraft.com",
            "play.wynncraft.com.evil.example:25565",
            "lobby.wynncraft.com.evil.example:25565",
            "play.wynncraft.com:",
            "play.wynncraft.com:0",
            "play.wynncraft.com:65536",
            "lobby.wynncraft.com:",
            "lobby.wynncraft.com:0",
            "lobby.wynncraft.com:65536",
        ).forEach { address -> assertFalse(BridgeClient.isWynncraftAddress(address), address) }
    }

    @Test
    fun `joining through the lobby connects and manual reconnect opens a new socket`() {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        val client = BridgeClient(transport, game, OdysseyConfig(), ReconnectPolicy { 0 })
        try {
            client.updateEnvironment("lobby.wynncraft.com", true)
            eventually { transport.sockets.size == 1 }
            transport.sendWelcome(0)
            eventually { client.status() == BridgeStatus.Connected("Alice", "Alps") }

            client.reconnect()

            eventually { transport.sockets.size == 2 }
            assertTrue(transport.sockets[0].closed)
            transport.sendWelcome(1)
            eventually { client.status() == BridgeStatus.Connected("Alice", "Alps") }
            assertEquals(1, transport.challengeCalls.get(), "manual reconnect reuses the valid session")
        } finally {
            client.stop()
        }
    }

    @Test
    fun `leaving Wynncraft clears presentation state`() {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        val client = BridgeClient(transport, game, OdysseyConfig(), ReconnectPolicy { 0 })
        client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
        eventually { transport.sockets.size == 1 }
        PresentationRepository.replace(PresentationSnapshot(7))

        client.updateEnvironment("minecraft.example", false)

        eventually {
            transport.sockets.single().closed &&
                PresentationRepository.snapshot() == PresentationSnapshot()
        }
        client.stop()
    }

    @Test
    fun `asynchronous send failure reconnects through the actor`() {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        val client = BridgeClient(transport, game, OdysseyConfig(), ReconnectPolicy { 0 })
        client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
        eventually { transport.sockets.size == 1 }
        transport.sendWelcome(0)
        eventually { client.status() == BridgeStatus.Connected("Alice", "Alps") }
        transport.sockets[0].failNextSend = IllegalStateException("send failed")

        client.observeOnWynncraft("Alice", "failure is observable")

        eventually { transport.sockets.size == 2 }
        client.stop()
    }


    @Test
    fun `presentation snapshot installs atomically and revision gaps reconnect`() {
        PresentationRepository.replace(PresentationSnapshot(3))
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        val client = BridgeClient(transport, game, OdysseyConfig(), ReconnectPolicy { 0 })
        client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
        eventually { transport.sockets.size == 1 }

        transport.sendWelcomeHeader(0, revision = 7)
        repeat(200) { index ->
            transport.sendSnapshotEntry(
                0,
                revision = 7,
                PresentationEntry(
                    "00000000-0000-4000-8000-${(index + 1).toString().padStart(12, '0')}",
                    "User$index",
                    RankPresentation("Pathfinder", RankColors(0x5865f2)),
                ),
            )
        }
        eventually { transport.sockets[0].requests >= 203 }
        assertEquals(PresentationSnapshot(3), PresentationRepository.snapshot())

        transport.completeSnapshot(0, revision = 7)
        eventually { PresentationRepository.snapshot().entries.size == 200 }
        assertEquals(7, PresentationRepository.snapshot().revision)

        transport.send(
            0,
            ServerMessage.PresentationUpsert(
                PROTOCOL_VERSION,
                9,
                PresentationEntry(
                    "ffffffff-ffff-4fff-8fff-ffffffffffff",
                    "Gap",
                    RankPresentation("Pathfinder", RankColors(0x5865f2)),
                ),
            ),
        )
        eventually { transport.sockets.size == 2 }
        assertEquals(7, PresentationRepository.snapshot().revision)
        client.stop()
    }

    @Test
    fun `presentation snapshot entry limit becomes terminal without retry`() {
        PresentationRepository.replace(PresentationSnapshot(3))
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        val client = BridgeClient(transport, game, OdysseyConfig(), ReconnectPolicy { 0 })
        client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
        eventually { transport.sockets.size == 1 }
        transport.sendWelcomeHeader(0, revision = 7)

        repeat(MAX_PRESENTATION_ENTRIES + 1) { index ->
            transport.sendSnapshotEntry(0, revision = 7, presentation(index))
        }

        eventually(timeoutMillis = 10_000) {
            client.status() is BridgeStatus.Terminal &&
                (client.status() as BridgeStatus.Terminal).code == "presentation_too_large"
        }
        assertEquals(1, transport.sockets.size)
        assertEquals(PresentationSnapshot(), PresentationRepository.snapshot())
        client.stop()
    }

    @Test
    fun `presentation deltas enforce capacity while allowing replacements and removals`() {
        val game = FakeGame()
        val transport = FakeTransport { game.identity }
        val client = BridgeClient(transport, game, OdysseyConfig(), ReconnectPolicy { 0 })
        client.updateEnvironment(BridgeClient.WYNNCRAFT_ADDRESS, true)
        eventually { transport.sockets.size == 1 }
        transport.sendWelcome(0, revision = 7)
        eventually { client.status() is BridgeStatus.Connected }

        val entries = (0 until MAX_PRESENTATION_ENTRIES)
            .associate { index -> presentation(index).let { it.minecraftUuid to it } }
        PresentationRepository.replace(PresentationSnapshot(7, entries))
        val existing = presentation(0).copy(minecraftUsername = "Updated")
        transport.send(
            0,
            ServerMessage.PresentationUpsert(PROTOCOL_VERSION, revision = 8, existing),
        )
        eventually {
            PresentationRepository.snapshot().let {
                it.revision == 8L &&
                    it.entries.size == MAX_PRESENTATION_ENTRIES &&
                    it.entries.getValue(existing.minecraftUuid).minecraftUsername == "Updated"
            }
        }

        transport.send(
            0,
            ServerMessage.PresentationRemove(PROTOCOL_VERSION, revision = 9, existing.minecraftUuid),
        )
        eventually { PresentationRepository.snapshot().entries.size == MAX_PRESENTATION_ENTRIES - 1 }
        val replacement = presentation(MAX_PRESENTATION_ENTRIES)
        transport.send(
            0,
            ServerMessage.PresentationUpsert(PROTOCOL_VERSION, revision = 10, replacement),
        )
        eventually {
            PresentationRepository.snapshot().let {
                it.revision == 10L && it.entries.size == MAX_PRESENTATION_ENTRIES
            }
        }

        transport.send(
            0,
            ServerMessage.PresentationUpsert(
                PROTOCOL_VERSION,
                revision = 11,
                presentation(MAX_PRESENTATION_ENTRIES + 1),
            ),
        )
        eventually {
            client.status() is BridgeStatus.Terminal &&
                (client.status() as BridgeStatus.Terminal).code == "presentation_too_large"
        }
        assertEquals(PresentationSnapshot(), PresentationRepository.snapshot())
        client.stop()
    }

    @Test
    fun `handshake statuses use the same recovery codes as socket failures`() {
        assertEquals("token_invalid", handshakeFailure(401)?.code)
        assertEquals("not_in_odyssey", handshakeFailure(403)?.code)
        assertEquals("protocol_invalid", handshakeFailure(426)?.code)
        assertEquals(null, handshakeFailure(500))
    }

    @Test
    fun `reconnect jitter honors exponential cap`() {
        val policy = ReconnectPolicy { it }
        assertEquals(
            listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 32_000L, 60_000L, 60_000L),
            (0..7).map(policy::delayMillis),
        )
    }

    private fun presentation(index: Int) = PresentationEntry(
        "00000000-0000-4000-8000-${(index + 1).toString().padStart(12, '0')}",
        "User$index",
        RankPresentation("Pathfinder", RankColors(0x5865f2)),
    )

    private fun observation(id: String, content: String = "body") =
        ClientMessage.GuildObservation(PROTOCOL_VERSION, id, "Alice", content)

    private fun PendingObservations.chats() = values().filterIsInstance<ClientMessage.GuildObservation>()

    private fun BridgeClient.observeEventOnWynncraft(event: GuildEvent, actorUsername: String? = null) =
        observeEvent(chatOrigin(BridgeClient.WYNNCRAFT_ADDRESS), event, actorUsername)

    private fun BridgeClient.observeOnWynncraft(author: String, content: String, shares: List<ItemShare> = emptyList()) =
        observe(chatOrigin(BridgeClient.WYNNCRAFT_ADDRESS), author, content, shares)

    // The client's play-connection join and disconnect, then the tick that reports the server.
    private fun BridgeClient.joinGame(address: String) {
        gameConnectionChanged()
        updateEnvironment(address, true)
    }

    private fun BridgeClient.leaveGame() {
        gameConnectionChanged()
        updateEnvironment(null, false)
    }

    private fun chatFixture(name: String): Component {
        SharedConstants.tryDetectVersion()
        Bootstrap.bootStrap()
        val json = checkNotNull(javaClass.getResource("/chat/$name")).readText()
        return ComponentSerialization.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(json)).getOrThrow()
    }

    private fun guildEventPacket(actor: Component, rest: String): Component =
        Component.empty().withColor(0x55FFFF)
            .append("\uDAFF\uDFFC\uE006\uDAFF\uDFFF\uE002\uDAFF\uDFFE ")
            .append(actor)
            .append(rest)

    private fun actorSpan(name: String, hover: String? = null, insertion: String? = null): Component =
        Component.literal(name).withStyle { style ->
            style.withColor(0x00AAAA)
                .withHoverEvent(hover?.let { HoverEvent.ShowText(Component.literal(it)) })
                .withInsertion(insertion)
        }
}

private class FakeTransport(private val identity: () -> LauncherIdentity) : OdysseyTransport {
    override val origin = BackendOrigin.parse("https://odyssey.notes.supply", false)
    var proofVersion = 2
    val completedNonces = CopyOnWriteArrayList<String>()
    val challengeCalls = AtomicInteger()
    val sockets = CopyOnWriteArrayList<FakeSocket>()
    val openSocketCalls = AtomicInteger()
    var openSocketGate: CompletableDeferred<Unit>? = null
    var failureBeforeOpenReturns: Throwable? = null
    val onlineCalls = AtomicInteger()
    var onlineGate: CompletableDeferred<Unit>? = null
    var onlineFailure: Exception? = null
    var completeFailure: Exception? = null
    var openSocketFailure: Exception? = null

    override suspend fun online(token: String): GuildOnlineSnapshot {
        onlineCalls.incrementAndGet()
        onlineGate?.await()
        onlineFailure?.let { throw it }
        return GuildOnlineSnapshot("2026-10-10T12:00:00Z", emptyList())
    }
    private lateinit var events: SocketEvents

    override suspend fun challenge(): MinecraftChallenge {
        challengeCalls.incrementAndGet()
        return MinecraftChallenge("ICEiIyQlJicoKSorLC0uLzAxMjM0NTY3ODk6Ozw9Pj8", "a".repeat(40), 60, proofVersion)
    }

    override suspend fun complete(challengeId: String, username: String, clientNonce: String): OdysseySession {
        completedNonces += clientNonce
        completeFailure?.let { throw it }
        val current = identity()
        return OdysseySession(
            "token-${challengeCalls.get()}",
            Instant.now().plusSeconds(3600).toString(),
            current.uuid,
        )
    }

    override suspend fun openSocket(token: String, events: SocketEvents): BridgeSocket {
        openSocketCalls.incrementAndGet()
        openSocketGate?.await()
        openSocketFailure?.let { throw it }
        this.events = events
        return FakeSocket().also { socket ->
            sockets += socket
            failureBeforeOpenReturns?.also { failureBeforeOpenReturns = null }?.let {
                events.failed(socket, it)
            }
        }
    }

    fun sendWelcome(
        index: Int,
        revision: Long = 1,
        entries: List<PresentationEntry> = emptyList(),
        capabilities: List<String> = listOf("guild_observation", "presentation"),
        guild: GuildRef = GuildRef("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa", "Alps"),
    ) {
        sendWelcomeHeader(index, revision, capabilities, guild)
        entries.forEach { sendSnapshotEntry(index, revision, it) }
        completeSnapshot(index, revision)
    }


    fun sendWelcomeHeader(
        index: Int,
        revision: Long,
        capabilities: List<String> = listOf("guild_observation", "presentation"),
        guild: GuildRef = GuildRef("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa", "Alps"),
    ) {
        // Real WebSockets deliver frames only after the client requests demand.
        eventually { sockets[index].requests > 0 }
        val current = identity()
        val welcome = ServerMessage.Welcome(
            PROTOCOL_VERSION,
            MinecraftIdentity(current.uuid, current.username),
            guild,
            capabilities,
            revision,
        )
        val encoded = ProtocolCodec.encode(welcome)
        val split = encoded.length / 2
        events.text(sockets[index], encoded.substring(0, split), false)
        events.text(sockets[index], encoded.substring(split), true)
    }

    fun sendSnapshotEntry(index: Int, revision: Long, entry: PresentationEntry) {
        send(
            index,
            ServerMessage.PresentationSnapshot(
                PROTOCOL_VERSION,
                revision,
                listOf(entry),
                complete = false,
            ),
        )
    }

    fun completeSnapshot(index: Int, revision: Long) {
        send(
            index,
            ServerMessage.PresentationSnapshot(
                PROTOCOL_VERSION,
                revision,
                emptyList(),
                complete = true,
            ),
        )
    }

    fun send(index: Int, message: ServerMessage) {
        events.text(sockets[index], ProtocolCodec.encode(message), true)
    }

    fun fragment(index: Int, fragment: String, last: Boolean) {
        events.text(sockets[index], fragment, last)
    }

    fun fail(index: Int, error: Throwable) {
        events.failed(sockets[index], error)
    }

    fun close(index: Int, code: Int, reason: String) {
        events.closed(sockets[index], code, reason)
    }

    fun ping(index: Int, bytes: ByteArray = byteArrayOf(1)) {
        events.ping(sockets[index], bytes)
    }
}

private class FakeSocket : BridgeSocket {
    val sent = CopyOnWriteArrayList<String>()
    @Volatile
    var requests = 0
    var closed = false

    override fun abort() { closed = true }

    override fun requestNext() {
        requests++
    }

    var failNextSend: Throwable? = null

    override fun send(text: String): CompletionStage<Unit> {
        sent += text
        val failure = failNextSend.also { failNextSend = null }
        return if (failure == null) {
            CompletableFuture.completedFuture(Unit)
        } else {
            CompletableFuture.failedFuture(failure)
        }
    }

    override fun pong(bytes: ByteArray): CompletionStage<Unit> =
        CompletableFuture.completedFuture(Unit)

    override fun close(statusCode: Int, reason: String): CompletionStage<Unit> {
        closed = true
        return CompletableFuture.completedFuture(Unit)
    }
}

private class FakeGame : GameAccess {
    @Volatile
    var identity = LauncherIdentity("11111111-1111-4111-8111-111111111111", "Alice")
    @Volatile
    var identityFailure: Throwable? = null
    val executeCalls = AtomicInteger()
    val rendered = CopyOnWriteArrayList<ServerMessage.Chat>()
    val statuses = CopyOnWriteArrayList<BridgeStatus>()
    val warnings = CopyOnWriteArrayList<BridgeWarning>()
    var dropLinkNotice = false

    override fun launcherIdentity(): LauncherIdentity {
        identityFailure?.let { throw it }
        return identity
    }
    val joined = CopyOnWriteArrayList<String>()
    override fun joinServer(serverId: String) { joined += serverId }
    override fun execute(action: () -> Unit) {
        executeCalls.incrementAndGet()
        action()
    }
    override fun updateStatus(status: BridgeStatus, onDisplayed: (Boolean) -> Unit) {
        if (dropLinkNotice && status is BridgeStatus.WaitingForLink) {
            onDisplayed(false)
            return
        }
        statuses += status
        onDisplayed(true)
    }
    override fun showWarning(warning: BridgeWarning) {
        warnings += warning
    }
    override fun renderChat(message: ServerMessage.Chat) {
        rendered += message
    }
}

private fun eventually(timeoutMillis: Long = 2_000, condition: () -> Boolean) {
    val deadline = System.nanoTime() + timeoutMillis * 1_000_000
    while (!condition()) {
        if (System.nanoTime() >= deadline) error("condition not met within ${timeoutMillis}ms")
        Thread.sleep(5)
    }
}
