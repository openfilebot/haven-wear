package haven.wear.playback

import cloud.filecoin.foc.cache.PieceRef
import cloud.filecoin.foc.cache.RawContentReader
import cloud.filecoin.foc.cache.RawContentRef
import cloud.filecoin.foc.cache.RetrievalPolicy
import haven.mobile.core.cache.HavenCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal data class QueueRead(val wallet: String, val piece: PieceRef, val policy: RetrievalPolicy)

/**
 * Keep at most the playhead and its immediate successor. A foreground open can take
 * ownership of a completed reader or wait for its own in-flight fill. No keys here.
 */
internal class QueuePrefetch(
    private val scope: CoroutineScope,
    private val cache: HavenCache,
    private val wallet: () -> String?,
) {
    private class Slot {
        lateinit var job: Job
        var ref: RawContentRef? = null
        var reader: RawContentReader? = null
    }

    private val slots = mutableMapOf<QueueRead, Slot>()

    fun update(current: QueueRead?, next: QueueRead?) {
        val discarded = mutableListOf<Slot>()
        val start = synchronized(slots) {
            val stale = slots.keys.filter { it != current && it != next }
            stale.forEach { discarded.add(checkNotNull(slots.remove(it))) }
            if (next == null || next == current || next in slots || next.policy == RetrievalPolicy.RemoteOnly) {
                null
            } else {
                val slot = Slot()
                slot.job = scope.launch(start = CoroutineStart.LAZY) { fill(next, slot) }
                slots[next] = slot
                slot.job
            }
        }
        discarded.forEach {
            it.job.cancel()
            it.reader?.close()
        }
        start?.start()
    }

    private suspend fun fill(key: QueueRead, slot: Slot) {
        var acquired: RawContentReader? = null
        try {
            if (wallet() != key.wallet) return
            // A piece ID alone cannot authorize a logical fetch. No legacy fallback on a miss.
            val ref = cache.knownContent(key.piece) ?: return
            currentCoroutineContext().ensureActive()
            if (wallet() != key.wallet || ref.carPiece != key.piece) return
            // Keep the caller policy in the slot identity. Narrow ordinary playback
            // lookahead to device bytes so clear ranges never come from a LAN peer.
            acquired = cache.openVerifiedContent(ref, RetrievalPolicy.DeviceOnly)
            currentCoroutineContext().ensureActive()
            synchronized(slots) {
                if (slots[key] === slot && wallet() == key.wallet) {
                    slot.ref = ref
                    slot.reader = acquired
                    acquired = null
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A speculative miss is not an availability verdict. Foreground playback can retry.
        } finally {
            synchronized(slots) {
                if (slot.reader == null && slots[key] === slot) slots.remove(key)
            }
            acquired?.close()
        }
    }

    suspend fun take(key: QueueRead, expected: RawContentRef): RawContentReader? {
        val slot = synchronized(slots) { slots[key] } ?: return null
        slot.job.join()
        currentCoroutineContext().ensureActive()
        return synchronized(slots) {
            if (slots[key] !== slot || slot.ref != expected || wallet() != key.wallet) return null
            slots.remove(key)
            slot.reader.also { slot.reader = null }
        }
    }
}
