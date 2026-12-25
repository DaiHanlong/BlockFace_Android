package com.blockface.app.geometry

import com.blockface.app.model.FaceOutline
import com.blockface.app.model.Follow
import com.blockface.app.model.Sticker
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** 画面坐标系里的矩形，单位是像素。不用 android.graphics.RectF，几何层才能脱离 Android 做单测。 */
data class Bounds(val left: Float, val top: Float, val right: Float, val bottom: Float) {
  val width: Float get() = right - left
  val height: Float get() = bottom - top
  val centerX: Float get() = (left + right) / 2
  val centerY: Float get() = (top + bottom) / 2
}

/**
 * 一次手势回调的增量：手指中点、自上次回调以来的平移（都是画面像素）、
 * 缩放倍数、旋转角度（顺时针度数）。单指拖动就是 zoom = 1、rotation = 0 的特例。
 */
data class TransformGesture(
  val centroidX: Float,
  val centroidY: Float,
  val panX: Float,
  val panY: Float,
  val zoom: Float,
  val rotation: Float,
)

/**
 * 贴纸几何。全部是纯函数，坐标一律用「画面像素」：
 * 原点在画面左上角，宽 frameW、高 frameH，画面是竖直显示方向。
 */
object StickerGeometry {

  /**
   * 贴纸未旋转时的外接矩形：宽 = widthFraction × 画面宽；
   * 高按 [Sticker.heightFraction] × 画面高，没有单独给高度时（固定贴纸）按图片宽高比由宽推出。
   * 跟随贴纸宽高各自按脸框算，所以同一个位图画在竖脸上会被拉长，盖住的是脸框而不是正方形。
   */
  fun rectIn(sticker: Sticker, frameW: Float, frameH: Float): Bounds {
    val width = sticker.widthFraction * frameW
    val height = sticker.heightFraction?.times(frameH) ?: (width * sticker.imageHeight / sticker.imageWidth)
    val cx = sticker.centerX * frameW
    val cy = sticker.centerY * frameH
    return Bounds(cx - width / 2, cy - height / 2, cx + width / 2, cy + height / 2)
  }

  // ---------- 遮挡贴纸的形状（Sticker.faceShaped） ----------
  //
  // 1.4.3/1.4.4 把圆底的笑脸当成一个椭圆贴在脸上，1.4.5 改成贴脸的圆角矩形，都要比脸框大一圈
  // （圆要盖住额头的两个上角得大到 1.22–1.27 倍，矩形每边宽出 7%），龙哥一直觉得遮挡太大。
  // 1.4.6 起贴纸只露出脸的轮廓（Sticker.outline，见 FaceOutline）：就是 ML Kit 的脸部描点连成的多边形本身，
  // 额头顺着发际线、两颊贴着皮肤，不往外扩（龙哥拍板：下颌两侧露出的一条皮肤可以接受）。

  /**
   * 位图比贴纸的框大这么多倍。内置的笑脸、爱心眼笑脸位图是直径 100 的圆（画布 108），可见的圆半径是位图半边的 100/108；
   * 「不确定」的形状（1.4.5 的圆角矩形，见 FaceOutline.uncertain）的角离中心 1.40 个半框，要盖住它至少得 1.52 倍，
   * 这里再留一点给位图边缘的抗锯齿。正常帧的轮廓比那个形状小一圈，更没问题。
   * 眼睛和嘴都在位图中间，放大后还是落在露出来的这一块里
   */
  const val FACE_BITMAP_SCALE = 1.6f

  /**
   * 余量（[com.blockface.app.model.FaceSample.slack]）到这么多，遮挡贴纸的形状就完全是「不确定」的形状，
   * 再小按比例向它靠近。离线扫描里缺口当中的点余量至少 0.3，缺口两头的真实点和之后的点从 0.3 多按 0.82 逐点衰减，
   * 大约一秒内回到贴着轮廓；实时录制里正常帧的余量多在 0.01–0.05，只是略鼓一点。
   */
  const val UNCERTAIN_SLACK = 0.15f

  /** 余量对应多少「不确定」的成分：0 是原轮廓，1 是完全按「不确定」的形状 */
  fun uncertainShare(slack: Float): Float = (slack / UNCERTAIN_SLACK).coerceIn(0f, 1f)

  /**
   * 遮挡贴纸可见形状的顶点（画面像素，x0,y0,x1,y1…）：轮廓在脸的坐标里的各个点，按贴纸的框放大、放到框的中心上。
   * **不转倾角**：顶点是贴纸还正着时的位置，倾角由使用方转（贴纸的位图就是先转画布再画的，形状要跟着转同一个角度；
   * 这里要是也转一遍就转了两次——脸正着的时候看不出来，手机横过来时会翻个個）。
   * 没有轮廓（不知道脸的形状）时是「不确定」的形状。三个宿主都拿它 clipPath，贴纸层、导出、相机看到的是同一个形状。
   */
  fun facePoints(sticker: Sticker, frameW: Float, frameH: Float): FloatArray {
    val rect = rectIn(sticker, frameW, frameH)
    val local = FaceOutline.localPoints(sticker.outline.ifEmpty { FaceOutline.uncertain })
    val points = FloatArray(local.size)
    var k = 0
    while (k < local.size) {
      points[k] = rect.centerX + local[k] * rect.width
      points[k + 1] = rect.centerY + local[k + 1] * rect.height
      k += 2
    }
    return points
  }

  /** 遮挡贴纸位图的绘制范围：贴纸的框绕中心放大 [FACE_BITMAP_SCALE] 倍。露出来的部分由 [facePoints] 围出来的形状决定 */
  fun faceBitmapRect(rect: Bounds): Bounds {
    val width = rect.width * FACE_BITMAP_SCALE
    val height = rect.height * FACE_BITMAP_SCALE
    return Bounds(rect.centerX - width / 2, rect.centerY - height / 2, rect.centerX + width / 2, rect.centerY + height / 2)
  }

  /** 画面上的点 (x, y) 在不在遮挡贴纸的可见形状里 */
  fun faceContains(sticker: Sticker, x: Float, y: Float, frameW: Float, frameH: Float): Boolean {
    val rect = rectIn(sticker, frameW, frameH)
    val radians = sticker.rotation * PI / 180
    val cos = cos(radians).toFloat()
    val sin = sin(radians).toFloat()
    val dx = x - rect.centerX
    val dy = y - rect.centerY
    // 画面 y 轴向下，顺时针转 θ 的贴纸相当于把局部坐标乘 [cos, -sin; sin, cos]；这里求它的逆，再除以框的宽高换成轮廓的单位
    val u = (dx * cos + dy * sin) / rect.width
    val v = (-dx * sin + dy * cos) / rect.height
    return FaceOutline.contains(sticker.outline.ifEmpty { FaceOutline.uncertain }, u, v)
  }

  /**
   * 命中测试：返回点 (x, y) 落在最上层的贴纸，没点到返回 null。
   * 点先反向旋转到贴纸自己的坐标系再判断，所以贴纸转过了也点得中。
   * 遮挡贴纸只认它的可见形状：框里、轮廓外面的地方点不中。
   */
  fun hitTest(stickers: List<Sticker>, x: Float, y: Float, frameW: Float, frameH: Float): Sticker? {
    for (sticker in stickers.asReversed()) {
      if (sticker.faceShaped) {
        if (faceContains(sticker, x, y, frameW, frameH)) return sticker
        continue
      }
      val rect = rectIn(sticker, frameW, frameH)
      val rad = (sticker.rotation * PI / 180).toFloat()
      val cos = cos(rad)
      val sin = sin(rad)
      val dx = x - rect.centerX
      val dy = y - rect.centerY
      // 画面 y 轴向下，顺时针转 θ 的贴纸相当于把局部坐标乘 [cos, -sin; sin, cos]；这里求它的逆
      val localX = dx * cos + dy * sin
      val localY = -dx * sin + dy * cos
      if (abs(localX) <= rect.width / 2 && abs(localY) <= rect.height / 2) return sticker
    }
    return null
  }

  /**
   * 手势的纯函数：贴纸绕手势中心缩放、旋转，再跟着手势平移，最后钳制在画面内。
   * 这样贴纸上被手指捏住的那一点始终跟着手指走。
   */
  fun applyGesture(sticker: Sticker, gesture: TransformGesture, frameW: Float, frameH: Float): Sticker {
    val moved = move(sticker, gesture, frameW, frameH, Sticker.MIN_WIDTH_FRACTION..Sticker.MAX_WIDTH_FRACTION)
    // 钳制：贴纸中心不许离开画面，贴纸至少留一半在画面里，不会丢
    return moved.copy(centerX = moved.centerX.coerceIn(0f, 1f), centerY = moved.centerY.coerceIn(0f, 1f))
  }

  /**
   * 跟随贴纸的手势：和 [applyGesture] 一样绕手势中心缩放、跟着手势平移，只有三处不同。
   * 不旋转：跟随贴纸的倾角始终等于脸的倾角（1.4.5 起）。不钳在画面里：它的位置由脸决定，脸走到画面边上时贴纸跟着出去一点是对的，
   * 钳回来反而会让它偏离脸。宽度的上限比固定贴纸的高得多：又宽又扁的贴纸要盖住脸，本来就很宽。
   * 传进来的和返回的都是某一刻的绝对位置。
   */
  fun applyFollowGesture(sticker: Sticker, gesture: TransformGesture, frameW: Float, frameH: Float): Sticker =
    move(sticker, gesture.copy(rotation = 0f), frameW, frameH, Follow.MIN_WIDTH_FRACTION..Follow.MAX_WIDTH_FRACTION)

  /**
   * 绕手势中心缩放、旋转，再跟着手势平移，不钳位置；宽度限制在 [widthRange] 里。
   * 有单独高度（跟随贴纸）时高度按实际生效的同一个倍数缩放，保持贴纸被拉成的长宽比对脸的比例不变。
   */
  private fun move(
    sticker: Sticker,
    gesture: TransformGesture,
    frameW: Float,
    frameH: Float,
    widthRange: ClosedFloatingPointRange<Float>,
  ): Sticker {
    // 缩放被上下限截断时，位置也按截断后的实际倍数算，否则手指捏住的点会和贴纸错开
    val newWidth = (sticker.widthFraction * gesture.zoom).coerceIn(widthRange.start, widthRange.endInclusive)
    val scale = if (sticker.widthFraction != 0f) newWidth / sticker.widthFraction else 1f
    val newHeight = sticker.heightFraction?.let { it * scale }
    val rad = (gesture.rotation * PI / 180).toFloat()
    val cos = cos(rad)
    val sin = sin(rad)
    val dx = sticker.centerX * frameW - gesture.centroidX
    val dy = sticker.centerY * frameH - gesture.centroidY
    // 新中心 = 手势中心 + 平移 + （原中心相对手势中心的偏移）缩放并旋转之后
    val cx = gesture.centroidX + gesture.panX + (dx * cos - dy * sin) * scale
    val cy = gesture.centroidY + gesture.panY + (dx * sin + dy * cos) * scale
    return sticker.copy(
      centerX = cx / frameW,
      centerY = cy / frameH,
      widthFraction = newWidth,
      rotation = sticker.rotation + gesture.rotation,
      heightFraction = newHeight,
    )
  }
}
