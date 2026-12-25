package com.blockface.app

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.Rational
import android.util.Size
import android.view.Surface
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraEffect
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.MirrorMode
import androidx.camera.core.Preview
import androidx.camera.core.ResolutionInfo
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ViewPort
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.effects.OverlayEffect
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 只在 debug 包里有的探针：试一下这台手机能不能把「预览 + 录制 + 人脸分析」三路同时绑上。
 * 相机页要让贴纸实时跟脸并直接录进成片，靠的就是这三路；调研时按源码推断多数手机绑不上，要在真机上试了才知道。
 *
 * 用法：`adb shell am start -n com.blockface.app/.ProbeActivity`，看 tag 为 `BLOCK_FACE_PROBE` 的日志。
 * 四步依次做，哪一步失败就停在哪一步，把异常类型、完整消息和堆栈原样记下来：
 * 1. 预览 + 录制 + 人脸分析（640×480 这一档）绑成一组，分组带 PreviewView 的 ViewPort，和相机页的写法一样；
 * 2. 在分组里再加上只作用于录制流的实时效果，重新绑一次；
 * 3. 录 3 秒到缓存目录，同时数人脸分析每秒出多少帧；
 * 4. 解绑、关效果、关页面。
 *
 * 用例的建法、分组、效果、录制都照 `ui/camera/CameraViewModel` 里经过真机验证的写法，这样试出来的结论才对得上相机页。
 */
class ProbeActivity : AppCompatActivity() {

  private lateinit var previewView: PreviewView
  private lateinit var status: TextView

  /** 主线程的执行器：相机 provider 的回调、录制的回调都回到主线程 */
  private val probeExecutor get() = ContextCompat.getMainExecutor(this)

  /** 人脸分析一共交出来多少帧 */
  private val analysisFrames = AtomicInteger()

  /** 效果的 GL 线程上出过没被接住的异常 */
  private val overlayCrashed = AtomicBoolean()

  private var provider: ProcessCameraProvider? = null
  private var analysis: ImageAnalysis? = null
  private var effect: OverlayEffect? = null
  private var glThread: HandlerThread? = null
  private var analyzerExecutor: ExecutorService? = null
  private var recording: Recording? = null

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    // 相机页是强制竖屏的。探针不锁方向，只保证和相机页一样是竖屏手机上的 9:16 视口
    title = "blockFace 相机三路流探针"
    setContentView(
      FrameLayout(this).apply {
        setBackgroundColor(Color.BLACK)
        previewView = PreviewView(this@ProbeActivity)
        addView(previewView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        status =
          TextView(this@ProbeActivity).apply {
            setPadding(32, 96, 32, 32)
            setTextColor(Color.WHITE)
            textSize = 14f
          }
        addView(status, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
      }
    )
    // 系统栏盖在上面，文字往下挪一点
    WindowCompat.setDecorFitsSystemWindows(window, false)
    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    if (!granted(Manifest.permission.CAMERA)) {
      say("camera permission not granted; grant it first, nothing to probe")
      finish()
      return
    }
    lifecycleScope.launch {
      try {
        runProbe()
      } finally {
        // 页面中途被关掉（协程被取消）时也要把相机、效果、线程放掉
        release()
      }
    }
  }

  override fun onDestroy() {
    release()
    super.onDestroy()
  }

  private suspend fun runProbe() {
    val cameraProvider = cameraProvider().also { provider = it }
    // PreviewView 布局好之后 viewPort 才有值
    while (previewView.width == 0) delay(100)
    // ViewPort 描述的是「屏幕上看到的画面」，PreviewView 自己算的最准；万一还没有就按竖屏的 9:16 占位（同相机页）
    val viewPort =
      previewView.viewPort ?: ViewPort.Builder(Rational(9, 16), previewView.display?.rotation ?: Surface.ROTATION_0).build()
    val executor = Executors.newSingleThreadExecutor().also { analyzerExecutor = it }
    say("api=${Build.VERSION.SDK_INT}, model=${Build.MODEL}, viewPort=${viewPort.aspectRatio}, rotation=${viewPort.rotation}")

    // ---------- 第 1 步 ----------
    say("step 1: bind preview + videoCapture + imageAnalysis, back camera")
    val preview = buildPreview()
    val video = VideoCapture.Builder(buildRecorder()).build()
    val first = buildAnalysis().also { analysis = it }
    first.setAnalyzer(executor, counter())
    val bound =
      attempt("step 1: bind three use cases") {
        cameraProvider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, group(viewPort, preview, video, first, null))
      }
    if (!bound) return
    say(
      "step 1 OK: bound. preview=${describe(preview.resolutionInfo)}, video=${describe(video.resolutionInfo)}, " +
        "analysis=${describe(first.resolutionInfo)}"
    )
    val idleStart = analysisFrames.get()
    delay(3000)
    say("step 1: while idle for 3s, imageAnalysis delivered ${analysisFrames.get() - idleStart} frames")
    // 顺序不能反：先解绑，再清分析器
    cameraProvider.unbindAll()
    first.clearAnalyzer()

    // ---------- 第 2 步 ----------
    say("step 2: bind the same three plus the overlay effect (VIDEO_CAPTURE only), back camera")
    glThread =
      HandlerThread("blockFaceProbeOverlay").also { thread ->
        // 这条线程上没被接住的异常会让进程退出，日志就没了。接住、记下完整堆栈，进程留着把后面的结果写完
        thread.uncaughtExceptionHandler =
          Thread.UncaughtExceptionHandler { _, error ->
            Log.e(TAG, "overlay thread crashed", error)
            overlayCrashed.set(true)
          }
        thread.start()
      }
    val preview2 = buildPreview()
    val video2 = VideoCapture.Builder(buildRecorder()).build()
    val second = buildAnalysis().also { analysis = it }
    second.setAnalyzer(executor, counter())
    val boundWithEffect =
      attempt("step 2: bind with the overlay effect") {
        val created =
          OverlayEffect(CameraEffect.VIDEO_CAPTURE, 0, Handler(glThread!!.looper)) { error ->
            Log.e(TAG, "overlay effect reported an error", error)
          }
        effect = created
        cameraProvider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, group(viewPort, preview2, video2, second, created))
      }
    if (!boundWithEffect) return
    say(
      "step 2 OK: bound with the effect. preview=${describe(preview2.resolutionInfo)}, video=${describe(video2.resolutionInfo)}, " +
        "analysis=${describe(second.resolutionInfo)}"
    )
    delay(2000)
    say("step 2: 2s after binding, overlay thread crashed=${overlayCrashed.get()}")

    // ---------- 第 3 步 ----------
    say("step 3: record 3 seconds into the cache dir, with audio if the mic permission is granted")
    val file = File(cacheDir, "probe-record.mp4")
    val finalized = CompletableDeferred<VideoRecordEvent.Finalize>()
    var startedAt = 0L
    var framesAtStart = -1
    val pending = video2.output.prepareRecording(this, FileOutputOptions.Builder(file).build())
    // 权限判断要写在调用点同一个方法里，lint 才认（同相机页）
    if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
      pending.withAudioEnabled()
    }
    val started =
      attempt("step 3: start recording") {
        recording =
          pending.start(probeExecutor) { event ->
            when (event) {
              is VideoRecordEvent.Start -> {
                startedAt = SystemClock.elapsedRealtime()
                framesAtStart = analysisFrames.get()
                say("record event: Start")
              }
              is VideoRecordEvent.Finalize -> {
                say(
                  "record event: Finalize: hasError=${event.hasError()}, error=${errorName(event.error)}, " +
                    "cause=${event.cause}, bytesRecorded=${event.recordingStats.numBytesRecorded}, " +
                    "recordedDurationMs=${event.recordingStats.recordedDurationNanos / 1_000_000}"
                )
                finalized.complete(event)
              }
              else -> say("record event: ${event.javaClass.simpleName}")
            }
          }
      }
    if (!started) return
    delay(3000)
    val framesAtStop = analysisFrames.get()
    val stoppedAt = SystemClock.elapsedRealtime()
    recording?.stop()
    val result = withTimeoutOrNull(10_000) { finalized.await() }
    recording = null
    if (result == null) {
      say("step 3: no Finalize event within 10s after stop()")
      return
    }
    val seconds = (stoppedAt - startedAt) / 1000f
    val frames = framesAtStop - framesAtStart
    val fps = if (seconds > 0f) "%.1f".format(frames / seconds) else "n/a"
    say(
      "step 3 done: recorded %.2fs, finalized with hasError=${result.hasError()}, error=${errorName(result.error)}, " +
        "file=${file.length()} bytes; imageAnalysis delivered $frames frames while recording = $fps fps".format(seconds)
    )

    // ---------- 第 4 步 ----------
    release()
    say("step 4: unbound all use cases, closed the effect, deleted the recording (${file.delete()}); finishing")
    delay(1500)
    finish()
  }

  /** 打一条日志，同时显示在屏幕上 */
  private fun say(message: String) {
    Log.i(TAG, message)
    if (::status.isInitialized) status.append("$message\n")
  }

  /** 哪一步失败了：异常类型、完整消息、堆栈都原样记下来，屏幕上也显示一行 */
  private fun failed(step: String, error: Exception) {
    Log.e(TAG, "$step FAILED: ${error.javaClass.name}: ${error.message}")
    Log.e(TAG, "$step FAILED, stack:", error)
    if (::status.isInitialized) status.append("$step FAILED: ${error.javaClass.name}: ${error.message}\n")
  }

  /** 做一步同步的操作（绑定、开始录制）。抛了异常就记下来并返回 false */
  private inline fun attempt(step: String, block: () -> Unit): Boolean =
    try {
      block()
      true
    } catch (e: Exception) {
      failed(step, e)
      false
    }

  /** 解绑、清分析器、关效果、关线程。可以重复调用 */
  private fun release() {
    recording?.let { runCatching { it.stop() } }
    recording = null
    runCatching { analysis?.clearAnalyzer() }
    runCatching { provider?.unbindAll() }
    // 顺序不能反：先解绑，再关效果。效果在还绑着的时候被关，会触发它的错误回调
    runCatching { effect?.close() }
    effect = null
    analyzerExecutor?.shutdown()
    analyzerExecutor = null
    // GL 线程过一会儿再退：CameraX 解绑相机是异步的，收尾时还会往这条线程投任务
    glThread?.let { thread -> Handler(Looper.getMainLooper()).postDelayed({ thread.quitSafely() }, GL_THREAD_QUIT_DELAY_MS) }
    glThread = null
  }

  /** 等相机 provider 就绪 */
  private suspend fun cameraProvider(): ProcessCameraProvider = suspendCancellableCoroutine { continuation ->
    val future = ProcessCameraProvider.getInstance(this)
    future.addListener(
      {
        try {
          continuation.resume(future.get())
        } catch (e: Exception) {
          continuation.resumeWithException(e)
        }
      },
      probeExecutor,
    )
  }

  // 下面几个建法都照 CameraViewModel，只把和这台相机页无关的东西去掉

  private fun buildPreview(): Preview =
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
      .also { it.setSurfaceProvider(previewView.surfaceProvider) }

  private fun buildRecorder(): Recorder =
    Recorder.Builder()
      .setQualitySelector(QualitySelector.from(Quality.FHD, FallbackStrategy.lowerQualityOrHigherThan(Quality.FHD)))
      .build()

  /** 人脸分析：640×480 这一档，没有就取最接近的 */
  private fun buildAnalysis(): ImageAnalysis =
    ImageAnalysis.Builder()
      .setResolutionSelector(
        ResolutionSelector.Builder()
          .setResolutionStrategy(ResolutionStrategy(Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
          .build()
      )
      .build()

  /** 每来一帧记一笔就关掉，不处理 */
  private fun counter() = ImageAnalysis.Analyzer { image -> analysisFrames.incrementAndGet(); image.close() }

  private fun group(
    viewPort: ViewPort,
    preview: Preview,
    video: VideoCapture<Recorder>,
    analysis: ImageAnalysis,
    effect: OverlayEffect?,
  ): UseCaseGroup =
    UseCaseGroup.Builder()
      .setViewPort(viewPort)
      .addUseCase(preview)
      .addUseCase(video)
      .addUseCase(analysis)
      .apply { if (effect != null) addEffect(effect) }
      .build()

  private fun describe(info: ResolutionInfo?) =
    info?.let { "${it.resolution}, crop=${it.cropRect.width()}x${it.cropRect.height()}, rotation=${it.rotationDegrees}" }
      ?: "unknown"

  /** 录制收尾的错误码翻成常量名 */
  private fun errorName(error: Int): String =
    when (error) {
      VideoRecordEvent.Finalize.ERROR_NONE -> "ERROR_NONE"
      VideoRecordEvent.Finalize.ERROR_UNKNOWN -> "ERROR_UNKNOWN"
      VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED -> "ERROR_FILE_SIZE_LIMIT_REACHED"
      VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE -> "ERROR_INSUFFICIENT_STORAGE"
      VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE -> "ERROR_SOURCE_INACTIVE"
      VideoRecordEvent.Finalize.ERROR_INVALID_OUTPUT_OPTIONS -> "ERROR_INVALID_OUTPUT_OPTIONS"
      VideoRecordEvent.Finalize.ERROR_ENCODING_FAILED -> "ERROR_ENCODING_FAILED"
      VideoRecordEvent.Finalize.ERROR_RECORDER_ERROR -> "ERROR_RECORDER_ERROR"
      VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA -> "ERROR_NO_VALID_DATA"
      VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED -> "ERROR_DURATION_LIMIT_REACHED"
      VideoRecordEvent.Finalize.ERROR_RECORDING_GARBAGE_COLLECTED -> "ERROR_RECORDING_GARBAGE_COLLECTED"
      else -> "error $error"
    }

  private fun granted(permission: String) = ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

  private companion object {
    const val TAG = "BLOCK_FACE_PROBE"
    const val GL_THREAD_QUIT_DELAY_MS = 3000L
  }
}
