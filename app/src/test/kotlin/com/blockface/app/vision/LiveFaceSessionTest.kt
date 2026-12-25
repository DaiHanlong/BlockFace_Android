package com.blockface.app.vision

import com.blockface.app.model.FaceTrack
import com.blockface.app.model.assertOutline
import com.blockface.app.model.spikedOutline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveFaceSessionTest {

  private fun ms(value: Long) = value * 1_000_000L

  private fun face(id: Int?, cx: Float, cy: Float = 0.4f, w: Float = 0.2f, h: Float = 0.14f) =
    DetectedFace(id, cx, cy, w, h)

  @Test
  fun detection_coversTheFace_thenHoldsAndGrowsWhileMissed() {
    val session = LiveFaceSession()
    val fresh = session.onDetected(ms(1000), listOf(face(7, 0.5f)))
    assertEquals(1, fresh.size)
    assertEquals(0.5f, fresh[0].cx, 1e-6f)
    assertEquals(0.2f, fresh[0].w, 1e-6f)
    // 这一帧查得到精确结果
    assertTrue(session.hasExact(ms(1000)))
    assertEquals(fresh, session.facesForFrame(ms(1000)))

    // 刚检测到：不留余量
    assertEquals(0f, fresh[0].slack, 0f)

    // 下一帧（300ms 之后）没检测到脸：按最后的位置继续盖住，框本身不变，位置不确定了才加余量：
    // 超过 150ms 的那 150ms 按每秒 35% 算
    val held = session.onDetected(ms(1300), emptyList())
    assertEquals(1, held.size)
    assertEquals(0.5f, held[0].cx, 1e-6f)
    assertEquals(0.2f, held[0].w, 1e-6f)
    assertEquals(0.14f, held[0].h, 1e-6f)
    assertEquals(LiveFaceSession.STALE_GROW_PER_SECOND * 0.15f, held[0].slack, 1e-5f)
    // 才过了 100ms：还没超过 150ms，正常排队的帧就是这个量级，不留余量
    val quick = session.onDetected(ms(1100), emptyList())
    assertEquals(0f, quick[0].slack, 0f)

    // 没有精确结果的帧（比如被跳过的那一帧）也按还活着的轨迹算
    val skipped = session.facesForFrame(ms(1400))
    assertEquals(1, skipped.size)
    assertEquals(0.4f, skipped[0].cy, 1e-6f)
  }

  @Test
  fun faceThatLeaves_disappearsAfterHold() {
    val session = LiveFaceSession()
    session.onDetected(ms(0), listOf(face(1, 0.5f)))
    assertEquals(1, session.onDetected(ms(LiveFaceSession.HOLD_MS), emptyList()).size)
    // 再晚 1ms 就超过停留时间
    assertTrue(session.onDetected(ms(LiveFaceSession.HOLD_MS + 1), emptyList()).isEmpty())
    assertTrue(session.facesForFrame(ms(LiveFaceSession.HOLD_MS + 1)).isEmpty())
    assertFalse(session.hasExact(ms(LiveFaceSession.HOLD_MS - 1)))
  }

  @Test
  fun trackingIdStableAcrossShortGap_keepsOneFace() {
    val session = LiveFaceSession()
    session.onDetected(ms(0), listOf(face(7, 0.3f)))
    session.onDetected(ms(100), emptyList())
    val next = session.onDetected(ms(300), listOf(face(7, 0.35f)))
    // 同一个 id 在停留时间内回来，还是一条轨迹，不会变成两张贴纸
    assertEquals(1, next.size)
    assertEquals(0.35f, next[0].cx, 1e-6f)
    assertEquals(0.2f, next[0].w, 1e-6f)
  }

  @Test
  fun trackingIdChanged_matchesNearbyFaceInsteadOfCreatingASecondOne() {
    val session = LiveFaceSession()
    session.onDetected(ms(0), listOf(face(7, 0.5f)))
    val next = session.onDetected(ms(100), listOf(face(9, 0.52f)))
    assertEquals(1, next.size)
    assertEquals(0.52f, next[0].cx, 1e-6f)
  }

  @Test
  fun farAwayFaceWithoutTrackingId_isNotMergedWithTheOldOne() {
    val session = LiveFaceSession()
    session.onDetected(ms(0), listOf(face(null, 0.2f)))
    val next = session.onDetected(ms(100), listOf(face(null, 0.8f)))
    // 0.6 个画面宽 = 3 个脸宽，超出 MAX_JUMP：新起一条，旧的那条还在停留
    assertEquals(2, next.size)
    assertEquals(setOf(0.2f, 0.8f), next.map { it.cx }.toSet())
  }

  @Test
  fun twoFaces_areBothCoveredAtTheSameTime() {
    val session = LiveFaceSession()
    val faces = session.onDetected(ms(1000), listOf(face(1, 0.25f), face(2, 0.75f, cy = 0.6f)))
    assertEquals(2, faces.size)
    assertEquals(listOf(0.25f, 0.75f), faces.map { it.cx })
    val held = session.onDetected(ms(1100), emptyList())
    assertEquals(2, held.size)
  }

  @Test
  fun framesSlightlyBeforeTheDetection_areStillCoveredUpToLookBack() {
    val session = LiveFaceSession()
    assertTrue(session.facesForFrame(ms(0)).isEmpty())
    session.onDetected(ms(1000), listOf(face(1, 0.5f)))
    // 排队里的旧帧时间戳比检测早一点：仍按最近一次检测盖住，不能露脸
    assertEquals(1, session.facesForFrame(ms(1000 - LiveFaceSession.LOOK_BACK_MS)).size)
    // 早太多就不拿「未来」的脸盖了
    assertTrue(session.facesForFrame(ms(1000 - LiveFaceSession.LOOK_BACK_MS - 1)).isEmpty())
  }

  @Test
  fun previewSlack_growsAfterTheDelay() {
    val session = LiveFaceSession()
    session.onDetected(ms(0), listOf(face(1, 0.5f, w = 0.2f, h = 0.14f)))
    // 到 0.8 秒停留末尾（最后还能画的一刻）：余量 0.35 × (0.8 - 0.15) = 0.2275，框本身还是检测到的大小
    val late = session.onDetected(ms(LiveFaceSession.HOLD_MS), emptyList())
    assertEquals(0.2f, late[0].w, 0f)
    assertEquals(0.14f, late[0].h, 0f)
    assertEquals(LiveFaceSession.STALE_GROW_PER_SECOND * 0.65f, late[0].slack, 1e-5f)
  }

  @Test
  fun roll_labelledUpsideDown_isTurnedBackToFollowTheTrack() {
    // 脸倒着（170°），下一帧 ML Kit 把它当成正脸标了 -10°：同一条轨迹上脸不会在 100ms 里转 180°，翻回 170°
    val session = LiveFaceSession()
    session.onDetected(ms(0), listOf(DetectedFace(1, 0.5f, 0.4f, 0.2f, 0.14f, roll = 170f)))
    assertEquals(170f, session.onDetected(ms(100), listOf(DetectedFace(1, 0.5f, 0.4f, 0.2f, 0.14f, roll = -10f)))[0].roll, 1e-4f)
    // 真的转了一点：照检测到的
    assertEquals(175f, session.onDetected(ms(200), listOf(DetectedFace(1, 0.5f, 0.4f, 0.2f, 0.14f, roll = 175f)))[0].roll, 1e-4f)
  }

  @Test
  fun outline_isKeptWhileHeld_andTurnedBackWithACorrectedRoll() {
    // 第 27 个方向（朝上）伸得远的是额头
    val forehead = spikedOutline(27, 0.6f, 0.3f)
    val session = LiveFaceSession()
    assertOutline(forehead, session.onDetected(ms(0), listOf(DetectedFace(1, 0.5f, 0.4f, 0.2f, 0.14f, roll = 170f, outline = forehead)))[0].outline)
    // 没检测到的那几帧照最后的轮廓画
    assertEquals(forehead, session.facesForFrame(ms(60))[0].outline)
    // 下一帧被 ML Kit 当成正脸标了（倾角差 180°，轮廓也跟着反了）：倾角翻回来，轮廓也转回来
    val chinUp = spikedOutline(9, 0.6f, 0.3f)
    assertOutline(forehead, session.onDetected(ms(100), listOf(DetectedFace(1, 0.5f, 0.4f, 0.2f, 0.14f, roll = -10f, outline = chinUp)))[0].outline)
  }

  @Test
  fun roll_afterALongMiss_isTakenAsIs() {
    // 隔了两秒才再检到：脸朝哪边都可能变了，不翻
    val session = LiveFaceSession()
    session.onDetected(ms(0), listOf(DetectedFace(1, 0.5f, 0.4f, 0.2f, 0.14f, roll = 170f)))
    session.setKeepTracks(true)
    assertEquals(-10f, session.onDetected(ms(2000), listOf(DetectedFace(1, 0.5f, 0.4f, 0.2f, 0.14f, roll = -10f)))[0].roll, 1e-4f)
  }

  @Test
  fun roll_isKeptWhileTheFaceIsHeld() {
    // 检测到的是一张侧着的脸：没检测到的那几帧照它最后的倾角画
    val session = LiveFaceSession()
    val sideways = listOf(DetectedFace(1, 0.5f, 0.4f, 0.2f, 0.14f, roll = 90f))
    assertEquals(90f, session.onDetected(ms(0), sideways)[0].roll, 0f)
    assertEquals(90f, session.facesForFrame(ms(60))[0].roll, 0f)
  }

  @Test
  fun keepTracks_duringRecording_neverDropsTheStickerWhenDetectionStalls() {
    val session = LiveFaceSession()
    session.onDetected(ms(0), listOf(face(1, 0.5f)))
    session.setKeepTracks(true)
    // 检测卡了 2 秒多没有结果：录制期间仍然有脸可画，不会出现空白帧
    assertEquals(1, session.facesForFrame(ms(2000)).size)
    assertEquals(1, session.onDetected(ms(2500), emptyList()).size)
    // 录制结束回到预览，再用正常停留窗口
    session.setKeepTracks(false)
    assertTrue(session.facesForFrame(ms(4000)).isEmpty())
    assertTrue(session.onDetected(ms(4000), emptyList()).isEmpty())
  }

  @Test
  fun keepTracks_singleFaceAfterLongGap_reusesTheOldTrackInsteadOfLeavingAGhost() {
    val session = LiveFaceSession()
    session.onDetected(ms(0), listOf(face(null, 0.2f)))
    session.setKeepTracks(true)
    session.onDetected(ms(500), emptyList())
    // 漏检 1 秒后脸已经到了画面另一侧：旧轨迹直接挪过去，不在旧位置再留一张
    val next = session.onDetected(ms(1000), listOf(face(null, 0.8f)))
    assertEquals(1, next.size)
    assertEquals(0.8f, next[0].cx, 1e-6f)
  }

  @Test
  fun velocity_predictionExtrapolatesForwardAndStopsAtTheHorizon() {
    val session = LiveFaceSession()
    // 每 100ms 向右 0.1 个画面宽 = 1.0/秒
    session.onDetected(ms(0), listOf(face(1, 0.4f)))
    session.onDetected(ms(100), listOf(face(1, 0.5f)))
    session.onDetected(ms(200), listOf(face(1, 0.6f)))
    // 检测还没回来：400ms 的帧按速度再往右推 200ms
    val predicted = session.facesForFrame(ms(400))
    assertEquals(1, predicted.size)
    assertEquals(0.8f, predicted[0].cx, 1e-5f)
    assertEquals(0.4f, predicted[0].cy, 1e-5f)
    // 外推封顶：600ms 时离最后一次检测差 400ms，只按 300ms 推
    val capped = session.facesForFrame(ms(600))
    assertEquals(0.9f, capped[0].cx, 1e-5f)
  }

  @Test
  fun velocity_predictionAlsoPullsQueuedOlderFramesBack() {
    val session = LiveFaceSession()
    session.onDetected(ms(100), listOf(face(1, 0.4f)))
    session.onDetected(ms(200), listOf(face(1, 0.5f)))
    // 150ms 的录制帧在队列里比最近一次检测（200ms）早 50ms，往回推 0.05 个画面宽
    val earlier = session.facesForFrame(ms(150))
    assertEquals(1, earlier.size)
    assertEquals(0.45f, earlier[0].cx, 1e-5f)
  }

  @Test
  fun slack_followsHowFarTheFaceCanMoveWhileWaitingForTheDetection() {
    // 脸以每秒 2 个脸宽向右走（宽 0.2，每 100ms 挪 0.04）。检测结果晚到 66ms 的那一帧：这段时间里脸能挪 2 × 0.066 = 0.13 个脸宽，
    // 余量就留这么多；脸没动的时候是 0
    val session = LiveFaceSession()
    session.onDetected(ms(0), listOf(face(1, 0.4f)))
    session.onDetected(ms(100), listOf(face(1, 0.44f)))
    session.onDetected(ms(200), listOf(face(1, 0.48f)))
    assertEquals(0f, session.facesForFrame(ms(200))[0].slack, 0f)
    val waiting = session.facesForFrame(ms(266))[0]
    assertEquals(2f * 0.066f, waiting.slack, 1e-4f)
    // 位置照样按速度往前推
    assertEquals(0.5064f, waiting.cx, 1e-4f)
    // 等得久了余量跟着涨，但不超过上限
    assertEquals(LiveFaceSession.SLACK_MAX, session.facesForFrame(ms(600))[0].slack, 1e-5f)
  }

  @Test
  fun velocity_isResetAfterALongDetectionGap() {
    val session = LiveFaceSession()
    session.onDetected(ms(0), listOf(face(1, 0.4f)))
    session.onDetected(ms(100), listOf(face(1, 0.5f)))
    // 500ms 才回来（间隔 400ms 超过测速窗口）：不把大跳当速度
    val back = session.onDetected(ms(500), listOf(face(1, 0.7f)))
    assertEquals(0.7f, back[0].cx, 1e-5f)
    // 500ms 后（600ms 的帧）按零速度，不再往右飘
    assertEquals(0.7f, session.facesForFrame(ms(600))[0].cx, 1e-5f)
  }

  @Test
  fun recordingSlack_waitsForTheDelay_thenGrowsFastAndCaps() {
    val session = LiveFaceSession()
    session.onDetected(ms(0), listOf(face(1, 0.5f, w = 0.2f, h = 0.14f)))
    session.setKeepTracks(true)
    // 150ms 以内不留余量：正常录制时排队等检测结果的帧落后 0–130ms 左右，不该一卡就涨
    assertEquals(0f, session.facesForFrame(ms(40))[0].slack, 0f)
    assertEquals(0f, session.facesForFrame(ms(LiveFaceSession.STALE_DELAY_MS))[0].slack, 0f)
    // 300ms：过了 150ms 才算卡住，之后的 150ms 按每秒 1.5 加
    val mid = session.facesForFrame(ms(300))[0]
    assertEquals(0.2f, mid.w, 0f)
    assertEquals(LiveFaceSession.RECORD_STALE_GROW_PER_SECOND * 0.15f, mid.slack, 1e-5f)
    // 长时间没检测到：封顶 0.7，不会无限放大。贴纸是脸框的 1.14 × 1.7 ≈ 1.94 倍，和 1.4.4 卡住时一样大
    //（1.296 × 1.5 ≈ 1.94）：底收紧了，卡住时的绝对大小不跟着缩
    val late = session.facesForFrame(ms(800))[0]
    assertEquals(LiveFaceSession.SLACK_MAX, late.slack, 0f)
    assertEquals(1.296f * 1.5f, 1.14f * (1f + late.slack), 0.01f)
    // 普通预览（非录制）加得慢
    session.setKeepTracks(false)
    val preview = session.facesForFrame(ms(800))[0]
    assertEquals(LiveFaceSession.STALE_GROW_PER_SECOND * 0.65f, preview.slack, 1e-5f)
  }

  @Test
  fun clear_dropsEverything() {
    val session = LiveFaceSession()
    session.onDetected(ms(0), listOf(face(1, 0.5f)))
    session.clear()
    assertTrue(session.facesForFrame(ms(0)).isEmpty())
    assertTrue(session.activeFaces(ms(0)).isEmpty())
    assertFalse(session.hasExact(ms(0)))
  }
}
