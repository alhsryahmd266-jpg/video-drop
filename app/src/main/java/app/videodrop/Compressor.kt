package app.videodrop

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import java.io.File

/** ضغط الفيديو على الهاتف (H.264) قبل الرفع. لازم يتنده من الـ main thread. */
object Compressor {
    @Volatile var cancel: (() -> Unit)? = null
    fun compress(ctx: Context, uri: Uri, out: File, onProgress: (Int) -> Unit, onDone: (Boolean) -> Unit) {
        var w = 0; var h = 0
        try {
            val r = MediaMetadataRetriever()
            r.setDataSource(ctx, uri)
            w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toInt() ?: 0
            h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toInt() ?: 0
            val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toInt() ?: 0
            if (rot == 90 || rot == 270) { val t = w; w = h; h = t }
            r.release()
        } catch (_: Throwable) {}
        // أفقي: ارتفاع 720، رأسي: ارتفاع 1280 (من غير تكبير)
        val limit = if (w >= h) 720 else 1280
        val target = if (h in 1 until limit) h else limit
        val main = Handler(Looper.getMainLooper())
        var finished = false
        var lastPct = -1; var lastChange = System.currentTimeMillis()
        fun finish(ok: Boolean) { if (!finished) { finished = true; onDone(ok) } }
        try {
            val transformer = Transformer.Builder(ctx)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setEncoderFactory(DefaultEncoderFactory.Builder(ctx)
                    .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(1_800_000).build())
                    .build())
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) { finish(true) }
                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) { finish(false) }
                })
                .build()
            val item = EditedMediaItem.Builder(MediaItem.fromUri(uri))
                .setEffects(Effects(emptyList(), listOf(Presentation.createForHeight(target))))
                .build()
            transformer.start(item, out.absolutePath)
            cancel = { if (!finished) { try { transformer.cancel() } catch (_: Throwable) {}; finish(false) } }
            val holder = ProgressHolder()
            main.post(object : Runnable {
                override fun run() {
                    if (finished) return
                    if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                        if (holder.progress != lastPct) { lastPct = holder.progress; lastChange = System.currentTimeMillis(); onProgress(holder.progress) }
                    }
                    // الضغط وقف 45 ثانية: نلغيه ونرفع الأصل
                    if (System.currentTimeMillis() - lastChange > 45_000) { try { transformer.cancel() } catch (_: Throwable) {}; finish(false); return }
                    main.postDelayed(this, 300)
                }
            })
        } catch (_: Throwable) { finish(false) }
    }
}
