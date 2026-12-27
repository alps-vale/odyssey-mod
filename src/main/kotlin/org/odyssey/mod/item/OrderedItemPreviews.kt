package org.odyssey.mod.item

import org.odyssey.mod.network.ItemShare
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

internal class OrderedItemPreviews(
    private val deadline: Executor = CompletableFuture.delayedExecutor(100, TimeUnit.MILLISECONDS),
) {
    private class Entry(val fallback: List<ItemShare>, val complete: (List<ItemShare>) -> Unit)

    private var waiting: Entry? = null

    @Synchronized
    fun begin(fallback: List<ItemShare>, complete: (List<ItemShare>) -> Unit): (List<ItemShare>) -> Unit {
        flush()
        val entry = Entry(fallback, complete)
        waiting = entry
        if (fallback.isNotEmpty()) deadline.execute { finish(entry, fallback) }
        return { previews -> finish(entry, previews) }
    }

    @Synchronized
    fun flush() {
        waiting?.let { finish(it, it.fallback) }
    }

    @Synchronized
    private fun finish(entry: Entry, previews: List<ItemShare>) {
        if (waiting !== entry) return
        waiting = null
        entry.complete(previews)
    }
}
