package com.blockface.app.ui.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.blockface.app.R
import com.blockface.app.model.TrimRange
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** 这次触摸在操作什么 */
private enum class Target {
  NONE, // 时长还不知道，没有可操作的东西
  START, // 左把手
  END, // 右把手
  PLAYHEAD, // 播放头：按在缩略图带上拖动就是定位
}

/** 这次触摸进行到哪一步 */
private enum class TouchMode {
  IDLE, // 没在操作
  PRESS, // 按下了但还没超过 touchSlop，可能是一次点击
  DRAG, // 正在拖动
}

/**
 * 裁剪时间轴：一条缩略图带代表整段视频，两端的把手调保留区间，区间之外压暗，琥珀色的线是当前播放位置。
 * 这里只做绘制和事件分发：区间的夹紧规则在 TrimRange 里，播放器和导出都归 ViewModel。
 * 一期时间轴是固定的，总是代表整段视频，不滚动也不缩放。
 */
class TrimRangeView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

  /** 把触摸翻译成意图之后，交给持有区间的一方（EditorViewModel）去改数据。时间都是原视频的时间 */
  interface Callbacks {
    /** 把手拖动中，区间变成了 range。只更新数据，不要在这时动播放器 */
    fun onTrimChange(range: TrimRange)

    /** 把手松开，或者这次触摸被系统打断：这时再让播放器按新区间播 */
    fun onTrimReleased()

    /** 拖动播放头：定位到原视频的 sourceTimeMs */
    fun onScrub(sourceTimeMs: Long)

    /** 播放头松开 */
    fun onScrubReleased()
  }

  var callbacks: Callbacks? = null

  /** 裁剪区间。视频时长还不知道时是 null，这时只画缩略图带 */
  var trim: TrimRange? = null
    set(value) {
      if (field == value) return
      field = value
      invalidate()
    }

  /** 播放头在原视频里的位置（毫秒）。落在保留区间外时画在离它最近的区间边上 */
  var playbackTimeMs: Long = 0L
    set(value) {
      if (field == value) return
      field = value
      invalidate()
    }

  /** 画面转正后的宽 / 高，决定一格缩略图多宽。拿到之前按 16:9 占位 */
  var aspectRatio: Float = 16f / 9f
    set(value) {
      if (field == value) return
      field = value
      invalidate()
    }

  /** 缩略图，按时间先后排；没有缩略图的地方就是缩略图带的底色 */
  var thumbnails: List<Bitmap?> = emptyList()
    set(value) {
      field = value
      invalidate()
    }

  private val density = resources.displayMetrics.density
  private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

  private val trackHeight = TRACK_HEIGHT_DP * density

  /** 缩略图带离左右两边的距离，等于把手的可点半径：两端的把手整个可点区域都在 View 里 */
  private val inset = HANDLE_HIT_RADIUS_DP * density
  private val handleWidth = 14 * density

  /** 把手和播放头比缩略图带上下各长出来一点 */
  private val handleOverhang = 4 * density
  private val lineWidth = 2 * density

  private val trackTop: Float
    get() = paddingTop.toFloat()

  private val trackBottom: Float
    get() = trackTop + trackHeight

  private val trackLeft: Float
    get() = inset

  private val trackRight: Float
    get() = width - inset

  private val trackPaint = Paint().apply { color = context.getColor(R.color.trim_track) }
  private val shadePaint = Paint().apply { color = context.getColor(R.color.trim_shade) }
  private val playheadPaint = Paint().apply { color = context.getColor(R.color.trim_playhead) }
  private val handlePaint =
    Paint().apply {
      color = Color.WHITE
      isAntiAlias = true
    }
  private val borderPaint = Paint().apply { color = Color.WHITE }
  private val handleMarkPaint = Paint().apply { color = context.getColor(R.color.trim_handle_mark) }
  private val bitmapPaint = Paint().apply { isFilterBitmap = true }

  /** 绘制时反复用的矩形，不在 onDraw 里新建对象 */
  private val rect = RectF()

  private var touchMode = TouchMode.IDLE

  /** 这次触摸操作的是什么，按下时就定下来 */
  private var target = Target.NONE

  private var downX = 0f

  private var grabOffsetX = 0f

  override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
    setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), measureHeight(heightMeasureSpec))
  }

  /** 想要的高度是缩略图带加上下留白（留给把手和播放头长出来的那一点）；布局里指定了高度就用指定的 */
  private fun measureHeight(spec: Int): Int {
    val wanted = trackHeight.roundToInt() + paddingTop + paddingBottom
    return when (MeasureSpec.getMode(spec)) {
      MeasureSpec.EXACTLY -> MeasureSpec.getSize(spec)
      MeasureSpec.AT_MOST -> min(wanted, MeasureSpec.getSize(spec))
      else -> wanted
    }
  }

  override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
    super.onSizeChanged(w, h, oldw, oldh)
    excludeSystemGestures()
  }

  /**
   * 时间轴横贯屏幕底部，两端的把手离屏幕边缘很近。全屏手势下从边缘起手会被系统当成「返回」，
   * 所以把这块区域从系统手势里让出来。
   */
  private fun excludeSystemGestures() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
    systemGestureExclusionRects = listOf(Rect(0, 0, width, height))
  }

  override fun onDraw(canvas: Canvas) {
    val range = trim
    canvas.drawRect(trackLeft, trackTop, trackRight, trackBottom, trackPaint)
    drawThumbnails(canvas)
    if (range == null) return

    val startX = timeToX(range.startMs)
    val endX = timeToX(range.endMs)
    // 保留区间之外压暗；保留区间的上下各画一条白线
    canvas.drawRect(trackLeft, trackTop, startX, trackBottom, shadePaint)
    canvas.drawRect(endX, trackTop, trackRight, trackBottom, shadePaint)
    canvas.drawRect(startX, trackTop, endX, trackTop + lineWidth, borderPaint)
    canvas.drawRect(startX, trackBottom - lineWidth, endX, trackBottom, borderPaint)

    val playX = timeToX(playbackTimeMs).coerceIn(startX, endX)
    canvas.drawRect(playX - lineWidth, trackTop - handleOverhang, playX + lineWidth, trackBottom + handleOverhang, playheadPaint)

    drawHandle(canvas, startX)
    drawHandle(canvas, endX)
  }

  /** 缩略图从左到右铺满缩略图带。一格的宽高比和画面一样，缩略图不裁也不变形；格子比缩略图多时相邻格子重复用同一张 */
  private fun drawThumbnails(canvas: Canvas) {
    val count = thumbnails.size
    if (count == 0) return
    val cellWidth = (trackHeight * aspectRatio).coerceAtLeast(0.1f)
    val cellCount = ceil((trackRight - trackLeft) / cellWidth).toInt()
    canvas.save()
    canvas.clipRect(trackLeft, trackTop, trackRight, trackBottom)
    for (i in 0 until cellCount) {
      val thumbnail = thumbnails[i * count / cellCount] ?: continue
      val left = trackLeft + i * cellWidth
      rect.set(left, trackTop, left + cellWidth, trackBottom)
      canvas.drawBitmap(thumbnail, null, rect, bitmapPaint)
    }
    canvas.restore()
  }

  /** 把手：白色的圆头竖条，中段一道深色横线，看得出是可以左右拖的东西 */
  private fun drawHandle(canvas: Canvas, x: Float) {
    rect.set(x - handleWidth / 2, trackTop - handleOverhang, x + handleWidth / 2, trackBottom + handleOverhang)
    canvas.drawRoundRect(rect, handleWidth / 2, handleWidth / 2, handlePaint)
    val half = handleWidth * 0.28f
    val centerY = (trackTop + trackBottom) / 2
    canvas.drawRect(x - half, centerY - lineWidth / 2, x + half, centerY + lineWidth / 2, handleMarkPaint)
  }

  /** 原视频时间 → 这一点的 x。原视频的开头在缩略图带左端，结尾在右端 */
  private fun timeToX(timeMs: Long): Float {
    val range = trim ?: return trackLeft
    return trackLeft + timeMs.toFloat() / range.sourceDurationMs * (trackRight - trackLeft)
  }

  /** x → 原视频时间，夹在 0 到原视频时长之间 */
  private fun timeAt(x: Float): Long {
    val range = trim ?: return 0L
    return ((x - trackLeft).toDouble() / (trackRight - trackLeft) * range.sourceDurationMs)
      .roundToLong()
      .coerceIn(0L, range.sourceDurationMs)
  }

  /** 按下点落在哪个把手的可点范围内就是哪个把手（都够得着时取更近的那个），不然就是播放头 */
  private fun targetAt(x: Float): Target {
    val range = trim ?: return Target.NONE
    val toStart = abs(x - timeToX(range.startMs))
    val toEnd = abs(x - timeToX(range.endMs))
    if (toStart <= inset || toEnd <= inset) return if (toStart <= toEnd) Target.START else Target.END
    return Target.PLAYHEAD
  }

  override fun onTouchEvent(event: MotionEvent): Boolean {
    when (event.actionMasked) {
      MotionEvent.ACTION_DOWN -> {
        downX = event.x
        target = targetAt(event.x)
        grabOffsetX = grabOffsetFor(event.x)
        touchMode = TouchMode.PRESS
      }
      MotionEvent.ACTION_MOVE -> {
        if (touchMode == TouchMode.PRESS && abs(event.x - downX) > touchSlop) touchMode = TouchMode.DRAG
        if (touchMode == TouchMode.DRAG) drag(event.x)
      }
      MotionEvent.ACTION_UP -> {
        if (touchMode == TouchMode.PRESS) {
          // 自己处理点击时也要调 performClick，无障碍服务才收得到点击事件
          performClick()
          if (target == Target.PLAYHEAD) tapPlayhead()
        } else if (touchMode == TouchMode.DRAG) {
          finishDrag()
        }
        touchMode = TouchMode.IDLE
      }
      MotionEvent.ACTION_CANCEL -> {
        // 被系统打断时拖动已经生效了，同样要收尾，不然播放器一直停在旧区间上
        if (touchMode == TouchMode.DRAG) finishDrag()
        touchMode = TouchMode.IDLE
      }
    }
    return true
  }

  private fun drag(x: Float) {
    val range = trim ?: return
    val time = timeAt(x - grabOffsetX)
    when (target) {
      Target.START -> callbacks?.onTrimChange(range.moveStart(time))
      Target.END -> callbacks?.onTrimChange(range.moveEnd(time))
      Target.PLAYHEAD -> scrubTo(time)
      Target.NONE -> Unit
    }
  }

  /** 把播放头放到原视频的 timeMs 处：先让它跟手显示，再让播放器定位 */
  private fun scrubTo(timeMs: Long) {
    playbackTimeMs = timeMs
    callbacks?.onScrub(timeMs)
  }

  private fun finishDrag() {
    when (target) {
      Target.START, Target.END -> callbacks?.onTrimReleased()
      Target.PLAYHEAD -> callbacks?.onScrubReleased()
      Target.NONE -> Unit
    }
  }

  /** 轻点缩略图带：播放头跳到点的地方，一落一起就算一次拖动 */
  private fun tapPlayhead() {
    scrubTo(timeAt(downX))
    callbacks?.onScrubReleased()
  }

  /** 按下点离所按把手中心多远。拖动时减掉它，把手不会一拖就跳到手指底下 */
  private fun grabOffsetFor(x: Float): Float {
    val range = trim ?: return 0f
    return when (target) {
      Target.START -> x - timeToX(range.startMs)
      Target.END -> x - timeToX(range.endMs)
      else -> 0f
    }
  }

  private companion object {
    /** 缩略图带的高度 */
    const val TRACK_HEIGHT_DP = 36f

    /** 把手的可点半径。可点范围是 48dp 宽 × 整个 View 高，都不少于 44dp */
    const val HANDLE_HIT_RADIUS_DP = 24f
  }
}
