package org.odyssey.play

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.mojang.blaze3d.platform.InputConstants
import com.mojang.blaze3d.textures.GpuTexture
import com.sun.net.httpserver.HttpServer
import net.fabricmc.api.ClientModInitializer
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents
import net.minecraft.client.Minecraft
import net.minecraft.client.Screenshot
import net.minecraft.client.gui.screens.ChatScreen
import net.minecraft.client.gui.screens.ConnectScreen
import net.minecraft.client.gui.screens.PauseScreen
import net.minecraft.client.gui.screens.TitleScreen
import net.minecraft.client.gui.screens.inventory.InventoryScreen
import net.minecraft.client.gui.screens.options.OptionsScreen
import net.minecraft.client.input.CharacterEvent
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonInfo
import net.minecraft.client.multiplayer.ServerData
import net.minecraft.client.multiplayer.resolver.ServerAddress
import org.odyssey.play.mixin.KeyboardInvoker
import org.odyssey.play.mixin.MouseInvoker
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

object PlayControl : ClientModInitializer {
    private class Entry(val at: Long, val kind: String, val text: String)

    private val minecraft get() = Minecraft.getInstance()
    private val entries = ArrayList<Entry>()
    private val afterTicks = ArrayList<Pair<LongArray, () -> Unit>>()
    @Volatile private var pictureDelayMillis = 0L

    override fun onInitializeClient() {
        ClientTickEvents.END_CLIENT_TICK.register {
            val due = afterTicks.filter { --it.first[0] <= 0 }
            afterTicks.removeAll(due)
            due.forEach { it.second() }
        }
        ClientSendMessageEvents.ALLOW_COMMAND.register { command ->
            val guild = command.startsWith("g ")
            if (guild) record("sent", command.drop(2))
            !guild
        }
        val port = Integer.getInteger("odyssey.play.port")
        HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0).apply {
            executor = Executors.newCachedThreadPool { Thread(it, "play-control").apply { isDaemon = true } }
            createContext("/") { exchange ->
                val (status, reply) = try {
                    val body = exchange.requestBody.reader().readText().ifEmpty { "{}" }
                    200 to handle(exchange.requestURI.path.drop(1), JsonParser.parseString(body).asJsonObject)
                } catch (error: Exception) {
                    500 to JsonObject().apply { addProperty("error", (error.cause ?: error).toString()) }
                }
                val bytes = reply.toString().toByteArray()
                exchange.sendResponseHeaders(status, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
        }.start()
    }

    fun record(kind: String, text: String) {
        synchronized(entries) { entries.add(Entry(System.currentTimeMillis(), kind, text)) }
    }

    fun slowed(texture: GpuTexture, ready: Runnable): Runnable {
        val delay = pictureDelayMillis
        if (delay == 0L || texture === minecraft.mainRenderTarget.colorTexture) return ready
        return Runnable {
            CompletableFuture.delayedExecutor(delay, TimeUnit.MILLISECONDS).execute { minecraft.execute(ready) }
        }
    }

    private fun handle(action: String, body: JsonObject): JsonObject {
        val reply = JsonObject()
        when (action) {
            "state" -> onClient {
                reply.addProperty("world", minecraft.level != null && minecraft.player != null)
                reply.addProperty("loading", minecraft.overlay != null)
                reply.addProperty("screen", minecraft.screen?.let { it.javaClass.simpleName } ?: "none")
                reply.addProperty("entries", synchronized(entries) { entries.size })
            }
            "entries" -> reply.add("entries", JsonArray().apply {
                synchronized(entries) { entries.drop(body.get("since").asInt) }.forEach {
                    add(JsonObject().apply {
                        addProperty("at", it.at)
                        addProperty("kind", it.kind)
                        addProperty("text", it.text)
                    })
                }
            })
            "text" -> onClient {
                body.get("text").asString.codePoints().forEach {
                    keyboard.playCharacter(window, CharacterEvent(it, 0))
                }
            }
            "key" -> {
                val modifiers = body.get("modifiers").asInt
                val events = body.getAsJsonArray("keys").map {
                    KeyEvent(InputConstants.getKey("key.keyboard.${it.asString}").value, 0, modifiers)
                }
                onClient { events.forEach { keyboard.playKey(window, 1, it) } }
                ticks(1) { events.asReversed().forEach { keyboard.playKey(window, 0, it) } }
            }
            "mouse" -> {
                onClient { repeat(2) { mouse.playMove(window, body.get("x").asDouble, body.get("y").asDouble) } }
                body.get("scroll")?.let { onClient { mouse.playScroll(window, 0.0, it.asDouble) } }
                body.get("button")?.let {
                    val button = MouseButtonInfo(it.asInt, 0)
                    onClient { mouse.playButton(window, button, 1) }
                    ticks(1) { mouse.playButton(window, button, 0) }
                }
            }
            "open" -> onClient {
                val options = minecraft.options
                minecraft.setScreen(when (val name = body.get("screen").asString) {
                    "none" -> null
                    "chat" -> ChatScreen("", false)
                    "inventory" -> InventoryScreen(checkNotNull(minecraft.player))
                    "pause" -> PauseScreen(true)
                    "options" -> OptionsScreen(minecraft.screen ?: PauseScreen(true), options)
                    else -> error("unknown screen $name")
                })
            }
            "clear" -> onClient {
                minecraft.gui.chat.clearMessages(true)
                minecraft.toastManager.clear()
            }
            "join" -> onClient {
                val address = System.getProperty("odyssey.play.server")
                ConnectScreen.startConnecting(
                    TitleScreen(), minecraft, ServerAddress.parseString(address),
                    ServerData("play", address, ServerData.Type.OTHER), false, null,
                )
            }
            "resources" -> {
                var reload: CompletableFuture<Void>? = null
                onClient { reload = minecraft.reloadResourcePacks() }
                checkNotNull(reload).get(60, TimeUnit.SECONDS)
            }
            "pictures" -> pictureDelayMillis = body.get("delay_ms").asLong
            "shot" -> {
                val written = CompletableFuture<Unit>()
                ticks(2) {
                    Screenshot.takeScreenshot(minecraft.mainRenderTarget) { image ->
                        CompletableFuture.runAsync {
                            image.use { it.writeToFile(File(body.get("path").asString)) }
                        }.whenComplete { _, error ->
                            if (error == null) written.complete(Unit) else written.completeExceptionally(error)
                        }
                    }
                }
                written.get(10, TimeUnit.SECONDS)
            }
            else -> error("unknown action $action")
        }
        return reply
    }

    private val window get() = minecraft.window.handle()
    private val keyboard get() = minecraft.keyboardHandler as KeyboardInvoker
    private val mouse get() = minecraft.mouseHandler as MouseInvoker

    private fun onClient(action: () -> Unit) {
        minecraft.submit(action).get(30, TimeUnit.SECONDS)
    }

    private fun ticks(count: Long, action: () -> Unit) {
        val done = CompletableFuture<Unit>()
        onClient {
            afterTicks.add(longArrayOf(count) to {
                runCatching(action).fold(done::complete, done::completeExceptionally)
            })
        }
        done.get(10, TimeUnit.SECONDS)
    }
}
