package org.odyssey.mod.update

import org.odyssey.mod.OdysseyDiagnostics
import org.odyssey.mod.config.OdysseyConfig
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

internal data class UpdateNotice(val text: String, val action: Action? = null, val warning: Boolean = false) {
    sealed interface Action {
        data class Download(val version: String) : Action
        data object AskFirst : Action
        data class Notes(val version: String) : Action
        data object Releases : Action
    }
}

/** Only background checks can auto-install. Manual checks always leave the choice to the player. */
internal class OdysseyUpdater(
    private val version: String,
    config: OdysseyConfig,
    private val notify: (UpdateNotice) -> Unit,
    private val files: UpdateFiles = FabricUpdateFiles(),
    private val worker: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "Odyssey updates").apply { isDaemon = true }
    },
) {
    private val queued = AtomicInteger()
    private val scheduling = Any()
    private var nextCheck: ScheduledFuture<*>? = null
    private var failures = 0
    private var candidate: VerifiedUpdate? = null
    private val announced = mutableSetOf<String>()
    @Volatile private var checksEnabled = config.checkUpdates
    @Volatile private var automatic = config.autoUpdate
    private val shouldInstall get() = checksEnabled && automatic
    // A helper started in this game is waiting for exit. A journal found at startup needs a retry.
    @Volatile private var readyVersion: String? = null
    private var automaticTransaction: String? = null
    @Volatile private var closed = false
    @Volatile var status = UpdateNotice("Running v$version. No checks yet.")
        private set

    fun start() = submit(false, automaticRun = true) {
        val pending = files.pending()
        if (pending == null && files.consumeInstalledVersion() == version)
            notify(UpdateNotice("Updated to v$version.", UpdateNotice.Action.Notes(version)))
        if (pending != null || checksEnabled) runInBackground(pending, fresh = true)
    }

    private fun runInBackground(pending: VerifiedUpdate? = files.pending(), fresh: Boolean = false) {
        if (pending == null || readyVersion != null) return checkRelease(false, fresh = fresh)
        val offered = pending.manifest.version()
        if (!shouldInstall || !files.canDownload) {
            status = UpdateNotice("The last update didn't install. Try again?", UpdateNotice.Action.Download(offered), true)
            if (announced.add(offered)) notify(status)
            return
        }
        if (reportMissing(pending, manual = false)) return
        if (files.countInterruption() >= PERSISTENT_FAILURES && announced.add(offered))
            notify(UpdateNotice("Odyssey can't install updates by itself here. Get v$offered from", UpdateNotice.Action.Releases, true))
        stage(pending, background = true)
    }

    fun check() = submit(true) { checkRelease(true) }

    /** A chat button includes its offered version, so stale buttons cannot select another release. */
    fun download(expectedVersion: String? = null) = submit(true) {
        synchronized(scheduling) {
            readyVersion?.let { staged ->
                if (!matchesOffer(expectedVersion, staged)) return@submit
                // Explicit approval keeps this install even if automatic updates are later disabled.
                automaticTransaction = null
                status = status.copy(action = null)
                return@submit notify(status)
            }
        }
        if (!files.canDownload) {
            notify(UpdateNotice("This instance needs a manual update.", UpdateNotice.Action.Releases))
            return@submit
        }
        val pending = files.pending()
        if (pending == null && candidate == null) checkRelease(true, offer = false)
        val release = pending ?: candidate
        if (release == null) return@submit
        if (!matchesOffer(expectedVersion, release.manifest.version())) return@submit
        val missing = files.missing(release)
        if (missing != null) {
            notify(UpdateNotice("Odyssey ${release.manifest.version()} needs $missing. Update it in your launcher.",
                UpdateNotice.Action.Releases, true))
            return@submit
        }
        notify(UpdateNotice("Downloading Odyssey ${release.manifest.version()}…"))
        stage(release, background = false)
    }

    private fun matchesOffer(expected: String?, actual: String): Boolean {
        if (expected == null || expected == actual) return true
        notify(UpdateNotice("That update offer has changed. Run /odyssey update check for the current version."))
        return false
    }

    private fun stage(release: VerifiedUpdate, background: Boolean) {
        val transaction = files.download(release, background) { !closed && (!background || shouldInstall) } ?: return
        synchronized(scheduling) {
            if (background) automaticTransaction = transaction
            readyVersion = release.manifest.version()
            status = UpdateNotice("v${release.manifest.version()} installs when Minecraft closes.",
                if (background) UpdateNotice.Action.AskFirst else null)
            // Opting out just after the journal was committed must still stop the helper.
            if (background && !shouldInstall) cancelAutomatic()
            else if (!closed && !background) notify(status)
        }
    }

    fun setChecks(enabled: Boolean) = synchronized(scheduling) {
        checksEnabled = enabled
        nextCheck?.cancel(false)
        nextCheck = null
        if (enabled) checkSoon() else cancelAutomatic()
    }

    fun setAutomatic(enabled: Boolean) = synchronized(scheduling) {
        automatic = enabled
        when {
            !enabled && automaticTransaction != null -> cancelAutomatic()
            !enabled -> notify(UpdateNotice("You'll be asked before each download."))
            !checksEnabled -> notify(UpdateNotice("To start auto updates, run /odyssey update checks on."))
            else -> {
                notify(UpdateNotice("Automatic updates on."))
                checkSoon()
            }
        }
    }

    private fun checkSoon() = submit(false, queue = true, automaticRun = true) {
        if (checksEnabled) runInBackground()
    }

    private fun cancelAutomatic() {
        val transaction = automaticTransaction ?: return
        try {
            files.cancel(transaction)
            automaticTransaction = null
            readyVersion = null
            status = UpdateNotice(if (checksEnabled) "Update cancelled. We'll ask next time." else "Update cancelled.")
        } catch (error: Exception) {
            OdysseyDiagnostics.logger.warn("[Odyssey Mod] Could not cancel pending update", error)
            status = UpdateNotice("Couldn't cancel this update. It may still install on exit.", warning = true)
        }
        notify(status)
    }

    fun stop() {
        synchronized(scheduling) {
            closed = true
            nextCheck?.cancel(false)
            nextCheck = null
            worker.shutdownNow()
        }
    }

    private fun checkRelease(manual: Boolean, offer: Boolean = true, fresh: Boolean = manual) {
        if (readyVersion != null) {
            if (automaticTransaction != null && shouldInstall) replaceWaitingUpdate(fresh)
            if (manual) notify(status)
            return
        }
        if (files.pending() != null) {
            if (manual) notify(status)
            return
        }
        val release = files.latest(fresh) ?: return
        candidate = null
        val latest = release.manifest.version()
        if (!UpdateCompatibility.newer(latest, version)) {
            status = UpdateNotice("v$version is up to date.")
            if (manual) notify(status)
            return
        }
        if (reportMissing(release, manual)) return
        candidate = release
        if (closed || (!manual && !checksEnabled)) return
        val rollback = files.canDownload && files.wasRolledBack()
        if (!manual && shouldInstall && files.canDownload && !rollback) {
            status = UpdateNotice("Downloading v$latest…")
            stage(release, background = true)
            if (readyVersion == null && !closed) status = UpdateNotice("v$latest is available.", UpdateNotice.Action.Download(latest))
            return
        }
        status = UpdateNotice(
            if (rollback) "Updates paused after rollback. v$latest available." else "v$latest is available.",
            if (files.canDownload) UpdateNotice.Action.Download(latest) else UpdateNotice.Action.Releases,
        )
        if (offer && (announced.add(latest) || manual)) notify(status)
    }

    private fun replaceWaitingUpdate(fresh: Boolean) {
        val release = files.latest(fresh) ?: return
        if (!UpdateCompatibility.newer(release.manifest.version(), readyVersion ?: return) || files.missing(release) != null) return
        synchronized(scheduling) {
            files.cancel(automaticTransaction ?: return)
            automaticTransaction = null
            readyVersion = null
        }
        stage(release, background = true)
    }

    private fun reportMissing(release: VerifiedUpdate, manual: Boolean): Boolean {
        val missing = files.missing(release) ?: return false
        val latest = release.manifest.version()
        status = UpdateNotice("Odyssey $latest needs $missing. Update it in your launcher.", UpdateNotice.Action.Releases, true)
        if (announced.add(latest) || manual) notify(status)
        return true
    }

    private fun scheduleNext() = synchronized(scheduling) {
        nextCheck?.cancel(false)
        nextCheck = null
        if (!checksEnabled || closed) return@synchronized
        // Sleep between requests, add jitter, and back off failures up to three hours.
        val minutes = (Random.nextLong(8, 13) * (1L shl failures.coerceAtMost(4))).coerceAtMost(240)
        nextCheck = worker.schedule({
            submit(false, automaticRun = true) { if (checksEnabled) runInBackground() }
        }, minutes, TimeUnit.MINUTES)
    }

    private fun submit(manual: Boolean, queue: Boolean = false, automaticRun: Boolean = false, task: () -> Unit) {
        synchronized(scheduling) {
            if (closed) return
            if (queue) queued.incrementAndGet()
            else if (!queued.compareAndSet(0, 1)) {
                if (manual) notify(UpdateNotice("An update operation is already running."))
                if (automaticRun) scheduleNext()
                return
            }
            worker.execute {
                try {
                    if (!closed) task()
                    if (automaticRun) failures = 0
                } catch (error: Exception) {
                    if (automaticRun) failures++
                    OdysseyDiagnostics.logger.warn("[Odyssey Mod] Update operation failed", error)
                    status = UpdateNotice("Update failed. Still on v$version. Try again later.", UpdateNotice.Action.Releases, true)
                    if (manual && !closed) notify(status)
                } finally {
                    queued.decrementAndGet()
                    if (automaticRun) scheduleNext()
                }
            }
        }
    }

    private companion object {
        const val PERSISTENT_FAILURES = 5
    }
}
