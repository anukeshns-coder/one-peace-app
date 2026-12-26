package app.onepeace.walkrecorder

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Plain 16-bit mono WAV. The sizes in the header are rewritten as the file grows,
 *  and can be rebuilt from the file length if the app was closed mid-recording. */
object Wav {
    const val HEADER_BYTES = 44
    const val SAMPLE_RATE = 16_000
    const val BYTES_PER_FRAME = 2

    fun header(dataBytes: Long, sampleRate: Int = SAMPLE_RATE): ByteArray {
        val b = ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray(Charsets.US_ASCII))
        b.putInt((36 + dataBytes).toInt())
        b.put("WAVE".toByteArray(Charsets.US_ASCII))
        b.put("fmt ".toByteArray(Charsets.US_ASCII))
        b.putInt(16)                                   // size of the fmt block
        b.putShort(1)                                  // PCM
        b.putShort(1)                                  // mono
        b.putInt(sampleRate)
        b.putInt(sampleRate * BYTES_PER_FRAME)         // bytes per second
        b.putShort(BYTES_PER_FRAME.toShort())          // block align
        b.putShort(16)                                 // bits per sample
        b.put("data".toByteArray(Charsets.US_ASCII))
        b.putInt(dataBytes.toInt())
        return b.array()
    }

    /** Rewrites the two size fields. Leaves the file position at the end. */
    fun writeSizes(raf: RandomAccessFile, dataBytes: Long) {
        val four = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
        raf.seek(4)
        raf.write(four.putInt(0, (36 + dataBytes).toInt()).array())
        raf.seek(40)
        raf.write(four.putInt(0, dataBytes.toInt()).array())
        raf.seek(HEADER_BYTES + dataBytes)
    }

    /** Makes a file that was cut off playable again. Returns the frames of audio in it. */
    fun repair(file: File): Long {
        if (!file.exists() || file.length() < HEADER_BYTES) return 0
        RandomAccessFile(file, "rw").use { raf ->
            var dataBytes = raf.length() - HEADER_BYTES
            if (dataBytes % BYTES_PER_FRAME != 0L) {
                dataBytes -= dataBytes % BYTES_PER_FRAME
                raf.setLength(HEADER_BYTES + dataBytes)
            }
            raf.seek(0)
            raf.write(header(dataBytes))
            return dataBytes / BYTES_PER_FRAME
        }
    }

    fun framesToMs(frames: Long, sampleRate: Int = SAMPLE_RATE): Long = frames * 1000 / sampleRate
}
