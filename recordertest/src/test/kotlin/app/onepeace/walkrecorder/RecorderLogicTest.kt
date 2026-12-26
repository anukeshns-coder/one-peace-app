package app.onepeace.walkrecorder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

class RecorderLogicTest {

    private fun tempDir(): File = Files.createTempDirectory("rec").toFile()

    private fun sizes(f: File): Pair<Int, Int> {
        val b = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        return b.getInt(4) to b.getInt(40)
    }

    @Test
    fun headerIsAValidWavHeader() {
        val h = Wav.header(32_000)
        assertEquals(44, h.size)
        assertEquals("RIFF", String(h, 0, 4))
        assertEquals("WAVE", String(h, 8, 4))
        val b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(32_036, b.getInt(4))
        assertEquals(16_000, b.getInt(24))
        assertEquals(32_000, b.getInt(28))
        assertEquals(32_000, b.getInt(40))
    }

    /** A force-close leaves the sizes in the header behind the real file. Repair fixes them. */
    @Test
    fun aCutOffFileIsRepairedFromItsLength() {
        val f = File(tempDir(), "walk_x.wav")
        RandomAccessFile(f, "rw").use {
            it.write(Wav.header(0))
            it.write(ByteArray(16_000 * 2 * 3 + 1))   // three seconds and one stray byte
        }
        val frames = Wav.repair(f)
        assertEquals(48_000L, frames)
        assertEquals(44L + 96_000L, f.length())
        assertEquals(96_036 to 96_000, sizes(f))
    }

    @Test
    fun sizesAreUpdatedInPlaceWhileRecording() {
        val f = File(tempDir(), "walk_y.wav")
        RandomAccessFile(f, "rw").use {
            it.write(Wav.header(0))
            it.write(ByteArray(3200))
            Wav.writeSizes(it, 3200)
            it.write(ByteArray(3200))                 // must land at the end, not over the header
        }
        assertEquals(44L + 6400L, f.length())
        assertEquals(3236 to 3200, sizes(f))
    }

    @Test
    fun aRecordingKilledMidWayShowsUpAsRecovered() {
        val dir = tempDir()
        val wav = File(dir, "walk_2026-12-27_20-00-00.wav")
        RandomAccessFile(wav, "rw").use {
            it.write(Wav.header(0))
            it.write(ByteArray(16_000 * 2 * 60))      // one minute
        }
        // The facts file was last saved at 58 seconds, before the kill.
        RecordingMeta(startWallMs = 1_000, clockMs = 58_000, frames = 16_000L * 58)
            .save(Store.metaFor(wav))

        val got = Store.list(dir, liveFileName = null).single()
        assertTrue(got.meta.finished)
        assertTrue(got.meta.recovered)
        assertEquals("closed", got.meta.stopReason)
        assertEquals(60_000L, got.meta.audioMs)
        assertEquals(Verdict.WHOLE, got.meta.verdict)
        // And it stays that way when read again.
        assertEquals(got.meta, RecordingMeta.load(Store.metaFor(wav)))
    }

    @Test
    fun theLiveRecordingIsLeftAlone() {
        val dir = tempDir()
        val wav = File(dir, "walk_live.wav")
        RandomAccessFile(wav, "rw").use { it.write(Wav.header(0)); it.write(ByteArray(3200)) }
        RecordingMeta(startWallMs = 1).save(Store.metaFor(wav))
        val got = Store.list(dir, liveFileName = "walk_live.wav").single()
        assertFalse(got.meta.finished)
        assertEquals(0 to 0, sizes(wav).let { (a, b) -> (a - 36) to b })
    }

    @Test
    fun verdicts() {
        val thirtyMin = 30 * 60 * 1000L
        val rate = 16_000L
        // A second short over half an hour is normal clock drift.
        assertEquals(Verdict.WHOLE, RecordingMeta(clockMs = thirtyMin, frames = rate * (1800 - 1)).verdict)
        // Twenty seconds short is a gap.
        val gap = RecordingMeta(clockMs = thirtyMin, frames = rate * (1800 - 20))
        assertEquals(Verdict.GAPS, gap.verdict)
        assertEquals(20_000L, gap.missingMs)
        // Full length, but a minute of it was blocked by the system.
        assertEquals(
            Verdict.SILENT,
            RecordingMeta(clockMs = thirtyMin, frames = rate * 1800, zeroFrames = rate * 60).verdict,
        )
        assertEquals(Verdict.EMPTY, RecordingMeta(clockMs = 5_000).verdict)
    }

    @Test
    fun clockText() {
        assertEquals("0:00", Fmt.clock(0))
        assertEquals("1:15", Fmt.clock(75_000))
        assertEquals("30:02", Fmt.clock(1_802_900))
        assertEquals("1:02:03", Fmt.clock(3_723_000))
    }
}
