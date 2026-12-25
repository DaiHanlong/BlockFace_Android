package com.blockface.app.ui.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.blockface.app.geometry.LayerMapping
import com.blockface.app.geometry.StickerGeometry
import com.blockface.app.geometry.TransformGesture
import com.blockface.app.model.Sticker
import com.blockface.app.model.StickerLayout
import com.blockface.app.render.StickerRenderer
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** 这次触摸进行到哪一步 */
private enum class Mode {
  IDLE, // 没在操作，或者这次触摸已经确定什么都不做
  PRESS, // 按下了但还没超过 touchSlop，可能是一次点击
  TRANSFORM, // 正在拖动、缩放、旋转
}

/**
 * 贴纸层：画贴纸、选中框和删除钮，并把触摸翻译成「选中 / 删除 / 手势」三件事。
 * 这里只做事件分发，几何计算都交给 geometry 里的纯函数。
 * 它必须和画面框（FrameBox）一样大：层上的像素就是画面上的像素。
 */
class StickerLayerView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

  /** 把触摸翻译成意图之后，交给持有布局的一方（EditorViewModel）去改数据 */
  interface Callbacks {
    fun onSelect(id: String?)

    fun onDelete(id: String)

    /** gesture 里的坐标是画面像素；frameW、frameH 是本层的大小 */
    fun onTransform(id: String, gesture: TransformGesture, frameW: Float, frameH: Float)
  }

  var callbacks: Callbacks? = null

  var layout: StickerLayout = StickerLayout()
    set(value) {
      field = value
      invalidate()
    }

  var selectedId: String? = null
    set(value) {
      field = value
      invalidate()
    }

  var bitmaps: Map<String, Bitmap> = emptyMap()
    set(value) {
      field = value
      invalidate()
    }

  /**
   * 是否把整个贴纸层左右镜像。相机页的前置预览是镜像的时候打开：画出来的贴纸和预览一致，手指点到哪张就是哪张。
   * 成片不受这里影响。默认关闭，编辑页的画面不镜像。
   */
  var mirrorX: Boolean
    get() = mapping.mirrorX
    set(value) {
      if (value == mapping.mirrorX) return
      mapping.mirrorX = value
      invalidate()
    }

  /** 布局坐标和画布坐标互转的唯一入口 */
  private val mapping = LayerMapping()

  private val density = resources.displayMetrics.density
  private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
  private val borderPaint =
    Paint().apply {
      color = Color.WHITE
      style = Paint.Style.STROKE
      strokeWidth = 2 * density
      isAntiAlias = true
    }
  private val deletePaint =
    Paint().apply {
      color = 0xFFE53935.toInt()
      isAntiAlias = true
    }
  private val crossPaint =
    Paint().apply {
      color = Color.WHITE
      style = Paint.Style.STROKE
      strokeWidth = 2 * density
      strokeCap = Paint.Cap.ROUND
      isAntiAlias = true
    }

  /** 删除钮的可见半径，以及更大的可点半径（手指点不准） */
  private val deleteRadius = 12 * density
  private val deleteHitRadius = 22 * density

  private var mode = Mode.IDLE

  /** 手指按下的位置：拖动时判断按在哪张贴纸上，点击时用来做命中 */
  private var downX = 0f
  private var downY = 0f

  /** 单指拖动时上一次的位置 */
  private var lastX = 0f
  private var lastY = 0f

  /** 这次手势正在操作哪张贴纸 */
  private var targetId: String? = null

  // 两指手势跟踪的两根手指的 pointer id，以及它们上一次的中点、间距、连线角度
  private var pointerA = MotionEvent.INVALID_POINTER_ID
  private var pointerB = MotionEvent.INVALID_POINTER_ID
  private var prevCentroidX = 0f
  private var prevCentroidY = 0f
  private var prevDistance = 0f
  private var prevAngle = 0.0

  /** 固定贴纸（布局里的）。参与绘制、命中和选中框 */
  private val drawable: List<Sticker>
    get() = layout.stickers.filter { bitmaps.containsKey(it.imagePath) }

  /**
   * 叠在最上层的只读贴纸（相机页实时跟脸的遮挡贴纸）：只画，不参与命中和选中框，
   * 免得用户点到一张跟着脸动的贴纸把它当成固定贴纸拖走。位图也要在 [bitmaps] 里。
   */
  var overlayStickers: List<Sticker> = emptyList()
    set(value) {
      if (value == field) return
      field = value
      invalidate()
    }

  /**
   * 触摸坐标（像素）到布局坐标（画面像素）的唯一入口：按下、移动、两指中点都先经过这里，
   * 命中和手势才不会和画出来的对不上。归一化坐标和像素的换算在 geometry 里（乘 frameW、frameH）。
   * 贴纸层和画面框等大，两个坐标系的差别只有 mirrorX 一种，见 LayerMapping。
   */
  private fun toFrameX(x: Float) = mapping.toFrameX(x, width)

  private fun toFrameY(y: Float) = y

  override fun onDraw(canvas: Canvas) {
    // 镜像时以画布中线为轴水平翻转，贴纸、选中框、删除钮一起翻；下面照常按布局坐标画
    canvas.save()
    canvas.scale(mapping.canvasScaleX, 1f, width / 2f, 0f)
    drawContent(canvas)
    canvas.restore()
  }

  private fun drawContent(canvas: Canvas) {
    val items = drawable
    // 固定贴纸在下，相机页的实时遮挡贴纸在最上面
    val visible = if (overlayStickers.isEmpty()) items else items + overlayStickers
    StickerRenderer.draw(canvas, visible, width.toFloat(), height.toFloat(), bitmaps)
    // 选中框和删除钮只给可操作的贴纸画（布局里的贴纸，不含相机页叠在上面的实时遮挡贴纸），画在所有贴纸之上
    val selected = items.lastOrNull { it.id == selectedId } ?: return
    val rect = StickerGeometry.rectIn(selected, width.toFloat(), height.toFloat())
    canvas.save()
    canvas.rotate(selected.rotation, rect.centerX, rect.centerY)
    if (selected.faceShaped) {
      // 跟着脸的遮挡贴纸没有方框：沿着它的可见形状画一圈（顶点是正着时的位置，画布已经按倾角转过了）
      canvas.drawPath(StickerRenderer.facePath(selected, width.toFloat(), height.toFloat()), borderPaint)
    } else {
      canvas.drawRect(rect.left, rect.top, rect.right, rect.bottom, borderPaint)
    }
    canvas.restore()
    val (cx, cy) = deleteButtonCenter(selected)
    canvas.drawCircle(cx, cy, deleteRadius, deletePaint)
    val k = deleteRadius * 0.45f
    canvas.drawLine(cx - k, cy - k, cx + k, cy + k, crossPaint)
    canvas.drawLine(cx - k, cy + k, cx + k, cy - k, crossPaint)
  }

  /** 删除钮中心：贴在选中框（旋转后）的右上角。中心被钳在本层范围内，贴纸贴边时按钮也不会跑到点不到的地方 */
  private fun deleteButtonCenter(sticker: Sticker): Pair<Float, Float> {
    val rect = StickerGeometry.rectIn(sticker, width.toFloat(), height.toFloat())
    val rad = (sticker.rotation * PI / 180).toFloat()
    // 未旋转时右上角相对中心是（宽/2, -高/2），顺时针转 rotation 之后：
    val cornerX = rect.centerX + rect.width / 2 * cos(rad) + rect.height / 2 * sin(rad)
    val cornerY = rect.centerY + rect.width / 2 * sin(rad) - rect.height / 2 * cos(rad)
    return cornerX.coerceIn(deleteRadius, width - deleteRadius) to
      cornerY.coerceIn(deleteRadius, height - deleteRadius)
  }

  override fun onTouchEvent(event: MotionEvent): Boolean {
    when (event.actionMasked) {
      MotionEvent.ACTION_DOWN -> {
        downX = toFrameX(event.x)
        downY = toFrameY(event.y)
        lastX = downX
        lastY = downY
        targetId = null
        mode = Mode.PRESS
      }
      MotionEvent.ACTION_POINTER_DOWN -> if (event.pointerCount == 2) startTwoFingers(event)
      MotionEvent.ACTION_MOVE ->
        if (mode == Mode.TRANSFORM && event.pointerCount >= 2) moveTwoFingers(event) else moveOneFinger(event)
      MotionEvent.ACTION_POINTER_UP -> onPointerUp(event)
      MotionEvent.ACTION_UP -> {
        if (mode == Mode.PRESS) {
          // 自己处理点击时也要调 performClick，无障碍服务才收得到点击事件
          performClick()
          tap()
        }
        mode = Mode.IDLE
      }
      MotionEvent.ACTION_CANCEL -> mode = Mode.IDLE
    }
    return true
  }

  /** 点击：点中删除钮就删；点到贴纸就选中它；点到空白处就取消选中 */
  private fun tap() {
    val items = drawable
    val selected = items.lastOrNull { it.id == selectedId }
    if (selected != null) {
      val (bx, by) = deleteButtonCenter(selected)
      if (hypot(downX - bx, downY - by) <= deleteHitRadius) {
        callbacks?.onDelete(selected.id)
        return
      }
    }
    callbacks?.onSelect(StickerGeometry.hitTest(items, downX, downY, width.toFloat(), height.toFloat())?.id)
  }

  /** 单指移动：超过 touchSlop 才算拖动 */
  private fun moveOneFinger(event: MotionEvent) {
    val x = toFrameX(event.x)
    val y = toFrameY(event.y)
    if (mode == Mode.PRESS) {
      // 按下的位置在贴纸上就抓住它；按在空白处，这次触摸什么都不做
      if (hypot(x - downX, y - downY) <= touchSlop) return
      val hit = StickerGeometry.hitTest(drawable, downX, downY, width.toFloat(), height.toFloat())
      mode = if (hit == null) Mode.IDLE else startGesture(hit.id)
    }
    if (mode == Mode.TRANSFORM) {
      dispatch(TransformGesture(x, y, x - lastX, y - lastY, 1f, 0f))
    }
    lastX = x
    lastY = y
  }

  /**
   * 两指手势作用在第一根手指按下的贴纸上；没按到贴纸就用当前选中的那张，不必把手指精确落在贴纸上。
   * 之后用 pointer id 跟踪这两根手指：第三根手指落下或抬起都不会打乱基准
   */
  private fun startTwoFingers(event: MotionEvent) {
    val id =
      StickerGeometry.hitTest(drawable, downX, downY, width.toFloat(), height.toFloat())?.id ?: selectedId
    pointerA = event.getPointerId(0)
    pointerB = event.getPointerId(1)
    rememberTwoFingers(event, 0, 1)
    mode = if (id == null) Mode.IDLE else startGesture(id)
  }

  /** 有手指抬起。抬起的不在跟踪的两根里就什么都不用做 */
  private fun onPointerUp(event: MotionEvent) {
    val lifted = event.getPointerId(event.actionIndex)
    if (lifted != pointerA && lifted != pointerB) return
    if (event.pointerCount == 2) {
      // 两指变一指：以剩下那根手指的当前位置为起点继续拖动，避免跳一下
      val rest = if (event.actionIndex == 0) 1 else 0
      lastX = toFrameX(event.getX(rest))
      lastY = toFrameY(event.getY(rest))
    } else {
      // 三指变两指：换成剩下的两根手指，重新记一次基准
      val rest = (0 until event.pointerCount).filter { it != event.actionIndex }
      pointerA = event.getPointerId(rest[0])
      pointerB = event.getPointerId(rest[1])
      rememberTwoFingers(event, rest[0], rest[1])
    }
  }

  /** 两指移动：贴纸跟着手指中点平移，并按两指间距的比例缩放、按连线转过的角度旋转 */
  private fun moveTwoFingers(event: MotionEvent) {
    val a = event.findPointerIndex(pointerA)
    val b = event.findPointerIndex(pointerB)
    if (a < 0 || b < 0) return
    val x1 = toFrameX(event.getX(a))
    val y1 = toFrameY(event.getY(a))
    val x2 = toFrameX(event.getX(b))
    val y2 = toFrameY(event.getY(b))
    val cx = (x1 + x2) / 2
    val cy = (y1 + y2) / 2
    val distance = hypot(x2 - x1, y2 - y1)
    // 两指连线的角度：画面 y 轴向下，顺时针转动时角度变大，和贴纸 rotation 的正方向一致。
    // 角度在 -180° 和 180° 之间来回跳时先换算成连续的，免得突然转一整圈
    var angle = atan2((y2 - y1).toDouble(), (x2 - x1).toDouble())
    if (angle - prevAngle > PI) angle -= 2 * PI else if (angle - prevAngle < -PI) angle += 2 * PI
    dispatch(
      TransformGesture(
        cx,
        cy,
        cx - prevCentroidX,
        cy - prevCentroidY,
        if (prevDistance > 0f) distance / prevDistance else 1f,
        Math.toDegrees(angle - prevAngle).toFloat(),
      )
    )
    prevCentroidX = cx
    prevCentroidY = cy
    prevDistance = distance
    prevAngle = angle
  }

  /** 记下第 a、b 根手指此刻的中点、间距、角度，作为下一次移动的基准 */
  private fun rememberTwoFingers(event: MotionEvent, a: Int, b: Int) {
    val x1 = toFrameX(event.getX(a))
    val y1 = toFrameY(event.getY(a))
    val x2 = toFrameX(event.getX(b))
    val y2 = toFrameY(event.getY(b))
    prevCentroidX = (x1 + x2) / 2
    prevCentroidY = (y1 + y2) / 2
    prevDistance = hypot(x2 - x1, y2 - y1)
    prevAngle = atan2((y2 - y1).toDouble(), (x2 - x1).toDouble())
  }

  /** 指定这次手势操作哪张贴纸，并顺手选中它 */
  private fun startGesture(id: String): Mode {
    targetId = id
    callbacks?.onSelect(id)
    return Mode.TRANSFORM
  }

  /** 把手势增量交给外部。外部改完数据会回流到 layout，触发重画 */
  private fun dispatch(gesture: TransformGesture) {
    val id = targetId ?: return
    callbacks?.onTransform(id, gesture, width.toFloat(), height.toFloat())
  }
}
