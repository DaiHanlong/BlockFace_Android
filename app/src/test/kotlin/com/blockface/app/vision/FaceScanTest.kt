package com.blockface.app.vision

import com.blockface.app.geometry.FollowResolver
import com.blockface.app.geometry.StickerGeometry
import com.blockface.app.model.Follow
import com.blockface.app.model.Sticker
import com.blockface.app.model.StickerLayout
import com.blockface.app.model.TrimRange
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 整条扫描链路的测试：检测结果 → FaceTracker → TrackPolisher → 配贴纸 → FollowResolver.stickersAt()，
 * 和 VideoScanner.scan() 里走的是同一段代码。这里只回答一个问题：脸明明还在画面里的时候，每一帧上有没有贴纸。
 * 每个测试对应一种会漏的情况；合成的检测结果按每秒 10 帧给（扫描的检测频率），检查按每秒 30 帧（视频的帧率）。
 */
class FaceScanTest {
  // 一帧：时刻 + 检测到的脸
  private data class Frame(val timeMs: Long, val faces: List<DetectedFace>)

  /** 一张脸：中心在 (cx, cy)，宽 0.2、高 0.14（竖屏下合起来是 1.25 倍高的框，和人脸框差不多） */
  private fun face(trackingId: Int, cx: Float, cy: Float = 0.4f) = DetectedFace(trackingId, cx, cy, 0.2f, 0.14f)

  /** 从 startMs 到 endMs 每 100ms 一帧（两头都算），每帧检测到的脸由 facesAt 给出 */
  private fun frames(startMs: Long, endMs: Long, facesAt: (Long) -> List<DetectedFace>) =
    (startMs..endMs step 100).map { Frame(it, facesAt(it)) }.toTypedArray()

  /**
   * 走完扫描的后半段：归轨迹 → 后处理 → 每条轨迹配一张跟随贴纸（正方形，和内置的笑脸一样）。
   * 返回「原视频 timeMs 这一刻画面上有哪些跟随贴纸」，用的是编辑页和导出共用的 FollowResolver.stickersAt()。
   */
  private fun coverAt(vararg frames: Frame): (Long) -> List<Sticker> {
    val tracker = FaceTracker()
    frames.sortedBy { it.timeMs }.forEach { tracker.update(it.timeMs, it.faces) }
    val tracks = TrackPolisher.polish(tracker.finish())
    val layout =
      StickerLayout()
        .withFollowingStickers(tracks) { Sticker("follow-${it.id}", "res:sticker_smile", 1024, 1024, 0.5f, 0.5f, 0.3f, 0f, Follow(it.id)) }
        .first
    return { timeMs -> FollowResolver.stickersAt(layout, timeMs) }
  }

  /** from 到 to（毫秒，含两头）之间的每一个视频帧的时刻，按每秒 30 帧算 */
  private fun videoFrames(fromMs: Long, toMs: Long): List<Long> =
    (((fromMs * FPS + 999) / 1000)..(toMs * FPS / 1000)).map { it * 1000 / FPS }

  /** 断言 from 到 to 的每一个视频帧上，贴纸的个数都是 expected */
  private fun assertStickerCount(expected: Int, coverAt: (Long) -> List<Sticker>, fromMs: Long, toMs: Long) {
    for (timeMs in videoFrames(fromMs, toMs)) {
      assertEquals("t=${timeMs}ms", expected, coverAt(timeMs).size)
    }
  }

  // ---------- 缺口超过了接回的窗口 ----------

  @Test
  fun gapOfThreeSeconds_butTheFaceNeverLeft_isBridged() {
    // 同一张脸一直在画面里：2 秒之前和 5.1 秒之后都检测到了，中间漏检了 3.1 秒（侧脸、低头时检测器常见的事）。
    // 漏检前后跟踪 id 还变了。原来窗口只有 2 秒：轨迹断成两条，中间 3.1 秒没有贴纸
    val coverAt = coverAt(*frames(0, 2000) { listOf(face(7, 0.5f)) }, *frames(5100, 8000) { listOf(face(9, 0.5f)) })
    assertStickerCount(1, coverAt, 0, 8000)
    // 缺口里贴纸照常盖在脸上
    assertEquals(0.5f, coverAt(3500).single().centerX, 1e-4f)
  }

  @Test
  fun gapOfMoreThanFiveSeconds_isNotBridged() {
    // 消失了 6 秒多：隔得太久，不接。前一段的贴纸停在最后的位置上 1.5 秒，后一段自己有一张，
    // 并且后一段开始前 0.5 秒内也会提前盖住（8100 - 500 = 7600ms 起）
    val coverAt = coverAt(*frames(0, 2000) { listOf(face(7, 0.3f)) }, *frames(8100, 12_000) { listOf(face(9, 0.7f)) })
    assertStickerCount(1, coverAt, 0, 3500)
    assertStickerCount(0, coverAt, 3600, 7599)
    assertStickerCount(1, coverAt, 7600, 8000)
    assertStickerCount(1, coverAt, 8100, 12_000)
    assertEquals(0.7f, coverAt(9000).single().centerX, 1e-4f)
  }

  // ---------- 位置跳了一下，接不上 ----------

  @Test
  fun movingFaceMissedForAWhile_isBridged() {
    // 脸以每秒 1.8 个脸宽的速度横着走（手持拍摄时整个画面在晃，就是这个量级），中间漏检了 0.9 秒：
    // 回来时已经挪出去 1.6 个脸宽。原来只认 1.5 个脸宽以内的，接不上，这 0.9 秒就露着脸
    val cx = { t: Long -> 0.05f + t * 0.00036f }
    val coverAt =
      coverAt(
        *frames(0, 800) { listOf(face(7, cx(it))) },
        *frames(1800, 2600) { listOf(face(9, cx(it))) },
      )
    assertStickerCount(1, coverAt, 0, 2600)
    // 缺口里按两头的位置线性插值，脸是匀速走的，贴纸正好在脸上
    assertEquals(cx(1250), coverAt(1250).single().centerX, 1e-3f)
  }

  @Test
  fun faceThatTurnedUpFarAwayAfterAShortMiss_isNotBridged() {
    // 漏检半秒之后在 3 个脸宽外出现：半秒走不了这么远，多半是换了一张脸。不接，各是各的轨迹
    val coverAt = coverAt(*frames(0, 2000) { listOf(face(7, 0.2f)) }, *frames(2500, 5000) { listOf(face(9, 0.8f)) })
    // 前一张贴纸在原处停到 3.5 秒，后一张从 2.5 秒起跟着新出现的脸
    assertEquals(2, coverAt(2600).size)
    assertStickerCount(1, coverAt, 3600, 5000)
    assertEquals(0.8f, coverAt(4000).single().centerX, 1e-4f)
  }

  // ---------- 短轨迹被整段丢掉，留下空洞 ----------

  @Test
  fun shortLeadInBeforeTheTrackingIdChanged_isKept() {
    // 跟踪 id 一开头就跳了一次：第一小段只有 400ms。原来它在接回之前就按「太短」被丢掉，开头 0.5 秒没有贴纸
    val coverAt = coverAt(*frames(0, 400) { listOf(face(7, 0.5f)) }, *frames(500, 3000) { listOf(face(9, 0.5f)) })
    assertStickerCount(1, coverAt, 0, 3000)
  }

  @Test
  fun shortTailAfterTheTrackingIdChanged_isKept() {
    // 结尾反过来：最后 300ms 跟踪 id 变了，自己成了一小段。原来被丢掉，最后 0.3 秒露着脸
    val coverAt = coverAt(*frames(0, 3000) { listOf(face(7, 0.5f)) }, *frames(3100, 3400) { listOf(face(9, 0.5f)) })
    assertStickerCount(1, coverAt, 0, 4900)
  }

  @Test
  fun shortTailSomewhereElse_nextToALongTrack_isKept() {
    // 一张长轨迹刚结束，0.1 秒后画面另一头有一张脸只出现了 200ms（也许是刚走过来的同一个人）。
    // 位置连不上长轨迹，接不到它后面；但它紧挨着一条长轨迹，不能当误检丢，那 0.2 秒就露着脸
    val coverAt = coverAt(*frames(0, 3000) { listOf(face(7, 0.3f)) }, *frames(3100, 3300) { listOf(face(9, 0.8f)) })
    val at3150 = coverAt(3150)
    assertEquals(2, at3150.size)
    assertTrue(at3150.any { abs(it.centerX - 0.8f) < 1e-4f })
    // 长轨迹那张停到 4.5 秒，之后只剩短轨迹那张（它也停 1.5 秒）
    assertStickerCount(2, coverAt, 3400, 4500)
    assertStickerCount(1, coverAt, 4501, 4800)
    assertStickerCount(0, coverAt, 4801, 6000)
  }

  @Test
  fun strayFlashFarFromAnyOtherFace_isDropped() {
    // 前后 5 秒再没有别的脸，只闪了 200ms：多半是误检，照旧丢掉
    val coverAt = coverAt(*frames(0, 200) { listOf(face(7, 0.5f)) }, *frames(300, 8000) { emptyList() })
    assertStickerCount(0, coverAt, 0, 8000)
  }

  @Test
  fun shortTrackThatStartsBetweenTwoSamples_isNotLostToAligning() {
    // 按帧序号取帧时，检测的时刻不在整 100ms 上。原来两头对齐到取样点之后，这段从 500ms 缩成了 400ms，
    // 被当成太短丢掉，整段露着脸
    val coverAt = coverAt(*frames(60, 560) { listOf(face(7, 0.5f)) })
    assertStickerCount(1, coverAt, 60, 2060)
  }

  // ---------- 检测不可靠的那几帧：框错得离谱的、脸走得快的 ----------
  // 下面三个是在真机视频上见到的三种情况（那段视频里脸凑得很近，画面晃得厉害，83 个采样有 22 个没检测到脸）

  @Test
  fun straySmallBoxInsideAGap_isNotTakenForTheFace() {
    // 一张大脸漏检了 1.3 秒，中间只检测到一次，还是个六分之一大的小框（多半是衣服上的图案）。
    // 接进去的话，贴纸会在这一秒多里缩成一小块、挪到别处再挪回来，脸全露着。它接不上大脸，也不留着：大脸的两半直接接回去
    val coverAt =
      coverAt(
        *frames(0, 3100) { listOf(face(7, 0.15f).copy(w = 0.9f, h = 0.52f)) },
        *frames(3600, 3600) { listOf(face(8, 0.58f).copy(w = 0.15f, h = 0.09f)) },
        *frames(4400, 6000) { listOf(face(9, 0.14f).copy(w = 0.9f, h = 0.52f)) },
      )
    assertStickerCount(1, coverAt, 0, 6000)
    // 整段缺口里贴纸都盖得住大脸，没有缩成一小块
    for (timeMs in videoFrames(3100, 4400)) assertTrue("t=${timeMs}ms", coverAt(timeMs).single().widthFraction >= 0.9f)
  }

  @Test
  fun faceThatWanderedOffTheLineWhileItWasMissed_staysCovered() {
    // 漏检的 0.7 秒里脸从 (0.3, 0.24) 移到 (0.1, 0.58)。缺口里贴纸跟着两头插值走，
    // 中途留出余量：每个时刻按插值位置放宽 10% 的脸框要盖住；到缺口正中时，两头的位置都要盖得住
    val coverAt = coverAt(*frames(6000, 6700) { listOf(face(7, 0.3f, 0.24f)) }, *frames(7400, 8000) { listOf(face(9, 0.1f, 0.58f)) })
    val frameW = 1080f
    val frameH = 1920f
    for (timeMs in videoFrames(6700, 7400)) {
      val rect = StickerGeometry.rectIn(coverAt(timeMs).single(), frameW, frameH)
      val context = "t=${timeMs}ms: $rect"
      val u = ((timeMs - 6700).coerceIn(0, 700)) / 700f
      val cx = 0.3f + (0.1f - 0.3f) * u
      val cy = 0.24f + (0.58f - 0.24f) * u
      // 当前（插值）位置的脸框放宽 10%
      assertTrue(context, rect.left <= (cx - 0.2f * 0.55f) * frameW + 0.01f)
      assertTrue(context, rect.right >= (cx + 0.2f * 0.55f) * frameW - 0.01f)
      assertTrue(context, rect.top <= (cy - 0.14f * 0.55f) * frameH + 0.01f)
      assertTrue(context, rect.bottom >= (cy + 0.14f * 0.55f) * frameH - 0.01f)
      // 正中间时余量最大：两头的脸框各放宽 10% 都要落在同一张贴纸里
      if (u == 0.5f) {
        for (endY in listOf(0.24f, 0.58f)) {
          assertTrue(context, rect.top <= (endY - 0.14f * 0.55f) * frameH + 0.01f)
          assertTrue(context, rect.bottom >= (endY + 0.14f * 0.55f) * frameH - 0.01f)
        }
        assertTrue(context, rect.right >= (0.3f + 0.2f * 0.55f) * frameW - 0.01f)
      }
    }
  }

  @Test
  fun fastMovingFace_isStillUnderTheStickerWhenDetectionDropsOut() {
    // 脸快速往上挪，挪到一半漏检了，回来时在下面。缺口里的点是按两头估的、在往回走；
    // 拿它们和真实检测一起平均，会把漏检前最后那几个真实点拉偏一大截，那几帧脸就露出来。缺口两头不平滑
    val cy = { t: Long -> 0.7f - (t - 6000) * 0.0017f }
    val coverAt = coverAt(*frames(6000, 6700) { listOf(face(7, 0.5f, cy(it))) }, *frames(7400, 8000) { listOf(face(9, 0.5f, 0.75f)) })
    // 漏检前最后一个真实点：贴纸就在检测到的位置上（中心比脸中心略往下）
    assertEquals(cy(6700) + Follow.COVER_CENTER_DROP * 0.14f, coverAt(6700).single().centerY, 1e-4f)
    // 它前面那一帧也是
    assertEquals(cy(6666) + Follow.COVER_CENTER_DROP * 0.14f, coverAt(6666).single().centerY, 0.005f)
  }

  @Test
  fun stickerNeverShrinksAndGrowsBack() {
    // 两个缺口之间只夹着三帧连续检测（真机上见过）。缺口里的框是放大过的，这三帧要是马上缩回原来那么大，
    // 贴纸就会凹一下：真机上见过凹到只剩一半的，那一帧露出脸的边缘。贴纸可以变大，但不能变小了再变回去
    val big = { id: Int, t: Long -> face(id, 0.15f, 0.55f).copy(w = 0.9f, h = 0.5f) }
    val coverAt =
      coverAt(
        *frames(0, 2900) { listOf(big(7, it)) },
        *frames(3000, 3000) { emptyList() },
        *frames(3100, 3300) { listOf(big(7, it)) },
        *frames(3400, 4300) { emptyList() },
        *frames(4400, 6000) { listOf(big(9, it)) },
      )
    val width = { timeMs: Long -> coverAt(timeMs).single().widthFraction }
    for (timeMs in videoFrames(1100, 5900)) {
      val (before, at, after) = Triple(width(timeMs - 100), width(timeMs), width(timeMs + 100))
      assertTrue(
        "t=${timeMs}ms: sticker $at between $before and $after",
        !(at < 0.8f * before && at < 0.8f * after),
      )
    }
  }

  // ---------- 端点上的缝 ----------

  @Test
  fun track_coversFromItsFirstDetection() {
    // 第一次检测到是 1040ms。原来对齐取样点之后从 1100ms 才开始，中间 60ms（两帧）没有贴纸
    val coverAt = coverAt(*frames(1040, 5040) { listOf(face(7, 0.5f)) })
    assertStickerCount(1, coverAt, 1040, 5040)
  }

  @Test
  fun track_coversHalfASecondBeforeItsFirstDetection_onlyWithinTheWindow() {
    // 第一次检测到是 1040ms：前面 0.5 秒内（540ms 起）也提前按第一个点盖住，更早的不出现
    val coverAt = coverAt(*frames(1040, 5040) { listOf(face(7, 0.5f)) })
    assertStickerCount(0, coverAt, 0, 539)
    assertStickerCount(1, coverAt, 540, 1039)
    assertEquals(0.5f, coverAt(700).single().centerX, 1e-4f)
    // 起点离第 0 帧不到 0.5 秒：从第 0 帧起就盖住
    val nearStart = coverAt(*frames(300, 4300) { listOf(face(7, 0.5f)) })
    assertStickerCount(1, nearStart, 0, 4300)
  }

  @Test
  fun trackEnds_stickerHoldsForOneAndAHalfSeconds_thenDisappears() {
    // 最后一次检测到是 5 秒。脸多半又待了几帧才出画（下一帧才轮到检测），贴纸不能立刻消失：
    // 在最后的位置上再停 1.5 秒
    val coverAt = coverAt(*frames(0, 5000) { listOf(face(7, 0.6f)) }, *frames(5100, 8000) { emptyList() })
    assertStickerCount(1, coverAt, 0, 6500)
    assertEquals(0.6f, coverAt(6000).single().centerX, 1e-4f)
    assertStickerCount(0, coverAt, 6501, 8000)
  }

  @Test
  fun twoTracksBackToBack_leaveNoGap() {
    // 3 秒时换了一个人（跟踪 id 和位置都变了）：前一条到 3000ms，后一条从 3100ms 起。
    // 原来两条都只管自己的时间范围，中间 100ms（三帧）谁都不在
    val coverAt = coverAt(*frames(0, 3000) { listOf(face(7, 0.3f)) }, *frames(3100, 6000) { listOf(face(9, 0.8f)) })
    assertStickerCount(2, coverAt, 3100, 4500)
    assertStickerCount(1, coverAt, 4501, 6000)
  }

  // ---------- 预览和导出 ----------

  @Test
  fun previewAndExport_giveTheSameStickerForTheSameMoment() {
    // 保留原视频 3 秒到 7 秒，脸匀速横穿画面。预览按播放器报的位置算，导出按 Transformer 报的时间算，
    // 两边换算出来的贴纸必须一模一样，成片里才不会比预览多漏或少漏
    val trim = TrimRange.whole(12_000)!!.moveStart(3_000).moveEnd(7_000)
    val coverAt = coverAt(*frames(0, 12_000) { listOf(face(7, 0.1f + it * 0.00006f)) })
    for (positionMs in 0..4000 step 33) {
      val preview = coverAt(trim.toSourceTime(positionMs.toLong()))
      val export = coverAt(FollowResolver.exportedSourceTimeMs(trim, positionMs * 1000L))
      assertEquals("position=${positionMs}ms", 1, preview.size)
      assertEquals(preview, export)
    }
  }

  // ---------- 已知的取舍 ----------

  @Test
  fun twoPeopleFourSecondsApart_areBridgedOnPurpose() {
    // 一个人 2 秒时离开，4 秒后另一个人在画面另一头出现。5 秒的窗口里这也会被接成一条：
    // 中间贴纸按直线飘过去，难看，但两个人都遮住了。宁可多遮，不能漏
    val coverAt = coverAt(*frames(0, 2000) { listOf(face(7, 0.2f)) }, *frames(6000, 9000) { listOf(face(9, 0.8f)) })
    assertStickerCount(1, coverAt, 0, 9000)
  }

  private companion object {
    const val FPS = 30L
  }
}
