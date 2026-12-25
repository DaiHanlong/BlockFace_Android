package com.blockface.app.vision

import com.blockface.app.model.FaceSample
import com.blockface.app.model.assertOutline
import com.blockface.app.model.polygonOutline
import com.blockface.app.model.spikedOutline
import com.blockface.app.model.FaceTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackPolisherTest {
  // 一张停在画面中间的脸：中心 (0.5, 0.4)，宽 0.2、高 0.25
  private fun still(timeMs: Long, cx: Float = 0.5f) = FaceSample(timeMs, cx, 0.4f, 0.2f, 0.25f)

  /** 0 到 endMs 每 100ms 一个点的轨迹，中间缺掉 missing 里列出的那些点 */
  private fun withGaps(id: Int, endMs: Long, vararg missing: Long) =
    FaceTrack(id, (0L..endMs step 100).filter { it !in missing }.map { still(it) })

  private fun times(track: FaceTrack) = track.samples.map { it.timeMs }

  private fun range(from: Long, to: Long) = (from..to step 100).toList()

  /** 整条轨迹上中心的 x，逐点比较（浮点运算的结果不能精确比较） */
  private fun xs(track: FaceTrack) = track.samples.map { it.cx }

  private fun assertXs(expected: List<Float>, track: FaceTrack) {
    assertEquals(expected.size, track.samples.size)
    expected.indices.forEach { assertEquals("sample $it", expected[it], track.samples[it].cx, 1e-5f) }
  }

  // ---------- 补缺口 ----------

  @Test
  fun polish_fillsShortGapsByInterpolation() {
    // 300 和 400 那两个点漏了（缺口 300ms，不超过 500ms）：补回来，值是两头的线性插值
    val raw = FaceTrack(1, listOf(still(0, 0.3f), still(100, 0.4f), still(500, 0.8f)))
    val track = TrackPolisher.polish(listOf(raw))[0]
    assertEquals(range(0, 500), times(track))
    assertXs(listOf(0.3f, 0.4f, 0.5f, 0.6f, 0.7f, 0.8f), track)
  }

  @Test
  fun polish_reconnectsWhenTheFaceComesBackNearby() {
    // 1100 到 1700 这张脸没检测到（断了 700ms，比短缺口长）：它回来时还在原来的地方附近，接上，中间补出来
    val polished = TrackPolisher.polish(listOf(withGaps(1, 2000, 1100, 1200, 1300, 1400, 1500, 1600, 1700)))
    assertEquals(1, polished.size)
    assertEquals(range(0, 2000), times(polished[0]))
  }

  @Test
  fun polish_doesNotReconnectWhenTheFaceTurnedUpFarAway() {
    // 回来时在画面的另一头：隔了 0.8 秒，中心挪了 4 个脸宽（脸宽 0.2）。按每秒 4 个脸宽也走不了这么远，
    // 多半是换了个人，或者中间走开过。不接，各是各的轨迹
    val raw = FaceTrack(1, (0L..1000 step 100).map { still(it, 0.1f) } + (1800L..2500 step 100).map { still(it, 0.9f) })
    val polished = TrackPolisher.polish(listOf(raw))
    assertEquals(2, polished.size)
    assertEquals(range(0, 1000), times(polished[0]))
    assertEquals(range(1800, 2500), times(polished[1]))
  }

  @Test
  fun polish_reconnectsUpToFiveSecondsLater() {
    // 断了 2 秒多、4 秒多：漏检一两秒是常事（侧脸、低头），5 秒以内都接回去，中间按直线补上
    val two = FaceTrack(1, (0L..1000 step 100).map { still(it) } + (3100L..4000 step 100).map { still(it) })
    assertEquals(range(0, 4000), times(TrackPolisher.polish(listOf(two))[0]))
    val four = FaceTrack(1, (0L..1000 step 100).map { still(it) } + (5100L..6000 step 100).map { still(it) })
    assertEquals(range(0, 6000), times(TrackPolisher.polish(listOf(four))[0]))
  }

  @Test
  fun polish_doesNotReconnectAfterMoreThanFiveSeconds() {
    // 断了 5 秒多：隔得太久，不接
    val raw = FaceTrack(1, (0L..1000 step 100).map { still(it) } + (6100L..7000 step 100).map { still(it) })
    assertEquals(2, TrackPolisher.polish(listOf(raw)).size)
  }

  @Test
  fun polish_reconnectsAFaceThatMovedWhileItWasMissed() {
    // 漏检的 0.9 秒里脸挪了 1.8 个脸宽（画面在晃）：每秒 2 个脸宽，说得过去，接回去，中间按直线补
    val moving =
      (0L..800 step 100).map { still(it, 0.1f + it * 0.0004f) } + (1800L..2600 step 100).map { still(it, 0.1f + it * 0.0004f) }
    assertEquals(range(0, 2600), times(TrackPolisher.polish(listOf(FaceTrack(1, moving)))[0]))
    // 同样是挪了很远，但只隔了 0.6 秒：这么点时间走不了三个脸宽，不接
    val jumped = (0L..800 step 100).map { still(it, 0.1f) } + (1400L..2200 step 100).map { still(it, 0.7f) }
    assertEquals(2, TrackPolisher.polish(listOf(FaceTrack(1, jumped))).size)
  }

  @Test
  fun polish_joinsTwoRawTracksWhenTheTrackingIdChanged() {
    // 检测器的跟踪 id 中途变了，同一个人被记成两条原始轨迹。前后隔了 300ms、位置连得上：接成一条
    val polished =
      TrackPolisher.polish(
        listOf(FaceTrack(1, (0L..1000 step 100).map { still(it) }), FaceTrack(2, (1300L..2000 step 100).map { still(it) }))
      )
    assertEquals(1, polished.size)
    assertEquals(range(0, 2000), times(polished[0]))
  }

  @Test
  fun polish_doesNotJoinTwoDifferentPeople() {
    // 一个人走出画面，0.2 秒后另一个人在两个脸宽外出现：这么点时间走不了这么远，不接
    val polished =
      TrackPolisher.polish(
        listOf(
          FaceTrack(1, (0L..1000 step 100).map { still(it) }),
          FaceTrack(2, (1200L..2500 step 100).map { still(it, 0.9f) }),
        )
      )
    assertEquals(2, polished.size)
  }

  @Test
  fun polish_joinsAPersonWhoCameBackSomewhereElseAfterALongMiss() {
    // 4 秒之后在两个脸宽外又出现一张脸：分不清是同一个人走开了还是换了个人。
    // 宁可多遮：接成一条，中间按直线补（难看，但两个人都遮住了）
    val polished =
      TrackPolisher.polish(
        listOf(
          FaceTrack(1, (0L..1000 step 100).map { still(it) }),
          FaceTrack(2, (5100L..6500 step 100).map { still(it, 0.9f) }),
        )
      )
    assertEquals(1, polished.size)
  }

  @Test
  fun polish_joinsTheNearestCandidate() {
    // 画面中间有三段前后相接的脸，和另一个一直在画面左边的人。
    // 第三段开始时，「刚结束不久的段」有两个：0.5 秒前结束的（离得远）和 0.3 秒前结束的（离得近）。接在近的那个后面
    val polished =
      TrackPolisher.polish(
        listOf(
          FaceTrack(1, (0L..500 step 100).map { still(it) }),
          FaceTrack(2, (0L..1500 step 100).map { still(it) }),
          FaceTrack(3, (1800L..2500 step 100).map { still(it) }),
          FaceTrack(4, (0L..2500 step 100).map { still(it, 0.2f) }),
        )
      )
    // 接对了：中间的人剩下两段，0 到 500 和 0 到 2500；接错的话会是 0 到 1500 和 0 到 2500
    val middle = polished.filter { track -> track.samples.all { it.cx > 0.4f } }.sortedBy { it.endMs }
    assertEquals(listOf(500L, 2500L), middle.map { it.endMs })
  }

  // ---------- 取样、平滑 ----------

  @Test
  fun polish_keepsEveryDetectionAtItsOwnTime_whenNothingWasMissed() {
    // 按帧序号取出来的原始轨迹，时间不是整 100ms，但相邻两个点之间没有漏检：
    // 每个点留在它自己的时刻上，不挪到取样点上，也不多插点
    val raw =
      FaceTrack(
        1,
        listOf(40L, 97L, 203L, 305L, 403L, 511L, 604L, 711L).map { FaceSample(it, 0.5f, 0.4f, 0.2f, 0.25f) },
      )
    val polished = TrackPolisher.polish(listOf(raw))
    assertEquals(1, polished.size)
    assertEquals(listOf(40L, 97L, 203L, 305L, 403L, 511L, 604L, 711L), times(polished[0]))
  }

  @Test
  fun polish_addsAPointEveryHundredMillisecondsInsideAGap() {
    // 97 之后漏检到 704：缺口里每 100ms 补一个点。两头还是检测到的真实时刻
    val raw =
      FaceTrack(
        1,
        listOf(FaceSample(40, 0.2f, 0.4f, 0.2f, 0.25f), FaceSample(97, 0.3f, 0.4f, 0.2f, 0.25f), FaceSample(704, 0.7f, 0.4f, 0.2f, 0.25f)),
      )
    assertEquals(listOf(40L, 97L, 100L, 200L, 300L, 400L, 500L, 600L, 700L, 704L), times(TrackPolisher.polish(listOf(raw))[0]))
  }

  @Test
  fun polish_keepsDetectedCentersWithoutAveraging() {
    // 1.4.3：中心不再做 ±200ms 平均（快速转头时会滞后、收紧后直接露脸），每个有检测的点保持检测到的位置
    val jitter = listOf(0.52f, 0.48f, 0.52f, 0.48f, 0.52f, 0.48f, 0.52f, 0.48f, 0.52f)
    val raw = FaceTrack(1, jitter.indices.map { still(it * 100L, jitter[it]) })
    val polished = TrackPolisher.polish(listOf(raw))[0]
    jitter.indices.forEach { assertEquals(jitter[it], polished.samples[it].cx, 0f) }
  }

  @Test
  fun polish_keepsBothEndsOfEverySample() {
    // 头尾（以及中间）都没有跨帧平均：它和原始检测点位置一一对应
    val jitter = listOf(0.52f, 0.48f, 0.52f, 0.48f, 0.52f, 0.48f, 0.52f, 0.48f, 0.52f)
    val raw = FaceTrack(1, jitter.indices.map { still(it * 100L, jitter[it]) })
    val polished = TrackPolisher.polish(listOf(raw))[0]
    assertEquals(0.52f, polished.samples.first().cx, 0f)
    assertEquals(0.52f, polished.samples.last().cx, 0f)
    assertEquals(0.48f, polished.samples[1].cx, 0f)
    assertEquals(0.48f, polished.samples[7].cx, 0f)
  }

  @Test
  fun polish_doesNotSmoothAcrossAGap() {
    // 脸快速往上挪（每 100ms 挪 0.03），挪到一半漏检了 0.6 秒，回来时在下面。
    // 缺口里的点是按两头估的、在往回走；拿它们来平均，会把缺口前最后一个真实点拉偏一大截，脸就露出来了。
    // 所以缺口两头不做居中平均，保持检测到的位置
    val fast = (0L..600 step 100).map { FaceSample(it, 0.5f, 0.9f - it * 0.0003f, 0.2f, 0.25f) }
    val back = (1200L..1800 step 100).map { FaceSample(it, 0.5f, 0.3f, 0.2f, 0.25f) }
    val polished = TrackPolisher.polish(listOf(FaceTrack(1, fast + back)))[0]
    assertEquals(0.72f, polished.samples.first { it.timeMs == 600L }.cy, 1e-6f)
    assertEquals(0.3f, polished.samples.first { it.timeMs == 1200L }.cy, 1e-6f)
    // 缺口之前的真实点还是照常平滑：脸匀速走，平滑之后每个点还在原来的位置上
    for (t in 100L..400L step 100) assertEquals(0.9f - t * 0.0003f, polished.samples.first { it.timeMs == t }.cy, 1e-5f)
  }

  @Test
  fun polish_smoothingHasNoLag() {
    // 脸匀速移动：平滑之后每个点还是落在原来的位置上，不会比真实位置慢半拍
    val raw = FaceTrack(1, (0L..1000 step 100).map { FaceSample(it, 0.2f + it / 1000f * 0.3f, 0.4f, 0.2f, 0.25f) })
    val polished = TrackPolisher.polish(listOf(raw))[0]
    assertXs((0L..1000 step 100).map { 0.2f + it / 1000f * 0.3f }, polished)
  }

  @Test
  fun polish_aSingleUndersizedDetection_isRaisedToItsNeighbours() {
    // 中间有一帧检测框突然小了一半（0.1，其它都是 0.2）：多半是检测器给小了一次，贴纸按它画就露脸。
    // 按两边里较小的那个补回 0.2；高没变小，还是检测到的
    val sizes = listOf(0.2f, 0.2f, 0.1f, 0.2f, 0.2f, 0.2f, 0.2f, 0.2f, 0.2f)
    val raw = FaceTrack(1, sizes.indices.map { FaceSample(it * 100L, 0.5f, 0.4f, sizes[it], 0.25f) })
    val polished = TrackPolisher.polish(listOf(raw))[0]
    assertEquals(0.2f, polished.samples[2].w, 0f)
    assertTrue(polished.samples.all { it.w == 0.2f })
    assertTrue(polished.samples.all { it.h == 0.25f })
    // 都是有检测的点，不留余量
    assertTrue(polished.samples.all { it.slack == 0f })
  }

  @Test
  fun polish_aSmallDip_isLeftAlone() {
    // 只比两边小 5%（转头时轮廓的正常变化）：不算塌一下，保持检测到的大小
    val sizes = listOf(0.2f, 0.2f, 0.19f, 0.2f, 0.2f)
    val raw = FaceTrack(1, sizes.indices.map { FaceSample(it * 100L, 0.5f, 0.4f, sizes[it], 0.25f) })
    assertEquals(0.19f, TrackPolisher.polish(listOf(raw))[0].samples[2].w, 0f)
  }

  @Test
  fun polish_aDipNextToAGap_isLeftAlone() {
    // 缺口边上那个点比另一边小：中间隔着漏检，脸可能真的变小了，没有「两边」可以对照，不动它
    val raw = FaceTrack(1, listOf(still(0), still(100, cx = 0.5f).copy(w = 0.2f), still(1000).copy(w = 0.15f), still(1100).copy(w = 0.15f)))
    assertEquals(0.15f, TrackPolisher.polish(listOf(raw))[0].samples.first { it.timeMs == 1000L }.w, 0f)
  }

  @Test
  fun polish_keepsDetectedSizes_evenWhenTheFaceIsGrowing() {
    // 脸凑近镜头，每 100ms 宽 2%：每个点就是它检测到的大小，不拿后面几帧的来撑。
    // 1.4.3/1.4.4 取前后各 3 个真实点里最大的，这里的每个点都会被撑到 300ms 之后的大小
    val raw = FaceTrack(1, (0L..1000 step 100).map { FaceSample(it, 0.5f, 0.4f, 0.2f + 0.004f * it / 100f, 0.25f) })
    val polished = TrackPolisher.polish(listOf(raw))[0]
    raw.samples.forEachIndexed { i, sample ->
      assertEquals("t=${sample.timeMs}", sample.w, polished.samples[i].w, 0f)
      assertEquals(0f, polished.samples[i].slack, 0f)
    }
  }

  // ---------- 去掉短的、编号 ----------

  @Test
  fun polish_dropsAShortTrackWithNoOtherFaceAround() {
    // 前后 5 秒再没有别的脸，只出现了 200ms：孤立的误检，丢掉
    val stray = FaceTrack(1, (1700L..1900 step 100).map { still(it) })
    assertEquals(0, TrackPolisher.polish(listOf(stray)).size)
  }

  @Test
  fun polish_keepsAShortPieceNextToALongTrack() {
    // 长轨迹刚结束，0.1 秒后画面另一头有一张脸只出现了 200ms（跟踪 id 不同，是另一条原始轨迹）：
    // 这么点时间走不到两个脸宽外，接不到长轨迹上。
    // 但它紧挨着一条长轨迹，不孤立：不能当误检丢，那一小段自己成一条轨迹（宁可多遮一块）
    val polished =
      TrackPolisher.polish(
        listOf(
          FaceTrack(1, (0L..1000 step 100).map { still(it) }),
          FaceTrack(2, (1100L..1300 step 100).map { still(it, 0.9f) }),
        )
      )
    assertEquals(2, polished.size)
    assertEquals(range(0, 1000), times(polished[0]))
    assertEquals(range(1100, 1300), times(polished[1]))
  }

  @Test
  fun polish_keepsAShortLeadInBeforeALongTrack() {
    // 开头 400ms 跟踪 id 是一个，之后跳成了另一个。头一小段接在长轨迹前面，整条留下来
    val polished =
      TrackPolisher.polish(
        listOf(
          FaceTrack(2, (500L..4000 step 100).map { still(it) }),
          FaceTrack(1, (0L..400 step 100).map { still(it) }),
        )
      )
    assertEquals(1, polished.size)
    assertEquals(range(0, 4000), times(polished[0]))
  }

  @Test
  fun polish_keepsATrackWhoseEndsFallBetweenSamples() {
    // 原始数据从 60ms 到 560ms，两头都不在取样点上。照原来的对齐办法缩成 100 到 500，只剩 400ms，
    // 正好卡在原来半秒的门槛下面被丢掉，整段露着脸。现在两头照实保留
    val raw = FaceTrack(1, listOf(60L, 160L, 260L, 360L, 460L, 560L).map { still(it) })
    val polished = TrackPolisher.polish(listOf(raw))
    assertEquals(1, polished.size)
    assertEquals(60L, polished[0].startMs)
    assertEquals(560L, polished[0].endMs)
  }

  @Test
  fun polish_aSingleStrayFrameAfterABreak_isKeptAsItsOwnTrackWithoutCrashing() {
    // 断开之后在别处只剩孤零零的一帧（另一条原始轨迹），还不落在取样点上：不能崩。
    // 它紧挨着一条长轨迹，自己成一条只有一个点的轨迹
    val polished =
      TrackPolisher.polish(
        listOf(FaceTrack(1, (0L..1000 step 100).map { still(it) }), FaceTrack(2, listOf(still(1055, 0.9f))))
      )
    assertEquals(2, polished.size)
    assertEquals(range(0, 1000), times(polished[0]))
    assertEquals(listOf(1055L), times(polished[1]))
    assertEquals(0.9f, polished[1].samples[0].cx, 0f)
  }

  @Test
  fun polish_aSingleStrayFrameWithNothingAround_isDropped() {
    assertEquals(0, TrackPolisher.polish(listOf(FaceTrack(1, listOf(still(1755, 0.9f))))).size)
  }

  // ---------- 缺口里的框、大小差很多的框 ----------

  /** 这一刻的贴纸相对脸框的总倍数（余量之外还有 FollowResolver 的系数，这里只看后处理给的） */
  private fun factor(sample: FaceSample) = 1f + sample.slack

  @Test
  fun polish_addsSlackInsideAGap_andTapersOutward() {
    // 漏检了 1.2 秒，两头脸框的中心从 0.3 挪到了 0.5（脸宽 0.2，竖屏上高 0.25）：delta=1.0 个脸宽，
    // 缺口时长超过 1 秒再加 0.3×0.2；放宽比例 .05 + 1.2×1.0 + 0.3×0.2 = 1.31，封顶 1.0 => 1 + 2×1.0 = 3 倍。
    // 缺口里的点大小是两头的线性插值（0.2、0.25），带余量 3 × 1.22 - 1 = 1.66（贴纸是脸框的 3.66 倍，
    // 和 1.4.3/1.4.4 缺口里的绝对大小持平）；两头的真实检测点大小、位置都不变，只是紧挨着的几个点分到一点余量，
    // 按每点 0.82 向两边衰减
    val raw = FaceTrack(1, (0L..800 step 100).map { still(it, 0.3f) } + (2000L..2800 step 100).map { still(it, 0.5f) })
    val polished = TrackPolisher.polish(listOf(raw))[0]
    assertEquals(range(0, 2800), times(polished))
    val gapFactor = 3f * 1.22f
    for (sample in polished.samples.filter { it.timeMs in 900L..1900L }) {
      assertEquals(0.2f, sample.w, 0f)
      assertEquals(0.25f, sample.h, 0f)
      assertEquals(gapFactor, factor(sample), 1e-5f)
    }
    // 缺口里位置还是按两头线性插值
    assertEquals(0.4f, polished.samples.first { it.timeMs == 1400L }.cx, 1e-5f)
    // 紧挨缺口两边的真实点：大小还是检测到的，余量按每 100ms 0.82 往外衰减
    val at = { timeMs: Long -> polished.samples.first { it.timeMs == timeMs } }
    assertEquals(0.2f, at(800).w, 0f)
    assertEquals(0.2f, at(2000).w, 0f)
    assertEquals(gapFactor * 0.82f, factor(at(800)), 1e-5f)
    assertEquals(gapFactor * 0.82f, factor(at(2000)), 1e-5f)
    assertEquals(gapFactor * 0.82f * 0.82f, factor(at(700)), 1e-5f)
    assertEquals(gapFactor * 0.82f * 0.82f * 0.82f, factor(at(600)), 1e-5f)
    // 离缺口足够远就回到自己的检测大小，不留余量
    assertEquals(0f, at(100).slack, 0f)
    assertEquals(0f, at(2700).slack, 0f)
  }

  @Test
  fun polish_slackIsSmoothNextToAGaps() {
    // 两个缺口之间夹着三帧连续检测。短的 200ms 缺口放宽 5%（1.1 倍），长的 1.1 秒缺口放宽 5%+0.3×0.1=8%（1.16 倍）；
    // 缺口里的贴纸是脸框的 1.1×1.22、1.16×1.22 倍。所有真实检测点的大小都是检测到的，紧挨缺口的分到一点余量。
    val raw =
      FaceTrack(
        1,
        (0L..2900 step 100).map { still(it) } + (3100L..3300 step 100).map { still(it) } + (4400L..5000 step 100).map { still(it) },
      )
    val polished = TrackPolisher.polish(listOf(raw))[0]
    val at = { timeMs: Long -> polished.samples.first { it.timeMs == timeMs } }
    val samples = polished.samples
    // 相邻两个点之间，总倍数最多缩 18%：缺口边界上贴纸不会一帧大、一帧小地跳
    for (i in 1 until samples.size) {
      val before = factor(samples[i - 1])
      val after = factor(samples[i])
      assertTrue("t=${samples[i].timeMs}", after >= before * 0.82f - 1e-5f && before >= after * 0.82f - 1e-5f)
    }
    // 框的大小始终是检测到的 0.2×0.25
    assertTrue(samples.all { it.w == 0.2f && it.h == 0.25f })
    assertEquals(1.10f * 1.22f, factor(at(3000)), 1e-5f)
    assertEquals(1.16f * 1.22f, factor(at(3400)), 1e-5f)
    assertEquals(at(3400).slack, at(4300).slack, 1e-5f)
    // 离缺口远的真实点不留余量；紧挨着的按 0.82 衰减分到一点
    assertEquals(0f, at(0).slack, 0f)
    assertEquals(0f, at(2800).slack, 0f)
    assertEquals(0f, at(3200).slack, 0f)
    assertEquals(0f, at(4500).slack, 0f)
    assertEquals(1.10f * 1.22f * 0.82f - 1f, at(2900).slack, 1e-5f)
    assertEquals(1.16f * 1.22f * 0.82f - 1f, at(3300).slack, 1e-5f)
    assertEquals(1.16f * 1.22f * 0.82f - 1f, at(4400).slack, 1e-5f)
  }

  @Test
  fun polish_dropsAStraySmallBoxInsideAGapOfABigFace() {    // 一张大脸漏检了 1.3 秒，中间只「检测到」一次，是个六分之一大的小框（多半是衣服上的图案）。
    // 前后都接不上大脸；它紧挨着大脸的轨迹，但大小差得远，是误检，丢掉。
    // 大脸的两半照常接回去
    val face =
      listOf(
        FaceTrack(1, (0L..3100 step 100).map { still(it, 0.15f).copy(w = 0.9f, h = 0.52f) }),
        FaceTrack(2, listOf(still(3600, 0.58f).copy(w = 0.15f, h = 0.09f))),
        FaceTrack(3, (4400L..6000 step 100).map { still(it, 0.14f).copy(w = 0.9f, h = 0.52f) }),
      )
    var stats: TrackPolisher.Stats? = null
    val polished = TrackPolisher.polish(face) { stats = it }
    assertEquals(1, polished.size)
    assertEquals(range(0, 3100) + range(4400, 6000), times(polished[0]).filter { it < 3150L || it > 4399L })
    val s = stats!!
    assertEquals(1, s.bridgedGaps)
    assertEquals(1300L, s.maxBridgedMs)
    assertEquals(1, s.droppedShort)
    // 接回去的那一整段里，框都不小于大脸本来的大小
    assertTrue(polished[0].samples.filter { it.timeMs in 3100L..4400L }.all { it.w >= 0.9f && it.h >= 0.52f })
    // 缺口里带着余量
    assertTrue(polished[0].samples.filter { it.timeMs in 3200L..4300L }.all { it.slack > 0f })
  }

  @Test
  fun polish_numbersTracksByFirstAppearance() {
    val polished =
      TrackPolisher.polish(
        listOf(FaceTrack(7, (300L..900 step 100).map { still(it, 0.2f) }), FaceTrack(2, (0L..900 step 100).map { still(it) })),
      )
    assertEquals(2, polished.size)
    assertEquals(1, polished[0].id)
    assertEquals(2, polished[1].id)
    assertEquals(0L, polished[0].startMs)
  }

  @Test
  fun polish_gapSlack_growsWithTheGapAndIsCapped() {
    // 短缺口 300ms、两头位置大小不变：放宽 5%，1 + 2×0.05 = 1.1 倍；缺口里的贴纸是脸框的 1.1 × 1.22 倍，框本身不变
    val short = FaceTrack(1, listOf(still(0), still(100), still(400), still(500)))
    val shortBox = TrackPolisher.polish(listOf(short))[0].samples.first { it.timeMs == 200L }
    assertEquals(0.2f, shortBox.w, 0f)
    assertEquals(0.25f, shortBox.h, 0f)
    assertEquals(1.1f * 1.22f - 1f, shortBox.slack, 1e-5f)
    // 缺口 5 秒：放宽 0.05 + 0.3×4 = 1.25，封顶 1.0 => 1 + 2×1.0 = 3 倍，不会无限撑大
    val long = FaceTrack(1, listOf(still(0), still(100)) + (5100L..5200 step 100).map { still(it) })
    val longBox = TrackPolisher.polish(listOf(long))[0].samples.first { it.timeMs == 2100L }
    assertEquals(3f * 1.22f - 1f, longBox.slack, 1e-5f)
    assertEquals(0.2f, longBox.w, 0f)
  }

  @Test
  fun polish_aRollLabelledUpsideDown_isTurnedBackToFollowTheOneBefore() {
    // 手机倒着拿，脸是倒的（170°）。中间两帧 ML Kit 把它当成正脸检了出来，标的倾角差了 180°（-8°）：
    // 脸不会在 100ms 里转 180°，按标颠倒了处理，翻回 172°。框的位置、大小不动
    val rolls = listOf(170f, 172f, -8f, -6f, 174f)
    val raw = FaceTrack(1, rolls.indices.map { still(it * 100L).copy(roll = rolls[it]) })
    val polished = TrackPolisher.polish(listOf(raw))[0]
    assertEquals(listOf(170f, 172f, 172f, 174f, 174f), polished.samples.map { it.roll })
    assertTrue(polished.samples.all { it.w == 0.2f && it.cx == 0.5f })
  }

  @Test
  fun polish_theOutlineTurnsWithACorrectedRoll_andIsInterpolatedAcrossAGap() {
    // 轮廓是按「哪边是额头」记的：第 27 个方向（朝上）伸得远。倾角被翻回来（-8° → 172°）时轮廓转 180°，额头换回朝上
    val forehead = spikedOutline(27, 0.6f, 0.3f)
    val chinUp = spikedOutline(9, 0.6f, 0.3f)
    val outlines = listOf(forehead, forehead, chinUp, chinUp, forehead)
    val rolls = listOf(170f, 172f, -8f, -6f, 174f)
    val raw = FaceTrack(1, rolls.indices.map { still(it * 100L).copy(roll = rolls[it], outline = outlines[it]) })
    val polished = TrackPolisher.polish(listOf(raw))[0]
    assertEquals(listOf(170f, 172f, 172f, 174f, 174f), polished.samples.map { it.roll })
    for (sample in polished.samples) assertOutline(forehead, sample.outline)
    // 缺口两头都有轮廓：补出来的点逐个半径插值；有一头没有：补出来的点也当不知道脸的形状
    val low = polygonOutline(0.3f)
    val high = polygonOutline(0.5f)
    val gap = TrackPolisher.polish(listOf(FaceTrack(1, listOf(still(100).copy(outline = low), still(500).copy(outline = high)))))[0]
    assertOutline(polygonOutline(0.4f), gap.samples.first { it.timeMs == 300L }.outline)
    val halfKnown = TrackPolisher.polish(listOf(FaceTrack(1, listOf(still(100), still(500).copy(outline = high)))))[0]
    assertTrue(halfKnown.samples.first { it.timeMs == 300L }.outline.isEmpty())
  }

  @Test
  fun polish_afterALongGap_theRollIsTakenAsIs() {
    // 缺口隔了 1 秒：脸朝哪边都可能变了，不拿缺口前的倾角当依据
    val raw = FaceTrack(1, listOf(still(0).copy(roll = 170f), still(100).copy(roll = 170f), still(1100).copy(roll = 10f)))
    assertEquals(10f, TrackPolisher.polish(listOf(raw))[0].samples.last().roll, 0f)
  }

  @Test
  fun polish_gapRoll_isInterpolatedBetweenTheTwoEnds() {
    // 缺口两头脸的倾角是 10° 和 30°：缺口里的点按两头线性插值（16.7°、23.3°），走短的那一边
    val roll = { timeMs: Long, degrees: Float -> still(timeMs).copy(roll = degrees) }
    val raw = FaceTrack(1, listOf(roll(0, 10f), roll(100, 10f), roll(400, 30f), roll(500, 30f)))
    val polished = TrackPolisher.polish(listOf(raw))[0]
    assertEquals(10f, polished.samples.first { it.timeMs == 100L }.roll, 0f)
    assertEquals(10f + 20f / 3, polished.samples.first { it.timeMs == 200L }.roll, 1e-4f)
    assertEquals(10f + 40f / 3, polished.samples.first { it.timeMs == 300L }.roll, 1e-4f)
    assertEquals(30f, polished.samples.first { it.timeMs == 400L }.roll, 0f)
  }

  @Test
  fun polish_gapRoll_takesTheShortWayRound() {
    // 两头是 170° 和 -170°（只差 20°）：中间经过头朝下的 180°，不能从 0° 那边绕一大圈
    val roll = { timeMs: Long, degrees: Float -> still(timeMs).copy(roll = degrees) }
    val raw = FaceTrack(1, listOf(roll(0, 170f), roll(100, 170f), roll(400, -170f), roll(500, -170f)))
    val polished = TrackPolisher.polish(listOf(raw))[0]
    assertEquals(176.6667f, polished.samples.first { it.timeMs == 200L }.roll, 1e-3f)
    assertEquals(-176.6667f, polished.samples.first { it.timeMs == 300L }.roll, 1e-3f)
  }

  @Test
  fun polish_emptyInput_givesEmptyOutput() {
    assertTrue(TrackPolisher.polish(emptyList()).isEmpty())
  }

  // ---------- 给日志的统计 ----------

  @Test
  fun polish_reportsTheBridgesItMade() {
    // 两处断口：跟踪 id 跳了留下的 100ms，和隔了 1.9 秒的一处，都接回去了。
    // 第一条轨迹里那个 300ms 的小缺口直接插值补上，不算断口
    val withAGap = FaceTrack(1, (0L..500 step 100).map { still(it) } + (800L..1000 step 100).map { still(it) })
    val afterIdChange = FaceTrack(2, (1100L..2000 step 100).map { still(it) })
    val later = FaceTrack(3, (3900L..5000 step 100).map { still(it) })
    var stats: TrackPolisher.Stats? = null
    val polished = TrackPolisher.polish(listOf(withAGap, afterIdChange, later)) { stats = it }
    assertEquals(1, polished.size)
    val s = stats!!
    assertEquals(2, s.bridgedGaps)
    assertEquals(2000L, s.bridgedMs)
    assertEquals(1900L, s.maxBridgedMs)
    assertEquals(0, s.droppedShort)
    // 5 秒结束，之后停 1.5 秒：中间没有空档
    assertEquals(0L, s.maxUncoveredMs)
  }

  @Test
  fun polish_reportsWhatItDroppedAndWhatIsLeftUncovered() {
    // 0 到 1 秒一个人；7 秒处闪了一帧（前后 5 秒都没有别的脸，丢掉）；13 到 14 秒又一张脸。
    // 第一条 1 秒结束、停到 2.5 秒，到 13 秒之间 10.5 秒没有任何轨迹
    val first = FaceTrack(1, (0L..1000 step 100).map { still(it) })
    val flash = FaceTrack(2, listOf(still(7000)))
    val last = FaceTrack(3, (13000L..14000 step 100).map { still(it, 0.2f) })
    var stats: TrackPolisher.Stats? = null
    val polished = TrackPolisher.polish(listOf(first, flash, last)) { stats = it }
    assertEquals(2, polished.size)
    val s = stats!!
    assertEquals(1, s.droppedShort)
    assertEquals(10_500L, s.maxUncoveredMs)
  }
}
