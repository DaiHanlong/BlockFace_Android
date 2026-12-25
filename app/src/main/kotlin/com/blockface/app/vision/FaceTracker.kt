package com.blockface.app.vision

import com.blockface.app.model.FaceSample
import com.blockface.app.model.FaceTrack
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * 归轨迹：把一帧一帧的检测结果归到「同一个人」名下，每帧调一次 [update]，最后用 [finish] 取出轨迹。
 *
 * 有跟踪 id 的脸直接按 id 归。id 不可靠的时候（检测器没给 id）按位置归：找上一帧里最像的那条轨迹，
 * 先比外接框的重合度，都不重叠时比中心点的距离，太远的不算同一张脸。
 * 一条轨迹超过 [MAX_BREAK_MS] 没有新样本就断了：中间这段时间不知道这张脸去了哪里，之后同一个 id 再出现也另起一条。
 * 这一层只做关联；补缺口、平滑在 [TrackPolisher] 里。
 *
 * 宁可多遮，不能漏：检测器漏检几帧是常事（侧脸、运动模糊、手挡一下），漏检的那段时间脸多半还在画面里。
 * 所以这里的断开都放宽到 5 秒，太短的原始轨迹也不在这里丢（见 [finish]）。
 */
class FaceTracker {

  /** 还在收集样本的一条轨迹 */
  private class Track(val trackingId: Int?) {
    val samples = mutableListOf<FaceSample>()
  }

  private val tracks = mutableListOf<Track>()

  /** 每个跟踪 id 现在对应哪条轨迹 */
  private val byTrackingId = mutableMapOf<Int, Track>()

  /** 处理一帧：timeMs 是这一帧的时间，faces 是检测到的脸 */
  fun update(timeMs: Long, faces: List<DetectedFace>) {
    val claimed = mutableSetOf<Track>()
    // 第一轮：有跟踪 id 的脸先认领，剩下的才轮到没有 id 的按位置去找
    for (face in faces) {
      val id = face.trackingId ?: continue
      val track = trackFor(id, timeMs)
      track.samples += face.at(timeMs)
      claimed += track
    }
    for (face in faces) {
      if (face.trackingId != null) continue
      val track = nearest(timeMs, face, claimed) ?: Track(null).also { tracks += it }
      track.samples += face.at(timeMs)
      claimed += track
    }
  }

  /** 跟踪 id 对应的轨迹。它断过太久的话另起一条，不让新出现的这张脸接上一段不知道去了哪里的轨迹 */
  private fun trackFor(trackingId: Int, timeMs: Long): Track {
    val existing = byTrackingId[trackingId]
    if (existing != null && timeMs - existing.samples.last().timeMs <= MAX_BREAK_MS) return existing
    return Track(trackingId).also {
      tracks += it
      byTrackingId[trackingId] = it
    }
  }

  /**
   * 没有跟踪 id 的脸该归哪条还活着的轨迹：这一帧还没被认领、并且最近 [MAX_BREAK_MS] 内有样本的里面，
   * 取和这张脸重合最多的；都不重叠时取中心点最近的，太远的宁可不认。
   */
  private fun nearest(timeMs: Long, face: DetectedFace, claimed: Set<Track>): Track? {
    val sample = face.at(timeMs)
    val alive = tracks.filter { it !in claimed && timeMs - it.samples.last().timeMs <= MAX_BREAK_MS }
    val overlapping = alive.map { it to overlap(it.samples.last(), sample) }.filter { it.second > 0f }
    if (overlapping.isNotEmpty()) return overlapping.maxBy { it.second }.first
    return alive
      .map { it to distance(it.samples.last(), sample) }
      .filter { it.second <= MAX_JUMP }
      .minByOrNull { it.second }
      ?.first
  }

  /**
   * 结束跟踪，返回原始轨迹，按出现的先后从 1 开始编号。
   * 太短的不在这里丢：一条长轨迹被漏检截断之后，剩下的一小段要等后处理把能接的接回去之后，才知道它是不是孤立的。
   * 在这里先丢，那一小段就再也接不回去，那里会露出脸。去误检放在 [TrackPolisher] 的最后一步。
   */
  fun finish(): List<FaceTrack> =
    tracks
      .sortedBy { it.samples.first().timeMs }
      .mapIndexed { index, track -> FaceTrack(index + 1, track.samples.toList()) }

  private companion object {
    /**
     * 一条轨迹这么久没有新样本就算断了。取 5 秒：漏检常常一漏就是一两秒（侧脸、低头），
     * 窗口短了同一个人就被断成两条，中间露着脸。和 [TrackPolisher] 接回断口的窗口是同一个数。
     */
    const val MAX_BREAK_MS = TrackPolisher.MAX_RECONNECT_MS

    /**
     * 按位置归轨迹时，中心点离得多远就不算同一张脸。以脸自己的宽高为单位。
     * 检测框前后两帧不重叠时（比如脸变小了），只要中心还在这个范围里就还认。
     */
    const val MAX_JUMP = 1.5f

    /** 两个外接框的重合度（交的面积 ÷ 并的面积），不重叠是 0 */
    fun overlap(a: FaceSample, b: FaceSample): Float {
      val width = min(a.cx + a.w / 2, b.cx + b.w / 2) - max(a.cx - a.w / 2, b.cx - b.w / 2)
      val height = min(a.cy + a.h / 2, b.cy + b.h / 2) - max(a.cy - a.h / 2, b.cy - b.h / 2)
      val intersection = width * height
      if (intersection <= 0f) return 0f
      return intersection / (a.w * a.h + b.w * b.h - intersection)
    }

    /** 两个中心的距离，x 方向以脸宽为单位、y 方向以脸高为单位（b 的），所以画面是竖的还是横的都不影响 */
    fun distance(a: FaceSample, b: FaceSample): Float = hypot((a.cx - b.cx) / b.w, (a.cy - b.cy) / b.h)
  }
}
