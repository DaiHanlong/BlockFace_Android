package com.blockface.app.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RollSearchTest {
  private val turns = RollSearch.TURNS

  /** 按角度找下标 */
  private fun indexOf(degrees: Float) = turns.indices.first { turns[it] == degrees }

  /**
   * 模拟一帧：画面里有一张倾角 [faceRoll] 的脸（null 表示没有）。ML Kit 只在脸离「在这个角度上正过来」不超过 [tolerance] 时
   * 才检得出，检出时报出来的倾角是它的真实倾角；试到检得出为止。返回这一帧试了几次、有没有找到。
   */
  private fun detectFrame(search: RollSearch, faceRoll: Float?, tolerance: Float = 35f): Pair<Int, Boolean> {
    var tries = 0
    for (index in search.plan()) {
      tries++
      val turn = turns[index]
      val residual = faceRoll?.let { Math.toDegrees(Math.toRadians((it - turn).toDouble())) }?.let { Math.IEEEremainder(it, 360.0) }?.toFloat() ?: 0f
      if (faceRoll != null && Math.abs(residual) <= tolerance) {
        search.found(faceRoll)
        return tries to true
      }
    }
    search.notFound()
    return tries to false
  }

  @Test
  fun plan_startsStraightAndGoesOutwards() {
    // 还没找到过脸：先试正面（绝大多数时候脸是正的），再 45°、-45°、90°、-90°……
    assertEquals(listOf(0, 1, 7, 2, 6, 3, 5, 4), RollSearch().plan())
  }

  @Test
  fun plan_startsNearestToTheRollFoundLastTime() {
    val search = RollSearch()
    search.found(-90f)
    // 手机横着拿：每帧第一个就试把脸摆正的那个角度（270°），一次命中
    assertEquals(6, search.plan().first())
    // 另一段：脸快倒过来了（160°），先试 180° 那一档
    val upsideDown = RollSearch()
    upsideDown.found(160f)
    assertEquals(4, upsideDown.plan().first())
  }

  @Test
  fun noFace_alternatesBetweenCheckingEveryAngleAndOne() {
    val search = RollSearch()
    // 画面里没人：八个角度都查了也没有，下一帧只查一个，再下一帧又查全——严格交替，省掉一大半检测
    assertEquals(8 to false, detectFrame(search, null))
    assertEquals(1 to false, detectFrame(search, null))
    assertEquals(8 to false, detectFrame(search, null))
    assertEquals(1 to false, detectFrame(search, null))
  }

  @Test
  fun aFaceThatComesBackAtAnotherAngle_isFoundAgain() {
    // 真机上复现过的 bug：脸丢开之后，只查一个角度的那一帧没找到，后面就一直只查那一个角度，
    // 脸换个角度再出现（比如手机转了 90° 之后脸才回到画面里）就永远找不回来
    val search = RollSearch()
    search.found(0f)
    repeat(6) { detectFrame(search, null) }
    // 脸横着回来了：最多两帧（一帧简查没中，下一帧查全）就要重新找到
    val first = detectFrame(search, 90f)
    val second = if (!first.second) detectFrame(search, 90f) else null
    assert(first.second || second!!.second) { "a sideways face that comes back must be found again" }
    // 找到之后回到正常：每帧第一个角度就命中
    assertEquals(1 to true, detectFrame(search, 90f))
    assertEquals(1 to true, detectFrame(search, 88f))
  }

  @Test
  fun offlineSearch_onceTheFaceHasBeenGoneAWhile_checksEveryAngleEveryFourthFrame() {
    // 离线扫描：画面里没有脸的视频，每帧都把八个角度查一遍太费。刚丢的三回还是一回全、一回简，
    // 从第四回查全也没有起，每查全一次接着三帧都只查一个角度
    val search = RollSearch(lostShallowRun = 3)
    assertEquals(8 to false, detectFrame(search, null))
    assertEquals(1 to false, detectFrame(search, null))
    assertEquals(8 to false, detectFrame(search, null))
    assertEquals(1 to false, detectFrame(search, null))
    assertEquals(8 to false, detectFrame(search, null))
    assertEquals(1 to false, detectFrame(search, null))
    assertEquals(8 to false, detectFrame(search, null))
    assertEquals(1 to false, detectFrame(search, null))
    assertEquals(1 to false, detectFrame(search, null))
    assertEquals(1 to false, detectFrame(search, null))
    assertEquals(8 to false, detectFrame(search, null))
    assertEquals(1 to false, detectFrame(search, null))
    assertEquals(1 to false, detectFrame(search, null))
    assertEquals(1 to false, detectFrame(search, null))
    assertEquals(8 to false, detectFrame(search, null))
  }

  @Test
  fun offlineSearch_aRolledFaceThatComesBack_isFoundWithinThreeFrames() {
    // 离线扫描省检测的代价：脸丢久了之后换个角度回来，要等下一次查全，最多晚三帧
    val search = RollSearch(lostShallowRun = 3)
    search.found(0f)
    repeat(8) { detectFrame(search, null) }
    var frames = 0
    var found = false
    while (!found && frames < 4) {
      frames++
      found = detectFrame(search, 90f).second
    }
    assertTrue("a sideways face that comes back must be found within three frames", found)
    // 找到之后一切从头来：下一帧一个角度就命中，丢了也先按「刚丢」算
    assertEquals(1 to true, detectFrame(search, 90f))
    assertEquals(8 to false, detectFrame(search, null))
    assertEquals(1 to false, detectFrame(search, null))
  }

  @Test
  fun liveSearch_neverStretchesTheAlternation() {
    // 相机实时跟脸一直是查全、简查交替：不管丢多久，脸换个角度回来最多两帧就能重新找到
    val search = RollSearch()
    repeat(20) { detectFrame(search, null) }
    var frames = 0
    var found = false
    while (!found && frames < 3) {
      frames++
      found = detectFrame(search, 180f).second
    }
    assertTrue(found)
  }

  @Test
  fun findingAFaceEndsTheNarrowSearch() {
    val search = RollSearch()
    detectFrame(search, null)
    // 简查的那一帧找到了：下一帧照常查全
    assertEquals(1 to true, detectFrame(search, 3f))
    assertEquals(8, search.plan().size)
  }

  @Test
  fun straighter_movesToTheNearest45TowardTheReportedRoll() {
    val search = RollSearch()
    // 在正面这一档上检出，脸才偏 20°：不用换
    assertNull(search.straighter(indexOf(0f), 20f))
    // 偏 35°：离 45° 那一档更近，换过去复检
    assertEquals(1, search.straighter(indexOf(0f), 35f))
    assertEquals(7, search.straighter(indexOf(0f), -40f))
    // 在 45° 这一档上检出，脸其实偏到了 100°：换到 90°
    assertEquals(2, search.straighter(indexOf(45f), 100f))
    // 315° 这一档上脸偏 265°：换到 270°
    assertEquals(6, search.straighter(indexOf(315f), 265f))
    // 已经在这一档的正中附近
    assertNull(search.straighter(indexOf(90f), 85f))
    assertNull(search.straighter(indexOf(180f), -160f))
  }

  @Test
  fun found_keepsTheRollContinuousAcrossTheUpsideDownLabelling() {
    val search = RollSearch()
    // 一开始脸就是倒着的（170°）：第一张脸没有上一回可以对照，照原样用，下一帧先试 180° 那一档
    search.found(170f)
    assertEquals(4, search.plan().first())
    // 下一回 ML Kit 把它当成正脸标了 -10°：按连续性翻回 170°，还是先试 180° 那一档
    search.found(-10f)
    assertEquals(4, search.plan().first())
  }
}
