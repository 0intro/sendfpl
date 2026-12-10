package app.sendfpl

import kotlin.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Items that come one at a time, gathered into batches: an item joins the batch in hand, and a
 * batch closes [window] after its last item. [open] gets each batch at its first item, as a
 * deferred that completes with its items, in the order they came, when it closes. iOS can hand
 * the app the files of one share a call each, as AirDrop does, and the iPhone app reads them as
 * the one share they are. Called on [scope]'s thread, where [open] runs too.
 */
internal class Batcher<T>(
    private val scope: CoroutineScope,
    private val window: Duration,
    private val open: (Deferred<List<T>>) -> Unit,
) {
    private val batch = mutableListOf<T>()
    private var closing: CompletableDeferred<List<T>>? = null
    private var timer: Job? = null

    fun add(item: T) {
        val pending = closing ?: CompletableDeferred<List<T>>().also {
            closing = it
            open(it)
        }
        batch += item
        timer?.cancel()
        timer = scope.launch {
            delay(window)
            closing = null
            pending.complete(batch.toList())
            batch.clear()
        }
    }
}
