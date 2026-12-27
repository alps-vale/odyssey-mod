package org.odyssey.mod.update

import org.junit.jupiter.api.io.TempDir
import org.odyssey.mod.config.OdysseyConfig
import java.io.IOException
import java.net.URI
import java.nio.file.Path
import java.nio.file.Files
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Delayed
import java.util.concurrent.FutureTask
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OdysseyUpdaterTest {
    @TempDir lateinit var root: Path

    @Test fun `a compatible update downloads by default without interrupting the player`() = session { s ->
        s.updater.start()
        s.drain()
        assertEquals(listOf("0.3.4"), s.files.downloads)
        assertTrue("0.3.4" in s.updater.status.text)
        assertEquals(UpdateNotice.Action.AskFirst, s.updater.status.action)
        s.poll()
        assertEquals(1, s.files.downloads.size)
        assertTrue(s.notices.isEmpty())
    }

    @Test fun `the only message after an update says which version is running`() = session { s ->
        s.files.installed = "0.3.3"
        s.files.release = release("0.3.3")
        s.updater.start()
        s.drain()
        s.poll()
        assertEquals(UpdateNotice("Updated to v0.3.3.", UpdateNotice.Action.Notes("0.3.3")), s.notices.single())
    }

    @Test fun `an interrupted automatic update finishes by itself on the next start`() = session { s ->
        s.files.pendingRelease = release("0.3.4")
        s.updater.start()
        s.drain()
        assertEquals(listOf("0.3.4"), s.files.downloads)
        assertEquals(1, s.files.interruptions)
        s.poll()
        assertEquals(1, s.files.downloads.size)
        assertTrue(s.notices.isEmpty())
        s.updater.setAutomatic(false)
        assertEquals(listOf("txn-0.3.4"), s.files.cancelled)
    }

    @Test fun `a newer release replaces the automatic update that is still waiting`() = session { s ->
        s.updater.start()
        s.drain()
        s.files.release = release("0.3.5")
        s.poll()
        assertEquals(listOf("0.3.4", "0.3.5"), s.files.downloads)
        assertEquals(listOf("txn-0.3.4"), s.files.replaced)
        assertTrue(s.files.cancelled.isEmpty())
        assertTrue("0.3.5" in s.updater.status.text)
        s.poll()
        assertEquals(2, s.files.downloads.size)
        assertTrue(s.notices.isEmpty())
    }

    @Test fun `a replacement that cannot be fetched keeps the waiting update`() = session { s ->
        s.updater.start()
        s.drain()
        s.files.release = release("0.3.5")
        s.files.beforeCommit = { throw IOException("Fixture connection lost") }
        s.poll()
        s.updater.setAutomatic(false)
        assertEquals(listOf("0.3.4"), s.files.downloads)
        assertEquals(listOf("txn-0.3.4"), s.files.cancelled, "The first update was still the one waiting")
    }

    @Test fun `an update the player asked for is never swapped`() = session { s ->
        s.updater.start()
        s.drain()
        s.updater.download("0.3.4")
        s.drain()
        s.files.release = release("0.3.5")
        s.poll()
        assertEquals(listOf("0.3.4"), s.files.downloads)
        assertTrue(s.files.cancelled.isEmpty())
    }

    @Test fun `every start looks for a release and later checks may use the last answer`() = session { s ->
        s.files.release = release("0.3.3")
        s.updater.start()
        s.drain()
        s.poll()
        assertEquals(listOf(true, false), s.files.checks)
    }

    @Test fun `an update found locked at startup resumes at the next check`() = session { s ->
        s.files.pendingRelease = release("0.3.4")
        s.files.locked = true
        s.updater.start()
        s.drain()
        assertTrue(s.files.downloads.isEmpty())
        s.files.locked = false
        s.poll()
        assertEquals(listOf("0.3.4"), s.files.downloads)
        assertTrue(s.notices.isEmpty())
    }

    @Test fun `an update that keeps failing is explained once and still retried`() = session { s ->
        s.files.pendingRelease = release("0.3.4")
        s.files.interruptions = 4
        s.updater.start()
        s.drain()
        s.poll()
        assertEquals(UpdateNotice.Action.Releases, s.notices.single().action)
        assertTrue(s.notices.single().warning)
        assertEquals(listOf("0.3.4"), s.files.downloads)
    }

    @Test fun `checks and installs default on and preserve earlier preferences`() {
        val path = root.resolve("config/odyssey/config.json")
        assertTrue(OdysseyConfig.load(path).checkUpdates)
        assertTrue(OdysseyConfig.load(path).autoUpdate)
        Files.writeString(path, """{"checkUpdates":true}""")
        assertTrue(OdysseyConfig.load(path).autoUpdate)
        for (oldSetting in listOf(true, false)) {
            Files.writeString(path, """{"autoConnect":false,"bridgeVisible":false,"autoUpdate":$oldSetting}""")
            val config = OdysseyConfig.load(path)
            assertTrue(config.checkUpdates)
            assertFalse(config.autoConnect)
            assertFalse(config.bridgeVisible)
            OdysseyConfig.save(config.copy(checkUpdates = false), path)
            assertFalse(OdysseyConfig.load(path).checkUpdates)
            assertEquals(oldSetting, OdysseyConfig.load(path).autoUpdate)
        }
    }

    @Test fun `startup and periodic checks offer once per version without downloading`() = session(automatic = false) { s ->
        s.updater.start()
        s.drain()
        assertEquals(listOf(UpdateNotice.Action.Download("0.3.4")), s.notices.map { it.action })
        assertEquals(0, s.files.downloads.size)
        assertTrue(s.worker.timers.last().minutes in 8..12)

        s.poll()
        assertEquals(1, s.notices.size)
        s.files.release = release("0.3.5")
        s.poll()
        assertEquals(UpdateNotice.Action.Download("0.3.5"), s.notices.last().action)
        assertEquals(2, s.notices.size)
        assertEquals(3, s.files.checks.size)
        s.files.release = release("0.3.4")
        s.poll()
        assertEquals(2, s.notices.size, "Restoring a previous latest release must not repeat its prompt")
        assertTrue(s.files.downloads.isEmpty())
    }

    @Test fun `an explicit click downloads only its offered version`() = session(automatic = false) { s ->
        s.updater.start()
        s.drain()
        s.updater.download("0.3.4")
        s.drain()
        assertEquals(listOf("0.3.4"), s.files.downloads)
        assertEquals(UpdateNotice("v0.3.4 installs when Minecraft closes."), s.updater.status)
    }

    @Test fun `a stale chat button cannot download a newer candidate`() = session(automatic = false) { s ->
        s.updater.start()
        s.drain()
        s.files.release = release("0.3.5")
        s.poll()
        s.updater.download("0.3.4")
        s.drain()
        assertTrue(s.files.downloads.isEmpty())
        assertTrue("offer has changed" in s.notices.last().text)
        s.updater.download("0.3.5")
        s.drain()
        assertEquals(listOf("0.3.5"), s.files.downloads)
    }

    @Test fun `manual downloads still work with automatic checks disabled`() = session(false) { s ->
        s.updater.start()
        s.drain()
        assertTrue(s.files.checks.isEmpty())
        assertTrue(s.worker.timers.isEmpty())
        s.updater.download()
        s.drain()
        assertEquals(listOf(true), s.files.checks)
        assertEquals(listOf("0.3.4"), s.files.downloads)
    }

    @Test fun `incompatible releases and manual instances never download`() = session { s ->
        s.files.incompatible = "Java 25"
        s.updater.check()
        s.drain()
        assertEquals(UpdateNotice.Action.Releases, s.notices.last().action)
        s.updater.download()
        s.drain()
        assertTrue(s.files.downloads.isEmpty())
        s.files.incompatible = null
        s.files.canDownload = false
        s.updater.check()
        s.drain()
        assertEquals(UpdateNotice.Action.Releases, s.notices.last().action)
        s.updater.download("0.3.4")
        s.drain()
        assertTrue(s.files.downloads.isEmpty())
    }

    @Test fun `a helper that never starts is explained instead of failing silently`() = session { s ->
        s.files.pendingRelease = release("0.3.4")
        s.files.afterCommit = { throw IOException("Fixture launcher blocks new processes") }
        s.updater.start()
        s.drain()
        repeat(6) { s.poll() }
        assertEquals(UpdateNotice.Action.Releases, s.notices.single().action)
        assertTrue(s.notices.single().warning)
    }

    @Test fun `a pending update waits for approval when automatic updates are off`() = session(automatic = false) { s ->
        s.files.pendingRelease = release("0.3.4")
        s.updater.start()
        s.drain()
        assertEquals(UpdateNotice.Action.Download("0.3.4"), s.notices.single().action)
        s.poll()
        assertEquals(1, s.notices.size)
        assertTrue(s.files.downloads.isEmpty())
        s.updater.download("0.3.5")
        s.drain()
        assertTrue(s.files.downloads.isEmpty())
        s.updater.download("0.3.4")
        s.drain()
        assertEquals(listOf("0.3.4"), s.files.downloads)
    }

    @Test fun `failed background checks back off quietly and recover`() = session(automatic = false) { s ->
        s.files.unavailable = true
        s.updater.start()
        s.drain()
        assertTrue(s.worker.timers.last().minutes in 16..24)
        assertTrue(s.notices.isEmpty())
        repeat(4) { s.poll() }
        assertTrue(s.worker.timers.last().minutes in 128..192)
        s.files.unavailable = false
        s.poll()
        assertTrue(s.worker.timers.last().minutes in 8..12)
        assertEquals(UpdateNotice.Action.Download("0.3.4"), s.notices.single().action)
        assertTrue(s.files.downloads.isEmpty())
    }

    @Test fun `opting out while the worker is occupied prevents queued checks`() = session { s ->
        val entered = CountDownLatch(1)
        val releaseWorker = CountDownLatch(1)
        try {
            s.worker.execute { entered.countDown(); releaseWorker.await(5, TimeUnit.SECONDS) }
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            s.updater.setChecks(true)
            s.updater.setChecks(false)
            assertEquals(1L, releaseWorker.count)
            releaseWorker.countDown()
            s.drain()
            assertTrue(s.files.checks.isEmpty())
            assertTrue(s.files.downloads.isEmpty())
            assertTrue(s.worker.timers.isEmpty())
        } finally { releaseWorker.countDown() }
    }

    @Test fun `disabling checks and closing the client cancel scheduled work`() = session(automatic = false) { s ->
        s.updater.start()
        s.drain()
        val timer = s.worker.timers.last()
        s.updater.setChecks(false)
        assertTrue(timer.future.isCancelled)
        s.updater.setChecks(true)
        s.drain()
        assertTrue(s.files.downloads.isEmpty())
        val enabledTimer = s.worker.timers.last()
        s.updater.stop()
        assertTrue(enabledTimer.future.isCancelled)
        assertTrue(s.worker.isShutdown)
        val checks = s.files.checks.size
        s.updater.check()
        s.updater.download()
        assertEquals(checks, s.files.checks.size)
        assertTrue(s.files.downloads.isEmpty())
    }

    @Test fun `opting out while metadata is arriving suppresses the automatic prompt`() = session { s ->
        val entered = CountDownLatch(1)
        val releaseWorker = CountDownLatch(1)
        s.files.beforeLatest = { entered.countDown(); releaseWorker.await(5, TimeUnit.SECONDS) }
        try {
            s.updater.start()
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            s.updater.setChecks(false)
            releaseWorker.countDown()
            s.drain()
            assertTrue(s.notices.none { it.action is UpdateNotice.Action.Download })
            assertTrue(s.files.downloads.isEmpty())
            assertTrue(s.worker.timers.isEmpty())
        } finally { releaseWorker.countDown() }
    }

    @Test fun `a release published during play installs once and repeated commands show ready status`() = session { s ->
        s.files.release = release("0.3.3")
        s.updater.start()
        s.drain()
        assertTrue(s.notices.isEmpty())
        s.files.release = release("0.3.5")
        s.poll()
        assertTrue(s.notices.isEmpty())
        assertEquals(UpdateNotice.Action.AskFirst, s.updater.status.action)
        s.updater.check()
        s.drain()
        assertTrue(s.notices.all { it == s.updater.status })
        s.updater.download()
        s.drain()
        s.updater.setChecks(false)
        assertEquals(listOf("0.3.5"), s.files.downloads)
        assertEquals(null, s.updater.status.action)
        assertTrue(s.files.cancelled.isEmpty(), "An explicit download keeps the ready update")
    }

    @Test fun `a stale click cannot approve an automatic update`() = session { s ->
        s.updater.start()
        s.drain()
        s.updater.download("0.3.3")
        s.drain()
        assertTrue("offer has changed" in s.notices.last().text)
        s.updater.setAutomatic(false)
        assertEquals(listOf("txn-0.3.4"), s.files.cancelled)
    }

    @Test fun `ask first cancels this automatic install and keeps future prompts and manual installs`() = session { s ->
        s.updater.start()
        s.drain()
        s.updater.setAutomatic(false)
        assertEquals(listOf("txn-0.3.4"), s.files.cancelled)
        assertTrue("cancelled" in s.updater.status.text)
        s.files.release = release("0.3.5")
        s.poll()
        assertEquals(UpdateNotice.Action.Download("0.3.5"), s.notices.last().action)
        s.updater.download("0.3.5")
        s.drain()
        s.updater.setChecks(false)
        assertEquals(listOf("0.3.4", "0.3.5"), s.files.downloads)
        assertEquals(1, s.files.cancelled.size)
    }

    @Test fun `manual checks only offer and switching auto on prepares the release`() = session { s ->
        s.updater.check()
        s.drain()
        assertTrue(s.files.downloads.isEmpty())
        s.updater.setAutomatic(false)
        s.updater.setAutomatic(true)
        s.drain()
        assertEquals(listOf("0.3.4"), s.files.downloads)
        s.updater.setChecks(false)
        assertEquals(listOf("txn-0.3.4"), s.files.cancelled)
    }

    @Test fun `a restored backup stays put until a manual download`() = session { s ->
        s.files.rollback = true
        s.updater.start()
        s.drain()
        s.poll()
        assertTrue(s.files.downloads.isEmpty())
        assertEquals(UpdateNotice.Action.Download("0.3.4"), s.notices.single().action)
        s.updater.download()
        s.drain()
        assertEquals(listOf("0.3.4"), s.files.downloads)
    }

    @Test fun `opting out during an automatic download prevents commit`() = session { s ->
        s.files.beforeCommit = { s.updater.setAutomatic(false) }
        s.updater.start()
        s.drain()
        assertTrue(s.files.downloads.isEmpty())
        assertTrue(s.notices.single().text.contains("asked"))
        assertEquals(UpdateNotice.Action.Download("0.3.4"), s.updater.status.action)
    }

    @Test fun `opting out during helper startup cancels the just committed transaction`() = session { s ->
        s.files.afterCommit = { s.updater.setAutomatic(false) }
        s.updater.start()
        s.drain()
        assertEquals(listOf("txn-0.3.4"), s.files.cancelled)
        assertTrue("cancelled" in s.notices.last().text)
    }

    @Test fun `manual instances and incompatible updates never auto install`() = session { s ->
        s.files.incompatible = "Java 25"
        s.updater.start()
        s.drain()
        s.files.incompatible = null
        s.files.canDownload = false
        s.poll()
        assertEquals(UpdateNotice.Action.Releases, s.notices.single().action)
        assertTrue(s.files.downloads.isEmpty())
    }

    private fun session(enabled: Boolean = true, automatic: Boolean = true, test: (Session) -> Unit) {
        val worker = ControlledWorker()
        val files = FakeFiles()
        val notices = CopyOnWriteArrayList<UpdateNotice>()
        val config = OdysseyConfig(checkUpdates = enabled, autoUpdate = automatic)
        val updater = OdysseyUpdater("0.3.3", config, notices::add, files, worker)
        try { test(Session(updater, files, worker, notices)) }
        finally { updater.stop(); assertTrue(worker.awaitTermination(2, TimeUnit.SECONDS)) }
    }

    private data class Session(val updater: OdysseyUpdater, val files: FakeFiles,
                               val worker: ControlledWorker, val notices: List<UpdateNotice>) {
        fun drain() { repeat(2) { worker.submit {}.get(2, TimeUnit.SECONDS) } }
        fun poll() {
            val timer = worker.timers.last()
            assertFalse(timer.future.isCancelled)
            worker.execute(timer.task)
            drain()
        }
    }

    private class FakeFiles : UpdateFiles {
        override var canDownload = true
        var release = release("0.3.4")
        var pendingRelease: VerifiedUpdate? = null
        var incompatible: String? = null
        var unavailable = false
        var rollback = false
        override fun wasRolledBack() = rollback
        val cancelled = mutableListOf<String>()
        override fun cancel(transaction: String) { cancelled.add(transaction) }
        var beforeCommit: () -> Unit = {}
        var afterCommit: () -> Unit = {}
        var beforeLatest: () -> Unit = {}
        val checks = mutableListOf<Boolean>()
        val downloads = mutableListOf<String>()
        override fun latest(fresh: Boolean): VerifiedUpdate {
            checks.add(fresh)
            beforeLatest()
            if (unavailable) throw IOException("Fixture release host unavailable")
            return release
        }
        var locked = false
        var interruptions = 0
        var installed: String? = null
        override fun countInterruption() = ++interruptions
        override fun pending() = if (locked) throw IOException("Fixture helper holds the lock") else pendingRelease
        override fun consumeInstalledVersion() = installed.also { installed = null }
        override fun missing(release: VerifiedUpdate) = incompatible
        val replaced = mutableListOf<String>()
        override fun download(release: VerifiedUpdate, background: Boolean, replaces: String?, canCommit: () -> Boolean): String? {
            beforeCommit()
            if (!canCommit()) return null
            downloads.add(release.manifest.version())
            replaces?.let(replaced::add)
            afterCommit()
            return "txn-${release.manifest.version()}"
        }
    }

    /** Run real executor jobs, but capture long timers so tests can advance without sleeping. */
    private class ControlledWorker : ScheduledThreadPoolExecutor(1) {
        data class Timer(val task: Runnable, val minutes: Int, val future: ScheduledFuture<Unit>)
        val timers = CopyOnWriteArrayList<Timer>()
        override fun schedule(task: Runnable, delay: Long, unit: TimeUnit): ScheduledFuture<*> {
            if (delay == 0L) return super.schedule(task, delay, unit)
            val sourceUnit = unit
            val future = object : FutureTask<Unit>(Callable { }), ScheduledFuture<Unit> {
                override fun getDelay(unit: TimeUnit): Long = unit.convert(delay, sourceUnit)
                override fun compareTo(other: Delayed): Int = 0
            }
            timers.add(Timer(task, TimeUnit.MINUTES.convert(delay, unit).toInt(), future))
            return future
        }
    }

    companion object {
        private fun release(version: String) = VerifiedUpdate(UpdateManifest(version,
            URI.create(UpdateManifest.RELEASES + "download/v$version/odyssey-mod.jar"), 1,
            "0".repeat(64), "0".repeat(64), emptyMap()), byteArrayOf(), byteArrayOf())
    }
}
