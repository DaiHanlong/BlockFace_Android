package com.blockface.app.model

import kotlin.math.abs
import kotlinx.serialization.Serializable

/**
 * 一张脸在某个时刻的位置：外接框的中心和宽高，都是竖直画面（转正后的画面，左上角是 (0, 0)）的归一化坐标，
 * 和贴纸是同一个坐标系。x 和宽以画面宽为单位，y 和高以画面高为单位。
 *
 * 框是跟着脸转的（1.4.5 起）：宽高是脸自己的「左右 × 上下」两条轴上的尺寸，[roll] 是脸相对画面转了多少。
 * 手机横着、倒着拿的时候脸在画面里是侧的、倒的，框跟着转，贴纸才贴得住。
 *
 * @param roll 脸的倾角，顺时针度数，范围 (-180, 180]。0 是头朝上；90 是头朝右（手机逆时针横过来）；180 是头朝下（手机倒着拿）。
 *   贴纸跟着它转：盖住的范围只看倾角对 180° 取余，但贴纸的图案有上下（眼睛在上、嘴在下），所以要把头朝哪边记清楚
 * @param slack 余量：这个点的位置有多不确定。刚检测到的是 0；缺口里插出来的、轨迹结束后停留的、还没等到检测结果的时候大于 0，
 *   贴纸按 (1 + slack) 放大，形状也越靠近「不确定」的形状。正常的帧不留余量，只有不确定的时候才放大
 * @param outline 脸的可见轮廓（1.4.6 起，见 [FaceOutline]）：ML Kit 的轮廓点在这个框的坐标里的位置（u0,v0,u1,v1…，
   *   框的中心是原点，四条边在 ±0.5）。空的表示不知道脸的形状
 */
@Serializable
data class FaceSample(
  val timeMs: Long,
  val cx: Float,
  val cy: Float,
  val w: Float,
  val h: Float,
  val roll: Float = 0f,
  val slack: Float = 0f,
  val outline: List<Float> = emptyList(),
)

/**
 * 一条人脸轨迹：被当成同一个人的脸，在一段时间里连续出现的位置。按时间先后排，每秒 10 个点。
 */
@Serializable
data class FaceTrack(val id: Int, val samples: List<FaceSample>) {

  val startMs: Long
    get() = samples.first().timeMs

  val endMs: Long
    get() = samples.last().timeMs

  /** 轨迹结束后贴纸还要再停一会儿，停到哪一刻 */
  val holdUntilMs: Long
    get() = endMs + HOLD_AFTER_END_MS

  /** timeMs 这一刻脸的位置，相邻两个点之间线性插值。timeMs 不在轨迹的时间范围里返回 null，也就是这时没有这张脸 */
  fun sampleAt(timeMs: Long): FaceSample? {
    if (samples.isEmpty() || timeMs < startMs || timeMs > endMs) return null
    val found = samples.binarySearchBy(timeMs) { it.timeMs }
    if (found >= 0) return samples[found]
    val next = -found - 1
    val before = samples[next - 1]
    val after = samples[next]
    val t = (timeMs - before.timeMs).toFloat() / (after.timeMs - before.timeMs)
    return FaceSample(
      timeMs,
      before.cx + (after.cx - before.cx) * t,
      before.cy + (after.cy - before.cy) * t,
      before.w + (after.w - before.w) * t,
      before.h + (after.h - before.h) * t,
      // 倾角走短的那一边：170° 和 -170° 只差 20°，不能从 0° 那边绕一大圈
      lerpRoll(before.roll, after.roll, t),
      before.slack + (after.slack - before.slack) * t,
      FaceOutline.lerp(before.outline, after.outline, t),
    )
  }

  /**
   * 遮挡时该按哪个位置贴。轨迹进行中就是 [sampleAt]；结束之后 [HOLD_AFTER_END_MS] 之内，停在最后一个点上，
   * 停留期间余量随时间加大（[HOLD_GROW_PER_SECOND]，封顶 [HOLD_GROW_MAX]）：最后一次检测之后脸可能还在动，
   * 贴纸原地停着会露出边缘，放大一点补上。
   * 开始之前 [COVER_BEFORE_START_MS] 之内，提前按第一个点盖住（可能是开头漏检了几帧，脸其实已经在画面里）。
   * 更早的位置不出现。开头同理，按第一个点的位置提前盖住，宁可多遮一会儿。
   */
  fun coverAt(timeMs: Long): FaceSample? {
    if (samples.isEmpty()) return null
    val first = samples.first()
    val last = samples.last()
    return when {
      timeMs < startMs -> if (timeMs >= startMs - COVER_BEFORE_START_MS) first else null
      timeMs > endMs ->
        if (timeMs <= holdUntilMs) {
          val grow = (1f + HOLD_GROW_PER_SECOND * (timeMs - endMs) / 1000f).coerceAtMost(HOLD_GROW_MAX)
          // 最后一个点自己可能带着余量（比如紧挨着一个缺口）：停留的放大叠在它上面
          last.copy(slack = (1f + last.slack) * grow - 1f)
        } else {
          null
        }
      else -> sampleAt(timeMs)
    }
  }

  companion object {
    /** 轨迹上相邻两个点的时间间隔，也是扫描时的检测频率：每秒 10 个点 */
    const val SAMPLE_INTERVAL_MS = 100L

    /** 轨迹开始之前，贴纸提前按第一个点盖住这么多毫秒（少于它才盖，再往前不出现） */
    const val COVER_BEFORE_START_MS = 500L

    /**
     * 轨迹结束后贴纸在最后的位置上再停这么久才消失。宁可多遮一会儿，不能露出脸。
     * 1.4.3 仍停 1.5 秒，但停留期间的放大收紧（0.5→0.35/秒，封顶 1.4→1.25），最后几帧不再鼓一大圈。
     */
    const val HOLD_AFTER_END_MS = 1_500L

    /** 停留期间每秒加多少余量（0.35 = 每秒多放大 35%）；1.4.3 从 0.5 收紧 */
    const val HOLD_GROW_PER_SECOND = 0.35f

    /** 停留期间余量最多加到多少。1.4.3 从 1.4 收紧到 1.25 */
    const val HOLD_GROW_MAX = 1.25f
  }
}

/** 把倾角归到 (-180, 180] */
fun wrapRoll(degrees: Float): Float = ((degrees + 180f) % 360f + 360f) % 360f - 180f

/**
 * 这一次检测到的倾角接在 [previous]（上一回这张脸的倾角）后面应该是多少。
 * ML Kit 对倒着的脸有时也会检出，但轮廓点、眼睛、嘴全按「脸朝上」来标，算出来的倾角差 180°（真机实测）；
 * 只看这一帧分不出来。脸不会在两帧之间转 180°，所以和上一次差了 90° 以上就认为标颠倒了，翻过来。
 * 框的位置、大小不受影响（矩形转 180° 还是同一个矩形），只是贴纸图案的上下。
 */
fun Float.rollAfter(previous: Float): Float = if (abs(wrapRoll(this - previous)) > 90f) wrapRoll(this + 180f) else this

/** 两个倾角之间按 t 插值，走相差不超过 180° 的那一边 */
fun lerpRoll(from: Float, to: Float, t: Float): Float = wrapRoll(from + wrapRoll(to - from) * t)

/**
 * 贴纸跟着哪条轨迹走。
 * 偏移以脸的宽和高为单位（不是以画面为单位），脸离镜头远了偏移跟着一起变小。
 * scale 是贴纸相对「刚好盖住整张脸的大小」（[DEFAULT_SCALE]，怎么算见 FollowResolver.coverWidth）的倍数，
 * 默认是 1，用户捏过之后才不是。「刚好盖住整张脸」就是脸框那么大：1.4.6 起贴纸的可见形状是脸的轮廓
 * （[FaceOutline]），轮廓以脸框为单位，所以贴纸的宽高就是脸框的宽高。
 * 跟随贴纸不跟着手势旋转，倾角始终等于脸的倾角。
 */
@Serializable
data class Follow(
  val trackId: Int,
  val offsetX: Float = 0f,
  val offsetY: Float = 0f,
  val scale: Float = DEFAULT_SCALE,
) {
  companion object {
    /** 默认大小：贴纸刚好盖住整张脸。[scale] 是相对它的倍数 */
    const val DEFAULT_SCALE = 1f

    /**
     * 跟随贴纸的中心相对脸框中心往下挪这么多（以脸高为单位）。1.4.3 去掉 1.4.2 为下巴/脖子专门加的 0.06 下移：
     * 只需要盖住脸，下巴以下脖子不用特意遮。
     */
    const val COVER_CENTER_DROP = 0.0f

    /** 跟随贴纸的宽（占画面宽的比例）的范围。上限比固定贴纸的高得多：又宽又扁的图要盖住脸，得拉得很长 */
    const val MIN_WIDTH_FRACTION = Sticker.MIN_WIDTH_FRACTION
    const val MAX_WIDTH_FRACTION = 12f
  }
}
