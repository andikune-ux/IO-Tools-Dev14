package dev.andikune.iottools.tools.tiktok

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import java.io.File
import java.nio.ByteBuffer

/**
 * Small platform-only slideshow encoder. Uses the device AVC encoder and MP4 muxer;
 * no bundled FFmpeg, native executable, or additional dependency is required.
 */
internal object TikTokSlideshowEncoder {
    private const val WIDTH = 720
    private const val HEIGHT = 1280
    private const val FRAME_RATE = 15
    private const val SECONDS_PER_PHOTO = 2
    private const val TIMEOUT_US = 10_000L

    fun encode(images: List<File>, output: File, optionalAudio: File?): Boolean {
        require(images.isNotEmpty()) { "Tidak ada foto untuk dijadikan video." }
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, WIDTH, HEIGHT).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar)
            setInteger(MediaFormat.KEY_BIT_RATE, 2_500_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, FRAME_RATE)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
        }
        val encoderName = MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(format)
            ?: error("Perangkat tidak menyediakan encoder video H.264.")
        val encoder = MediaCodec.createByCodecName(encoderName)
        val muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val extractor = MediaExtractor()
        var audioTrack = -1
        var videoTrack = -1
        var muxerStarted = false
        var audioReady = false
        val durationUs = images.size.toLong() * SECONDS_PER_PHOTO * 1_000_000L
        try {
            if (optionalAudio != null && optionalAudio.isFile && optionalAudio.length() > 0L) {
                runCatching {
                    extractor.setDataSource(optionalAudio.absolutePath)
                    for (index in 0 until extractor.trackCount) {
                        val trackFormat = extractor.getTrackFormat(index)
                        val mime = trackFormat.getString(MediaFormat.KEY_MIME).orEmpty()
                        // MP4 muxing accepts AAC directly. Other source formats are left out
                        // rather than producing a corrupt MP4 or adding a transcoding library.
                        if (mime == MediaFormat.MIMETYPE_AUDIO_AAC) {
                            extractor.selectTrack(index)
                            audioTrack = muxer.addTrack(trackFormat)
                            audioReady = true
                            break
                        }
                    }
                }.onFailure {
                    audioTrack = -1
                    audioReady = false
                }
            }

            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            var inputEnded = false
            var outputEnded = false
            var framePtsUs = 0L
            val totalFrames = images.size * SECONDS_PER_PHOTO * FRAME_RATE
            var frameIndex = 0
            var cachedImageIndex = -1
            var cachedYuv: ByteArray? = null

            while (!outputEnded) {
                if (!inputEnded && frameIndex < totalFrames) {
                    val inputIndex = encoder.dequeueInputBuffer(TIMEOUT_US)
                    if (inputIndex >= 0) {
                        val imageIndex = frameIndex / (SECONDS_PER_PHOTO * FRAME_RATE)
                        if (cachedImageIndex != imageIndex) {
                            cachedYuv = imageToYuv(images[imageIndex])
                            cachedImageIndex = imageIndex
                        }
                        val data = cachedYuv ?: error("Gagal menyiapkan frame foto.")
                        val input = encoder.getInputBuffer(inputIndex)
                            ?: error("Buffer input encoder tidak tersedia.")
                        input.clear()
                        check(data.size <= input.remaining()) { "Resolusi frame melebihi buffer encoder." }
                        input.put(data)
                        encoder.queueInputBuffer(inputIndex, 0, data.size, framePtsUs, 0)
                        framePtsUs += 1_000_000L / FRAME_RATE
                        frameIndex++
                    }
                } else if (!inputEnded) {
                    val inputIndex = encoder.dequeueInputBuffer(TIMEOUT_US)
                    if (inputIndex >= 0) {
                        encoder.queueInputBuffer(inputIndex, 0, 0, framePtsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputEnded = true
                    }
                }

                val info = MediaCodec.BufferInfo()
                val outputIndex = encoder.dequeueOutputBuffer(info, TIMEOUT_US)
                when {
                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        videoTrack = muxer.addTrack(encoder.outputFormat)
                        muxer.start()
                        muxerStarted = true
                    }
                    outputIndex >= 0 -> {
                        val encoded = encoder.getOutputBuffer(outputIndex)
                        if (encoded != null && info.size > 0 && muxerStarted) {
                            encoded.position(info.offset)
                            encoded.limit(info.offset + info.size)
                            muxer.writeSampleData(videoTrack, encoded, info)
                        }
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputEnded = true
                        encoder.releaseOutputBuffer(outputIndex, false)
                    }
                }
            }

            if (muxerStarted && audioReady && audioTrack >= 0) {
                runCatching {
                    val buffer = ByteBuffer.allocate(1024 * 1024)
                    val info = MediaCodec.BufferInfo()
                    while (true) {
                        buffer.clear()
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) break
                        val pts = extractor.sampleTime
                        if (pts < 0L || pts > durationUs) break
                        val sampleFlags = extractor.sampleFlags
                        if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED) == 0) {
                            info.set(0, size, pts, sampleFlags.toCodecBufferFlags())
                            buffer.position(0)
                            buffer.limit(size)
                            muxer.writeSampleData(audioTrack, buffer, info)
                        }
                        if (!extractor.advance()) break
                    }
                }.onFailure { audioReady = false }
            }
            check(muxerStarted && videoTrack >= 0) { "Encoder tidak menghasilkan format video." }
            return audioReady
        } finally {
            runCatching { encoder.stop() }
            runCatching { encoder.release() }
            if (muxerStarted) runCatching { muxer.stop() }
            runCatching { muxer.release() }
            runCatching { extractor.release() }
        }
    }

    private fun imageToYuv(file: File): ByteArray {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "File foto tidak dapat dibaca: ${file.name}" }
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= WIDTH && bounds.outHeight / (sample * 2) >= HEIGHT) sample *= 2
        val source = BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }) ?: error("Gagal mendekode foto: ${file.name}")
        val frame = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(frame)
            canvas.drawColor(Color.BLACK)
            // Fit the complete photo inside the portrait canvas. Do not crop either edge.
            val scale = minOf(WIDTH.toFloat() / source.width, HEIGHT.toFloat() / source.height)
            val drawWidth = (source.width * scale).toInt().coerceAtLeast(1)
            val drawHeight = (source.height * scale).toInt().coerceAtLeast(1)
            val left = (WIDTH - drawWidth) / 2
            val top = (HEIGHT - drawHeight) / 2
            canvas.drawBitmap(source, null, Rect(left, top, left + drawWidth, top + drawHeight), Paint(Paint.FILTER_BITMAP_FLAG))
            val pixels = IntArray(WIDTH * HEIGHT)
            frame.getPixels(pixels, 0, WIDTH, 0, 0, WIDTH, HEIGHT)
            val ySize = WIDTH * HEIGHT
            val uvSize = ySize / 4
            val yuv = ByteArray(ySize + uvSize * 2)
            var yIndex = 0
            var uIndex = ySize
            var vIndex = ySize + uvSize
            for (row in 0 until HEIGHT) {
                for (column in 0 until WIDTH) {
                    val color = pixels[row * WIDTH + column]
                    val red = (color shr 16) and 0xff
                    val green = (color shr 8) and 0xff
                    val blue = color and 0xff
                    val y = ((66 * red + 129 * green + 25 * blue + 128) shr 8) + 16
                    val u = ((-38 * red - 74 * green + 112 * blue + 128) shr 8) + 128
                    val v = ((112 * red - 94 * green - 18 * blue + 128) shr 8) + 128
                    yuv[yIndex++] = y.coerceIn(0, 255).toByte()
                    if (row % 2 == 0 && column % 2 == 0) {
                        yuv[uIndex++] = u.coerceIn(0, 255).toByte()
                        yuv[vIndex++] = v.coerceIn(0, 255).toByte()
                    }
                }
            }
            return yuv
        } finally {
            source.recycle()
            frame.recycle()
        }
    }
}


private fun Int.toCodecBufferFlags(): Int {
    var flags = 0
    if ((this and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
        flags = flags or MediaCodec.BUFFER_FLAG_KEY_FRAME
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
        (this and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0
    ) {
        flags = flags or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
    }
    return flags
}
