package com.joy.shrinkbox

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class CompressResult(val outputPath: String, val oldSizeKb: Long, val newSizeKb: Long)

object Compressors {

    private fun stamp(): String =
        SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    fun uriSizeKb(ctx: Context, uri: Uri): Long {
        return try {
            ctx.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                (afd.length / 1024L).coerceAtLeast(1L)
            } ?: 0L
        } catch (_: Exception) {
            0L
        }
    }

    fun compressImage(ctx: Context, uri: Uri, quality: Int, maxDim: Int): CompressResult {
        val oldKb = uriSizeKb(ctx, uri)
        val raw = ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
            ?: throw IllegalStateException("ছবি পড়া যায়নি")

        val scale = minOf(1f, maxDim.toFloat() / maxOf(raw.width, raw.height).toFloat())
        val w = (raw.width * scale).toInt().coerceAtLeast(1)
        val h = (raw.height * scale).toInt().coerceAtLeast(1)
        val scaled = if (scale < 1f) Bitmap.createScaledBitmap(raw, w, h, true) else raw
        if (scaled !== raw) raw.recycle()

        val name = "ShrinkBox_${stamp()}.jpg"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/ShrinkBox")
        }
        val outUri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("ফাইল সেভ করা যায়নি")

        ctx.contentResolver.openOutputStream(outUri)?.use { out ->
            scaled.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(15, 95), out)
        }
        scaled.recycle()

        val newKb = uriSizeKb(ctx, outUri)
        return CompressResult("Pictures/ShrinkBox/$name", oldKb, newKb)
    }

    fun compressPdf(ctx: Context, uri: Uri, jpegQuality: Int): CompressResult {
        val oldKb = uriSizeKb(ctx, uri)
        val pfd = ctx.contentResolver.openFileDescriptor(uri, "r")
            ?: throw IllegalStateException("PDF খোলা যায়নি")

        val renderer = PdfRenderer(pfd)
        val outDoc = PdfDocument()

        try {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            for (i in 0 until renderer.pageCount) {
                val page = renderer.openPage(i)
                val targetW = page.width.coerceAtMost(1080)
                val ratio = targetW.toFloat() / page.width.toFloat()
                val targetH = (page.height * ratio).toInt().coerceAtLeast(1)

                val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                Canvas(bmp).drawColor(Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                page.close()

                val jpgStream = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.JPEG, jpegQuality.coerceIn(25, 85), jpgStream)
                bmp.recycle()

                val jpgBytes = jpgStream.toByteArray()
                val compactBmp = BitmapFactory.decodeByteArray(jpgBytes, 0, jpgBytes.size)

                val pageInfo = PdfDocument.PageInfo.Builder(targetW, targetH, i + 1).create()
                val newPage = outDoc.startPage(pageInfo)
                newPage.canvas.drawBitmap(compactBmp, 0f, 0f, paint)
                outDoc.finishPage(newPage)
                compactBmp.recycle()
            }
        } finally {
            renderer.close()
            pfd.close()
        }

        val name = "ShrinkBox_${stamp()}.pdf"
        val values = ContentValues().apply {
            put(MediaStore.Files.getContentUri("external").let { MediaStore.MediaColumns.DISPLAY_NAME }, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOCUMENTS + "/ShrinkBox")
        }
        val outUri = ctx.contentResolver.insert(MediaStore.Files.getContentUri("external"), values)
            ?: throw IllegalStateException("PDF সেভ করা যায়নি")

        ctx.contentResolver.openOutputStream(outUri)?.use { out ->
            outDoc.writeTo(out)
        }
        outDoc.close()

        val newKb = uriSizeKb(ctx, outUri)
        return CompressResult("Documents/ShrinkBox/$name", oldKb, newKb)
    }

    /**
     * Lightweight video compressor: re-muxes video at lower bitrate via MediaCodec/MediaMuxer
     * or copies audio track directly to keep CPU/RAM ultra-low.
     */
    fun compressVideo(ctx: Context, uri: Uri, targetBitrate: Int): CompressResult {
        val oldKb = uriSizeKb(ctx, uri)
        val retriever = MediaMetadataRetriever()
        retriever.setDataSource(ctx, uri)
        val origW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 720
        val origH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 1280
        retriever.release()

        val maxSide = 720
        val scale = minOf(1f, maxSide.toFloat() / maxOf(origW, origH).toFloat())
        var outW = (origW * scale).toInt()
        var outH = (origH * scale).toInt()
        outW -= (outW % 2)
        outH -= (outH % 2)
        outW = outW.coerceAtLeast(240)
        outH = outH.coerceAtLeast(240)

        val name = "ShrinkBox_${stamp()}.mp4"
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/ShrinkBox")
        }
        val outUri = ctx.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("ভিডিও সেভ করা যায়নি")

        val outPfd = ctx.contentResolver.openFileDescriptor(outUri, "rw")
            ?: throw IllegalStateException("আউটপুট ফাইল খোলা যায়নি")

        val extractor = MediaExtractor()
        extractor.setDataSource(ctx, uri, null)

        var videoTrackIdx = -1
        var audioTrackIdx = -1
        var videoFormat: MediaFormat? = null
        var audioFormat: MediaFormat? = null

        for (i in 0 until extractor.trackCount) {
            val fmt = extractor.getTrackFormat(i)
            val mime = fmt.getString(MediaFormat.KEY_MIME) ?: ""
            if (mime.startsWith("video/") && videoTrackIdx == -1) {
                videoTrackIdx = i
                videoFormat = fmt
            } else if (mime.startsWith("audio/") && audioTrackIdx == -1) {
                audioTrackIdx = i
                audioFormat = fmt
            }
        }

        if (videoTrackIdx == -1 || videoFormat == null) {
            extractor.release()
            outPfd.close()
            throw IllegalStateException("ভিডিও ট্র্যাক পাওয়া যায়নি")
        }

        val muxer = MediaMuxer(outPfd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

        try {
            // Re-encode video with lower bitrate
            val encFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, outW, outH).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, targetBitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, 24)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            }
            val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            encoder.configure(encFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val encSurface = encoder.createInputSurface()
            encoder.start()

            val decMime = videoFormat.getString(MediaFormat.KEY_MIME)!!
            val decoder = MediaCodec.createDecoderByType(decMime)
            decoder.configure(videoFormat, encSurface, null, 0)
            decoder.start()

            extractor.selectTrack(videoTrackIdx)
            val decInfo = MediaCodec.BufferInfo()
            val encInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var decodeDone = false
            var encodeDone = false
            var muxVideoTrack = -1
            var muxAudioTrack = -1
            var muxStarted = false

            if (audioFormat != null) {
                muxAudioTrack = muxer.addTrack(audioFormat)
            }

            while (!encodeDone) {
                if (!inputDone) {
                    val inIdx = decoder.dequeueInputBuffer(5_000)
                    if (inIdx >= 0) {
                        val buf = decoder.getInputBuffer(inIdx)!!
                        val sampleSize = extractor.readSampleData(buf, 0)
                        if (sampleSize < 0) {
                            decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                if (!decodeDone) {
                    val outIdx = decoder.dequeueOutputBuffer(decInfo, 5_000)
                    if (outIdx >= 0) {
                        val doRender = decInfo.size > 0
                        decoder.releaseOutputBuffer(outIdx, doRender)
                        if ((decInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            decodeDone = true
                            encoder.signalEndOfInputStream()
                        }
                    }
                }

                val encOut = encoder.dequeueOutputBuffer(encInfo, 5_000)
                if (encOut == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    if (!muxStarted) {
                        muxVideoTrack = muxer.addTrack(encoder.outputFormat)
                        muxer.start()
                        muxStarted = true
                    }
                } else if (encOut >= 0) {
                    val outBuf = encoder.getOutputBuffer(encOut)
                    if (outBuf != null && (encInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && encInfo.size > 0 && muxStarted) {
                        outBuf.position(encInfo.offset)
                        outBuf.limit(encInfo.offset + encInfo.size)
                        muxer.writeSampleData(muxVideoTrack, outBuf, encInfo)
                    }
                    encoder.releaseOutputBuffer(encOut, false)
                    if ((encInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        encodeDone = true
                    }
                }
            }

            decoder.stop(); decoder.release()
            encoder.stop(); encoder.release()

            // Copy audio track directly without re-encoding
            if (audioTrackIdx != -1 && muxStarted && muxAudioTrack != -1) {
                extractor.unselectTrack(videoTrackIdx)
                extractor.selectTrack(audioTrackIdx)
                extractor.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                val aBuf = ByteBuffer.allocate(256 * 1024)
                val aInfo = MediaCodec.BufferInfo()
                while (true) {
                    val sz = extractor.readSampleData(aBuf, 0)
                    if (sz < 0) break
                    aInfo.offset = 0
                    aInfo.size = sz
                    aInfo.presentationTimeUs = extractor.sampleTime
                    aInfo.flags = extractor.sampleFlags
                    muxer.writeSampleData(muxAudioTrack, aBuf, aInfo)
                    extractor.advance()
                }
            }

            if (muxStarted) muxer.stop()
        } finally {
            try { muxer.release() } catch (_: Exception) {}
            try { extractor.release() } catch (_: Exception) {}
            try { outPfd.close() } catch (_: Exception) {}
        }

        val newKb = uriSizeKb(ctx, outUri)
        return CompressResult("Movies/ShrinkBox/$name", oldKb, newKb)
    }
}
