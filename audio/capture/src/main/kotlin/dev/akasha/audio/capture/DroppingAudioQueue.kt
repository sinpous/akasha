package dev.akasha.audio.capture

import dev.akasha.core.model.AudioChunk
import java.util.concurrent.ArrayBlockingQueue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class DroppingAudioQueue(capacity: Int) {
    private val queue = ArrayBlockingQueue<AudioChunk>(capacity)
    private val mutableDropped = MutableStateFlow(0L)
    val dropped: StateFlow<Long> = mutableDropped.asStateFlow()

    init {
        require(capacity > 0)
    }

    fun offer(chunk: AudioChunk) {
        if (!queue.offer(chunk)) {
            queue.poll()
            check(queue.offer(chunk))
            mutableDropped.value += 1
        }
    }

    fun poll(): AudioChunk? = queue.poll()

    fun clear() = queue.clear()
}
