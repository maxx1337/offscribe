package de.offscribe.core.testing

import de.offscribe.core.plaud.PlaudLink
import kotlinx.coroutines.channels.Channel

/** A [PlaudLink] whose other end is a [FakePlaudDevice] running in the same coroutine scope. */
class InMemoryLink(override val maxWriteLength: Int = 244) : PlaudLink {
    val toDevice = Channel<ByteArray>(Channel.UNLIMITED)
    val toApp = Channel<ByteArray>(Channel.UNLIMITED)
    var closed = false
        private set

    override suspend fun write(packet: ByteArray) {
        check(packet.size <= maxWriteLength) { "Packet of ${packet.size} bytes exceeds the link limit" }
        toDevice.send(packet)
    }

    override suspend fun receive(): ByteArray = toApp.receive()

    override suspend fun close() {
        closed = true
    }
}
