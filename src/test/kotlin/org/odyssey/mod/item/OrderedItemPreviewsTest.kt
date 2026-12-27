package org.odyssey.mod.item

import org.odyssey.mod.network.ItemShare
import org.odyssey.mod.network.ItemShareKind
import kotlin.test.Test
import kotlin.test.assertEquals

class OrderedItemPreviewsTest {
    private val metadata = ItemShare(ItemShareKind.WYNNCRAFT, "[Bow]", "Bow", 0xaa00aa)
    private val rendered = metadata.copy(png = "AAAA")

    @Test
    fun `only the current picture can finish before its deadline`() {
        val deadlines = ArrayDeque<Runnable>()
        val queue = OrderedItemPreviews { deadlines.addLast(it) }
        val sent = mutableListOf<List<ItemShare>>()
        queue.begin(listOf(metadata)) { sent.add(it) }(listOf(rendered))
        val late = queue.begin(listOf(metadata)) { sent.add(it) }
        deadlines.removeFirst().run()
        assertEquals(listOf(listOf(rendered)), sent)
        deadlines.removeFirst().run()
        late(listOf(rendered))
        assertEquals(listOf(listOf(rendered), listOf(metadata)), sent)
    }

    @Test
    fun `ordinary chat cannot overtake a slow item render`() {
        val queue = OrderedItemPreviews { }
        val sent = mutableListOf<Pair<String, List<ItemShare>>>()
        val finishItem = queue.begin(listOf(metadata)) { sent.add("item" to it) }
        queue.begin(emptyList()) { sent.add("plain" to it) }(emptyList())
        val expected = listOf("item" to listOf(metadata), "plain" to emptyList())
        assertEquals(expected, sent)
        finishItem(listOf(rendered))
        assertEquals(expected, sent)
    }

    @Test
    fun `changing world flushes the text once even if the image arrives later`() {
        val queue = OrderedItemPreviews { }
        val sent = mutableListOf<List<ItemShare>>()
        val finish = queue.begin(listOf(metadata)) { sent.add(it) }
        queue.flush()
        assertEquals(listOf(listOf(metadata)), sent)
        finish(listOf(rendered))
        assertEquals(listOf(listOf(metadata)), sent)
    }
}
