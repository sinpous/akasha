package dev.akasha.audio.vad

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.akasha.core.model.AudioChunk
import kotlin.system.measureNanoTime
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SherpaSileroVadInstrumentedTest {
    @Test
    fun sileroInferenceAveragesUnderOneMillisecond() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val scorer = SherpaSileroVadScorer(context)
        val frame = AudioChunk(ByteArray(1_024), timestampMs = 0)
        repeat(10) { scorer.score(frame) }

        val elapsed = measureNanoTime { repeat(100) { scorer.score(frame) } }

        scorer.close()
        assertTrue("average inference was ${elapsed / 100} ns", elapsed / 100 < 1_000_000)
    }
}
