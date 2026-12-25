package com.blockface.app.ui.editor

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import com.blockface.app.BlockFaceApp
import com.blockface.app.R
import com.blockface.app.data.ThumbnailLoader
import com.blockface.app.model.FaceTrack
import com.blockface.app.model.Sticker
import com.blockface.app.model.TrimRange
import com.blockface.app.ui.common.StickerEditor
import com.blockface.app.ui.export.ExportFailedException
import com.blockface.app.ui.export.MediaSaver
import com.blockface.app.ui.export.VideoExporter
import com.blockface.app.ui.export.toClippingConfiguration
import com.blockface.app.vision.ScanFailure
import com.blockface.app.vision.ScanFailedException
import com.blockface.app.vision.VideoScanner
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

private const val TAG = "BLOCK_FACE"

/**
 * 编辑页的状态和操作：播放器 + 裁剪区间 + 贴纸布局 + 一键遮挡人脸 + 导出。
 * ViewModel 的作用域是 Fragment：旋转屏幕不重建（播放不中断），退出编辑页时才销毁、释放播放器。
 * 继承 AndroidViewModel 是为了直接用默认工厂构造，共享对象从 application as BlockFaceApp 取。
 */
class EditorViewModel(application: Application) : AndroidViewModel(application) {

  /** 导出时的界面状态 */
  sealed interface ExportUi {
    data object Idle : ExportUi

    /** percent 为 null 表示暂时拿不到百分比 */
    data class Running(val percent: Int?) : ExportUi

    /** location 是给用户看的位置，例如 Movies/blockFace/xxx.mp4 */
    data class Done(val uri: Uri, val location: String) : ExportUi

    data class Failed(val message: String) : ExportUi
  }

  /** 一键遮挡时的界面状态 */
  sealed interface CoverUi {
    data object Idle : CoverUi

    /** percent 为 null 表示暂时拿不到百分比 */
    data class Running(val percent: Int?) : CoverUi

    /** 一条要给用户看的消息，比如没有检测到脸。点「关闭」回到 Idle */
    data class Message(val text: String) : CoverUi
  }

  private val app get() = getApplication<BlockFaceApp>()
  private val exporter = VideoExporter(app)
  private val thumbnailLoader = ThumbnailLoader(app)
  private val scanner = VideoScanner(app)

  /** 贴纸布局、选中项、位图 */
  val stickers = StickerEditor(viewModelScope, app)

  /** 画面宽高比（宽 / 高）。播放器上报的 videoSize 已经是转正后的尺寸，直接用；拿到之前按 16:9 占位 */
  private val _videoAspectRatio = MutableStateFlow(16f / 9f)
  val videoAspectRatio: StateFlow<Float> = _videoAspectRatio.asStateFlow()

  /** 播放器有没有上报过画面尺寸。缩略图要知道真实的宽高比才能取，占位的 16:9 不算 */
  private var videoSizeKnown = false

  private val _isPlaying = MutableStateFlow(false)
  val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

  private val _playbackFailed = MutableStateFlow(false)
  val playbackFailed: StateFlow<Boolean> = _playbackFailed.asStateFlow()

  /** 裁剪区间。视频时长还不知道时是 null，这时不能裁 */
  private val _trim = MutableStateFlow<TrimRange?>(null)
  val trim: StateFlow<TrimRange?> = _trim.asStateFlow()

  /**
   * 播放器现在按哪个区间播。null 表示没设过裁剪，也就是整段。
   * 拖把手的过程中区间一直在变，播放器只在松手时才换到新区间，所以要和 [trim] 分开记。
   */
  private var appliedTrim: TrimRange? = null

  /** 时间轴上的缩略图，按时间先后排；没取到的那张是 null，还没开始取时是空列表 */
  private val _thumbnails = MutableStateFlow<List<Bitmap?>>(emptyList())
  val thumbnails: StateFlow<List<Bitmap?>> = _thumbnails.asStateFlow()
  private var thumbnailJob: Job? = null

  private val _export = MutableStateFlow<ExportUi>(ExportUi.Idle)
  val export: StateFlow<ExportUi> = _export.asStateFlow()
  private var exportJob: Job? = null

  private val _cover = MutableStateFlow<CoverUi>(CoverUi.Idle)
  val cover: StateFlow<CoverUi> = _cover.asStateFlow()
  private var scanJob: Job? = null

  /** 扫描结束后要不要恢复播放。扫描期间页面退到了后台的话，[pause] 会把它清掉，免得扫完声音在后台响 */
  private var resumeAfterScan = false

  private var player: ExoPlayer? = null

  /** 正在编辑的视频，导出时用 */
  private var videoUri: Uri? = null

  /** 拖播放头之前是不是在播放；null 表示没在拖 */
  private var wasPlayingBeforeScrub: Boolean? = null

  private val playerListener =
    object : Player.Listener {
      override fun onVideoSizeChanged(videoSize: VideoSize) {
        if (videoSize.width > 0 && videoSize.height > 0) {
          _videoAspectRatio.value = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
          videoSizeKnown = true
          loadThumbnails()
        }
      }

      override fun onPlaybackStateChanged(playbackState: Int) {
        // 准备好之后时长才有意义。区间只在第一次准备好时设成整段，之后以用户拖出来的为准
        if (playbackState == Player.STATE_READY && _trim.value == null) {
          _trim.value = TrimRange.whole(durationMs)
          loadThumbnails()
        }
      }

      override fun onIsPlayingChanged(isPlaying: Boolean) {
        _isPlaying.value = isPlaying
      }

      override fun onPlayerError(error: PlaybackException) {
        Log.e(TAG, "play video failed", error)
        _playbackFailed.value = true
      }
    }

  // ---------- 播放 ----------

  /** 取播放器：第一次调用时按 uri 创建并开始播放；之后（比如旋转后 View 重建）复用同一个 */
  fun player(uri: Uri): ExoPlayer {
    videoUri = uri
    player?.let { return it }
    return ExoPlayer.Builder(app)
      .build()
      .apply {
        // 保留区间反复播，方便来回看要裁的那一段
        repeatMode = Player.REPEAT_MODE_ONE
        setMediaItem(mediaItem(uri, null))
        addListener(playerListener)
        prepare()
        play()
      }
      .also { player = it }
  }

  /**
   * 给播放器的 MediaItem。trim 是整段时就不带裁剪配置，这时播放器和没有这个功能时一模一样。
   * 带上裁剪配置之后，播放器的 duration 和 currentPosition 都是区间内的时间，不是原视频的时间。
   */
  private fun mediaItem(uri: Uri, trim: TrimRange?): MediaItem {
    val builder = MediaItem.Builder().setUri(uri)
    if (trim != null && !trim.isWhole) builder.setClippingConfiguration(trim.toClippingConfiguration())
    return builder.build()
  }

  /** 播放 / 暂停；播完了再按就是从头重播 */
  fun togglePlayback() {
    val p = player ?: return
    if (p.playbackState == Player.STATE_ENDED) p.seekTo(0)
    if (p.isPlaying) p.pause() else p.play()
  }

  /**
   * 页面退到后台时调用：不让声音在后台继续播。
   * 扫描期间退到后台的话，扫完也不再恢复播放。
   */
  fun pause() {
    player?.pause()
    resumeAfterScan = false
  }

  val currentPositionMs: Long
    get() = player?.currentPosition ?: 0L

  /** 播放头在原视频里的位置。播放器报的是它正在播的那个区间内的时间，这里换算回原视频的时间 */
  val currentSourceTimeMs: Long
    get() = appliedTrim?.toSourceTime(currentPositionMs) ?: currentPositionMs

  /**
   * 时长还不知道时返回 0；带裁剪配置之后是保留区间的时长。
   * 换区间之后播放器要重新准备，这个空档里问不到时长，这时直接用区间的时长顶上，时间文本不会闪成 0:00。
   */
  val durationMs: Long
    get() = (player?.duration ?: 0L).takeIf { it > 0L } ?: _trim.value?.durationMs ?: 0L

  // ---------- 裁剪 ----------

  /** 把手拖动中：只记下区间，播放器还按旧区间播。每拖一下就重设播放器会一直卡在缓冲上 */
  fun setTrim(range: TrimRange) {
    _trim.value = range
  }

  /**
   * 把手松开：让播放器按新区间播，画面停在原来那一帧上（原来那一帧不在新区间里，就停在离它最近的边上）。
   * 用 setMediaItem 而不是 replaceMediaItem：Media3 1.11.1 的 replaceMediaItem 在新旧 MediaItem 的地址相同时
   * 会就地改写素材（ProgressiveMediaSource.canUpdateMediaItem 只比地址），不会给素材套上裁剪那一层，
   * 结果是第一次设裁剪时播放器其实还在播整段。setMediaItem 每次都按新的 MediaItem 重新建素材。
   */
  fun applyTrim() {
    val p = player ?: return
    val uri = videoUri ?: return
    val range = _trim.value ?: return
    if (range == appliedTrim) return
    // 换了区间之后播放器报的位置就是新区间内的时间了，所以先把当前画面记成原视频时间
    val sourceTimeMs = appliedTrim?.toSourceTime(p.currentPosition) ?: p.currentPosition
    p.setMediaItem(mediaItem(uri, range), range.toPosition(sourceTimeMs))
    appliedTrim = range
  }

  /** 拖播放头（原视频时间）：先暂停再定位，松手（[finishScrub]）时恢复成拖之前的状态 */
  fun scrubTo(sourceTimeMs: Long) {
    val p = player ?: return
    if (wasPlayingBeforeScrub == null) wasPlayingBeforeScrub = p.isPlaying
    p.pause()
    // 播放器只认它正在播的那个区间内的时间
    p.seekTo(appliedTrim?.toPosition(sourceTimeMs) ?: sourceTimeMs)
  }

  /** 播放头松开 */
  fun finishScrub() {
    val wasPlaying = wasPlayingBeforeScrub ?: return
    wasPlayingBeforeScrub = null
    if (wasPlaying) player?.play()
  }

  /**
   * 取缩略图。要等时长和画面宽高比都知道，两者到的先后不固定，所以两处都试着起一次；只会起一个任务。
   * 任务跑在 viewModelScope 里，离开页面时自动取消。
   */
  private fun loadThumbnails() {
    val uri = videoUri ?: return
    val duration = durationMs
    if (thumbnailJob != null || duration <= 0L || !videoSizeKnown) return
    _thumbnails.value = List(ThumbnailLoader.COUNT) { null }
    thumbnailJob =
      viewModelScope.launch {
        thumbnailLoader.load(uri, duration, _videoAspectRatio.value).collect { (index, bitmap) ->
          _thumbnails.value = _thumbnails.value.toMutableList().also { it[index] = bitmap }
        }
      }
  }

  // ---------- 一键遮挡人脸 ----------

  /**
   * 一键遮挡，用 imagePath 这张贴纸（内置贴纸或已经复制进贴纸目录的自定义图）。
   * 这个视频已经扫描过（布局里有轨迹）就不重扫，直接按现有轨迹重新配贴纸：换一张贴纸、或者删掉几张之后想恢复，都用得上。
   * 没扫描过就扫一遍，扫完每条轨迹配一张。
   * 扫描要解码整段视频，所以期间暂停预览，别让两个解码器抢资源；扫完恢复成点按钮之前的状态。
   * 任务跑在 viewModelScope 里：离开页面自动取消，检测器由 VideoScanner 关掉，布局不变。
   */
  fun coverFaces(imagePath: String) {
    val layout = stickers.layout.value
    if (layout.tracks.isNotEmpty()) {
      viewModelScope.launch { applyTracks(layout.tracks, imagePath) }
      return
    }
    // 扫的是整段原视频，所以要真实的时长和画面宽高比，播放器带了裁剪配置之后报的时长只是保留区间的。
    // 视频还没准备好（时长、画面尺寸还不知道）时什么都不做
    val durationMs = _trim.value?.sourceDurationMs ?: return
    if (!videoSizeKnown) return
    val uri = videoUri ?: return
    resumeAfterScan = player?.isPlaying == true
    player?.pause()
    _cover.value = CoverUi.Running(null)
    Log.i(TAG, "face scan start: duration=${durationMs}ms, aspectRatio=${_videoAspectRatio.value}")
    scanJob =
      viewModelScope.launch {
        try {
          val tracks = scanner.scan(uri, durationMs, _videoAspectRatio.value) { percent ->
            _cover.value = CoverUi.Running(percent)
          }
          if (tracks.isEmpty()) {
            _cover.value = CoverUi.Message(app.getString(R.string.face_scan_no_faces))
          } else {
            applyTracks(tracks, imagePath)
          }
        } catch (e: ScanFailedException) {
          _cover.value = CoverUi.Message(app.getString(messageFor(e.failure)))
        } finally {
          // 取消的时候也会走到这里：扫描中暂停的播放恢复原状，布局没有任何改动
          if (resumeAfterScan) player?.play()
          resumeAfterScan = false
        }
      }
  }

  /** 取消扫描。协程被取消后 VideoScanner 会自己关掉检测器 */
  fun cancelScan() {
    scanJob?.cancel()
    _cover.value = CoverUi.Idle
  }

  /** 关掉扫描给出的消息 */
  fun dismissCover() {
    _cover.value = CoverUi.Idle
  }

  /**
   * 用相册里的图遮挡人脸：每条脸都要贴同一张图，先把它复制进贴纸目录，再拿它走 [coverFaces]。
   * 视频还没准备好（选图的时候页面刚好退到了后台）的话什么都不发生。
   */
  fun coverFaces(image: Uri) {
    viewModelScope.launch { stickers.copyIn(image)?.let { coverFaces(it) } }
  }

  /** 把轨迹存进布局，每条轨迹配一张选中的贴纸。有脸因为贴纸满了没配上时，告诉用户 */
  private suspend fun applyTracks(tracks: List<FaceTrack>, imagePath: String) {
    val skipped = stickers.followTracks(tracks, imagePath)
    _cover.value =
      if (skipped > 0) {
        CoverUi.Message(app.getString(R.string.face_scan_some_skipped, Sticker.MAX_COUNT, skipped))
      } else {
        CoverUi.Idle
      }
  }

  /** 扫描失败的原因翻成给用户看的话 */
  private fun messageFor(failure: ScanFailure): Int =
    when (failure) {
      ScanFailure.FRAMES_UNAVAILABLE -> R.string.face_scan_frames_failed
      ScanFailure.DETECTOR_FAILED -> R.string.face_scan_detector_failed
    }

  // ---------- 导出 ----------

  /**
   * 导出。用的是点击这一刻的贴纸布局（连同轨迹）、位图和裁剪区间。
   * 导出任务跑在 viewModelScope 里：用户离开编辑页时 ViewModel 被清理，任务自动取消，临时文件由 VideoExporter 删掉。
   */
  fun export() {
    if (exportJob?.isActive == true) return
    val videoUri = videoUri ?: return
    val layout = stickers.layout.value
    val bitmaps = stickers.bitmaps.value
    // 区间还是整段时不裁，导出和没有这个功能时一模一样
    val trim = _trim.value?.takeUnless { it.isWhole }
    val displayName = MediaSaver.newDisplayName()
    // 导出要再解码一遍视频，先停掉预览，别让两个解码器抢资源
    player?.pause()
    _export.value = ExportUi.Running(null)
    exportJob =
      viewModelScope.launch {
        try {
          val uri =
            exporter.export(videoUri, displayName, layout, bitmaps, VideoExporter.Target.ToGallery, trim) { percent ->
              _export.value = ExportUi.Running(percent)
            }
          _export.value = ExportUi.Done(uri, MediaSaver.location(displayName))
        } catch (e: ExportFailedException) {
          _export.value = ExportUi.Failed(app.getString(e.messageRes))
        }
      }
  }

  /** 取消导出。协程被取消后 VideoExporter 会自己停掉任务、删掉临时文件 */
  fun cancelExport() {
    exportJob?.cancel()
    _export.value = ExportUi.Idle
  }

  /** 关掉导出结果 */
  fun dismissExport() {
    _export.value = ExportUi.Idle
  }

  override fun onCleared() {
    scanJob?.cancel()
    exportJob?.cancel()
    player?.release()
    player = null
    super.onCleared()
  }
}
