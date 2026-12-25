package com.blockface.app.vision

import com.blockface.app.model.FaceTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FaceTrackerTest {
  // 一帧：时刻 + 检测到的脸
  private data class Frame(val timeMs: Long, val faces: List<DetectedFace>)

  /** 一张脸：中心在 (cx, cy)，外接框宽 w、高 0.25（都是占画面的比例）。trackingId 是 null 表示检测器没给跟踪 id */
  private fun face(trackingId: Int?, cx: Float, cy: Float = 0.5f, w: Float = 0.2f) =
    DetectedFace(trackingId, cx, cy, w, 0.25f)

  /** 从 startMs 到 endMs 每 100ms 一帧（两头都算），每帧检测到的脸由 facesAt 给出 */
  private fun frames(startMs: Long, endMs: Long, facesAt: (Long) -> List<DetectedFace>): Array<Frame> =
    (startMs..endMs step 100).map { Frame(it, facesAt(it)) }.toTypedArray()

  /** 按时间顺序喂给跟踪器，返回轨迹 */
  private fun track(vararg frames: Frame): List<FaceTrack> {
    val tracker = FaceTracker()
    frames.forEach { tracker.update(it.timeMs, it.faces) }
    return tracker.finish()
  }

  // ---------- 按跟踪 id 归 ----------

  @Test
  fun update_followsTheTrackingIdNotThePosition() {
    // 同一个 id 的脸一下跳到画面的另一头：只按位置的话该断成两条，检测器说还是同一个人，就是同一条
    val tracks =
      track(
        *frames(0, 300) { listOf(face(7, 0.2f)) },
        *frames(400, 900) { listOf(face(7, 0.8f)) },
      )
    assertEquals(1, tracks.size)
    assertEquals(0.2f, tracks[0].samples[3].cx, 0f)
    assertEquals(0.8f, tracks[0].samples[4].cx, 0f)
  }

  @Test
  fun update_twoFacesWithIds_stayTwoTracks() {
    val times = 0L..800 step 100
    val frames =
      times.map { t ->
        Frame(t, listOf(face(7, 0.3f + t / 10000f), face(9, 0.7f - t / 10000f)))
      }
    val tracks = track(*frames.toTypedArray())

    assertEquals(2, tracks.size)
    assertEquals(times.map { 0.3f + it / 10000f }, tracks[0].samples.map { it.cx })
    assertEquals(times.map { 0.7f - it / 10000f }, tracks[1].samples.map { it.cx })
  }

  @Test
  fun update_sameIdAfterAShortMiss_staysOnTheSameTrack() {
    // 400 和 500 那两帧漏检了，之后同一个 id 又出现：还是同一条轨迹
    val tracks =
      track(
        *frames(0, 300) { listOf(face(7, 0.5f)) },
        *frames(600, 1000) { listOf(face(7, 0.6f)) },
      )
    assertEquals(1, tracks.size)
    assertEquals(listOf(0L, 100L, 200L, 300L, 600L, 700L, 800L, 900L, 1000L), tracks[0].samples.map { it.timeMs })
  }

  @Test
  fun update_sameIdBackAfterAShortBreak_isTheSameTrack() {
    val tracks =
      track(
        *frames(0, 500) { listOf(face(7, 0.5f)) },
        *frames(2500, 3000) { listOf(face(7, 0.5f)) },
      )
    assertEquals(1, tracks.size)
  }

  @Test
  fun update_sameIdBackWithinFiveSeconds_isTheSameTrack() {
    // 断了 2 秒多又回来：漏检一两秒是常事，窗口放到 5 秒，还是同一条
    val tracks =
      track(
        *frames(0, 500) { listOf(face(7, 0.5f)) },
        *frames(2700, 3200) { listOf(face(7, 0.5f)) },
      )
    assertEquals(1, tracks.size)
  }

  @Test
  fun update_sameIdAfterMoreThanFiveSeconds_startsANewTrack() {
    // 断了 5 秒多：中间这张脸去了哪里不知道，不让它接上
    val tracks =
      track(
        *frames(0, 500) { listOf(face(7, 0.5f)) },
        *frames(5700, 6200) { listOf(face(7, 0.5f)) },
      )
    assertEquals(2, tracks.size)
    assertEquals(0L, tracks[0].startMs)
    assertEquals(5700L, tracks[1].startMs)
  }

  // ---------- 没有跟踪 id：按位置归 ----------

  @Test
  fun update_withoutTrackingId_joinsTheMostOverlappingTrack() {
    // 两个人并排站着，都慢慢向右挪。每帧的两个检测按位置各归各，不能串
    val tracks =
      track(
        *frames(0, 800) { t ->
          listOf(face(null, 0.3f + t / 10000f), face(null, 0.7f + t / 10000f))
        }
      )
    assertEquals(2, tracks.size)
    val (left, right) = tracks
    assertTrue(left.samples.all { it.cx < 0.4f })
    assertTrue(right.samples.all { it.cx > 0.6f })
    for (path in listOf(left, right)) {
      assertTrue(path.samples.zipWithNext().all { (a, b) -> b.cx > a.cx })
    }
  }

  @Test
  fun update_withoutTrackingId_joinsTheClosestWhenBoxesNoLongerOverlap() {
    // 脸很窄（宽 0.02），每帧向右挪 0.025：前后两帧的外接框已经不重叠，但中心点只挪了一个多脸宽（上限一个半）：仍然是同一张
    val tracks = track(*frames(0, 600) { t -> listOf(face(null, 0.1f + t / 100f * 0.025f, w = 0.02f)) })
    assertEquals(1, tracks.size)
    assertEquals(7, tracks[0].samples.size)
  }

  @Test
  fun update_withoutTrackingId_tooFarForEvenTheClosest_isNotRejoined() {
    // 外接框不重叠，中心点也挪出去两个脸宽（上限是一个半）：谁都不认，每一帧各成一条轨迹
    val tracks = track(*frames(0, 600) { t -> listOf(face(null, 0.1f + t / 100f * 0.04f, w = 0.02f)) })
    // 连成一条的话这里会是 1；各成一条的话每条都只有一帧。丢不丢是后处理的事
    assertEquals(7, tracks.size)
    assertTrue(tracks.all { it.samples.size == 1 })
  }

  @Test
  fun update_withoutTrackingId_farAwayFace_startsANewTrack() {
    // 一下出现在画面的另一头：不是同一张
    val tracks =
      track(
        *frames(0, 500) { listOf(face(null, 0.2f)) },
        *frames(600, 1100) { listOf(face(null, 0.8f)) },
      )
    assertEquals(2, tracks.size)
    assertEquals(0.2f, tracks[0].samples.last().cx, 0f)
    assertEquals(0.8f, tracks[1].samples.first().cx, 0f)
  }

  @Test
  fun update_withoutTrackingId_backNearTheSamePlaceWithinFiveSeconds_isRejoined() {
    // 没有跟踪 id 的脸离开 1 秒多又回到原处：5 秒内，位置也连得上，接回同一条轨迹
    val tracks =
      track(
        *frames(0, 500) { listOf(face(null, 0.5f)) },
        *frames(1600, 2100) { listOf(face(null, 0.5f)) },
      )
    assertEquals(1, tracks.size)
  }

  // ---------- 去掉短的、编号 ----------

  @Test
  fun finish_keepsShortTracks() {
    // 0 到 400 一共 5 个点：可能是误检，也可能是长轨迹被漏检截断后剩下的一小段。这里不丢，
    // 要等后处理把能接的接回去，才知道它孤不孤立；在这里丢了就再也接不回去
    assertEquals(1, track(*frames(0, 400) { listOf(face(7, 0.5f)) }).size)
  }

  @Test
  fun finish_numbersTracksByFirstAppearance() {
    val tracks =
      track(
        *frames(0, 600) { listOf(face(9, 0.3f)) },
        *frames(300, 900) { listOf(face(9, 0.3f), face(4, 0.7f)) },
      )
    assertEquals(2, tracks.size)
    assertEquals(1, tracks[0].id)
    assertEquals(2, tracks[1].id)
    assertEquals(0L, tracks[0].startMs)
    assertEquals(300L, tracks[1].startMs)
  }

  @Test
  fun update_noFaces_producesNoTracks() {
    assertEquals(0, track(*frames(0, 1000) { emptyList() }).size)
  }
}
