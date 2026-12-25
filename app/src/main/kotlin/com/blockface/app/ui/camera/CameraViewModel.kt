package com.blockface.app.ui.camera

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PorterDuff
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.util.Rational
import android.util.Size
import android.view.Surface
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.camera.core.CameraEffect
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.MirrorMode
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ViewPort
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.effects.Frame
import androidx.camera.effects.OverlayEffect
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.PendingRecording
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.viewModelScope
import com.blockface.app.BlockFaceApp
import com.blockface.app.R
import com.blockface.app.geometry.AnalysisMapping
import com.blockface.app.geometry.FollowResolver
import com.blockface.app.geometry.FrameTransform
import com.blockface.app.model.FaceSample
import com.blockface.app.model.Sticker
import com.blockface.app.model.StickerLayout
import com.blockface.app.render.StickerBitmaps
import com.blockface.app.render.StickerRenderer
import com.blockface.app.ui.common.StickerEditor
import com.blockface.app.ui.export.ExportFailedException
import com.blockface.app.ui.export.MediaSaver
import com.blockface.app.ui.export.VideoExporter
import com.blockface.app.vision.DetectedFace
import com.blockface.app.vision.LiveFaceBitmap
import com.blockface.app.vision.LiveFaceSession
import com.blockface.app.vision.MlKitFaceDetector
import com.blockface.app.vision.ScanFailure
import com.blockface.app.vision.ScanFailedException
import com.blockface.app.vision.VideoScanner
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "BLOCK_FACE"

/**
 * 相机页：预览 + 贴纸层 + 录制，贴纸直接进成片。
 *
 * 贴纸进成片有两条路：
 * - 主路径「实时效果」：OverlayEffect 只作用于录制流，每帧把贴纸画进视频；预览上的贴纸由贴纸层画。
 * - 回退路径「录后补画」：不挂效果，录到缓存目录，录完用 VideoExporter 补画贴纸再存成成品。
 *
 * 改走录后补画的情况：
 * - 带效果的分组绑定失败（同步抛异常）；
 * - 效果的 GL 线程上出了没被接住的异常，或者绘制回调出错；
 * - 上一次进程在实时效果刚启动时没了（绑定后 5 秒内，或者带效果录制还没出满 10 帧；原生崩溃，或者在别的线程上
 *   崩了，这里接不住），下次启动直接走录后补画；
 * - 调试开关强制回退。
 * 除了调试开关，其余几种都会记在 SharedPreferences 里，下次进相机页也不再试实时效果。
 *
 * ViewModel 的作用域是 Fragment，写法同编辑页。
 */
class CameraViewModel(application: Application) : AndroidViewModel(application) {

  /** 录后补画的处理状态。percent 为 null 表示暂时拿不到百分比 */
  data class Processing(val percent: Int?)

  /**
   * 相机页的「遮挡人脸」：选中了哪张贴纸（位图加载好之后才置 enabled）。
   * template 是给 FollowResolver.coverStickers 用的贴纸模板，只取 imagePath 和图片宽高。
   */
  data class Cover(
    val enabled: Boolean = false,
    val imagePath: String? = null,
    val bitmap: Bitmap? = null,
    val imageWidth: Int = 0,
    val imageHeight: Int = 0,
  ) {
    val template: Sticker?
      get() =
        if (enabled && imagePath != null && bitmap != null && imageWidth > 0 && imageHeight > 0) {
          Sticker(COVER_TEMPLATE_ID, imagePath, imageWidth, imageHeight, 0.5f, 0.5f, 0.3f, 0f)
        } else {
          null
        }
  }

  // ---------- 状态 ----------

  private val _processing = MutableStateFlow<Processing?>(null)

  /** 不为 null 表示正在做录后补画 */
  val processing: StateFlow<Processing?> = _processing.asStateFlow()

  private val _recording = MutableStateFlow(false)
  val recording: StateFlow<Boolean> = _recording.asStateFlow()

  /** 已录秒数，录制期间每秒更新一次，页面上的录制提示显示它 */
  private val _recordedSeconds = MutableStateFlow(0L)
  val recordedSeconds: StateFlow<Long> = _recordedSeconds.asStateFlow()

  private val _cover = MutableStateFlow(Cover())

  /** 遮挡人脸的开关和选中的贴纸 */
  val cover: StateFlow<Cover> = _cover.asStateFlow()

  /** 实时检测到的脸（ViewPort 归一化坐标），给预览贴纸层用 */
  private val _liveFaces = MutableStateFlow<List<FaceSample>>(emptyList())
  val liveFaces: StateFlow<List<FaceSample>> = _liveFaces.asStateFlow()

  /** 遮挡人脸只能走录后补画（实时效果不可用）时为 true */
  private val _coverFallback = MutableStateFlow(false)
  val coverFallback: StateFlow<Boolean> = _coverFallback.asStateFlow()

  /** 是不是前置摄像头 */
  private val _front = MutableStateFlow(false)
  val front: StateFlow<Boolean> = _front.asStateFlow()

  /** 贴纸层要不要左右镜像 */
  private val _mirrorX = MutableStateFlow(false)
  val mirrorX: StateFlow<Boolean> = _mirrorX.asStateFlow()

  /** 画面框的宽高比（宽 / 高）。默认 9:16，绑定后按预览流的实际裁切区域更新 */
  private val _aspectRatio = MutableStateFlow(9f / 16f)
  val aspectRatio: StateFlow<Float> = _aspectRatio.asStateFlow()

  // 每发一次就是要（重新）绑定相机。绑定需要页面的 LifecycleOwner 和 PreviewView，只有页面存活时才有，
  // 所以 ViewModel 只发请求，由页面来调 bind()。页面回到前台、权限到了、切换摄像头、效果回退都会发
  private val _bindRequests = MutableSharedFlow<Unit>(replay = 1)
  val bindRequests: SharedFlow<Unit> = _bindRequests.asSharedFlow()

  private val app get() = getApplication<BlockFaceApp>()

  val stickers = StickerEditor(viewModelScope, app)
  private val exporter = VideoExporter(app)
  private val scanner = VideoScanner(app)

  // ---------- 相机对象 ----------

  private var provider: ProcessCameraProvider? = null
  @Volatile private var overlayEffect: OverlayEffect? = null

  /** 实时遮挡人脸的分析用例和后台线程。只在开了遮挡人脸、并且实时效果可用时挂上 */
  private var analysis: ImageAnalysis? = null
  private var liveAnalyzer: LiveFaceAnalyzer? = null
  private val liveSession = LiveFaceSession()
  private val analysisExecutor: ExecutorService =
    Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "blockFaceFaceAnalysis").apply { isDaemon = true } }

  /** 交给叠加层线程的遮挡贴纸模板（帧里按每张脸摆一张）。关掉遮挡人脸时是 null */
  @Volatile private var liveCoverTemplate: Sticker? = null

  /** 当前绑定里实时效果有没有挂上遮挡人脸的分析流（录完就是成片）；没有就是走录后补画 */
  private var liveCoverBound = false

  /** 录制途中实时检测失败：录完别直接当成品，走录后补画把整段重扫一遍 */
  private var liveCoverFailedDuringRecording = false

  /** 正在录制（从收到 Start 到 Finalize）。只有这时才按时间戳放行效果的帧：预览时 VIDEO_CAPTURE 流还没有帧缓冲 */
  @Volatile private var recordingActive = false

  /** 实时检测的诊断数：分析帧数、其中检测到脸的帧数、叠加层查到精确帧/退到停留的各多少帧，以及检测平均耗时 */
  private val analysisFrames = AtomicInteger()
  private val detectedFrames = AtomicInteger()
  private val exactFrames = AtomicInteger()
  private val fallbackFrames = AtomicInteger()
  private val missingFrames = AtomicInteger()

  /** 开着遮挡、画了贴纸，并且带了余量的录制帧数。脸在动或者检测结果晚到就会有（见 LiveFaceSession.staleSlack），站着不动时是 0 */
  private val grownFrames = AtomicInteger()

  /** 带余量的那些帧里，余量最大是多少（存成千分比：700 = 多放大 70%） */
  private val maxSlack = AtomicInteger()

  private val analysisDone = AtomicInteger()
  private val detectNanos = java.util.concurrent.atomic.AtomicLong()
  private val detectCount = AtomicInteger()

  /** 开了遮挡人脸、但第一张脸还没检测到时，点了录制先等一小会儿再真正开始（避免片头几帧没有贴纸） */
  private var pendingStartJob: Job? = null

  /**
   * 实时效果的 GL 线程。CameraX 的 camera-effects 源码里没有任何 try/catch：GL 初始化、每帧的绘制回调、
   * 渲染都跑在这条线程上，任何异常都会成为未捕获异常，直接让进程退出。CameraX core 对效果的包装层
   * 只接 ProcessingException，所以传给 OverlayEffect 的 errorListener 对其余异常无效。
   * 因此这里自己兜底：线程上装未捕获异常处理器，出异常就回退到录后补画。
   * ViewModel 存活期间只有这一条线程，不跟着效果重建。
   */
  private var glThread: HandlerThread? = null

  private var activeRecording: Recording? = null

  /** 已录秒数的计时器。录制结束它自己会停；记着它是为了重新开始录制时先停掉上一个 */
  private var recordTick: Job? = null

  /** 绑定后 5 秒清保险标记的任务，见 disarmLater()。记着它是为了该取消的时候能取消 */
  private var disarmJob: Job? = null

  /** 本次绑定带没带实时效果 */
  private var liveEffect = false

  /** 当前绑在哪个页面的生命周期上，用来判断要不要重新绑定。页面的 View 重建后它会换人 */
  private var boundOwner: LifecycleOwner? = null

  /** 为 true 表示下一次 bind() 必须重新绑定（比如切换了摄像头），不做「已经是这个状态就跳过」的判断 */
  private var forceRebind = true

  private val prefs = app.getSharedPreferences(PREFS_CAMERA, Context.MODE_PRIVATE)

  /**
   * 实时效果出过问题，或者调试开关强制回退：之后都不再带效果，改走录后补画。
   * 这个状态会存下来，下次进相机页也不再试。
   */
  private var effectBroken = DEBUG_FORCE_FALLBACK || processDiedDuringLiveEffect()

  private var loggedFirstFrame = false
  private var processJob: Job? = null
  private var aspectJob: Job? = null

  /** 上一帧有没有贴纸。没有贴纸时不用碰效果的画布 */
  private var frameHadStickers = false

  /** 效果连续出了多少帧，用来判断它是不是好的 */
  private var healthyFrames = 0

  /** 停止录制那一刻的贴纸布局和位图，录后补画用 */
  private var snapshotLayout: StickerLayout? = null
  private var snapshotBitmaps: Map<String, Bitmap>? = null
  private var snapshotCover: Cover? = null

  // 绘制在效果的线程上执行，只做绘制：布局和位图通过这两个 volatile 引用交给它，每帧取最新的
  @Volatile private var frameStickers: List<Sticker> = emptyList()
  @Volatile private var frameBitmaps: Map<String, Bitmap> = emptyMap()

  private val mainExecutor = ContextCompat.getMainExecutor(app)
  private val mainHandler = Handler(Looper.getMainLooper())

  // Android 13 及以上：把预览的镜像关掉，前置预览就和成片一致。更早的系统上这个设置是空操作
  private val preview: Preview =
    Preview.Builder()
      .setResolutionSelector(
        ResolutionSelector.Builder()
          .setAspectRatioStrategy(AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY)
          .build()
      )
      .apply {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) setMirrorMode(MirrorMode.MIRROR_MODE_OFF)
      }
      .build()

  // 优先 FHD，不支持就退到相邻的档位。成片不镜像：VideoCapture 的 MirrorMode 默认就是 OFF
  private val videoCapture: VideoCapture<Recorder> =
    VideoCapture.Builder(
        Recorder.Builder()
          .setQualitySelector(
            QualitySelector.from(Quality.FHD, FallbackStrategy.lowerQualityOrHigherThan(Quality.FHD))
          )
          .build()
      )
      .build()

  init {
    Log.i(TAG, "camera page created: fallback=$effectBroken, api=${Build.VERSION.SDK_INT}")
    // 进入页面时恢复上次保存的贴纸布局；文件损坏时 LayoutStore 回到空布局
    stickers.restore(app.cameraLayoutStore.load())
    saveLayoutDebounced()
    // 上次录完没来得及补画的中间文件已经没用了（比如录完就离开了页面），清掉免得占空间
    recordDir().listFiles()?.forEach { it.delete() }
    // 布局、位图或遮挡贴纸一变就更新给效果线程的引用，实时效果每一帧都用最新的
    viewModelScope.launch {
      combine(stickers.layout, stickers.bitmaps, _cover) { layout, bitmaps, cover ->
        Triple(layout.stickers, bitmaps, cover)
      }.collect { (stickersForFrame, bitmapsForFrame, cover) ->
        frameStickers = stickersForFrame
        val template = cover.template
        liveCoverTemplate = template
        // 遮挡贴纸的位图也交给叠加层，和固定贴纸一起画
        frameBitmaps =
          if (template != null && cover.bitmap != null) bitmapsForFrame + (cover.imagePath!! to cover.bitmap)
          else bitmapsForFrame
      }
    }
    val future = ProcessCameraProvider.getInstance(app)
    future.addListener(
      {
        provider = runCatching { future.get() }.getOrNull()
        if (provider == null) Log.e(TAG, "get ProcessCameraProvider failed") else Log.i(TAG, "camera provider ready")
        // provider 到位之前页面可能已经请求过绑定了，这里再请求一次
        requestBind()
      },
      mainExecutor,
    )
  }

  /**
   * 上一次进程是不是在实时效果刚开始运行时死掉的。
   * 绑定效果之前会先落下 KEY_LIVE_EFFECT_RUNNING；如果进程在它被清掉之前就没了（原生崩溃，或者在别的线程上崩了，
   * 这里的兜底接不住），下次启动就会读到它，直接改走录后补画，免得每次进相机页都退出。
   * 不录的话，绑定 5 秒后它会自动清掉（见 disarmLater()），所以被记下的只有绑定后的头几秒和录制刚开始的那几帧。
   */
  private fun processDiedDuringLiveEffect(): Boolean {
    // 之前已经判定过这台机器上实时效果有问题：以后进相机页都直接走录后补画
    if (prefs.getBoolean(KEY_EFFECT_BROKEN, false)) {
      Log.w(TAG, "live effect is marked broken; fall back to post-processing")
      return true
    }
    if (!prefs.getBoolean(KEY_LIVE_EFFECT_RUNNING, false)) return false
    Log.e(TAG, "the process died while the live effect was running; fall back to post-processing")
    prefs.edit().putBoolean(KEY_EFFECT_BROKEN, true).remove(KEY_LIVE_EFFECT_RUNNING).apply()
    return true
  }

  /** 实时效果出了问题：这次和以后都不再用它 */
  private fun markEffectBroken() {
    effectBroken = true
    prefs.edit().putBoolean(KEY_EFFECT_BROKEN, true).remove(KEY_LIVE_EFFECT_RUNNING).apply()
  }

  /** 贴纸布局持久化：跳过恢复出来的那一份，之后每次变化 500ms 防抖后写入文件 */
  @OptIn(FlowPreview::class)
  private fun saveLayoutDebounced() =
    viewModelScope.launch {
      stickers.layout.drop(1).debounce(500).collect { app.cameraLayoutStore.save(it) }
    }

  /** 请求（重新）绑定相机。页面收到后调 bind() */
  fun requestBind() {
    _bindRequests.tryEmit(Unit)
  }

  /**
   * 把相机绑定到页面的生命周期上，页面离开时自动解绑。相机权限没给时什么都不做。
   * ViewPort 取屏幕上看到的画面（竖屏是 9:16）：预览和录制按同一个区域裁切，两边看到的范围一致。
   * 已经是想要的状态时会跳过；绑定过程中抛出的异常都会接住，不让页面退出。
   */
  fun bind(owner: LifecycleOwner, previewView: PreviewView) {
    val cameraProvider = provider ?: return
    if (ContextCompat.checkSelfPermission(app, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
      return
    }
    preview.setSurfaceProvider(previewView.surfaceProvider)
    val wantEffect = !effectBroken
    val coverEnabled = _cover.value.enabled
    // 遮挡人脸要实时跟脸再烧进成片，需要多挂一路 ImageAnalysis 并让效果把帧按住等检测结果（queueDepth=1）
    val wantLiveCover = wantEffect && coverEnabled
    // 已经是想要的状态就不用重复绑定。CameraX 会跟着页面生命周期自己开关相机，回到前台不需要重绑；
    // 重复绑定会让相机关了再开，画面闪一下。
    if (
      !forceRebind &&
        boundOwner === owner &&
        liveEffect == wantEffect &&
        liveCoverBound == wantLiveCover &&
        cameraProvider.isBound(videoCapture)
    ) {
      return
    }
    forceRebind = false
    val selector = if (_front.value) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
    try {
      // 顺序不能反：先解绑上一次的分组，再关它的效果。效果在还绑着的时候被关，会触发它的错误回调
      cameraProvider.unbindAll()
      closeEffect()
      closeAnalysis()
      // 首帧日志每次绑定都打一份，前后摄各留一条
      loggedFirstFrame = false
      frameHadStickers = false
      healthyFrames = 0
      analysisFrames.set(0)
      detectedFrames.set(0)
      exactFrames.set(0)
      fallbackFrames.set(0)
      missingFrames.set(0)
      grownFrames.set(0)
      maxSlack.set(0)
      analysisDone.set(0)
      detectNanos.set(0)
      detectCount.set(0)
      var effect =
        if (wantEffect) {
          createOverlayEffect(if (coverEnabled) LIVE_EFFECT_QUEUE_DEPTH else 0)
        } else {
          null
        }
      // 效果创建失败时 effectBroken 已经置上，就不挂分析流了，直接走录后补画
      var analysisUseCase: ImageAnalysis? = null
      if (coverEnabled && effect != null) {
        val useCase = buildImageAnalysis()
        val analyzer = LiveFaceAnalyzer()
        useCase.setAnalyzer(analysisExecutor, analyzer)
        analysis = useCase
        liveAnalyzer = analyzer
        analysisUseCase = useCase
      }
      // ViewPort 描述的是「屏幕上看到的画面」：宽高比是屏幕上的宽比高，旋转量是屏幕的旋转量
      // （CameraX 自己的 PreviewView.getViewPort() 就是这么构造的）。竖屏手机上就是竖向的 9:16。
      // 之前写成 16:9 加 ROTATION_0，在竖屏手机上被解释成「竖向画面中间的一条横向宽带」：
      // 预览变成一条横带，录出来也是横的 1080x608（Android 14 真机实测）。
      // PreviewView 自己算的最准；它还没布局好（宽高为 0）时先按 9:16 占位
      val viewPort =
        previewView.viewPort
          ?: ViewPort.Builder(Rational(9, 16), previewView.display?.rotation ?: Surface.ROTATION_0).build()
      Log.i(
        TAG,
        "bind: front=${_front.value}, withEffect=${effect != null}, withAnalysis=${analysisUseCase != null}, " +
          "cover=$coverEnabled, viewPort=${viewPort.aspectRatio}, rotation=${viewPort.rotation}",
      )
      try {
        // 如果效果把进程带崩，这个标记会留到下次启动，见 processDiedDuringLiveEffect
        if (effect != null) armLiveEffect()
        cameraProvider.bindToLifecycle(owner, selector, buildGroup(viewPort, effect, analysisUseCase))
      } catch (e: Exception) {
        if (effect == null) throw e
        // 带效果（或它带的分析流）的分组绑定不了：关掉效果和分析，用不带效果的预览+录制重新绑定，走录后补画。
        // 这是同步抛出来的异常，不是进程崩溃，所以不算「效果运行中死掉」
        Log.e(TAG, "bind with effect failed, fall back to post-processing", e)
        markEffectBroken()
        cameraProvider.unbindAll()
        closeEffect()
        closeAnalysis()
        effect = null
        analysisUseCase = null
        cameraProvider.bindToLifecycle(owner, selector, buildGroup(viewPort, null, null))
      }
      boundOwner = owner
      liveEffect = effect != null
      liveCoverBound = liveEffect && analysisUseCase != null
      if (liveEffect) {
        disarmLater()
        logAnalysisInfo(analysisUseCase)
      }
      updateMirrorX()
      updateCoverFallback()
      Log.i(
        TAG,
        "bound: front=${_front.value}, liveEffect=$liveEffect, liveCover=$liveCoverBound, " +
          "analysis=${analysisUseCase != null}, fallback=$effectBroken, api=${Build.VERSION.SDK_INT}",
      )
      watchAspectRatio()
    } catch (e: Exception) {
      // 绑定过程中抛出来的异常都接住：相机用不了就提示一下，不让页面退出
      Log.e(TAG, "bind camera failed", e)
      toast(R.string.camera_error_bind)
    }
  }

  /**
   * 预览 + 录制 +（可选）人脸分析，带实时效果时再挂上效果。
   * 预览和录制按 ViewPort 裁切；分析流也挂在同一个分组里，按同一个 ViewPort 裁切，归一化坐标才能对得上。
   */
  private fun buildGroup(viewPort: ViewPort, effect: OverlayEffect?, analysisUseCase: ImageAnalysis?): UseCaseGroup =
    UseCaseGroup.Builder()
      .setViewPort(viewPort)
      .addUseCase(preview)
      .addUseCase(videoCapture)
      .apply {
        if (analysisUseCase != null) addUseCase(analysisUseCase)
        if (effect != null) addEffect(effect)
      }
      .build()

  /** 实时跟脸的分析流：640×480（没有就取最接近的档位），只留最新一帧，不镜像（和录制流的坐标一致） */
  private fun buildImageAnalysis(): ImageAnalysis =
    ImageAnalysis.Builder()
      .setResolutionSelector(
        ResolutionSelector.Builder()
          .setResolutionStrategy(
            ResolutionStrategy(Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
          )
          .build()
      )
      .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
      .build()

  /** 停掉分析流并关掉它持有的检测器；检测器在分析线程上关，不会和正在跑的检测撞上 */
  private fun closeAnalysis() {
    analysis?.clearAnalyzer()
    analysis = null
    liveAnalyzer?.requestClose()
    liveAnalyzer = null
    liveSession.clear()
    _liveFaces.value = emptyList()
  }

  /** 绑上分析流后等它的分辨率出来，记一条日志方便真机上核对裁切和旋转 */
  private fun logAnalysisInfo(useCase: ImageAnalysis?) {
    if (useCase == null) return
    viewModelScope.launch {
      repeat(30) {
        val info = useCase.resolutionInfo
        if (info != null) {
          Log.i(TAG, "analysis: ${info.resolution}, crop=${info.cropRect}, rotation=${info.rotationDegrees}")
          return@launch
        }
        delay(100)
      }
    }
  }

  /**
   * 实时检测一帧的 Analyzer。所有异常都在这里接住（分析线程上抛出去会让这条线程退出），
   * 出错就通知主线程：没在录制就立刻回退到录后补画；正在录制就记下，录完把文件重扫一遍再导出。
   */
  private inner class LiveFaceAnalyzer : ImageAnalysis.Analyzer {
    private var detector: MlKitFaceDetector? = null
    private var closed = false
    private var failed = false
    private var loggedFirst = false
    private var loggedFirstFace = false

    override fun analyze(image: ImageProxy) {
      try {
        if (closed) return
        val timestamp = image.imageInfo.timestamp
        analysisFrames.incrementAndGet()
        if (failed) return
        val rotation = image.imageInfo.rotationDegrees
        val crop = image.cropRect
        if (!loggedFirst) {
          loggedFirst = true
          Log.i(
            TAG,
            "live face analysis: size=${image.width}x${image.height}, crop=$crop, rotation=$rotation, t=$timestamp",
          )
        }
        val det =
          detector
            ?: try {
              // 实时检测不开 tracking：这台手机上 enableTracking 对极暗的帧会报假脸
              MlKitFaceDetector(enableTracking = false).also { detector = it }
            } catch (t: Throwable) {
              fail(t)
              return
            }
        val convertStart = SystemClock.elapsedRealtimeNanos()
        // ML Kit 统一吃转正后的 Bitmap（见 MlKitFaceDetector.detectBlocking）：先转正整帧，再按 cropRect 换到 ViewPort 坐标
        val source = image.toBitmap()
        val upright =
          try {
            LiveFaceBitmap.upright(source, rotation)
          } finally {
            source.recycle()
          }
        val raw =
          try {
            det.detectBlocking(upright)
          } finally {
            upright.recycle()
          }
        detectNanos.addAndGet(SystemClock.elapsedRealtimeNanos() - convertStart)
        detectCount.incrementAndGet()
        // 检测如果比流间交付还快（正常要 40ms 以上，这里只防以后变快），先等够一点再按时间戳放行，
        // 免得分析帧比同时间戳的录制帧先到，把队列里更早的录制帧挤掉
        if (recordingActive) {
          val tookMs = (SystemClock.elapsedRealtimeNanos() - convertStart) / 1_000_000
          if (tookMs < MIN_DETECT_TO_DRAW_MS) {
            try {
              Thread.sleep(MIN_DETECT_TO_DRAW_MS - tookMs)
            } catch (_: InterruptedException) {
              // 被中断就照常往下走，不当作检测失败
            }
          }
        }
        val mapped =
          raw.mapNotNull { face ->
            val box =
              AnalysisMapping.toViewport(
                face.cx,
                face.cy,
                face.w,
                face.h,
                face.roll,
                image.width,
                image.height,
                crop.left,
                crop.top,
                crop.width(),
                crop.height(),
                rotation,
              )
            // 分析帧比录制画面宽，裁切线外的脸不要
            if (box.cx < -0.5f || box.cx > 1.5f || box.cy < -0.5f || box.cy > 1.5f) {
              null
            } else {
              // 轮廓以脸框为单位，脸框换到 ViewPort 坐标之后它原样能用
              DetectedFace(face.trackingId, box.cx, box.cy, box.w, box.h, box.roll, face.outline)
            }
          }
        if (mapped.isNotEmpty()) {
          detectedFrames.incrementAndGet()
          if (!loggedFirstFace) {
            loggedFirstFace = true
            val f = mapped.first()
            Log.i(
              TAG,
              "live face first: t=$timestamp, cx=${f.cx}, cy=${f.cy}, w=${f.w}, h=${f.h}, faces=${mapped.size}",
            )
          }
        }
        val active = liveSession.onDetected(timestamp, mapped)
        _liveFaces.value = active
        analysisDone.incrementAndGet()
        // 按这一帧的时间戳放行录制的对应帧；队列里没有（已经自动放行）时会返回失败，不影响画面。
        // 只在录制中调：预览时 VIDEO_CAPTURE 的帧缓冲还没建，提前调会在效果线程上抛空指针
        if (recordingActive) {
          overlayEffect?.let { effect ->
            try {
              effect.drawFrameAsync(timestamp)
            } catch (t: Throwable) {
              Log.w(TAG, "drawFrameAsync($timestamp) failed", t)
            }
          }
        }
      } catch (t: Throwable) {
        fail(t)
      } finally {
        runCatching { image.close() }
      }
    }

    private fun fail(t: Throwable) {
      if (failed) return
      failed = true
      // 出错只报一次，后面的帧直接关掉
      Log.e(TAG, "live face detect failed", t)
      mainHandler.post { if (liveAnalyzer === this) onLiveDetectionFailed() }
    }

    fun requestClose() {
      closed = true
      val d = detector
      detector = null
      if (d != null) {
        analysisExecutor.execute { runCatching { d.close() } }
      }
    }
  }

  /** 实时检测出错。没在录制就立刻回退；在录制中记下来，录完走录后补画 */
  private fun onLiveDetectionFailed() {
    if (activeRecording != null) {
      liveCoverFailedDuringRecording = true
      Log.w(TAG, "live face detection failed while recording; will post-process when it stops")
      return
    }
    if (overlayEffect != null || liveCoverBound) {
      Log.w(TAG, "live face detection failed; fall back to post-processing")
      markEffectBroken()
      closeEffect()
      closeAnalysis()
      requestBind()
    }
  }

  /**
   * 取 GL 线程的 Handler。线程没有，或者已经因为异常退出了，就重新起一条。
   * 这条线程上没被接住的异常本来会让进程退出：装上处理器，记下完整的堆栈，回到主线程做回退。
   * 处理器返回后这条线程就结束了，下次用到时会重新起一条。
   */
  private fun glHandler(): Handler {
    var thread = glThread
    if (thread == null || !thread.isAlive) {
      thread = HandlerThread("blockFaceOverlay").also { it.start() }
      thread.uncaughtExceptionHandler =
        Thread.UncaughtExceptionHandler { _, error ->
          Log.e(TAG, "overlay thread crashed, fall back to post-processing", error)
          mainHandler.post { if (overlayEffect != null) onEffectError(error) else markEffectBroken() }
        }
      glThread = thread
    }
    return Handler(thread.looper)
  }

  /**
   * 新建实时效果：只作用于录制流。[queueDepth] 是排队等结果的最多帧数：
   * 不开遮挡人脸时是 0，帧到了立刻画；开遮挡人脸时是 1，让录制帧最多等分析一帧（约 33ms）再用时间戳精确放行。
   * 新建失败就退到录后补画。
   */
  private fun createOverlayEffect(queueDepth: Int): OverlayEffect? =
    try {
      lateinit var effect: OverlayEffect
      // 错误回调是异步回到主线程的，那时这个效果可能已经被换掉，所以只认它自己的报错
      effect =
        OverlayEffect(CameraEffect.VIDEO_CAPTURE, queueDepth, glHandler()) { error ->
          mainHandler.post { if (overlayEffect === effect) onEffectError(error) }
        }
      effect.setOnDrawListener { frame ->
        // 这段代码跑在 GL 线程上，抛出去没人兜，所以自己接住：出异常就触发回退，这一帧照常渲染出去
        try {
          drawOverlay(frame)
        } catch (t: Throwable) {
          Log.e(TAG, "draw overlay failed, fall back to post-processing", t)
          mainHandler.post { if (overlayEffect === effect) onEffectError(t) }
        }
        true
      }
      overlayEffect = effect
      effect
    } catch (e: Exception) {
      Log.e(TAG, "create overlay effect failed, fall back to post-processing", e)
      markEffectBroken()
      null
    }

  /**
   * 效果报了错：关掉效果，重新绑定成不带效果的分组，之后走录后补画。
   * 错误可能连续报好几次，效果关掉之后再来的就不管了，免得反复重绑。
   */
  private fun onEffectError(error: Throwable?) {
    if (overlayEffect == null) return
    Log.e(TAG, "overlay effect failed, fall back to post-processing", error)
    markEffectBroken()
    closeEffect()
    closeAnalysis()
    requestBind()
  }

  /** 关掉当前的效果。GL 线程留着，下一条效果接着用 */
  private fun closeEffect() {
    overlayEffect?.let { runCatching { it.close() } }
    overlayEffect = null
    // 效果是被正常关掉的，说明进程没有崩，保险标记可以清掉；绑定时排的那个 5 秒任务也不用再跑
    disarmJob?.cancel()
    disarmLiveEffect()
  }

  /** 落下「实时效果正在运行」的标记。它如果一直没被清掉，说明进程在效果运行期间没了 */
  private fun armLiveEffect() {
    prefs.edit().putBoolean(KEY_LIVE_EFFECT_RUNNING, true).apply()
  }

  /**
   * 绑定带上效果之后排一个 5 秒后的任务：到点时没在录制，就把保险标记清掉。
   * GL 初始化出问题都在绑定后的几秒内，5 秒没崩，之后进程没了就和效果无关。不排的话，停在相机页不录的时候
   * 标记会一直落着（效果只作用于录制流，不录就不出帧，凑不够那 10 帧），覆盖安装、强行停止、后台回收
   * 都会被下次启动误判成「效果把进程带崩了」。开始录制、重新绑定或关掉效果、页面销毁时都会把它取消。
   */
  private fun disarmLater() {
    disarmJob?.cancel()
    disarmJob =
      viewModelScope.launch {
        delay(LIVE_EFFECT_GRACE_MS)
        if (activeRecording == null) disarmLiveEffect()
      }
  }

  private fun disarmLiveEffect() {
    prefs.edit().remove(KEY_LIVE_EFFECT_RUNNING).apply()
  }

  /** 效果连续出了 10 帧就认为它是好的，清掉保险标记 */
  private fun noteHealthyFrame() {
    if (++healthyFrames != HEALTHY_FRAMES) return
    Log.i(TAG, "live effect is running")
    disarmLiveEffect()
  }

  /** 贴纸层要不要左右镜像：Android 12L 及以下 setMirrorMode 是空操作，前置预览一定是镜像的 */
  private fun updateMirrorX() {
    val mirror = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU && _front.value
    _mirrorX.value = mirror
    Log.i(TAG, "mirrorX=$mirror (api=${Build.VERSION.SDK_INT}, front=${_front.value})")
  }

  /** 绑定后等预览流的分辨率出来，按实际的裁切区域更新画面框的宽高比。最多等 5 秒，等不到就还用 9:16 */
  private fun watchAspectRatio() {
    aspectJob?.cancel()
    aspectJob =
      viewModelScope.launch {
        repeat(50) {
          val info = preview.resolutionInfo
          if (info == null) {
            delay(100)
            return@repeat
          }
          val crop = info.cropRect
          val (width, height) = FrameTransform.uprightSize(crop.width(), crop.height(), info.rotationDegrees)
          _aspectRatio.value = width.toFloat() / height
          Log.i(
            TAG,
            "preview: ${info.resolution}, cropRect=$crop, rotation=${info.rotationDegrees}, upright=${width}x$height}",
          )
          return@launch
        }
      }
  }

  /** 遮挡人脸当前是不是只能走录后补画（开着重绑还没完成时不显示，避免闪一下） */
  private fun updateCoverFallback() {
    _coverFallback.value = _cover.value.enabled && !liveCoverBound && boundOwner != null
  }

  // ---------- 遮挡人脸 ----------

  /** 开/关遮挡人脸。录制和处理期间不响应 */
  fun toggleCover() {
    if (_recording.value || activeRecording != null || _processing.value != null) return
    if (_cover.value.enabled) disableCover() else enableDefaultCover()
  }

  /** 选中一张贴纸（内置 "res:..." 或贴纸目录里的文件名）来遮挡人脸，选好就开启 */
  fun setCoverSticker(imagePath: String) {
    if (_recording.value || activeRecording != null || _processing.value != null) return
    viewModelScope.launch {
      val bitmap =
        app.stickerBitmaps.load(imagePath)
          ?: run {
            toast(R.string.sticker_import_failed)
            return@launch
          }
      if (_recording.value || activeRecording != null) return@launch
      applyCover(imagePath, bitmap)
    }
  }

  /** 从相册选图做遮挡贴纸：先复制进贴纸目录再加载，和编辑页一键遮挡走同一条导入路径 */
  fun setCoverFromGallery(uri: Uri) {
    if (_recording.value || activeRecording != null || _processing.value != null) return
    viewModelScope.launch {
      val imagePath = stickers.copyIn(uri) ?: return@launch
      val bitmap =
        app.stickerBitmaps.load(imagePath)
          ?: run {
            toast(R.string.sticker_import_failed)
            return@launch
          }
      if (_recording.value || activeRecording != null) return@launch
      applyCover(imagePath, bitmap)
    }
  }

  private fun enableDefaultCover() {
    setCoverSticker(DEFAULT_COVER_PATH)
  }

  /** 关掉遮挡人脸，并重新绑定去掉分析流和效果的排队 */
  private fun disableCover() {
    if (_recording.value || activeRecording != null) return
    cancelPendingStart()
    _cover.value = Cover()
    liveCoverTemplate = null
    liveSession.clear()
    _liveFaces.value = emptyList()
    _coverFallback.value = false
    if (analysis != null || liveCoverBound) rebindForCover()
  }

  private fun applyCover(imagePath: String, bitmap: Bitmap) {
    val wasEnabled = _cover.value.enabled
    if (!wasEnabled) cancelPendingStart()
    val next = Cover(true, imagePath, bitmap, bitmap.width, bitmap.height)
    _cover.value = next
    liveCoverTemplate = next.template
    if (!wasEnabled) {
      liveSession.clear()
      _liveFaces.value = emptyList()
      _coverFallback.value = false
      rebindForCover()
    } else {
      updateCoverFallback()
    }
  }

  private fun rebindForCover() {
    if (provider == null) return
    forceRebind = true
    requestBind()
  }

  /**
   * 在效果的线程上执行，每帧一次：只做绘制，不解码、不读文件。
   * 坐标基准是 cropRect，不是整帧：把 cropRect 转正之后的宽高当作画面尺寸。
   * 开着遮挡人脸时，再按这一帧的时间戳取实时检测得到的脸，用同一个 StickerRenderer 和固定贴纸一起画。
   */
  private fun drawOverlay(frame: Frame) {
    val crop = frame.cropRect
    if (!loggedFirstFrame) {
      loggedFirstFrame = true
      Log.i(
        TAG,
        "first frame: cropRect=$crop, rotationDegrees=${frame.rotationDegrees}, " +
          "size=${frame.size.width}x${frame.size.height}, isMirroring=${frame.isMirroring}, " +
          "cover=${liveCoverTemplate != null}, t=${frame.timestampNanos}",
      )
    }
    val (width, height) = FrameTransform.uprightSize(crop.width(), crop.height(), frame.rotationDegrees)
    val template = liveCoverTemplate
    var coverStickers: List<Sticker> = emptyList()
    if (template != null) {
      if (liveSession.hasExact(frame.timestampNanos)) exactFrames.incrementAndGet() else fallbackFrames.incrementAndGet()
      val faces = liveSession.facesForFrame(frame.timestampNanos)
      // 开着遮挡但这一帧没有脸可画（诊断用，正常录制应为 0）
      if (faces.isEmpty()) missingFrames.incrementAndGet()
      if (faces.isNotEmpty()) {
        // 带余量的帧（脸在动，或者检测结果晚到）：记下帧数和最大的余量，看贴合程度用
        val slack = faces.maxOf { it.slack }
        if (slack > 0f) {
          grownFrames.incrementAndGet()
          maxSlack.updateAndGet { maxOf(it, (slack * 1000).toInt()) }
        }
        coverStickers = FollowResolver.coverStickers(template, faces)
      }
    }
    val stickers = if (coverStickers.isEmpty()) frameStickers else frameStickers + coverStickers
    // 没有贴纸就不碰画布：省掉每帧锁画布、清屏的开销，也少一个出错点。
    // 贴纸从有变成没有的那一帧还要再画一次空白的，不然上一帧的贴纸会留在后面的成片里
    if (stickers.isEmpty() && !frameHadStickers) {
      noteHealthyFrame()
      return
    }
    frameHadStickers = stickers.isNotEmpty()
    val canvas = frame.overlayCanvas
    // CameraX 只在输入尺寸变化时清一次这块画布，之后每帧的旧内容都还在，所以每帧自己先清掉，不然贴纸会拖影
    canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
    canvas.save()
    FrameTransform.applyToCanvas(canvas, crop.left, crop.top, crop.width(), crop.height(), frame.rotationDegrees)
    StickerRenderer.draw(canvas, stickers, width.toFloat(), height.toFloat(), frameBitmaps)
    canvas.restore()
    noteHealthyFrame()
  }

  // ---------- 操作 ----------

  /** 开始或停止录制 */
  fun toggleRecording() {
    val current = activeRecording
    if (current != null) {
      // 记下停止这一刻的贴纸布局，录后补画就按它来画
      snapshotLayout = stickers.layout.value
      snapshotBitmaps = stickers.bitmaps.value
      snapshotCover = _cover.value
      current.stop()
      return
    }
    if (_processing.value != null) return
    if (pendingStartJob != null) {
      // 还在等第一张脸，再点一次就取消等待
      cancelPendingStart()
      return
    }
    if (
      liveEffect &&
        liveCoverBound &&
        _cover.value.enabled &&
        !liveSession.hasLiveTrack(SystemClock.elapsedRealtimeNanos()) &&
        analysisDone.get() == 0
    ) {
      // 首次检测结果还没回来（相机刚绑定时首帧常要 0.7–0.9 秒）：最多等 START_WAIT_FOR_FACE_MS，
      // 或者等到第一帧分析处理完（有脸就已经有轨迹，没脸也不会白等太久），避免片头几帧没有贴纸可画
      pendingStartJob =
        viewModelScope.launch {
          val deadline = SystemClock.elapsedRealtime() + START_WAIT_FOR_FACE_MS
          while (
            activeRecording == null &&
              _processing.value == null &&
              SystemClock.elapsedRealtime() < deadline &&
              !liveSession.hasLiveTrack(SystemClock.elapsedRealtimeNanos()) &&
              analysisDone.get() == 0
          ) {
            delay(15)
          }
          pendingStartJob = null
          if (activeRecording == null && _processing.value == null) startRecording()
        }
      return
    }
    startRecording()
  }

  private fun cancelPendingStart() {
    pendingStartJob?.cancel()
    pendingStartJob = null
  }

  /** 切换前后摄像头。录制和处理期间不切 */
  fun toggleCamera() {
    if (activeRecording != null || _processing.value != null) return
    cancelPendingStart()
    _front.value = !_front.value
    forceRebind = true
    requestBind()
  }

  /** 取消录后补画。协程被取消后 VideoScanner 会停掉检测，VideoExporter 会自己停掉任务、删掉它的临时文件 */
  fun cancelProcessing() {
    processJob?.cancel()
  }

  /** 开始一次录制。带实时效果时直接录到成品位置，不带效果时先录到缓存目录 */
  private fun startRecording() {
    val live = liveEffect
    val cover = _cover.value
    val displayName = MediaSaver.newDisplayName()
    var file: File? = null
    try {
      // 如果带效果录制时进程崩了，这个标记会留到下次启动，见 processDiedDuringLiveEffect。
      // 录制期间这份标记归录制收尾和「连续出 10 帧」去清，绑定时排的那个 5 秒任务不能再动它
      if (live) {
        disarmJob?.cancel()
        armLiveEffect()
      }
      // 输出分三种：
      // - 带实时效果、Android 10 及以上：直接写相册（先标成「待定」，录完再解除），录完就是成品；
      // - 带实时效果、更早的系统：写应用专属目录，录完就是成品；
      // - 不带效果（录后补画）：先写到缓存目录当中间文件，录完再补画。
      // prepareRecording 只接受具体的输出类型，所以在这里分支。系统版本的判断写在分支条件上，lint 才认
      val pending: PendingRecording =
        if (live && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
          videoCapture.output.prepareRecording(
            app,
            MediaStoreOutputOptions.Builder(app.contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
              .setContentValues(MediaSaver.pendingValues(displayName))
              .build(),
          )
        } else {
          val target = if (live) File(MediaSaver.legacyDir(app), displayName) else File(recordDir(), displayName)
          target.parentFile?.mkdirs()
          file = target
          videoCapture.output.prepareRecording(app, FileOutputOptions.Builder(target).build())
        }
      // 有录音权限才收声音，没有就静音录制
      if (
        ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
      ) {
        pending.withAudioEnabled()
      }
      snapshotLayout = null
      snapshotBitmaps = null
      snapshotCover = null
      liveCoverFailedDuringRecording = false
      analysisFrames.set(0)
      detectedFrames.set(0)
      exactFrames.set(0)
      fallbackFrames.set(0)
      missingFrames.set(0)
      grownFrames.set(0)
      maxSlack.set(0)
      detectNanos.set(0)
      detectCount.set(0)
      activeRecording = pending.start(mainExecutor) { event -> onRecordEvent(event, live, displayName, file, cover) }
      Log.i(
        TAG,
        "record start: live=$live, cover=${cover.enabled}, liveCover=$liveCoverBound, file=$file",
      )
    } catch (e: Exception) {
      // 准备和开始录制时抛出来的异常都接住：提示一下，不让页面退出
      Log.e(TAG, "start recording failed", e)
      if (live) disarmLiveEffect()
      activeRecording = null
      recordingActive = false
      liveSession.setKeepTracks(false)
      toast(R.string.camera_error_record)
    }
  }

  private fun onRecordEvent(event: VideoRecordEvent, live: Boolean, displayName: String, file: File?, cover: Cover) {
    when (event) {
      is VideoRecordEvent.Start -> {
        recordingActive = true
        // 录制期间检测卡顿时也不让轨迹过期，保证每一帧都有贴纸
        liveSession.setKeepTracks(true)
        _recording.value = true
        startRecordTick()
      }
      is VideoRecordEvent.Finalize ->
        try {
          handleFinalize(event, live, displayName, file, cover)
        } catch (e: Exception) {
          // 这个回调跑在主线程上，抛出去就是页面退出。录制的收尾出错只提示，不让应用退出
          Log.e(TAG, "handle recording result failed", e)
          recordingActive = false
          _recording.value = false
          toast(R.string.camera_error_record)
        }
    }
  }

  /**
   * 已录时长每秒更新一次，录制结束（recording 变回 false）就停。
   * 从收到 Start 事件这一刻起算，不是从点按钮算；每次睡到下一个整秒，计时不漂。
   */
  private fun startRecordTick() {
    val startedAt = SystemClock.elapsedRealtime()
    recordTick?.cancel()
    recordTick =
      viewModelScope.launch {
        while (_recording.value) {
          val elapsed = SystemClock.elapsedRealtime() - startedAt
          _recordedSeconds.value = elapsed / 1000
          delay(1000 - elapsed % 1000)
        }
      }
  }

  /** 录制结束：出了错就清掉半截文件并提示；成功了，带效果的就是成品，不带的去补画 */
  private fun handleFinalize(
    event: VideoRecordEvent.Finalize,
    live: Boolean,
    displayName: String,
    file: File?,
    cover: Cover,
  ) {
    activeRecording = null
    recordingActive = false
    liveSession.setKeepTracks(false)
    _recording.value = false
    // 录制正常收尾了（哪怕带了错误码），进程没有崩，保险标记可以清掉
    if (live) disarmLiveEffect()
    videoCapture.resolutionInfo?.let {
      Log.i(TAG, "recorded: ${it.resolution}, cropRect=${it.cropRect}, rotation=${it.rotationDegrees}")
    }
    val coverSnapshot = snapshotCover ?: cover
    val coverOn = cover.enabled || coverSnapshot.enabled
    if (coverOn) logLiveStats(live)
    if (event.hasError()) {
      Log.e(TAG, "record failed: ${event.error}", event.cause)
      deleteUnfinished(live, event.outputResults.outputUri, file)
      toast(
        if (event.error == VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE) {
          R.string.camera_error_storage
        } else {
          R.string.camera_error_record
        }
      )
      return
    }
    val finish = CameraCoverPolicy.finish(live, coverOn, liveCoverFailedDuringRecording)
    if (finish == CameraCoverPolicy.Finish.SAVE_LIVE) {
      finishLiveRecording(event.outputResults.outputUri)
      return
    }
    if (live) {
      // 录制途中实时检测坏了：这份文件不能直接当成品，重扫一遍补上遮挡再发布，成功后删掉原记录
      Log.w(TAG, "live cover failed during recording; post-processing the recording")
      val uri = event.outputResults.outputUri
      postProcess(uri, displayName, coverSnapshot) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
          runCatching { app.contentResolver.delete(uri, null, null) }
        } else {
          file?.delete()
        }
      }
    } else {
      val recorded = file ?: return
      postProcess(Uri.fromFile(recorded), displayName, coverSnapshot) { recorded.delete() }
    }
  }

  /**
   * 实时跟脸的诊断日志：分析帧数、检测到脸的帧数、叠加层精确/停留各多少帧、带余量的帧数（grown）和其中最大的余量
   * （maxSlack）、平均检测耗时
   */
  private fun logLiveStats(live: Boolean) {
    val count = detectCount.get()
    val avgMs = if (count > 0) detectNanos.get() / count / 1_000_000 else 0L
    Log.i(
      TAG,
      "live cover stats: live=$live, analysis=${analysisFrames.get()}, withFaces=${detectedFrames.get()}, " +
        "exact=${exactFrames.get()}, fallback=${fallbackFrames.get()}, missing=${missingFrames.get()}, " +
        "grown=${grownFrames.get()}, maxSlack=${maxSlack.get() / 1000f}, detectAvgMs=$avgMs, " +
        "failed=$liveCoverFailedDuringRecording",
    )
  }

  /** 带实时效果的录制：文件已经是成品了，解除相册里的「待定」标记 */
  private fun finishLiveRecording(uri: Uri) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) MediaSaver.markReady(app, uri)
    Log.i(TAG, "saved: $uri")
    toast(R.string.camera_record_saved)
  }

  /**
   * 录后补画：把录好的视频补上固定贴纸，开着遮挡人脸时再扫一遍人脸、给每条轨迹配跟随贴纸，
   * 存成成品，最后删掉输入（缓存中间文件，或者实时检测失败时那条待定相册记录）。
   * 扫描和导出共用「处理中」状态：扫描占前 [SCAN_SHARE] %，导出占其余；随时可以取消。
   */
  private fun postProcess(input: Uri, displayName: String, cover: Cover, deleteInput: () -> Unit) {
    // 停下来就先告诉用户录上了，免得以为没录成；补画完成后再提示一次存到了哪儿
    toast(R.string.camera_stopped_processing)
    val layout = snapshotLayout ?: stickers.layout.value
    val bitmaps = snapshotBitmaps ?: stickers.bitmaps.value
    _processing.value = Processing(null)
    processJob =
      viewModelScope.launch {
        try {
          val coverTemplate = cover.template
          // 相机页的布局里只有固定贴纸；跟随贴纸只在这一份临时布局里，不写回 camera_layout.json
          var layoutForExport = layout.copy(stickers = layout.stickers.filter { it.follow == null }, tracks = emptyList())
          var bitmapsForExport = bitmaps
          var progressBase = 0
          if (coverTemplate != null) {
            val coverBitmap = cover.bitmap!!
            val info = withContext(Dispatchers.IO) { readVideoInfo(input) }
            if (info == null) {
              Log.e(TAG, "cover fallback: read recording info failed")
              throw ScanFailedException(ScanFailure.FRAMES_UNAVAILABLE, IllegalStateException("read recording info failed"))
            }
            val (durationMs, aspectRatio) = info
            Log.i(TAG, "cover fallback scan start: duration=${durationMs}ms, aspectRatio=$aspectRatio")
            val tracks =
              scanner.scan(input, durationMs, aspectRatio) { percent ->
                _processing.value = Processing(percent * SCAN_SHARE / 100)
              }
            Log.i(TAG, "cover fallback scan done: tracks=${tracks.size}")
            if (tracks.isNotEmpty()) {
              layoutForExport = layoutForExport.withCoverStickers(tracks, coverTemplate).first
              bitmapsForExport = bitmapsForExport + (coverTemplate.imagePath to coverBitmap)
            }
            progressBase = SCAN_SHARE
          }
          // 录下来的整段都要，不裁剪
          val uri =
            exporter.export(
              input,
              displayName,
              layoutForExport,
              bitmapsForExport,
              VideoExporter.Target.ToGallery,
              null,
            ) { percent ->
              _processing.value = Processing(progressBase + percent * (100 - progressBase) / 100)
            }
          Log.i(TAG, "saved: $uri")
          toast(R.string.export_saved, MediaSaver.location(displayName))
        } catch (e: ScanFailedException) {
          Log.e(TAG, "cover fallback scan failed: ${e.failure}", e)
          toast(messageFor(e.failure))
        } catch (e: ExportFailedException) {
          toast(e.messageRes)
        } finally {
          // 成功、失败、取消都不留输入文件
          runCatching { deleteInput() }
          _processing.value = null
        }
      }
  }

  /** 读录制文件的时长（毫秒）和转正后的画面宽 ÷ 高（给录后补画的扫描用） */
  private fun readVideoInfo(uri: Uri): Pair<Long, Float>? {
    val retriever = MediaMetadataRetriever()
    try {
      retriever.setDataSource(app, uri)
      val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: return null
      if (duration <= 0L) return null
      val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
      val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        if (width <= 0 || height <= 0) return null
        val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        val (uprightWidth, uprightHeight) = if (rotation == 90 || rotation == 270) height to width else width to height
        return duration to (uprightWidth.toFloat() / uprightHeight)
      }
      // Android 9 及以下旋转元数据不公开：解一帧量转正后的尺寸
      val frame = retriever.getFrameAtTime(-1) ?: return null
      try {
        return duration to (frame.width.toFloat() / frame.height)
      } finally {
        frame.recycle()
      }
    } catch (e: RuntimeException) {
      Log.e(TAG, "read recording info failed", e)
      return null
    } finally {
      retriever.release()
    }
  }

  /** 扫描失败的原因翻成给用户看的话，和编辑页一键遮挡用同一组文案 */
  private fun messageFor(failure: ScanFailure): Int =
    when (failure) {
      ScanFailure.FRAMES_UNAVAILABLE -> R.string.face_scan_frames_failed
      ScanFailure.DETECTOR_FAILED -> R.string.face_scan_detector_failed
    }

  /** 录制没成功：把写了一半的文件删掉。带实时效果且写在相册里的（Android 10 及以上），删的是那条「待定」记录 */
  private fun deleteUnfinished(live: Boolean, uri: Uri?, file: File?) {
    when {
      !live || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q -> file?.delete()
      else -> uri?.let { app.contentResolver.delete(it, null, null) }
    }
  }

  private fun recordDir(): File = File(app.cacheDir, "record")

  private fun toast(@StringRes resId: Int, vararg args: Any) {
    Toast.makeText(app, app.getString(resId, *args), Toast.LENGTH_SHORT).show()
  }

  override fun onCleared() {
    cancelPendingStart()
    processJob?.cancel()
    activeRecording?.stop()
    closeAnalysis()
    // 关效果时保险标记和那个 5 秒任务一起清了，页面销毁不会把标记留到下次启动
    closeEffect()
    provider?.unbindAll()
    // 分析线程上的检测器关闭任务已经排进去了，允许它跑完再退出
    analysisExecutor.shutdown()
    // GL 线程过一会儿再退：CameraX 解绑相机是异步的，收尾时还会往这条线程投任务
    glThread?.let { thread -> mainHandler.postDelayed({ thread.quitSafely() }, GL_THREAD_QUIT_DELAY_MS) }
    glThread = null
    super.onCleared()
  }

  companion object {
    /**
     * 调试开关：改成 true 就强制走「录后补画」，不带实时效果。用来在真机上验证回退路径。
     * 默认 false：先试实时效果，出问题再自动回退。
     */
    const val DEBUG_FORCE_FALLBACK = false

    /** 遮挡贴纸模板的固定 id（只用来画，不进任何布局文件） */
    const val COVER_TEMPLATE_ID = "camera-cover-template"

    /** 相机页遮挡人脸的默认贴纸：爱心眼笑脸（1.4.3 从马赛克换掉；换贴纸面板里仍可选马赛克/其它内置/相册图） */
    const val DEFAULT_COVER_PATH = StickerBitmaps.RES_PREFIX + "sticker_love"

    /** 实时遮挡时效果把录制帧按住等检测，最多排两帧（约 66ms）。
     * 实测单帧「取帧 → 转正位图 → ML Kit 检测」约 46ms：排两帧时检测完的帧大多能按时间戳精确放行；
     * 分析跟不上的帧到队列满时自动放行，按最近一次检测结果画。再深会增加画面延迟，也可能在停止时留尾帧。
     */
    const val LIVE_EFFECT_QUEUE_DEPTH = 2

    /** 录制中从检测完成到按时间戳放行，至少隔这么久（毫秒），保证同时间戳的录制帧已经到了效果队列 */
    const val MIN_DETECT_TO_DRAW_MS = 20L

    /** 开了遮挡人脸、点了录制但首帧分析结果还没回来时，最多等这么久（毫秒）再开始录 */
    const val START_WAIT_FOR_FACE_MS = 1_500L

    /** 录后补画总进度里，扫描人脸占前多少 %，剩下的是导出 */
    const val SCAN_SHARE = 40

    private const val PREFS_CAMERA = "camera"

    /** 实时效果在这台机器上出过问题，以后都走录后补画。清掉应用数据可以恢复 */
    private const val KEY_EFFECT_BROKEN = "live_effect_broken"

    /** 实时效果刚启动（绑定后 5 秒内）或者带效果录制刚开始（还没出满 10 帧）。进程在这期间没了，下次启动就改走录后补画 */
    private const val KEY_LIVE_EFFECT_RUNNING = "live_effect_running"

    /** 效果连续出了这么多帧，就认为它是好的 */
    private const val HEALTHY_FRAMES = 10

    /** 绑定后保险标记最多落这么久：到点没在录制就清掉，见 disarmLater() */
    private const val LIVE_EFFECT_GRACE_MS = 5000L

    private const val GL_THREAD_QUIT_DELAY_MS = 3000L
  }
}
