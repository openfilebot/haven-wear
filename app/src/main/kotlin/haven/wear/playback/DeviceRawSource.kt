package haven.wear.playback

import cloud.filecoin.foc.cache.RawContentReader
import dev.ic.kotlin.crypto.fee.FeeRangeSource
import kotlinx.coroutines.runBlocking
import java.io.Closeable
import java.io.IOException
import java.io.InterruptedIOException

/** Media3 calls from a loader thread. The reader owns the verified, open CAR descriptor. */
internal class DeviceRawSource(private val reader: RawContentReader) : FeeRangeSource, Closeable {
    override fun sizeLong(): Long = reader.length
    override fun size(): Int = Math.toIntExact(reader.length)
    override fun readAt(offset: Int, length: Int) = readAt(offset.toLong(), length)

    override fun readAt(offset: Long, length: Int): ByteArray {
        if (offset < 0 || length < 0 || offset > reader.length - length) {
            throw IOException("Invalid ciphertext range")
        }
        return try {
            runBlocking { reader.readAt(offset, length) }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Playback interrupted").apply { initCause(e) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            throw IOException("Device ciphertext unavailable", e)
        }
    }

    override fun close() = reader.close()
}
