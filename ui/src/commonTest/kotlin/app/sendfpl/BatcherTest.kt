package app.sendfpl

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class BatcherTest {

    /** A batch: when it opened and closed, in milliseconds from the first item, and its items. */
    private data class Batch(val opened: Long, val closed: Long, val items: List<Int>)

    /** When items come, in milliseconds from the first, and the batches a 500 ms window makes. */
    private val cases = listOf(
        listOf(0L) to listOf(Batch(0, 500, listOf(0))),
        listOf(0L, 0L, 0L) to listOf(Batch(0, 500, listOf(0, 1, 2))),
        listOf(0L, 499L, 998L) to listOf(Batch(0, 1498, listOf(0, 1, 2))),
        listOf(0L, 501L) to listOf(Batch(0, 500, listOf(0)), Batch(501, 1001, listOf(1))),
    )

    @Test
    fun `items a moment apart are one batch opened at the first`() = runTest {
        for ((arrivals, want) in cases) {
            val start = currentTime
            val got = mutableListOf<Batch>()
            val batcher = Batcher<Int>(this, 500.milliseconds) { batch ->
                val opened = currentTime - start
                launch {
                    val items = batch.await()
                    got += Batch(opened, currentTime - start, items)
                }
            }
            for ((i, at) in arrivals.withIndex()) {
                advanceTimeBy(start + at - currentTime)
                batcher.add(i)
            }
            advanceUntilIdle()
            assertEquals(want, got, "items at $arrivals")
        }
    }
}
