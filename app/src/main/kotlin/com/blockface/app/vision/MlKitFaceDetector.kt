package com.blockface.app.vision

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PointF
import androidx.core.graphics.createBitmap
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceContour
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector as MlKitDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.blockface.app.model.FaceOutline
import com.blockface.app.model.wrapRoll
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * ML Kit 的人脸检测（bundled 版，模型在包里，不需要 Google 服务）。
 * 跟踪 id 只有在同一个检测器实例里才有意义，所以一段视频从头到尾用同一个实例，扫完再关。
 *
 * 脸在画面里是侧的、倒的也检得到（1.4.5 起）。ML Kit 只认倾角大约 ±45° 以内的脸（V2232A 上实测：转够 60° 就基本检不出，
 * 转回去又能检出）；相机页锁竖屏，手机横着、倒着拿的时候脸在画面里就是侧的、倒的，直接检测等于整段漏掉。
 * 所以正面检不到就把画面分别转 45° 的整数倍再检，结果换回原来的画面，并记下脸的倾角让贴纸跟着转。
 *
 * 有一点这里解决不了，要靠调用方：ML Kit 对小一点的、运动模糊的倒脸有时也会直接检出，但轮廓点、眼睛、嘴全按「脸朝上」来标
 * （V2232A 上把合成画面转满一圈实测），算出来的倾角差 180°，只看这一帧分不出来。脸不会在两帧之间转 180°，
 * 所以 LiveFaceSession 和 TrackPolisher 都拿上一回的倾角把这种点翻回来（见 [FaceOutline.alignRoll]）。
 * 一条轨迹一开始就是倒着的（比如手机倒着拿的时候脸才进画面），这一条的贴纸图案会一直相对脸是倒的；盖住的范围不受影响。
 *
 * 每张脸还带着它的可见轮廓（1.4.6 起，[DetectedFace.outline]）：ML Kit 的脸部轮廓点，换到脸自己的坐标里。
 * 转角度重检的结果先换回原来的画面再算，所以手机横着、倒着拿时算出来的一样。
 *
 * @param enableTracking 要不要让 ML Kit 分配跟踪 id。离线扫描用 true；相机实时跟脸在 V2232A 上发现
 *   开着 enableTracking 时对全黑/极暗的帧会报出几张假脸（同一帧不开 tracking 是 0 张），
 *   实时检测传 false，按位置归轨迹交给 LiveFaceSession。
 */
class MlKitFaceDetector(enableTracking: Boolean = true) : FaceDetector {

  private val detector: MlKitDetector =
    FaceDetection.getClient(
      FaceDetectorOptions.Builder()
        .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
        // 开启人脸轮廓（FACE）：检测框取轮廓的外接框，ML Kit 自己的外接框比脸宽很多（约 1.46 倍）；
        // 轮廓点的排列顺序能定出脸的倾角，轮廓点本身就是遮挡贴纸的可见形状（1.4.6 起）
        .setContourMode(FaceDetectorOptions.CONTOUR_MODE_ALL)
        .apply { if (enableTracking) enableTracking() }
        .build()
    )

  /** 实时跟脸用的重试顺序：一回全、一回简地交替（见 [RollSearch]） */
  private val search = RollSearch()

  /** 离线扫描用的重试顺序：没有实时压力，画面里长时间没有脸时每查全一次就多简查几帧 */
  private val offlineSearch = RollSearch(FaceDetector.LOST_SHALLOW_RUN)

  private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

  override suspend fun detect(bitmap: Bitmap): List<DetectedFace> {
    // 帧比要求的宽（取帧的一方没有缩过）就先缩小，比直接送 1080p 甚至 4K 的整帧快得多
    val frame = scaledDown(bitmap)
    try {
      return tryOrientations(frame, offlineSearch) { image -> await(detector.process(InputImage.fromBitmap(image, 0))) }
    } finally {
      // 检测完成后 ML Kit 不会再读这张图，回收是安全的。协程被取消时走不到这里，那张图留给 GC（它可能还在读）。
      // 尺寸要先读出来：回收之后再问宽高会抛异常
      if (frame !== bitmap) frame.recycle()
    }
  }

  /**
   * 同步检测一张已经转正的画面（给相机页实时跟脸用：那条线程专门做这件事，可以阻塞等结果）。
   * 和 [detect] 一样走 InputImage.fromBitmap，返回 0..1 的归一化框。
   *
   * 相机实时分析**没有**用 InputImage.fromMediaImage：在 V2232A（Android 14）上对着全黑的相机画面，
   * fromMediaImage + 90° 旋转会报出 4 张假脸，同一帧转成 Bitmap 再检测是 0 张；统一走 Bitmap 这条路，
   * 和离线扫描的检测路径也保持一致。
   * 实时跟脸不用 enableTracking（见构造函数说明），没有 trackingId 时由 LiveFaceSession 按位置归轨迹。
   */
  fun detectBlocking(bitmap: Bitmap): List<DetectedFace> =
    tryOrientations(scaledDown(bitmap), search) { image -> Tasks.await(detector.process(InputImage.fromBitmap(image, 0))) }

  override fun close() {
    // 关闭失败不影响任何结果（比如协程已经被取消），不让它盖掉真正的异常
    runCatching { detector.close() }
  }

  /**
   * 按 [search]（[RollSearch]）给的顺序，把画面依次转各个角度交给 [detectImage]，找到脸就停。
   * [detectImage] 是真正的检测（挂起的或阻塞的都行）：结果里的坐标是交给它的那张图的像素坐标。
   * 内联是为了让挂起的调用方能把挂起函数当参数传进来。
   */
  private inline fun tryOrientations(frame: Bitmap, search: RollSearch, detectImage: (Bitmap) -> List<Face>): List<DetectedFace> {
    for (index in search.plan()) {
      var faces = detectTurned(frame, index, detectImage)
      if (faces.isEmpty()) continue
      // 检出的脸离在这个角度上正过来还差得远：多半有更正的角度，那边轮廓更准；没检到就还用这次的
      search.straighter(index, faces.first().roll)?.let { faces = detectTurned(frame, it, detectImage).ifEmpty { faces } }
      search.found(faces.first().roll)
      return faces
    }
    search.notFound()
    return emptyList()
  }

  /** 把画面转 [RollSearch.TURNS] 的第 [index] 个角度再交给 [detectImage]，结果换回原来的画面 */
  private inline fun detectTurned(frame: Bitmap, index: Int, detectImage: (Bitmap) -> List<Face>): List<DetectedFace> {
    val turn = RollSearch.TURNS[index]
    if (turn == 0f) return detectImage(frame).map { it.toDetected(frame.width, frame.height, null) }
    // 转多少才能让脸回到大约正的位置上：脸的倾角是 turn，画面转 -turn。方向不影响结果，取 0..360 里的那个
    val matrix = Matrix().apply { setRotate(-turn) }
    // 画布开到刚好装得下转过来的整张画面：四个角转过去之后的范围
    val corners = floatArrayOf(0f, 0f, frame.width.toFloat(), 0f, frame.width.toFloat(), frame.height.toFloat(), 0f, frame.height.toFloat())
    matrix.mapPoints(corners)
    val left = minOf(corners[0], corners[2], corners[4], corners[6])
    val top = minOf(corners[1], corners[3], corners[5], corners[7])
    val width = ceil(maxOf(corners[0], corners[2], corners[4], corners[6]) - left).toInt()
    val height = ceil(maxOf(corners[1], corners[3], corners[5], corners[7]) - top).toInt()
    matrix.postTranslate(-left, -top)
    val turned = createBitmap(width, height)
    try {
      val canvas = Canvas(turned)
      canvas.drawColor(Color.BLACK)
      canvas.drawBitmap(frame, matrix, paint)
      val toFrame = Matrix()
      matrix.invert(toFrame)
      return detectImage(turned).map { it.toDetected(frame.width, frame.height, toFrame) }
    } finally {
      turned.recycle()
    }
  }

  private fun scaledDown(bitmap: Bitmap): Bitmap {
    val width = bitmap.width
    val limit = FaceDetector.FRAME_WIDTH_PX
    if (width <= limit) return bitmap
    val height = (bitmap.height.toLong() * limit / width).toInt().coerceAtLeast(1)
    return Bitmap.createScaledBitmap(bitmap, limit, height, true)
  }

  /** 检测器的结果是异步回调的，这里换成挂起函数；协程被取消之后就不再等结果 */
  private suspend fun await(task: Task<List<Face>>): List<Face> =
    suspendCancellableCoroutine { continuation ->
      task
        .addOnSuccessListener { faces -> if (continuation.isActive) continuation.resume(faces) }
        .addOnFailureListener { error -> if (continuation.isActive) continuation.resumeWithException(error) }
    }
}

/**
 * ML Kit 的结果换成原来那张画面的归一化坐标。[toFrame] 是「检测时交给它的那张图 → 原来的画面」的换算，正面检测时是 null。
 *
 * 有轮廓点时框就是轮廓的外接框，并且跟着脸转：先把轮廓点按倾角摆正再取外接框，宽高是脸自己的左右、上下两条轴上的尺寸，
 * 倾角由轮廓点的排列顺序定出来（见 [rollOf]）。轮廓点原样交给调用方（[DetectedFace.outline]，换到脸的坐标里），
 * 遮挡贴纸的可见形状就是这些点连成的多边形（见 [FaceOutline]）。
 * 没有轮廓点时退回 ML Kit 自己的外接框（比脸宽很多），倾角是 0，轮廓是空的。
 */
private fun Face.toDetected(frameWidth: Int, frameHeight: Int, toFrame: Matrix?): DetectedFace {
  val contour = getContour(FaceContour.FACE)?.points?.takeIf { it.isNotEmpty() }
  if (contour == null) {
    val box = boundingBox
    if (toFrame == null) {
      return DetectedFace(
        trackingId,
        box.exactCenterX() / frameWidth,
        box.exactCenterY() / frameHeight,
        box.width() / frameWidth.toFloat(),
        box.height() / frameHeight.toFloat(),
      )
    }
    // 框在转过的图里是正的，换回原来的画面之后是斜的：取它的外接框
    val corners =
      floatArrayOf(
        box.left.toFloat(), box.top.toFloat(), box.right.toFloat(), box.top.toFloat(),
        box.right.toFloat(), box.bottom.toFloat(), box.left.toFloat(), box.bottom.toFloat(),
      )
    toFrame.mapPoints(corners)
    val left = minOf(corners[0], corners[2], corners[4], corners[6])
    val right = maxOf(corners[0], corners[2], corners[4], corners[6])
    val top = minOf(corners[1], corners[3], corners[5], corners[7])
    val bottom = maxOf(corners[1], corners[3], corners[5], corners[7])
    return DetectedFace(
      trackingId,
      (left + right) / 2 / frameWidth,
      (top + bottom) / 2 / frameHeight,
      (right - left) / frameWidth,
      (bottom - top) / frameHeight,
    )
  }
  val points =
    if (toFrame == null) {
      contour
    } else {
      val flat = FloatArray(contour.size * 2)
      contour.forEachIndexed { i, point -> flat[i * 2] = point.x; flat[i * 2 + 1] = point.y }
      toFrame.mapPoints(flat)
      List(contour.size) { PointF(flat[it * 2], flat[it * 2 + 1]) }
    }
  val roll = rollOf(points)
  // 每个点绕原点转 -roll：摆正之后外接框的边就和脸的左右、上下轴平行
  val radians = Math.toRadians(roll.toDouble())
  val cos = cos(radians).toFloat()
  val sin = sin(radians).toFloat()
  var left = Float.POSITIVE_INFINITY
  var top = Float.POSITIVE_INFINITY
  var right = Float.NEGATIVE_INFINITY
  var bottom = Float.NEGATIVE_INFINITY
  for (point in points) {
    val x = point.x * cos + point.y * sin
    val y = -point.x * sin + point.y * cos
    left = minOf(left, x)
    right = maxOf(right, x)
    top = minOf(top, y)
    bottom = maxOf(bottom, y)
  }
  val centerX = (left + right) / 2
  val centerY = (top + bottom) / 2
  // 轮廓点换到脸的坐标里：摆正，减去脸框中心，u 除以脸框的宽、v 除以高（脸框的四条边在 ±0.5）
  val outline =
    List(points.size * 2) { i ->
      val point = points[i / 2]
      if (i % 2 == 0) ((point.x * cos + point.y * sin) - centerX) / (right - left) else ((-point.x * sin + point.y * cos) - centerY) / (bottom - top)
    }
  return DetectedFace(
    trackingId,
    (centerX * cos - centerY * sin) / frameWidth,
    (centerX * sin + centerY * cos) / frameHeight,
    (right - left) / frameWidth,
    (bottom - top) / frameHeight,
    roll,
    outline,
  )
}

/**
 * 脸的倾角（顺时针度数，(-180, 180]，0 是头朝上）。ML Kit 的 36 个轮廓点是按固定顺序排的：第 0 个在头顶正中，第 18 个在下巴正中，
 * 从头顶起顺时针绕一圈（V2232A 上把画面转到各个角度核对过）。头顶三个点和下巴四个点各自的中心连起来就是脸的上下轴，
 * 比按轮廓的主轴、按眼睛到嘴的方向估都准：那两种在转头时会有 4°–20° 的偏差。
 */
private fun rollOf(points: List<PointF>): Float {
  if (points.size != 36) return 0f
  val topX = (points[35].x + points[0].x + points[1].x) / 3
  val topY = (points[35].y + points[0].y + points[1].y) / 3
  val bottomX = (points[16].x + points[17].x + points[18].x + points[19].x) / 4
  val bottomY = (points[16].y + points[17].y + points[18].y + points[19].y) / 4
  // 脸从头顶到下巴的方向是 (dx, dy)；atan2(-dx, dy) 给出的角度顺时针为正
  return wrapRoll(Math.toDegrees(atan2(-(bottomX - topX).toDouble(), (bottomY - topY).toDouble())).toFloat())
}
