package com.blockface.app.vision

import com.blockface.app.model.FaceSample
import com.blockface.app.model.FaceOutline
import com.blockface.app.model.FaceTrack
import com.blockface.app.model.lerpRoll
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * 离线轨迹的后处理。扫描出来的原始轨迹是按检测器给的样本排的：中间有漏检造成的缺口，跟踪 id 一变同一个人也会断成两条，
 * 外接框还会一帧一帧地抖。[FaceTracker] 只负责关联，把这些整理成能直接用的轨迹是这里的事：
 *
 * 1. 一条轨迹里相邻两点隔了超过 [MAX_GAP_MS] 的地方断开；
 * 2. 断开的地方、以及前后两条轨迹之间，隔了不超过 [MAX_RECONNECT_MS]、位置连得上（脸没有一下跳到别处）、
 *    大小也对得上的，接成一条；
 * 3. 有检测的帧：中心、大小都用检测到的，不做跨帧平均，也不拿前后帧的来撑大（1.4.5 起贴纸在这里贴得最紧，
 *    余量为 0）。只防「单个点比两边都小了一大截」：检测器偶尔会给小一次，这时按两边里较小的那个补上；
 * 4. 缺口里补上取样点：横向位置按两头线性插值，纵向用两端的检测速度做三次 Hermite 插值（准确跟住快速上下移动的弧线）；
 *    大小、倾角、轮廓在两头之间线性插值。缺口里不知道脸在哪，这些点带余量（[FaceSample.slack]），贴纸按余量放大，
 *    余量按两端的位移、移动速度、缺口时长算（见 [gapMargin]）；
 *    倾角按连续性纠正（见 [alignRolls]）：ML Kit 把倒着的脸当成正脸标出来的那几帧，翻回来；
 * 5. [smoothSlack]：相邻两个点（100ms）之间放大倍数最多缩 18%，缺口里的余量向两边平滑衰减，缺口边界上不会一帧大、一帧小地跳；
 * 6. 太短、而且前后好一阵再没有别的脸的，当成误检丢掉。
 *
 * 原则还是不能露脸，但只有不确定的时候才放大：有检测的帧不留余量；缺口里位移/速度小的只略放大，
 * 转头这种位移大、速度快的缺口才明显放大；超过 1 秒的长缺口单独按秒加余量（漏检期间脸可能整个转出去再回来）。
 */
object TrackPolisher {

  /** 后处理的几项统计，打在扫描结束的日志里（VideoScanner.scan），漏帧的时候对着它们能看出是哪一种 */
  class Stats(
    /** 接回去的缺口有几个 */
    val bridgedGaps: Int,
    /** 接回去的缺口加起来有多长 */
    val bridgedMs: Long,
    /** 接回去的缺口里最长的一个有多长 */
    val maxBridgedMs: Long,
    /** 当成误检丢掉的短轨迹有几个 */
    val droppedShort: Int,
    /** 第一条轨迹开始到最后一条轨迹结束之间，连一条轨迹都没有（算上结束后的停留）的最长一段有多长 */
    val maxUncoveredMs: Long,
  )

  /** 轨迹按出现的先后从 1 开始编号。[onStats] 收到上面那几项统计，可以不传 */
  fun polish(tracks: List<FaceTrack>, onStats: ((Stats) -> Unit)? = null): List<FaceTrack> {
    val (joined, bridges) = join(tracks.flatMap(::split).sortedBy { it.first().timeMs })
    val polished = joined.map { FaceTrack(0, smoothSlack(fillGaps(alignRolls(guardDips(it))))) }
    val (kept, dropped) = dropStrayFlashes(polished)
    val result = kept.sortedBy { it.startMs }.mapIndexed { index, track -> track.copy(id = index + 1) }
    onStats?.invoke(
      Stats(
        bridgedGaps = bridges.size,
        bridgedMs = bridges.sum(),
        maxBridgedMs = bridges.maxOrNull() ?: 0L,
        droppedShort = dropped,
        maxUncoveredMs = longestUncovered(kept),
      )
    )
    return result
  }

  /** 相邻两点隔得太远的地方断开：中间那张脸不见了一阵，不能直接当成连续的 */
  private fun split(track: FaceTrack): List<List<FaceSample>> {
    val segments = mutableListOf<List<FaceSample>>()
    var start = 0
    for (i in 1 until track.samples.size) {
      if (track.samples[i].timeMs - track.samples[i - 1].timeMs > MAX_GAP_MS) {
        segments += track.samples.subList(start, i)
        start = i
      }
    }
    segments += track.samples.subList(start, track.samples.size)
    return segments
  }

  /**
   * 把断开的段接起来。按开始时间逐段处理，每一段试着接在「某一段已经结束的段」后面：
   * 两段之间隔了不超过 [MAX_RECONNECT_MS]，并且前一段的末尾和这一段的开头连得上（见 [joins]）。
   * 有好几段可选时取隔得最近的。接不上（隔得太久，脸换了个地方，或者根本不是一样大的东西）的各自成一条轨迹。
   * 返回接好的轨迹，和每个接回去的缺口的时长。
   */
  private fun join(sorted: List<List<FaceSample>>): Pair<List<List<FaceSample>>, List<Long>> {
    val open = mutableListOf<MutableList<FaceSample>>()
    val bridges = mutableListOf<Long>()
    for (segment in sorted) {
      val next = segment.first()
      val candidate =
        open
          .map { it to next.timeMs - it.last().timeMs }
          .filter { (before, gap) -> gap in 1..MAX_RECONNECT_MS && before.last().joins(next, gap) }
          .minByOrNull { it.second }
      if (candidate == null) {
        open += segment.toMutableList()
      } else {
        candidate.first += segment
        bridges += candidate.second
      }
    }
    return open to bridges
  }

  /**
   * 有真实检测的帧：位置、大小就用检测到的。
   * 1.4.3/1.4.4 取前后各 3 个真实点里最大的（封顶 1.25 倍），本意是防检测器偶尔给小一次，结果脸凑近、远离镜头时
   * 正常的帧也被放大：a.mp4 上 65 个真实点里 44 个宽被放大了 3% 以上，中位 6.8%，最多 25%。
   * 现在只挡真正的「塌一下」：单个点比前后两个点（都在 [GAP_MS] 之内）都小了 [DIP_RATIO] 以上，才按两边里较小的那个补上。
   * a.mp4 第 5.8 秒有一帧就是这样，宽高都比两边小了一成。
   */
  private fun guardDips(samples: List<FaceSample>): List<FaceSample> =
    samples.mapIndexed { i, sample ->
      val before = samples.getOrNull(i - 1)?.takeIf { sample.timeMs - it.timeMs <= GAP_MS }
      val after = samples.getOrNull(i + 1)?.takeIf { it.timeMs - sample.timeMs <= GAP_MS }
      if (before == null || after == null) return@mapIndexed sample
      sample.copy(w = raisedFromDip(sample.w, minOf(before.w, after.w)), h = raisedFromDip(sample.h, minOf(before.h, after.h)))
    }

  /**
   * 倾角接不上的那几个点翻过来。ML Kit 对倒着的脸有时也会检出，但轮廓点是按「脸朝上」标的，算出来的倾角差 180°
   * （V2232A 上把合成画面转满一圈实测）；只看那一帧分不出来，脸也不会在相邻两次检测之间转 180°，
   * 所以和上一个点差了 90° 以上的，按标颠倒了处理（见 [FaceOutline.alignRoll]）。框的位置、大小不动，轮廓跟着转 180°。
   */
  private fun alignRolls(samples: List<FaceSample>): List<FaceSample> {
    // 第一个点没有上一个可以对照，照原样用，当后面的依据
    var previous = samples.firstOrNull()?.roll ?: 0f
    return samples.mapIndexed { i, sample ->
      if (i == 0) return@mapIndexed sample
      // 和上一个点隔得太久（中间有缺口），脸朝哪边都可能变了，不拿它当依据
      val aligned = if (sample.timeMs - samples[i - 1].timeMs <= MAX_GAP_MS) FaceOutline.alignRoll(sample, previous) else sample
      previous = aligned.roll
      aligned
    }
  }

  /** 自己比两边的框都小了 [DIP_RATIO] 以上才补到两边的大小，否则保持原样 */
  private fun raisedFromDip(own: Float, neighbours: Float): Float = if (own < DIP_RATIO * neighbours) neighbours else own

  /**
   * 补缺口：相邻两个真实检测点隔得超过 [GAP_MS] 就在中间补点。
   * - 横向位置按两头线性插值；纵向用两端的检测速度做三次 Hermite 插值（快速上下移动时直线会漏掉弧线）；
   * - 大小、倾角在两头之间线性插值，不带余量；
   * - 缺口里不知道脸到底在哪，补出来的点带余量：`(1 + 2 × [gapMargin]) × [GAP_COVER_SCALE] - 1`。
   *   两头挪得远、移动快、或者缺口很长时才放大得多，短而稳的缺口只略放宽；
   * - 缺口两头的真实检测点不带余量，贴得紧（余量向两边的过渡由 [smoothSlack] 平滑）。
   */
  private fun fillGaps(points: List<FaceSample>): List<FaceSample> {
    val out = mutableListOf<FaceSample>()
    for (i in points.indices) {
      val a = points[i]
      out += a
      val after = points.getOrNull(i + 1) ?: continue
      val gapMs = after.timeMs - a.timeMs
      if (gapMs <= GAP_MS) continue
      val prev = points.getOrNull(i - 1)
      val beforePrev = prev?.takeIf { a.timeMs - it.timeMs in 1..VELOCITY_WINDOW_MS }
      val afterNext = points.getOrNull(i + 2)?.takeIf { it.timeMs - after.timeMs in 1..VELOCITY_WINDOW_MS }
      val speed =
        max(
          beforePrev?.let { a.speedFrom(it) } ?: 0f,
          afterNext?.let { it.speedFrom(after) } ?: 0f,
        )
      val jump = hypot((after.cx - a.cx) / max(a.w, after.w), (after.cy - a.cy) / max(a.h, after.h))
      val slack = (1f + 2f * gapMargin(gapMs, jump, speed)) * GAP_COVER_SCALE - 1f
      val v0y = beforePrev?.let { (a.cy - it.cy) / ((a.timeMs - it.timeMs) / 1000f) } ?: 0f
      val v1y = afterNext?.let { (it.cy - after.cy) / ((it.timeMs - after.timeMs) / 1000f) } ?: 0f
      val gapSec = gapMs / 1000f
      for (timeMs in alignUp(a.timeMs + 1) until after.timeMs step SAMPLE_INTERVAL_MS) {
        val u = (timeMs - a.timeMs).toFloat() / gapMs
        val h00 = 2 * u * u * u - 3 * u * u + 1
        val h10 = u * u * u - 2 * u * u + u
        val h01 = -2 * u * u * u + 3 * u * u
        val h11 = u * u * u - u * u
        val cy = h00 * a.cy + h10 * gapSec * v0y + h01 * after.cy + h11 * gapSec * v1y
        out +=
          FaceSample(
            timeMs,
            a.cx + (after.cx - a.cx) * u,
            cy,
            a.w + (after.w - a.w) * u,
            a.h + (after.h - a.h) * u,
            lerpRoll(a.roll, after.roll, u),
            slack,
            // 两头的轮廓逐点插值；有一头没有轮廓，补出来的点也当没有
            FaceOutline.lerp(a.outline, after.outline, u),
          )
      }
    }
    return out
  }

  /**
   * 相邻两个点（100ms）之间，放大倍数（1 + slack）最多缩 [SLACK_DECAY_PER_SAMPLE]：缺口里的余量向两边按这个比例衰减回 0，
   * 缺口边界上贴纸不会一帧大、一帧小地跳。以前是把缺口里撑大的框直接铺到两头的真实帧上，现在只动余量，
   * 真实帧自己的位置和大小还是检测到的；贴纸的大小是两者相乘，过渡一样平滑。
   */
  private fun smoothSlack(samples: List<FaceSample>): List<FaceSample> {
    if (samples.isEmpty()) return samples
    val out = samples.toMutableList()
    for (i in 1 until out.size) out[i] = out[i].withFactorAtLeast((1f + out[i - 1].slack) * SLACK_DECAY_PER_SAMPLE)
    for (i in out.size - 2 downTo 0) out[i] = out[i].withFactorAtLeast((1f + out[i + 1].slack) * SLACK_DECAY_PER_SAMPLE)
    return out
  }

  /** 放大倍数不到 [factor] 的点补到它，已经够大的不动 */
  private fun FaceSample.withFactorAtLeast(factor: Float): FaceSample = if (1f + slack >= factor) this else copy(slack = factor - 1f)

  /**
   * 缺口里的放宽比例：基础 [GAP_MARGIN_MIN]；再加三部分不确定性：
   * - 两头的框中心挪了多远（[jump]，以脸宽高为单位）× [GAP_MARGIN_PER_JUMP]：挪得远，中间偏离直线的可能性大；
   * - 两头相邻检测的移动速度（[speed]，脸大小/秒）超过 [GAP_MARGIN_MOTION_FREE] 的部分 × [GAP_MARGIN_MOTION_PER_SPEED]：
   *   快速转头时中间可能甩出去再回来；
   * - 缺口超过 [GAP_MARGIN_LONG_FREE_SEC] 秒的部分每秒再加 [GAP_MARGIN_LONG_PER_SECOND]：长时间整个没有检测，
   *   脸可能完全转出画面再回来，单靠两端位置/速度预判不了。
   * 封顶 [GAP_MARGIN_CAP]。1.4.3 用它在 15 组真实 + 52 组扰动重放里做到露脸 0/0；1.4.5 起正常的帧不带余量，
   * 这个公式只管缺口里的点，缺口里的贴纸不跟着正常的帧一起缩小（见 [GAP_COVER_SCALE]）。
   */
  private fun gapMargin(gapMs: Long, jump: Float, speed: Float): Float =
    minOf(
      GAP_MARGIN_CAP,
      GAP_MARGIN_MIN +
        GAP_MARGIN_PER_JUMP * jump +
        GAP_MARGIN_MOTION_PER_SPEED * max(0f, speed - GAP_MARGIN_MOTION_FREE) +
        GAP_MARGIN_LONG_PER_SECOND * max(0f, gapMs / 1000f - GAP_MARGIN_LONG_FREE_SEC),
    )

  /** 从 [earlier] 移到这一点的速度（以脸自己的宽高为单位，每秒）；时间不前进时返回 0 */
  private fun FaceSample.speedFrom(earlier: FaceSample): Float {
    val dtMs = timeMs - earlier.timeMs
    if (dtMs <= 0) return 0f
    return hypot((cx - earlier.cx) / max(w, earlier.w), (cy - earlier.cy) / max(h, earlier.h)) / (dtMs / 1000f)
  }

  /**
   * 去掉误检：持续不到 [MIN_DURATION_MS]、而且前后 [MAX_RECONNECT_MS] 之内再没有一张连得上的脸的，丢掉。
   * 「连得上」是时间和大小都挨得上：紧挨着一条差不多大的轨迹的短轨迹要留下，一条长轨迹被截断之后剩下的一小段、
   * 跟踪 id 一跳掉下来的头尾，都是这种，丢了它那一段就露出脸。
   * 而挨着一条大得多的轨迹的小框多半是误检（检测器在漏检的边缘常把画面里别的东西当成一张小脸），
   * 留着它就是在那里多贴一小块。返回留下来的轨迹，和丢掉的个数。
   */
  private fun dropStrayFlashes(tracks: List<FaceTrack>): Pair<List<FaceTrack>, Int> {
    val kept =
      tracks.filter { short ->
        short.endMs - short.startMs >= MIN_DURATION_MS ||
          tracks.any { other ->
            other !== short && other.startMs <= short.endMs + MAX_RECONNECT_MS && other.endMs >= short.startMs - MAX_RECONNECT_MS &&
              // 拿那条轨迹上离这条短轨迹最近的样本比：脸走近走远，框的大小是会变的
              other.samples.minByOrNull { abs(it.timeMs - short.startMs) }!!.sameSize(short.samples.first())
          }
      }
    return kept to tracks.size - kept.size
  }

  /** 第一条轨迹开始到最后一条轨迹结束之间，连一条轨迹都没有（算上结束后的停留）的最长一段有多长 */
  private fun longestUncovered(tracks: List<FaceTrack>): Long {
    if (tracks.isEmpty()) return 0L
    var coveredUntil = tracks.minOf { it.startMs }
    var longest = 0L
    for (track in tracks.sortedBy { it.startMs }) {
      if (track.startMs > coveredUntil) longest = max(longest, track.startMs - coveredUntil)
      coveredUntil = max(coveredUntil, track.holdUntilMs)
    }
    return longest
  }

  private fun alignUp(timeMs: Long) = (timeMs + SAMPLE_INTERVAL_MS - 1) / SAMPLE_INTERVAL_MS * SAMPLE_INTERVAL_MS

  /**
   * 这个样本所在的那一段，能不能接上从 next 开始的那一段。gapMs 是两段之间隔的时间。要两条都满足：
   * - 位置连得上：脸没有一下跳到别处。以两个框里较大的那个为单位算距离，小框把自己的宽高当单位会把距离放大好几倍。
   *   缺口越长，脸来得及挪得越远：允许的距离取 [MAX_RECONNECT_JUMP] 和「按 [MAX_RECONNECT_SPEED] 走完整个缺口」里较大的那个。
   *   手持拍摄时整个画面在晃，脸每秒挪一两个脸宽是常事；只看一个固定的距离，稍微一漏检就接不上了；
   * - 大小对得上：脸不会一下子缩成三分之一或者涨成三倍。差这么多就不是同一样大的东西，
   *   多半是漏检的边缘把画面里别的东西（衣服上的图案、一小块皮肤）当成了一张小脸。
   */
  private fun FaceSample.joins(next: FaceSample, gapMs: Long) =
    sameSize(next) &&
      hypot(
        (cx - next.cx) / max(w, next.w),
        (cy - next.cy) / max(h, next.h),
      ) <= max(MAX_RECONNECT_JUMP, MAX_RECONNECT_SPEED * gapMs / 1000f)

  /** 两个框算不算差不多大：宽和高都相差不到 [MAX_SIZE_RATIO] 倍 */
  private fun FaceSample.sameSize(other: FaceSample) =
    max(w, other.w) <= min(w, other.w) * MAX_SIZE_RATIO && max(h, other.h) <= min(h, other.h) * MAX_SIZE_RATIO

  /**
   * 相邻两个检测点隔了超过这么久，就算中间漏检过，是个缺口（[fillGaps] 会补点、带余量）。正常的间隔是一个取样间隔：
   * 每秒 10 到 30 帧的视频上是 83 到 133 毫秒（[com.blockface.app.data.RetrieverFrameSource] 每隔 stride 帧取一帧）
   */
  private const val GAP_MS = 150L

  /** 缺口里框至少放宽的比例 */
  private const val GAP_MARGIN_MIN = 0.05f

  /**
   * 缺口里的点额外放宽的倍数：余量 = (1 + 2 × gapMargin) × 1.22 - 1，贴纸再乘脸框系数 1.14，
   * 所以缺口帧是脸框的 (1 + 2 × gapMargin) × 1.39 倍（1.4.3/1.4.4 是「插值框 × (1 + 2 × gapMargin) × 1.31」）：
   * 正常的帧收到了 1.14 倍，缺口里不跟着缩、比 1.4.4 还宽 6%–7%，不因为底收紧了就更容易露脸
   */
  private const val GAP_COVER_SCALE = 1.22f

  /** 单个真实点比两边的框都小了这么多以上，才当成检测器给小了一次 */
  private const val DIP_RATIO = 0.93f

  /** 两端相邻检测在多久之内才算有效的速度来源（超过这么久的速度不用，免得拿旧运动外推） */
  private const val VELOCITY_WINDOW_MS = 300L

  /** 两头框中心挪动的距离（以脸宽高为单位）每 1 个单位增加多少放宽比例 */
  private const val GAP_MARGIN_PER_JUMP = 1.2f

  /** 两端相邻检测移动速度（脸大小/秒）不超过这么多时不额外放宽 */
  private const val GAP_MARGIN_MOTION_FREE = 1.8f

  /** 超过 [GAP_MARGIN_MOTION_FREE] 的每秒速度每 1 脸大小增加多少放宽比例 */
  private const val GAP_MARGIN_MOTION_PER_SPEED = 0.115f

  /** 缺口不超过这么多秒时不按长度加余量 */
  private const val GAP_MARGIN_LONG_FREE_SEC = 1.0f

  /** 超过 [GAP_MARGIN_LONG_FREE_SEC] 秒的缺口每秒再加多少放宽比例 */
  private const val GAP_MARGIN_LONG_PER_SECOND = 0.3f

  /** 缺口放宽的上限比例（1 + 2×1.0 = 最多放宽到 3 倍），不会无限撑大 */
  private const val GAP_MARGIN_CAP = 1.0f

  /** 相邻两个取样点（100ms）之间，放大倍数最多缩这么多；缺口里的余量按这个比例向两边平滑衰减 */
  private const val SLACK_DECAY_PER_SAMPLE = 0.82f

  /** 相接的两段、或者短轨迹和它旁边的轨迹，脸框的宽和高最多可以相差这么多倍 */
  private const val MAX_SIZE_RATIO = 3f

  /** 持续不到这么久、前后又都没有别的脸的轨迹，当成误检丢掉。每秒 10 个采样点，这么长是连续 4 个点 */
  const val MIN_DURATION_MS = 300L

  /**
   * 同一条原始轨迹里相邻两点隔了超过这么久，就先断开、再判断接不接得上（同一个跟踪 id 说的也不一定对）。
   * 不超过这么久的缺口不检查，直接当是同一张脸：这么短的时间里，多半只是侧了一下脸没检测出来
   */
  private const val MAX_GAP_MS = 500L

  /**
   * 隔了不超过这么久又出现，位置和大小都对得上就接回去。5 秒：漏检常常一漏就是一两秒（侧脸、低头、手挡一下），
   * 窗口短了同一个人就被断成两条，中间露着脸。FaceTracker 断开轨迹用的也是这个数。
   */
  const val MAX_RECONNECT_MS = 5_000L

  /** 接回去时，不管缺口多长，两头的中心至少可以隔这么远（以脸的宽高为单位） */
  private const val MAX_RECONNECT_JUMP = 1.5f

  /** 缺口每长一秒，两头的中心可以多隔这么远（以脸的宽高为单位） */
  private const val MAX_RECONNECT_SPEED = 4f

  private const val SAMPLE_INTERVAL_MS = FaceTrack.SAMPLE_INTERVAL_MS
}
