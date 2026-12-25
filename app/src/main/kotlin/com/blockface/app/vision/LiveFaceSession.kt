package com.blockface.app.vision

import com.blockface.app.model.FaceSample
import com.blockface.app.model.FaceOutline
import com.blockface.app.model.FaceTrack
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * 相机实时跟脸的在线状态：把分析帧的检测结果归到「同一张脸」上，并回答某个时刻该用哪些脸的位置画贴纸。
 *
 * 和离线扫描用的 [FaceTracker] / [TrackPolisher] 不同，这里只保留最近几帧：
 * - 检测到脸就更新那条轨迹的最后位置和速度，按 trackingId（没有就按位置）关联；
 * - 没检测到、或者检测结果还没回来的帧，[HOLD_MS] 之内仍按最后的位置盖住。刚检测到、脸没动的不留余量（贴得紧）；
 *   脸在动就按等结果的这段时间里它能挪多远留余量，超过 [STALE_DELAY_MS] 还没等到下一次检测才算卡住了，余量随时间加大
 *   （宁可多遮，不能因为漏检露脸）；
 *   按最近两次检测估出来的速度往前/往后外推一小段，快速转头时贴纸跟得上；
 * - 录制期间 `keepTracks` 打开：检测卡顿/连续漏检也不让轨迹过期，保证录出来的每一帧都有贴纸可画；
 * - 超过 [HOLD_MS] 没再检测到（非录制状态）就消失；
 * - 同一时刻检测到多张脸就各盖一张。
 *
 * 时间统一用相机时间戳（纳秒），和 `ImageInfo.getTimestamp()` / `Frame.getTimestampNanos()` 是同一个时钟。
 * 检测线程和叠加层线程都会调用，所有公开方法都加锁。
 */
class LiveFaceSession {

  private class Track(
    val id: Long,
    val trackingId: Int?,
    var last: FaceSample,
    var lastSeenMs: Long,
    /** 最近估计的速度，单位是归一化画面宽/高每秒 */
    var vx: Float = 0f,
    var vy: Float = 0f,
  )

  private var nextId = 1L
  private val tracks = mutableListOf<Track>()

  /** 录制期间为 true：没检测到脸也不让轨迹过期，避免检测卡顿超过停留时间后成片里出现无贴纸的帧 */
  private var keepTracks = false

  /** 每处理过的一帧，记下那一刻实际该画的脸。只留最近几帧给排队中的录制帧查 */
  private val exact = object : LinkedHashMap<Long, List<FaceSample>>(16, 0.75f, false) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, List<FaceSample>>?): Boolean = size > EXACT_HISTORY
  }

  /** 录制开始/结束时由相机页设置；录制期间轨迹不过期 */
  @Synchronized
  fun setKeepTracks(keep: Boolean) {
    keepTracks = keep
  }

  /** 现在还活着的轨迹里有没有脸（预览/等待首帧用） */
  @Synchronized
  fun hasLiveTrack(nowNanos: Long): Boolean = activeAt(nowNanos / 1_000_000).isNotEmpty()

  /**
   * 送进一帧时间戳为 [timestampNanos] 的检测结果（[faces] 已经换到 ViewPort 的归一化坐标），
   * 返回此刻该画哪些脸。空检测结果也会更新停留计时，所以相机一直有帧时停留到期会自然消失。
   */
  @Synchronized
  fun onDetected(timestampNanos: Long, faces: List<DetectedFace>): List<FaceSample> {
    val timeMs = timestampNanos / 1_000_000
    val claimed = mutableSetOf<Track>()
    for (face in faces) {
      val sample = FaceSample(timeMs, face.cx, face.cy, face.w, face.h, face.roll, outline = face.outline)
      // 有 trackingId 先按 id 认领还活着的同一条轨迹；id 不可靠（换了或者没有）时按位置找最近的
      var track =
        face.trackingId?.let { id ->
          tracks.firstOrNull { it.trackingId == id && it !in claimed && timeMs - it.lastSeenMs <= HOLD_MS }
        } ?: nearest(timeMs, sample, claimed)
      if (track == null && keepTracks && faces.size == 1) {
        // 录制中只有一张脸：长时间漏检后脸挪了很远，也把旧轨迹挪到新位置，不在旧位置再留一张过期的
        track = tracks.firstOrNull { it !in claimed }
      }
      if (track == null) {
        track = Track(nextId++, face.trackingId, sample, timeMs)
        tracks += track
      } else {
        val dtMs = timeMs - track.lastSeenMs
        if (dtMs in 1..VELOCITY_WINDOW_MS) {
          // 相邻两次检测间隔不长才估速度；限速防止检测框抖动被外推放大
          val maxVx = MAX_SPEED_FACES_PER_SEC * sample.w
          val maxVy = MAX_SPEED_FACES_PER_SEC * sample.h
          val instVx = ((sample.cx - track.last.cx) / (dtMs / 1000f)).coerceIn(-maxVx, maxVx)
          val instVy = ((sample.cy - track.last.cy) / (dtMs / 1000f)).coerceIn(-maxVy, maxVy)
          if (track.vx == 0f && track.vy == 0f) {
            track.vx = instVx
            track.vy = instVy
          } else {
            track.vx += (instVx - track.vx) * VELOCITY_SMOOTHING
            track.vy += (instVy - track.vy) * VELOCITY_SMOOTHING
          }
        } else {
          // 间隔太久的位置差不算速度，避免把一次大跳当成匀速运动
          track.vx = 0f
          track.vy = 0f
        }
        // 同一条轨迹上脸不会在两次检测之间转 180°：倾角接不上的，是 ML Kit 把倒着的脸当成正脸标了，翻过来（轮廓也跟着翻）
        track.last = if (dtMs <= ROLL_CONTINUITY_MS) FaceOutline.alignRoll(sample, track.last.roll) else sample
        track.lastSeenMs = timeMs
      }
      claimed += track
    }
    // 普通预览超过停留时间的轨迹清掉，下次这张脸再出现时当新脸；录制期间保留，保证每帧有贴纸
    if (!keepTracks) tracks.removeAll { timeMs - it.lastSeenMs > HOLD_MS }
    val active = activeAt(timeMs)
    exact[timestampNanos] = active
    return active
  }

  /** 某一刻该画哪些脸。检测过这一帧就用那一刻存下的；没有（比如被跳过的帧）就用此刻还活着的轨迹，按帧时间算停留 */
  @Synchronized
  fun facesForFrame(timestampNanos: Long): List<FaceSample> {
    exact[timestampNanos]?.let { return it }
    return activeAt(timestampNanos / 1_000_000)
  }

  /** 这一帧时间戳有没有对应的检测结果（叠加层统计用） */
  @Synchronized
  fun hasExact(timestampNanos: Long): Boolean = exact.containsKey(timestampNanos)

  /** 预览用：不管时间戳，直接看当前还活着的脸 */
  @Synchronized
  fun activeFaces(nowNanos: Long): List<FaceSample> = activeAt(nowNanos / 1_000_000)

  @Synchronized
  fun clear() {
    tracks.clear()
    exact.clear()
    nextId = 1L
    keepTracks = false
  }

  /**
   * 按位置找一条还活着、没被这一帧别的脸认领的轨迹：取中心距离最近的，太远的不认。
   * 距离以脸自己的宽高为单位，画面横竖都不影响。
   */
  private fun nearest(timeMs: Long, sample: FaceSample, claimed: Set<Track>): Track? =
    tracks
      .asSequence()
      .filter { it !in claimed && timeMs - it.lastSeenMs <= HOLD_MS }
      .map { it to distance(it.last, sample) }
      .filter { it.second <= MAX_JUMP }
      .minByOrNull { it.second }
      ?.first

  /**
   * 此刻该画哪些轨迹。
   * - 普通预览只保留 `[-LOOK_BACK_MS, HOLD_MS]` 窗口；录制期间（keepTracks）向后不设上限，检测卡顿也不丢贴纸；
   * - 脸的大小、倾角按最后一次检测的，位置按速度外推：往后的帧最多外推 [PREDICT_MS]，排队里比检测早的帧最多往回 [LOOK_BACK_MS]；
   * - 余量（[staleSlack]）：脸在动的时候按「等检测结果的这段时间里它能挪多远」留；卡住了（超过 [STALE_DELAY_MS]）按秒加大。
   *   刚检测到、脸没动的帧不留
   */
  private fun activeAt(timeMs: Long): List<FaceSample> =
    tracks
      .sortedBy { it.id }
      .mapNotNull { track ->
        val dt = timeMs - track.lastSeenMs
        // 普通预览：停留到期就不再画。录制期间：轨迹不过期
        if (dt < -LOOK_BACK_MS || (!keepTracks && dt > HOLD_MS)) return@mapNotNull null
        val predictMs = dt.coerceIn(-LOOK_BACK_MS, PREDICT_MS)
        track.last.copy(
          timeMs = timeMs,
          cx = (track.last.cx + track.vx * predictMs / 1000f).coerceIn(-0.25f, 1.25f),
          cy = (track.last.cy + track.vy * predictMs / 1000f).coerceIn(-0.25f, 1.25f),
          slack = staleSlack(abs(dt), hypot(track.vx / track.last.w, track.vy / track.last.h)),
        )
      }

  /**
   * 这一帧离最近一次检测过了 [ageMs]，该留多少余量。两部分，取大的：
   * - 脸在动（[speed]，每秒挪几个脸宽高）：检测结果要晚几十毫秒才到，这段时间里脸挪了 speed × age 个脸宽高。
   *   贴纸的位置按估出来的速度往前推，可是速度是拿最近两次检测估的：脸刚起步时偏小，停下来时又还按老速度推，
   *   贴纸会落后或者冲出去这么远。所以按「这段时间里脸能挪多远」留余量：脸没动不留，走得越快、等得越久留得越多；
   * - 卡住了（超过 [STALE_DELAY_MS] 还没等到下一次检测）：按秒加大，录制中加得快（见 [RECORD_STALE_GROW_PER_SECOND]），
   *   最多到 [SLACK_MAX]。
   *   1.4.4 是从 50ms 起就按 0.8/秒额外放大：正常排队等检测结果的帧本来就落后几十毫秒，等于一卡就涨。
   */
  private fun staleSlack(ageMs: Long, speed: Float): Float {
    val age = ageMs / 1000f
    val stalled = (ageMs - STALE_DELAY_MS).coerceAtLeast(0L) / 1000f
    val forStall = if (keepTracks) RECORD_STALE_GROW_PER_SECOND * stalled else STALE_GROW_PER_SECOND * stalled
    return min(SLACK_MAX, max(MOTION_SLACK_PER_FACE * speed * age, forStall))
  }

  companion object {
    /** 没在录制时，没检测到脸之后贴纸在最后的位置上最多再停这么久（录制期间不设上限） */
    const val HOLD_MS = 800L

    /**
     * 一帧离最近一次检测这么久之内不算卡住，不留余量。正常录制时排队等检测结果的帧落后 0–130 毫秒左右，
     * 留到 150 毫秒它们都不会被放大；真卡住了（超过它）才开始加余量
     */
    const val STALE_DELAY_MS = 150L

    /** 普通预览（没在录制）卡住之后，每秒加多少余量（0.35 = 每秒多放大 35%），和离线结束停留的 [FaceTrack.HOLD_GROW_PER_SECOND] 一致 */
    const val STALE_GROW_PER_SECOND = FaceTrack.HOLD_GROW_PER_SECOND

    /**
     * 录制中卡住之后，每秒加多少余量。录制期间轨迹不过期，检测长时间没结果时位置的外推最多管 300ms，
     * 之后只能靠放大兜住脸的移动，所以比预览加得快：1.5/秒，约 620ms 就到上限（1.4.4 是约 480ms 到 1.5 倍）
     */
    const val RECORD_STALE_GROW_PER_SECOND = 1.5f

    /**
     * 余量最多加到这么多（多放大 70%）。只在检测结果晚到、脸又在动或者卡住了的时候才会到：贴纸是脸框的 1.14 倍，
     * 1.14 × 1.7 ≈ 1.94 倍，和 1.4.4 卡住时的绝对大小一样（1.296 × 1.5 ≈ 1.94），不因为底收紧了就在卡住时更容易露脸
     */
    const val SLACK_MAX = 0.7f

    /** 脸在等检测结果的这段时间里每挪一个脸宽高，余量加多少（1 = 把这段距离补上） */
    const val MOTION_SLACK_PER_FACE = 1f

    /** 和上一次检测隔了这么久之内，才按连续性纠正倾角（见 [com.blockface.app.model.rollAfter]）；隔久了脸朝哪边都可能变了 */
    const val ROLL_CONTINUITY_MS = 1_000L

    /** 没有 trackingId 时，中心离得多远就不算同一张脸（以脸自己的宽高为单位） */
    const val MAX_JUMP = 1.5f

    /** 某一帧的时间戳早于最近一次检测时，最多往回用多久的检测结果（再多就不拿「未来」的脸盖了） */
    const val LOOK_BACK_MS = FaceTrack.COVER_BEFORE_START_MS

    /** 按速度外推最多往前看这么久；再久就停在最后外推出的位置，不无限飘 */
    const val PREDICT_MS = 300L

    /** 相邻两次检测隔了不超过这么久才用它们估速度；超过就清掉速度 */
    const val VELOCITY_WINDOW_MS = 300L

    /** 外推速度上限：每秒最多多少个脸宽/脸高 */
    const val MAX_SPEED_FACES_PER_SEC = 5f

    /** 新速度在平滑里占的比重（0.5 = 新旧各一半） */
    const val VELOCITY_SMOOTHING = 0.5f

    /** 精确匹配的帧时间戳留最近多少帧 */
    const val EXACT_HISTORY = 16

    private fun distance(a: FaceSample, b: FaceSample): Float = hypot((a.cx - b.cx) / b.w, (a.cy - b.cy) / b.h)
  }
}
