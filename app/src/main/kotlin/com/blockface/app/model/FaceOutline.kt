package com.blockface.app.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 脸部轮廓：遮挡贴纸的可见形状，也是 [FaceSample.outline] 的格式（1.4.6 起）。
 *
 * 就是 ML Kit `FaceContour.FACE` 的轮廓点连成的多边形本身（龙哥拍板：按描点裁剪，不往外扩、不留余量）。
 * 点记在脸自己的坐标里：原点是脸框中心，u 以脸框的半宽为单位、v 以半高为单位（脸框的四条边在 ±0.5），
 * 顺序照 ML Kit 给的顺序（从头顶起绕一圈）。记在脸的坐标里，脸挪动、变大、转个角度，轮廓跟着脸框走；
 * 相邻两个采样点之间逐点线性插值，就是中间那一刻的轮廓。
 *
 * ML Kit 的描点在头顶正中、脸颊最宽处、下巴最低点是贴着皮肤的；下颌两侧偏在皮肤里面（圆下颌的皮肤超出描点
 * 0.05–0.15 个脸高），额头两角偏里 0.03–0.05。这两处会露出一条皮肤，是 1.4.6 有意接受的（见交付报告 1.4.6 一节）。
 * ML Kit 没给轮廓点时轮廓是空的，按 [uncertain] 画。
 */
object FaceOutline {

  /** 「不确定」的形状相邻两个点之间的方向角（10°，一圈 36 个点） */
  private const val STEP = 2.0 * PI / 36

  /** 「不确定」的形状是脸框的这么多倍宽高：1.4.5 的遮挡贴纸就是脸框 × 1.14 的圆角矩形，离线重放和实时合成都验证过它盖得住 */
  private const val UNCERTAIN_SIZE = 0.57f

  /** 「不确定」的形状的圆角半径，占半宽、半高的比例（和 1.4.5 一样） */
  private const val UNCERTAIN_CORNER = 0.45f

  /**
   * 「不确定」的形状：脸框 × 1.14 的圆角矩形（每 10° 一个点）。没有描点的时候（ML Kit 没给轮廓点），
   * 和余量大的时候（漏检缺口里、检测结果迟迟没回来，见 [towardUncertain]）按它画：位置不准的时候要靠大一圈兜住脸。
   */
  val uncertain: List<Float> by lazy {
    List(72) { i ->
      val angle = (i / 2) * STEP
      val radius = roundedRectRadius(angle)
      if (i % 2 == 0) radius * cos(angle).toFloat() else radius * sin(angle).toFloat()
    }
  }

  /** 圆角矩形在 direction 这个方向上离中心多远（半宽、半高是 [UNCERTAIN_SIZE]，圆角半径是它的 [UNCERTAIN_CORNER] 倍） */
  private fun roundedRectRadius(direction: Double): Float {
    val cos = abs(cos(direction))
    val sin = abs(sin(direction))
    val radius = UNCERTAIN_SIZE * UNCERTAIN_CORNER
    val along = UNCERTAIN_SIZE / max(cos, sin)
    // 射线和方框的边的交点离角不够远（还在直边上），就是它；落到角的范围里再和角上的四分之一圆求交
    if (min(cos, sin) * along <= UNCERTAIN_SIZE - radius) return along.toFloat()
    val corner = UNCERTAIN_SIZE - radius
    val projection = corner * (cos + sin)
    return (projection + sqrt(projection * projection - 2.0 * corner * corner + radius * radius)).toFloat()
  }

  /**
   * 两个轮廓之间按 t 插值（逐点）。两个轮廓的点数不一样就没法逐点对应，结果是空。
   * 点是照 ML Kit 的固定顺序记的（第 0 个在头顶正中、第 18 个在下巴正中），逐点插值才是同一处皮肤对同一处皮肤。
   */
  fun lerp(from: List<Float>, to: List<Float>, t: Float): List<Float> {
    if (from.isEmpty() || from.size != to.size) return emptyList()
    return List(from.size) { from[it] + (to[it] - from[it]) * t }
  }

  /**
   * 倾角被翻过来（差了 180°）之后这份轮廓该是什么样，见 [alignRoll]。
   * 两件事一起做：点绕脸框中心转 180°；序号也挪半圈。
   * ML Kit 把倒着的脸当成正脸标的时候，它的「第 k 个点」物理上其实是「第 k + 半圈个点」（它说是头顶的其实是下巴）。
   * 倾角翻成真的之后，第 k 个点应该是真实的第 k 个点（和前后正常检出的点才是同一处皮肤，逐点插值才对得上），
   * 也就是把原来的第 k + 半圈个点转 180° 放过来。只转 180° 不挪序号的话，额头和下巴的点是同一圈，但和相邻的点对不上。
   */
  fun flipped(outline: List<Float>): List<Float> {
    val count = outline.size / 2
    if (count < 3) return outline
    return List(outline.size) { i -> -outline[2 * ((i / 2 + count / 2) % count) + (i and 1)] }
  }

  /**
   * 按连续性纠正一个样本的倾角（见 [rollAfter]）。轮廓是按「哪边是额头」记的：倾角翻过来，轮廓也要跟着翻
   * （见 [flipped]），不然贴纸的形状上下颠倒，额头那一段会盖到下巴上。
   */
  fun alignRoll(sample: FaceSample, previousRoll: Float): FaceSample {
    val roll = sample.roll.rollAfter(previousRoll)
    return if (roll == sample.roll) sample else sample.copy(roll = roll, outline = flipped(sample.outline))
  }

  /**
   * 余量越大，形状越靠近「不确定」的形状：share 是 0 就是原轮廓，是 1 就是 [uncertain]。
   * 每个点沿着「中心到它自己」的方向往外走，走到圆角矩形的边上为止，share 是走了全程的多少。
   * 没有轮廓（不知道脸的形状）时一律按 [uncertain]。
   */
  fun towardUncertain(outline: List<Float>, share: Float): List<Float> {
    if (outline.size < 6) return uncertain
    if (share <= 0f) return outline
    if (share >= 1f) return uncertain
    return List(outline.size) { i ->
      val value = outline[i]
      val other = outline[i xor 1]
      val reach = roundedRectRadius(atan2(other.toDouble(), value.toDouble()))
      val distance = hypot(value, other)
      // 这个点要放大到圆角矩形边上的倍数；点就在中心上时没有方向，不动它
      val factor = if (distance > 0f) reach / distance else 1f
      value + (value * factor - value) * share
    }
  }

  /** 轮廓的顶点（u0,v0,u1,v1…），单位同 [FaceSample.outline]：脸框的半宽、半高是 0.5 */
  fun localPoints(outline: List<Float>): FloatArray = outline.toFloatArray()

  /** 脸的坐标里的点 (u, v) 在不在轮廓里（射线法，凹多边形也算得对）。点太少围不出面积时不在 */
  fun contains(outline: List<Float>, u: Float, v: Float): Boolean {
    val size = outline.size / 2
    if (size < 3) return false
    var inside = false
    var j = size - 1
    for (i in 0 until size) {
      val xi = outline[2 * i]
      val yi = outline[2 * i + 1]
      val xj = outline[2 * j]
      val yj = outline[2 * j + 1]
      // 从 (u, v) 向右的水平射线穿过这条边
      if ((yi > v) != (yj > v) && u < (xj - xi) * (v - yi) / (yj - yi) + xi) inside = !inside
      j = i
    }
    return inside
  }
}
