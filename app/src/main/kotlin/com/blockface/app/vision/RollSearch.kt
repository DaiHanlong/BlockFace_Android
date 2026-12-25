package com.blockface.app.vision

import com.blockface.app.model.rollAfter
import com.blockface.app.model.wrapRoll
import kotlin.math.abs
import kotlin.math.round

/**
 * 多角度重试的顺序，给 [MlKitFaceDetector] 用：ML Kit 只认倾角大约 ±45° 以内的脸，正面检不到就要把画面转 45° 的整数倍再检。
 * 这里只管「这一帧依次试哪些角度」，不碰画面，所以能脱离 ML Kit 单测。每个检测器实例一个，只在它自己的线程上用。
 *
 * - 每一帧按离上一回找到的脸的倾角从近到远试，找到就停。脸是连续转的，上次那个角度附近最可能一次就中；
 *   而且手机横着、倒着拿的时候每帧都直接试最正的那个角度，框和倾角都准，不会停在临界的 45° 上
 *   （临界角度上检出的框偏大一圈、倾角差十来度）；
 * - 某个角度上检出的脸离「在这个角度上正过来」还差 30° 以上时，换到离它最近的 45° 再检一次（[straighter]）；
 * - 画面里没有人的时候，八个角度每帧都查太费：查全了也没有，接下来几帧只查一个角度，然后再查全（[notFound]）。
 *
 * @param lostShallowRun 连着好几回查全了都没有脸之后，每查全一次，接着只查一个角度的帧数。
 *   实时跟脸传 1（一回全、一回简地交替：脸换个角度回来，最多两帧就能重新找到）；
 *   离线扫描传大一些：没有实时压力，画面里长时间没人时省掉大半检测
 */
internal class RollSearch(private val lostShallowRun: Int = 1) {

  /** 上一回找到的脸的倾角（顺时针度数）。还没找到过脸时是 null：先试正面，再往两边 */
  private var lastRoll: Float? = null

  /** 接下来还有几帧只查一个角度 */
  private var shallowFramesLeft = 0

  /** 刚交给出去的方案是不是只查一个角度的（是的话这一帧没找到不算「查全了也没有」） */
  private var lastPlanWasShallow = false

  /** 连着几回「查全了也没有脸」 */
  private var misses = 0

  /** 这一帧依次要试的角度（[TURNS] 的下标），找到脸就停 */
  fun plan(): List<Int> {
    val order = TURNS.indices.sortedBy { abs(wrapRoll(TURNS[it] - (lastRoll ?: 0f))) }
    lastPlanWasShallow = shallowFramesLeft > 0
    if (shallowFramesLeft > 0) shallowFramesLeft--
    return if (lastPlanWasShallow) order.take(1) else order
  }

  /**
   * 在第 [index] 个角度上检出了倾角为 [roll] 的脸之后，要不要换一个更正的角度再检一次：要的话返回那个角度的下标。
   * 脸离「在这个角度上正过来」还差 [REFINE_ABOVE_DEGREES] 以上才换；按报出来的倾角找最近的 45°。
   */
  fun straighter(index: Int, roll: Float): Int? {
    val turn = TURNS[index]
    val residual = wrapRoll(roll - turn)
    val target = wrapRoll(turn + 45f * round(residual / 45f)).let { if (it < 0f) it + 360f else it }
    if (abs(residual) <= REFINE_ABOVE_DEGREES || target == turn) return null
    return TURNS.indices.first { TURNS[it] == target }
  }

  /** 找到了倾角为 [roll] 的脸。记下倾角给下一帧当起点；和上一回差了 180° 的按标颠倒了翻回来（见 [rollAfter]） */
  fun found(roll: Float) {
    // 第一张脸没有上一回可以对照，照原样用：不然一开始就倒着的脸会被拿 0° 当依据错翻成反的
    lastRoll = lastRoll?.let { roll.rollAfter(it) } ?: roll
    misses = 0
    shallowFramesLeft = 0
  }

  /**
   * 这一帧没找到脸。只查了一个角度的不算数（它本来就没查全）。
   * 查全了也没有：连着没找到的回数加一，接下来几帧只查一个角度。
   * 必须保证早晚会再查全：只查一个角度的那一帧没找到之后也要回到查全，不然脸换个角度再出现就永远找不回来
   * （1.4.5 开发中写错过一次：侧着录的视频后半段整整 4 秒没有贴纸，真机上复现过）。
   */
  fun notFound() {
    if (lastPlanWasShallow) return
    misses++
    // 刚丢（前后不过几回）隔一帧就查全：转头、眨眼漏掉一两帧，脸马上回来能立刻接上；
    // 连着好几回查全都没有，多半画面里真的没人：之后每查全一次，接着 lostShallowRun 帧都只查一个角度
    shallowFramesLeft = if (misses <= RECENTLY_LOST_MISSES) 1 else lostShallowRun
  }

  companion object {
    /** 依次要试的角度（顺时针度数）。隔 45° 一个：不管脸转了多少度，总有一个角度能让它离正着不超过 22.5° */
    val TURNS = floatArrayOf(0f, 45f, 90f, 135f, 180f, 225f, 270f, 315f)

    /** 检出的脸离「在这个角度上正过来」差了这么多以上，就再找一个更正的角度复检一次 */
    const val REFINE_ABOVE_DEGREES = 30f

    /** 连着这么多回「查全了也没有」之内算刚丢：还是隔一帧就查全 */
    const val RECENTLY_LOST_MISSES = 3
  }
}
