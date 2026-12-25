package com.blockface.app.ui.export

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PorterDuff
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.blockface.app.R
import com.blockface.app.geometry.FollowResolver
import com.blockface.app.model.Sticker
import com.blockface.app.model.StickerLayout
import com.blockface.app.model.TrimRange
import com.blockface.app.render.StickerRenderer
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "BLOCK_FACE"

/** 导出失败。[messageRes] 是给用户看的原因 */
class ExportFailedException(val messageRes: Int) : Exception("export failed")

/**
 * 把保留区间变成 Media3 的裁剪配置。预览的播放器和 Transformer 用的是同一个配置，看到的和成片才是同一段。
 */
internal fun TrimRange.toClippingConfiguration(): MediaItem.ClippingConfiguration =
  MediaItem.ClippingConfiguration.Builder()
    .setStartPositionMs(startMs)
    .setEndPositionMs(endMs)
    .build()

/**
 * 把贴纸烧录进视频，导出成新的 MP4。编辑页和相机页（录后补画）共用。
 * 输入可以是 content Uri，也可以是本地文件的 Uri；输出可以发布到相册，也可以写到指定文件。
 * Media3 的 @UnstableApi 用的是 androidx 版的 @RequiresOptIn，所以这里要用 androidx.annotation.OptIn。
 */
@androidx.annotation.OptIn(UnstableApi::class)
class VideoExporter(private val context: Context) {

  /** 输出去向 */
  sealed interface Target {
    /** 发布到相册的 Movies/blockFace（Android 9 及以下是应用专属目录） */
    data object ToGallery : Target

    /** 写到指定文件 */
    class ToFile(val file: File) : Target
  }

  /**
   * 导出。挂起函数：成功返回成品的 Uri，失败抛 ExportFailedException，协程被取消时抛 CancellationException；
   * 失败和取消都会删掉临时文件。
   * trim 是要保留的那一段；为 null 时导出整段。
   * Transformer 要求在主线程操作，所以要从主线程的协程里调用；读尺寸、建位图、存文件这些耗时步骤在 IO 线程做。
   */
  suspend fun export(
    input: Uri,
    displayName: String,
    layout: StickerLayout,
    bitmaps: Map<String, Bitmap>,
    target: Target,
    trim: TrimRange?,
    onProgress: (Int) -> Unit,
  ): Uri {
    val temp = File(File(context.cacheDir, "export"), "${UUID.randomUUID()}.mp4")
    val transformer = Transformer.Builder(context).build()
    try {
      val prepared = withContext(Dispatchers.IO) { prepare(input, layout, bitmaps) }
      // 真机验证时看这条日志：输入竖直尺寸、输出帧尺寸、位图尺寸三者要对得上；trim 是要保留的那一段，不裁时是 none
      val trimText = trim?.let { "${it.startMs}-${it.endMs}ms" } ?: "none"
      Log.i(
        TAG,
        "export start: input=${prepared.inputWidth}x${prepared.inputHeight}, " +
          "frame=${prepared.frameWidth}x${prepared.frameHeight}, bitmap=${prepared.overlay.width}x${prepared.overlay.height}, " +
          "trim=$trimText, animated=${prepared.animated}",
      )
      val result =
        awaitExport(transformer, buildComposition(input, prepared, layout, bitmaps, trim), temp, onProgress)
      Log.i(TAG, "export done: ${result.width}x${result.height}, frames=${result.videoFrameCount}")
      return withContext(Dispatchers.IO) { save(temp, displayName, target) }
    } finally {
      // 没有导出在进行时 cancel() 是空操作
      transformer.cancel()
      temp.delete()
    }
  }

  /**
   * 准备阶段的数据：输入的竖直尺寸、输出帧尺寸、和输出帧等大的透明位图，
   * 以及布局里有没有跟随贴纸（animated）：有的话位图要到导出时逐帧重画，这里不画。
   */
  private class Prepared(
    val inputWidth: Int,
    val inputHeight: Int,
    val frameWidth: Int,
    val frameHeight: Int,
    val overlay: Bitmap,
    val animated: Boolean,
  )

  /** 读输入的竖直尺寸，建一张和输出帧等大的透明位图；贴纸都固定不动时直接把贴纸画在上面 */
  private fun prepare(input: Uri, layout: StickerLayout, bitmaps: Map<String, Bitmap>): Prepared {
    val (inputWidth, inputHeight) = readUprightSize(input)
    // 竖直长边超过 1920 时，把输出帧的长边缩到 1920，短边按比例取整；不缩放时保持输入尺寸不变
    val scale = min(1f, MAX_LONG_SIDE.toFloat() / max(inputWidth, inputHeight))
    var frameWidth = Math.round(inputWidth * scale)
    var frameHeight = Math.round(inputHeight * scale)
    if (scale < 1f) {
      // 缩放后的宽高各自向下取到偶数（比如 1080×2376 得到 872×1920）：
      // 奇数尺寸可能让部分机型的硬件编码器初始化失败，而 Media3 自己不做这个对齐。
      // Presentation 两个边都给定之后，输出就是给定的宽高，所以位图和输出帧仍然完全相等
      frameWidth = frameWidth / 2 * 2
      frameHeight = frameHeight / 2 * 2
    }
    // 软件位图（ARGB_8888）， OverlayEffect 直接拿它当贴图
    val overlay = Bitmap.createBitmap(frameWidth, frameHeight, Bitmap.Config.ARGB_8888)
    val animated = layout.stickers.any { it.follow != null }
    if (!animated) {
      StickerRenderer.draw(Canvas(overlay), layout.stickers, frameWidth.toFloat(), frameHeight.toFloat(), bitmaps)
    }
    return Prepared(inputWidth, inputHeight, frameWidth, frameHeight, overlay, animated)
  }

  /**
   * Presentation 排在最前面做缩放，OverlayEffect 排在后面贴图：
   * 位图和缩放之后的帧一样大，正好 1:1 叠上去。叠加设置保持默认，不设 scale 和 anchor。
   * 裁剪写在 MediaItem 上：Transformer 读素材时只经过保留的那一段，和缩放、贴图互不相干。
   */
  private fun buildComposition(
    input: Uri,
    prepared: Prepared,
    layout: StickerLayout,
    bitmaps: Map<String, Bitmap>,
    trim: TrimRange?,
  ): Composition {
    val mediaItem =
      if (trim == null) {
        MediaItem.fromUri(input)
      } else {
        MediaItem.Builder().setUri(input).setClippingConfiguration(trim.toClippingConfiguration()).build()
      }
    val videoEffects = mutableListOf<Effect>()
    if (prepared.frameWidth != prepared.inputWidth || prepared.frameHeight != prepared.inputHeight) {
      videoEffects +=
        Presentation.createForWidthAndHeight(
          prepared.frameWidth,
          prepared.frameHeight,
          Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP,
        )
    }
    // 没有跟随贴纸时位图是画好的，整段不变；有跟随贴纸时每一帧按时间重画
    val overlay =
      if (prepared.animated) {
        animatedOverlay(prepared, layout, bitmaps, trim)
      } else {
        BitmapOverlay.createStaticBitmapOverlay(prepared.overlay)
      }
    videoEffects += OverlayEffect(listOf(overlay))
    val edited =
      EditedMediaItem.Builder(mediaItem)
        .setEffects(Effects(emptyList(), videoEffects))
        .build()
    // HDR 输入转成 SDR 输出；SDR 输入不受这个设置影响
    val sequence = EditedMediaItemSequence.withAudioAndVideoFrom(listOf(edited))
    return Composition.Builder(sequence)
      .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
      .build()
  }

  /**
   * 有跟随贴纸时的叠加层：每一帧的时间由 Transformer 给出（微秒），换算成原视频时间之后解析出贴纸这一刻的位置。
   * 第一帧打一条日志，把两个时间都记下来：真机上核对成片里贴纸和脸对不对齐，靠的就是它。
   */
  private fun animatedOverlay(
    prepared: Prepared,
    layout: StickerLayout,
    bitmaps: Map<String, Bitmap>,
    trim: TrimRange?,
  ): AnimatedOverlay {
    var firstFrame = true
    return AnimatedOverlay(
      prepared.overlay,
      prepared.frameWidth,
      prepared.frameHeight,
      { presentationTimeUs ->
        val sourceTimeMs = FollowResolver.exportedSourceTimeMs(trim, presentationTimeUs)
        if (firstFrame) {
          firstFrame = false
          Log.i(TAG, "export overlay first frame: presentationTimeUs=$presentationTimeUs, sourceTimeMs=${sourceTimeMs}ms")
        }
        // 跟随贴纸的宽高分别按脸框算，不需要再用输出帧的宽高比换算
        FollowResolver.stickersAt(layout, sourceTimeMs)
      },
      bitmaps,
    )
  }

  /**
   * 导出用的叠加层：整帧透明位图，贴纸的位置变了才重画。
   * 没变就不碰位图，它的 generationId 不变，BitmapOverlay 也就不会把整帧重新上传，这一帧没有额外的开销。
   * 在效果的处理线程上被调用：传进来的布局和位图都是导出开始那一刻的快照，之后没人改。
   */
  private class AnimatedOverlay(
    private val overlay: Bitmap,
    private val frameWidth: Int,
    private val frameHeight: Int,
    private val stickersAt: (presentationTimeUs: Long) -> List<Sticker>,
    private val bitmaps: Map<String, Bitmap>,
  ) : BitmapOverlay() {

    /** 位图上现在画着的内容 */
    private var drawn: List<Sticker>? = null

    override fun getBitmap(presentationTimeUs: Long): Bitmap {
      val stickers = stickersAt(presentationTimeUs)
      if (stickers != drawn) {
        drawn = stickers
        val canvas = Canvas(overlay)
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        StickerRenderer.draw(canvas, stickers, frameWidth.toFloat(), frameHeight.toFloat(), bitmaps)
      }
      // 位图内容改过之后 generationId 会变，BitmapOverlay 靠它知道要重新上传
      return overlay
    }
  }

  /** 启动导出并等到结束，期间每 500ms 报一次进度（0..100；暂时拿不到进度时不报） */
  private suspend fun awaitExport(
    transformer: Transformer,
    composition: Composition,
    output: File,
    onProgress: (Int) -> Unit,
  ): ExportResult {
    val done = CompletableDeferred<ExportResult>()
    transformer.addListener(
      object : Transformer.Listener {
        override fun onCompleted(ignored: Composition, exportResult: ExportResult) {
          done.complete(exportResult)
        }

        override fun onError(ignored: Composition, exportResult: ExportResult, exportException: ExportException) {
          Log.e(TAG, "export failed, code=${exportException.errorCodeName}", exportException)
          done.completeExceptionally(ExportFailedException(messageFor(exportException.errorCode)))
        }
      }
    )
    output.parentFile?.mkdirs()
    try {
      transformer.start(composition, output.absolutePath)
    } catch (e: RuntimeException) {
      Log.e(TAG, "export start failed", e)
      throw ExportFailedException(R.string.export_failed)
    }
    val holder = ProgressHolder()
    while (true) {
      if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(holder.progress)
      withTimeoutOrNull(500) { done.await() }?.let { return it }
    }
  }

  /** 把临时文件变成成品 */
  private fun save(temp: File, displayName: String, target: Target): Uri =
    try {
      when (target) {
        Target.ToGallery -> MediaSaver.save(context, temp, displayName)
        is Target.ToFile -> {
          target.file.parentFile?.mkdirs()
          temp.copyTo(target.file, overwrite = true)
          Uri.fromFile(target.file)
        }
      }
    } catch (e: IOException) {
      Log.e(TAG, "save export failed", e)
      throw ExportFailedException(R.string.export_failed)
    }

  /**
   * 读竖直显示方向的尺寸。效果链里的帧已经是转正的，整帧位图要按这个尺寸建。
   * 旋转角元数据 Android 10 才公开，更早的系统解一帧出来量。
   */
  private fun readUprightSize(input: Uri): Pair<Int, Int> {
    val retriever = MediaMetadataRetriever()
    var width = 0
    var height = 0
    try {
      retriever.setDataSource(context, input)
      width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
      height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
      if (width > 0 && height > 0) {
        val rotation =
          if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
          } else {
            // -1 表示还不知道有没有转过
            -1
          }
        if (rotation == 90 || rotation == 270) {
          val swap = width
          width = height
          height = swap
        } else if (rotation < 0) {
          retriever.getFrameAtTime(-1)?.let { frame ->
            width = frame.width
            height = frame.height
            frame.recycle()
          }
        }
      }
    } catch (e: RuntimeException) {
      Log.e(TAG, "read video size failed", e)
    } finally {
      retriever.release()
    }
    if (width <= 0 || height <= 0) throw ExportFailedException(R.string.export_failed_unsupported)
    return width to height
  }

  /** 把导出错误码翻成给用户看的话 */
  private fun messageFor(errorCode: Int): Int =
    when (errorCode) {
      ExportException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
      ExportException.ERROR_CODE_DECODER_INIT_FAILED,
      ExportException.ERROR_CODE_DECODING_FAILED,
      ExportException.ERROR_CODE_ENCODER_INIT_FAILED,
      ExportException.ERROR_CODE_ENCODING_FORMAT_UNSUPPORTED -> R.string.export_failed_unsupported
      else -> R.string.export_failed
    }

  private companion object {
    /** 输出帧长边的上限：规避 4K 导出内存吃紧，贴纸位图也不至于太大 */
    const val MAX_LONG_SIDE = 1920
  }
}
