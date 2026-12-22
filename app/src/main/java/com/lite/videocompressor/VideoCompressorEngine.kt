package com.lite.videocompressor

import android.content.ContentValues
import android.content.Context
import android.media.*
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min

enum class AudioMode { KEEP, COMPRESS_AAC, MUTE }

data class CompressConfig(
    val useHevc: Boolean = true,
    val maxHeight: Int = 1080, // 0 = Original
    val videoBitrateBps: Int = 2_500_000,
    val audioMode: AudioMode = AudioMode.KEEP
)

data class VideoInfo(
    val uri: Uri,
    val name: String,
    val sizeBytes: Long,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val bitrateBps: Int
)

data class CompressResult(
    val success: Boolean,
    val outputUri: Uri? = null,
    val originalBytes: Long = 0,
    val outputBytes: Long = 0,
    val usedCodec: String = "",
    val errorMessage: String? = null
)

object VideoCompressorEngine {

    fun getVideoInfo(context: Context, uri: Uri): VideoInfo {
        var name = "video.mp4"
        var sizeBytes = 0L
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                if (nameIdx >= 0) name = cursor.getString(nameIdx) ?: name
                if (sizeIdx >= 0) sizeBytes = cursor.getLong(sizeIdx)
            }
        }

        val retriever = MediaMetadataRetriever()
        var durationMs = 0L
        var width = 0
        var height = 0
        var bitrate = 0
        try {
            retriever.setDataSource(context, uri)
            durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            bitrate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull() ?: 0
        } catch (_: Exception) {
        } finally {
            try { retriever.release() } catch (_: Exception) {}
        }

        if (bitrate <= 0 && durationMs > 0 && sizeBytes > 0) {
            bitrate = ((sizeBytes * 8) / (durationMs / 1000.0)).toInt()
        }

        return VideoInfo(uri, name, sizeBytes, durationMs, width, height, bitrate)
    }

    fun estimateOutputBytes(info: VideoInfo, config: CompressConfig): Long {
        if (info.durationMs <= 0) return (info.sizeBytes * 0.45).toLong()
        val seconds = info.durationMs / 1000.0
        val hevcFactor = if (config.useHevc) 0.72 else 1.0
        val audioBps = when (config.audioMode) {
            AudioMode.MUTE -> 0
            AudioMode.COMPRESS_AAC -> 96_000
            AudioMode.KEEP -> 128_000
        }
        val estimated = ((config.videoBitrateBps * hevcFactor + audioBps) * seconds / 8.0).toLong()
        return min(info.sizeBytes, max(100_000L, estimated))
    }

    fun isHevcEncoderAvailable(): Boolean {
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        return list.codecInfos.any { it.isEncoder && it.supportedTypes.any { t -> t.equals(MediaFormat.MIMETYPE_VIDEO_HEVC, ignoreCase = true) } }
    }

    fun compress(
        context: Context,
        inputUri: Uri,
        config: CompressConfig,
        isCancelled: () -> Boolean,
        onProgress: (Int) -> Unit
    ): CompressResult {
        val info = getVideoInfo(context, inputUri)
        val tempFile = File(context.cacheDir, "cmp_${System.currentTimeMillis()}.mp4")

        val useHevcActual = config.useHevc && isHevcEncoderAvailable()
        val mime = if (useHevcActual) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
        val codecLabel = if (useHevcActual) "H.265 (HEVC)" else "H.264 (AVC)"

        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null

        return try {
            extractor.setDataSource(context, inputUri, null)

            var videoTrackIndex = -1
            var audioTrackIndex = -1
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val trackMime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (trackMime.startsWith("video/") && videoTrackIndex == -1) {
                    videoTrackIndex = i
                } else if (trackMime.startsWith("audio/") && audioTrackIndex == -1) {
                    audioTrackIndex = i
                }
            }

            if (videoTrackIndex == -1) {
                return CompressResult(false, errorMessage = "No video track found")
            }

            val inputFormat = extractor.getTrackFormat(videoTrackIndex)
            val srcW = inputFormat.getInteger(MediaFormat.KEY_WIDTH)
            val srcH = inputFormat.getInteger(MediaFormat.KEY_HEIGHT)
            val rotation = if (inputFormat.containsKey(MediaFormat.KEY_ROTATION)) {
                inputFormat.getInteger(MediaFormat.KEY_ROTATION)
            } else 0
            val durationUs = if (inputFormat.containsKey(MediaFormat.KEY_DURATION)) {
                inputFormat.getLong(MediaFormat.KEY_DURATION)
            } else info.durationMs * 1000L

            var outW = srcW
            var outH = srcH
            if (config.maxHeight > 0 && min(srcW, srcH) > config.maxHeight) {
                val ratio = config.maxHeight.toFloat() / min(srcW, srcH).toFloat()
                outW = ((srcW * ratio).toInt() / 2) * 2
                outH = ((srcH * ratio).toInt() / 2) * 2
            } else {
                outW = (outW / 2) * 2
                outH = (outH / 2) * 2
            }

            val targetBitrate = if (useHevcActual) {
                (config.videoBitrateBps * 0.72).toInt()
            } else config.videoBitrateBps

            val frameRate = if (inputFormat.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                inputFormat.getInteger(MediaFormat.KEY_FRAME_RATE)
            } else 30

            val outFormat = MediaFormat.createVideoFormat(mime, outW, outH).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, targetBitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, frameRate)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            }

            muxer = MediaMuxer(tempFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            if (rotation != 0) muxer.setOrientationHint(rotation)

            extractor.selectTrack(videoTrackIndex)
            val decoder = MediaCodec.createDecoderByType(inputFormat.getString(MediaFormat.KEY_MIME)!!)
            val encoder = MediaCodec.createEncoderByType(mime)

            encoder.configure(outFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            decoder.configure(inputFormat, null, null, 0)
            decoder.start()

            val bufferInfo = MediaCodec.BufferInfo()
            var muxerVideoTrack = -1
            var muxerAudioTrack = -1
            var muxerStarted = false
            var inputDone = false
            var outputDone = false

            val audioExtractor = if (audioTrackIndex != -1 && config.audioMode != AudioMode.MUTE) {
                MediaExtractor().apply {
                    setDataSource(context, inputUri, null)
                    selectTrack(audioTrackIndex)
                }
            } else null

            while (!outputDone) {
                if (isCancelled()) {
                    try { decoder.stop(); decoder.release() } catch (_: Exception) {}
                    try { encoder.stop(); encoder.release() } catch (_: Exception) {}
                    try { audioExtractor?.release() } catch (_: Exception) {}
                    tempFile.delete()
                    return CompressResult(false, errorMessage = "Cancelled")
                }

                if (!inputDone) {
                    val inIdx = decoder.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val inBuf = decoder.getInputBuffer(inIdx)!!
                        val sampleSize = extractor.readSampleData(inBuf, 0)
                        if (sampleSize < 0) {
                            decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                val decOutIdx = decoder.dequeueOutputBuffer(bufferInfo, 10_000)
                if (decOutIdx >= 0) {
                    val doEos = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    val decBuf = decoder.getOutputBuffer(decOutIdx)
                    if (bufferInfo.size > 0 && decBuf != null) {
                        val encInIdx = encoder.dequeueInputBuffer(10_000)
                        if (encInIdx >= 0) {
                            val encInBuf = encoder.getInputBuffer(encInIdx)!!
                            encInBuf.clear()
                            val toCopy = min(encInBuf.remaining(), decBuf.remaining())
                            val limit = decBuf.limit()
                            decBuf.limit(decBuf.position() + toCopy)
                            encInBuf.put(decBuf)
                            decBuf.limit(limit)
                            encoder.queueInputBuffer(encInIdx, 0, toCopy, bufferInfo.presentationTimeUs, if (doEos) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                        }
                    } else if (doEos) {
                        val encInIdx = encoder.dequeueInputBuffer(10_000)
                        if (encInIdx >= 0) {
                            encoder.queueInputBuffer(encInIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        }
                    }
                    decoder.releaseOutputBuffer(decOutIdx, false)
                }

                val encOutIdx = encoder.dequeueOutputBuffer(bufferInfo, 10_000)
                when {
                    encOutIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (!muxerStarted) {
                            muxerVideoTrack = muxer.addTrack(encoder.outputFormat)
                            if (audioExtractor != null && audioTrackIndex != -1) {
                                muxerAudioTrack = muxer.addTrack(audioExtractor.getTrackFormat(audioTrackIndex))
                            }
                            muxer.start()
                            muxerStarted = true
                        }
                    }
                    encOutIdx >= 0 -> {
                        val encoded = encoder.getOutputBuffer(encOutIdx)!!
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                            bufferInfo.size = 0
                        }
                        if (bufferInfo.size > 0 && muxerStarted) {
                            encoded.position(bufferInfo.offset)
                            encoded.limit(bufferInfo.offset + bufferInfo.size)
                            muxer.writeSampleData(muxerVideoTrack, encoded, bufferInfo)
                            if (durationUs > 0) {
                                val pct = ((bufferInfo.presentationTimeUs * 100L) / durationUs).toInt().coerceIn(0, 95)
                                onProgress(pct)
                            }
                        }
                        encoder.releaseOutputBuffer(encOutIdx, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }
            }

            try { decoder.stop(); decoder.release() } catch (_: Exception) {}
            try { encoder.stop(); encoder.release() } catch (_: Exception) {}

            if (muxerStarted && audioExtractor != null && muxerAudioTrack != -1) {
                val audioBuf = ByteBuffer.allocate(256 * 1024)
                val audioInfo = MediaCodec.BufferInfo()
                while (!isCancelled()) {
                    audioBuf.clear()
                    val read = audioExtractor.readSampleData(audioBuf, 0)
                    if (read < 0) break
                    audioInfo.offset = 0
                    audioInfo.size = read
                    audioInfo.presentationTimeUs = audioExtractor.sampleTime
                    audioInfo.flags = audioExtractor.sampleFlags
                    muxer.writeSampleData(muxerAudioTrack, audioBuf, audioInfo)
                    audioExtractor.advance()
                }
                audioExtractor.release()
            }

            if (muxerStarted) muxer.stop()
            muxer.release()
            muxer = null

            val baseName = info.name.substringBeforeLast('.')
            val savedUri = saveToGallery(context, tempFile, "${baseName}_compressed.mp4")
            val outBytes = tempFile.length()
            tempFile.delete()
            onProgress(100)

            CompressResult(
                success = savedUri != null,
                outputUri = savedUri,
                originalBytes = info.sizeBytes,
                outputBytes = outBytes,
                usedCodec = codecLabel,
                errorMessage = if (savedUri == null) "Failed to save video" else null
            )
        } catch (e: Exception) {
            tempFile.delete()
            CompressResult(false, errorMessage = e.message ?: "Compression failed")
        } finally {
            try { extractor.release() } catch (_: Exception) {}
            try { muxer?.release() } catch (_: Exception) {}
        }
    }

    private fun saveToGallery(context: Context, file: File, displayName: String): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/Compressed")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
        }
        val uri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        return try {
            context.contentResolver.openOutputStream(uri)?.use { out ->
                FileInputStream(file).use { input -> input.copyTo(out) }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.clear()
                values.put(MediaStore.Video.Media.IS_PENDING, 0)
                context.contentResolver.update(uri, values, null, null)
            }
            uri
        } catch (_: Exception) {
            context.contentResolver.delete(uri, null, null)
            null
        }
    }
}
