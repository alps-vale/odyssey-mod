package org.odyssey.mod

import com.mojang.brigadier.Command
import com.mojang.brigadier.arguments.IntegerArgumentType
import com.mojang.brigadier.arguments.StringArgumentType
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.argument
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource
import net.fabricmc.api.ClientModInitializer
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.literal
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import org.odyssey.mod.config.OdysseyConfig
import org.odyssey.mod.config.OdysseySetting
import org.odyssey.mod.config.OdysseySettings
import org.odyssey.mod.config.SettingsCommands
import org.odyssey.mod.chat.BridgeChatRenderer
import org.odyssey.mod.chat.OdysseyNotifications
import org.odyssey.mod.chat.GuildChatDecorator
import org.odyssey.mod.chat.GuildEventActors
import org.odyssey.mod.chat.RoleColorMotion
import org.odyssey.mod.item.ItemSharing
import net.minecraft.network.chat.Component
import org.odyssey.mod.network.BackendOrigin
import org.odyssey.mod.network.BridgeClient
import org.odyssey.mod.network.GuildEvent
import org.odyssey.mod.network.JavaOdysseyTransport
import org.odyssey.mod.network.MinecraftGameAccess
import org.odyssey.mod.update.OdysseyUpdater
import org.odyssey.mod.update.UpdateNotice

object OdysseyMod : ClientModInitializer {
    private lateinit var bridge: BridgeClient
    private var lastAddress: String? = null
    private var lastPlayable = false
    private lateinit var updater: OdysseyUpdater
    private lateinit var settings: OdysseySettings
    private val updateNotices = ArrayDeque<UpdateNotice>()
    private val guildEventActors = GuildEventActors()

    override fun onInitializeClient() = OdysseyDiagnostics.callback("client initialization") {
        val origin = BackendOrigin.configured()
        val version = FabricLoader.getInstance()
            .getModContainer("odyssey")
            .orElseThrow()
            .metadata
            .version
            .friendlyString
        val config = OdysseyConfig.load()
        settings = OdysseySettings(config) { setting, next ->
            when (setting) {
                OdysseySetting.AUTO_CONNECT, OdysseySetting.BRIDGE_VISIBLE -> bridge.updateConfig(next)
                OdysseySetting.DISCORD_RANK_OVERRIDES -> GuildChatDecorator.enabled = next.discordRankOverrides
                OdysseySetting.CHECK_UPDATES -> updater.setChecks(next.checkUpdates)
                OdysseySetting.AUTO_UPDATE -> updater.setAutomatic(next.autoUpdate)
                OdysseySetting.ANIMATED_ROLE_COLORS -> RoleColorMotion.enabled = next.animatedRoleColors
            }
        }
        RoleColorMotion.enabled = config.animatedRoleColors
        updater = OdysseyUpdater(version, config, notify = { notice ->
            Minecraft.getInstance().execute { updateNotices.addLast(notice) }
        })
        updater.start()
        GuildChatDecorator.enabled = config.discordRankOverrides
        bridge = BridgeClient(
            JavaOdysseyTransport(origin, version),
            MinecraftGameAccess(chatRenderer = { message ->
                BridgeChatRenderer.render(message, settings.current.discordRankOverrides)
            }),
            config,
        )
        ClientTickEvents.END_CLIENT_TICK.register { minecraft ->
            OdysseyDiagnostics.callback("client tick") {
                tick(minecraft)
            }
        }
        // Fired on the client thread as the play login completes, before that connection's chat.
        ClientPlayConnectionEvents.JOIN.register { _, _, _ ->
            OdysseyDiagnostics.callback("client join") {
                bridge.gameConnectionChanged()
            }
        }
        ClientPlayConnectionEvents.DISCONNECT.register { _, _ ->
            OdysseyDiagnostics.callback("client disconnect") {
                ItemSharing.flush()
                resetVisualState()
                guildEventActors.clear()
                bridge.gameConnectionChanged()
                lastAddress = null
                lastPlayable = false
                bridge.updateEnvironment(null, false)
            }
        }
        ClientLifecycleEvents.CLIENT_STOPPING.register {
            OdysseyDiagnostics.callback("client stopping") {
                bridge.stop()
                updater.stop()
            }
        }
        ClientCommandRegistrationCallback.EVENT.register { dispatcher, _ ->
            OdysseyDiagnostics.callback("client command registration") {
                dispatcher.register(
                    literal("odyssey")
                        .then(SettingsCommands.tree(settings))
                        .then(
                            literal("update")
                                .executes { context ->
                                    context.source.sendFeedback(
                                        OdysseyNotifications.update(updater.status, commandUsesPill()),
                                    )
                                    Command.SINGLE_SUCCESS
                                }
                                .then(literal("check").executes { updater.check(); Command.SINGLE_SUCCESS })
                                .then(literal("download").executes { updater.download(); Command.SINGLE_SUCCESS }
                                    .then(argument("version", StringArgumentType.word()).executes { context ->
                                        updater.download(StringArgumentType.getString(context, "version"))
                                        Command.SINGLE_SUCCESS
                                    }))
                                .then(
                                    literal("auto")
                                        .then(literal("on").executes { SettingsCommands.set(it.source, settings, OdysseySetting.AUTO_UPDATE, true) })
                                        .then(literal("off").executes { SettingsCommands.set(it.source, settings, OdysseySetting.AUTO_UPDATE, false) }),
                                )
                                .then(
                                    literal("checks")
                                        .then(literal("on").executes { SettingsCommands.set(it.source, settings, OdysseySetting.CHECK_UPDATES, true) })
                                        .then(literal("off").executes { SettingsCommands.set(it.source, settings, OdysseySetting.CHECK_UPDATES, false) }),
                                ),
                        )
                        .then(
                            literal("online").executes { context -> showOnline(context.source, 1) }
                                .then(argument("page", IntegerArgumentType.integer(1)).executes { context ->
                                    showOnline(context.source, IntegerArgumentType.getInteger(context, "page"))
                                }),
                        )
                        .then(
                            literal("status").executes { context ->
                                OdysseyDiagnostics.callback("status command") {
                                    context.source.sendFeedback(
                                        OdysseyNotifications.statusReport(bridge.status(), commandUsesPill()),
                                    )
                                    Command.SINGLE_SUCCESS
                                }
                            },
                        )
                        .then(
                            literal("reconnect").executes { context ->
                                OdysseyDiagnostics.callback("reconnect command") {
                                    bridge.reconnect()
                                    context.source.sendFeedback(
                                        OdysseyNotifications.reconnectRequested(commandUsesPill()),
                                    )
                                    Command.SINGLE_SUCCESS
                                }
                            },
                        ),
                )
            }
        }
        OdysseyDiagnostics.logger.info("[Odyssey Mod] Initialized version={} backend={}", version, origin.http)
    }

    private fun showOnline(source: FabricClientCommandSource, page: Int): Int {
        val minecraft = Minecraft.getInstance()
        val connection = minecraft.connection
        val profile = minecraft.user.profileId
        bridge.online { result ->
            if (minecraft.connection !== connection || minecraft.user.profileId != profile) return@online
            result.fold(
                onSuccess = { snapshot -> OdysseyNotifications.onlineReport(snapshot, page, commandUsesPill()).forEach(source::sendFeedback) },
                onFailure = { source.sendFeedback(OdysseyNotifications.onlineError(it.message ?: "Guild activity is unavailable.", commandUsesPill())) },
            )
        }
        return Command.SINGLE_SUCCESS
    }

    internal fun observeGuildMessage(authorUsername: String, visibleName: String, content: String, body: List<Component>) {
        if (!::bridge.isInitialized) return
        // Bind chat to its packet's server and guild scope: guild-format chat elsewhere is never
        // rendered or queued, and a delayed item capture cannot reach another guild.
        val origin = bridge.chatOrigin(Minecraft.getInstance().currentServer?.ip)
        if (!bridge.acceptsObservations(origin)) return
        guildEventActors.learn(origin, visibleName, authorUsername)
        ItemSharing.capture(body, content) { shares ->
            bridge.observe(origin, authorUsername, content, shares)
        }
    }

    internal fun guildChanged(joined: String?) {
        if (!::bridge.isInitialized || !BridgeClient.isWynncraftAddress(Minecraft.getInstance().currentServer?.ip)) return
        bridge.guildChanged(joined)
        guildEventActors.clear()
        resetVisualState()
    }

    internal fun observeGuildEvent(event: GuildEvent, packet: Component) {
        if (!::bridge.isInitialized) return
        val minecraft = Minecraft.getInstance()
        val address = minecraft.currentServer?.ip
        if (!BridgeClient.isWynncraftAddress(address)) return
        val origin = bridge.chatOrigin(address)
        val actor = guildEventActors.actorFor(origin, packet, event)
        if (guildEventActors.isDeparture(origin, packet, event, actor, minecraft.user.name)) {
            guildChanged(null)
            return
        }
        if (!bridge.acceptsObservations(origin)) return
        ItemSharing.flush()
        bridge.observeEvent(origin, event, actor)
    }

    private fun tick(minecraft: Minecraft) {
        val address = minecraft.currentServer?.ip ?: lastAddress
        val playable = minecraft.level != null && minecraft.player != null
        if (playable) {
            while (updateNotices.isNotEmpty()) {
                minecraft.gui.chat.addMessage(
                    OdysseyNotifications.update(updateNotices.removeFirst(), commandUsesPill()),
                )
            }
        }
        if (address != lastAddress || playable != lastPlayable) {
            if (address != lastAddress) resetVisualState()
            lastAddress = address
            lastPlayable = playable
            OdysseyDiagnostics.logger.debug(
                "[Odyssey Mod] Bridge environment address={} playable={}",
                address,
                playable,
            )
            bridge.updateEnvironment(address, playable)
        }
    }

    private fun resetVisualState() {
        BridgeChatRenderer.reset()
        RoleColorMotion.reset()
    }

    private fun commandUsesPill(): Boolean =
        BridgeClient.isWynncraftAddress(Minecraft.getInstance().currentServer?.ip)

}
