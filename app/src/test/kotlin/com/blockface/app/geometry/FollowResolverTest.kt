package com.blockface.app.geometry

import com.blockface.app.model.FaceOutline
import com.blockface.app.model.FaceSample
import com.blockface.app.model.assertOutline
import com.blockface.app.model.polygonOutline
import com.blockface.app.model.FaceTrack
import com.blockface.app.model.Follow
import com.blockface.app.model.Sticker
import com.blockface.app.model.StickerLayout
import com.blockface.app.model.TrimRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FollowResolverTest {
  // 一张脸从画面中间往右下走、同时变小（离镜头远了）
  private val track =
    FaceTrack(
      1,
      listOf(
        FaceSample(1000, 0.5f, 0.4f, 0.2f, 0.12f),
        FaceSample(1100, 0.6f, 0.5f, 0.1f, 0.06f),
      ),
    )
  private val fixed = Sticker("fixed", "res:sticker_smile", 1024, 1024, 0.25f, 0.75f, 0.3f, 45f)

  // 跟着这条轨迹走的贴纸，正方形（和内置的笑脸一样）：身上的位置字段是没有意义的旧值，故意填得离谱
  private val following =
    Sticker("follow", "res:sticker_smile", 1024, 1024, 9f, 9f, 3f, 180f, Follow(trackId = 1))

  private fun sticker(follow: Follow) = following.copy(follow = follow)

  private fun resolve(sticker: Sticker, tracks: List<FaceTrack>, timeMs: Long) =
    FollowResolver.resolve(sticker, tracks, timeMs)

  private fun stickersAt(layout: StickerLayout, timeMs: Long) = FollowResolver.stickersAt(layout, timeMs)

  private fun followFor(sticker: Sticker, track: FaceTrack, timeMs: Long) =
    FollowResolver.followFor(sticker, track, timeMs)

  @Test
  fun resolve_fixedSticker_isReturnedAsIs() {
    assertEquals(fixed, resolve(fixed, listOf(track), 1050))
  }

  @Test
  fun resolve_fitsFaceWidthAndHeightSeparately() {
    val resolved = resolve(following, listOf(track), 1000)!!
    assertEquals(0.5f, resolved.centerX, 1e-6f)
    // 中心就在脸框中心（1.4.3 起不再为脖子往下挪）
    assertEquals(0.4f + Follow.COVER_CENTER_DROP * 0.12f, resolved.centerY, 1e-6f)
    // 贴纸的框就是脸框：宽按脸框宽、高按脸框高，不再为了保持正方形取两者里大的那个
    assertEquals(0.2f, resolved.widthFraction, 1e-6f)
    assertEquals(0.12f, resolved.heightFraction!!, 1e-6f)
    // 脸是正的，贴纸也是正的
    assertEquals(0f, resolved.rotation, 0f)
    // 贴纸还是原来那张贴纸，只是位置、宽高换了，并且只露出贴脸的那一块
    assertEquals(
      following.copy(
        centerX = resolved.centerX,
        centerY = resolved.centerY,
        widthFraction = resolved.widthFraction,
        heightFraction = resolved.heightFraction,
        rotation = 0f,
        faceShaped = true,
        outline = FaceOutline.uncertain,
      ),
      resolved,
    )
  }

  @Test
  fun resolve_followsTheRollOfTheFace() {
    // 脸在画面里顺时针转了 35°（手机横着、倒着拿，或者歪头）：贴纸跟着转，盖住的还是这张脸
    val turned = track.copy(samples = listOf(FaceSample(1000, 0.5f, 0.4f, 0.2f, 0.12f, roll = 35f), FaceSample(1100, 0.6f, 0.5f, 0.1f, 0.06f, roll = 35f)))
    val resolved = resolve(following, listOf(turned), 1000)!!
    assertEquals(35f, resolved.rotation, 0f)
    assertTrue(resolved.faceShaped)
    // 宽高还是脸自己的左右、上下两条轴上的尺寸，位置在脸的中心
    assertEquals(0.5f, resolved.centerX, 1e-6f)
    assertEquals(0.2f, resolved.widthFraction, 1e-6f)
  }

  @Test
  fun resolve_slack_enlargesTheStickerAroundTheFace() {
    // 这一刻脸的位置不确定（缺口里插出来的点），带着 50% 的余量：贴纸按 1.5 倍放大，中心不动
    val uncertain = track.copy(samples = listOf(FaceSample(1000, 0.5f, 0.4f, 0.2f, 0.12f, slack = 0.5f), FaceSample(1100, 0.6f, 0.5f, 0.1f, 0.06f, slack = 0.5f)))
    val resolved = resolve(following, listOf(uncertain), 1000)!!
    assertEquals(0.5f, resolved.centerX, 1e-6f)
    assertEquals(0.4f, resolved.centerY, 1e-6f)
    assertEquals(0.2f * 1.5f, resolved.widthFraction, 1e-6f)
    assertEquals(0.12f * 1.5f, resolved.heightFraction!!, 1e-6f)
    // 刚检测到的脸（余量 0）没有这一层放大
    assertEquals(0.2f, resolve(following, listOf(track), 1000)!!.widthFraction, 1e-6f)
  }

  @Test
  fun resolve_tallFaceDoesNotBlowTheStickerUpToTheWidthOfThePicture() {
    // 竖屏近景：脸只占画面宽 0.3，但高占画面高 0.7（像素上又高又长）。旧算法为了正方形贴纸的高够，
    // 会把宽撑到 0.3 × H/W × 1.17 ≈ 0.8 个画面宽；现在宽只按脸宽算，高只按脸高算。
    val tall = FaceTrack(1, listOf(FaceSample(0, 0.5f, 0.5f, 0.3f, 0.7f), FaceSample(100, 0.5f, 0.5f, 0.3f, 0.7f)))
    val resolved = resolve(following, listOf(tall), 0)!!
    assertEquals(0.3f, resolved.widthFraction, 1e-6f)
    assertEquals(0.7f, resolved.heightFraction!!, 1e-6f)
    assertEquals(0.5f + Follow.COVER_CENTER_DROP * 0.7f, resolved.centerY, 1e-6f)
    assertTrue(resolved.widthFraction < 0.4f)
  }

  @Test
  fun resolve_movesWithTheFaceAndScalesDownWithIt() {
    // 100ms 之后脸挪到了右下方、缩小了一半：贴纸跟着过去，宽高也各缩小一半
    val at1000 = resolve(following, listOf(track), 1000)!!
    val at1100 = resolve(following, listOf(track), 1100)!!
    assertEquals(0.6f, at1100.centerX, 1e-6f)
    assertEquals(0.5f + Follow.COVER_CENTER_DROP * 0.06f, at1100.centerY, 1e-6f)
    assertEquals(at1000.widthFraction / 2, at1100.widthFraction, 1e-6f)
    assertEquals(at1000.heightFraction!! / 2, at1100.heightFraction!!, 1e-6f)
  }

  @Test
  fun resolve_offsetIsMeasuredInFaceSizes() {
    // 偏移以脸的宽高为单位：脸缩小一半，偏移在画面上也缩小一半
    val follow = Follow(trackId = 1, offsetX = 1f, offsetY = -2f)
    val at1000 = resolve(sticker(follow), listOf(track), 1000)!!
    val at1100 = resolve(sticker(follow), listOf(track), 1100)!!
    assertEquals(0.5f + 0.2f, at1000.centerX, 1e-6f)
    assertEquals(0.4f + (-2f + Follow.COVER_CENTER_DROP) * 0.12f, at1000.centerY, 1e-6f)
    assertEquals(0.6f + 0.1f, at1100.centerX, 1e-6f)
    assertEquals(0.5f + (-2f + Follow.COVER_CENTER_DROP) * 0.06f, at1100.centerY, 1e-6f)
  }

  @Test
  fun resolve_interpolatesBetweenSamples() {
    // 两个点之间的时刻：脸在两点的中间，贴纸也是
    val resolved = resolve(following, listOf(track), 1050)!!
    assertEquals(0.55f, resolved.centerX, 1e-6f)
    assertEquals(0.45f + Follow.COVER_CENTER_DROP * 0.09f, resolved.centerY, 1e-6f)
    assertEquals(0.15f, resolved.widthFraction, 1e-6f)
    assertEquals(0.09f, resolved.heightFraction!!, 1e-6f)
  }

  @Test
  fun resolve_sizesAreClampedToTheStickerWidthLimits() {
    val huge = resolve(sticker(Follow(1, scale = 1000f)), listOf(track), 1000)!!
    // 跟随贴纸的上限比固定贴纸的高得多：跟着脸走的遮挡贴纸可以很宽
    assertEquals(Follow.MAX_WIDTH_FRACTION, huge.widthFraction, 0f)
    val tiny = resolve(sticker(Follow(1, scale = 0.001f)), listOf(track), 1000)!!
    assertEquals(Follow.MIN_WIDTH_FRACTION, tiny.widthFraction, 0f)
  }

  @Test
  fun resolve_withoutAFaceAtThatTime_isNull() {
    // 轨迹还没开始，而且离开始超过 0.5 秒
    assertNull(resolve(following, listOf(track), 1000 - FaceTrack.COVER_BEFORE_START_MS - 1))
    // 离开始正好 0.5 秒：提前按第一个点盖住
    val early = resolve(following, listOf(track), 1000 - FaceTrack.COVER_BEFORE_START_MS)!!
    assertEquals(0.5f, early.centerX, 1e-6f)
    assertEquals(0.4f + Follow.COVER_CENTER_DROP * 0.12f, early.centerY, 1e-6f)
    // 轨迹结束，并且已经在最后的位置上停够了 1.5 秒
    assertNull(resolve(following, listOf(track), 1100 + FaceTrack.HOLD_AFTER_END_MS + 1))
    // 布局里没有它跟的那条轨迹（比如轨迹被删了）
    assertNull(resolve(following, emptyList(), 1050))
    assertNull(resolve(following, listOf(track.copy(id = 2)), 1050))
    // 没有脸的时候固定贴纸照样在
    assertEquals(fixed, resolve(fixed, emptyList(), 0))
  }

  @Test
  fun followFor_isTheInverseOfResolve() {
    // 把跟随贴纸拖到画面上的某个位置、捏到某个大小，换算回偏移和缩放；再换算过来还是原来的位置和宽度
    val dragged = Sticker("follow", "res:sticker_block", 120, 40, centerX = 0.75f, centerY = 0.2f, widthFraction = 0.42f, rotation = 0f)
    for (timeMs in listOf(1000L, 1050L, 1100L)) {
      val follow = followFor(dragged, track, timeMs)!!
      assertEquals(1, follow.trackId)
      val back = resolve(dragged.copy(follow = follow), listOf(track), timeMs)!!
      assertEquals(dragged.centerX, back.centerX, 1e-5f)
      assertEquals(dragged.centerY, back.centerY, 1e-5f)
      assertEquals(dragged.widthFraction, back.widthFraction, 1e-5f)
    }
    assertNull(followFor(dragged, track, 1100 + FaceTrack.HOLD_AFTER_END_MS + 1))
  }

  @Test
  fun followFor_stickerRightOnTheFace_givesTheDefaultOffsetAndScale() {
    // 贴纸正好盖在脸上、是默认的大小：换回去是「不偏移、1 倍」
    val onFace =
      Sticker(
        "follow",
        "res:sticker_smile",
        1024,
        1024,
        centerX = 0.6f,
        centerY = 0.5f + Follow.COVER_CENTER_DROP * 0.06f,
        widthFraction = 0.1f,
        rotation = 0f,
        heightFraction = 0.06f,
      )
    val follow = followFor(onFace, track, 1100)!!
    assertEquals(0f, follow.offsetX, 1e-5f)
    assertEquals(0f, follow.offsetY, 1e-5f)
    assertEquals(Follow.DEFAULT_SCALE, follow.scale, 1e-5f)
  }

  @Test
  fun resolve_holdsTheLastPositionForAWhileAfterTheTrackEnds() {
    // 轨迹在 1100 结束：之后 1.5 秒贴纸停在最后的位置上，框慢慢放大（封顶 1.25 倍），停够了才消失
    val atEnd = resolve(following, listOf(track), 1100)!!
    val held = resolve(following, listOf(track), 2000)!!
    assertEquals(0.6f, held.centerX, 1e-6f)
    // 框变高之后向下的偏移也跟着变一点
    assertEquals(0.5f + Follow.COVER_CENTER_DROP * 0.06f * FaceTrack.HOLD_GROW_MAX, held.centerY, 1e-6f)
    // 2000 是结束后 900ms：1 + 0.35 × 0.9 = 1.315，封顶 1.25
    assertEquals(atEnd.widthFraction * FaceTrack.HOLD_GROW_MAX, held.widthFraction, 1e-6f)
    assertEquals(atEnd.heightFraction!! * FaceTrack.HOLD_GROW_MAX, held.heightFraction!!, 1e-6f)
    // 刚结束只放大一点点，和轨迹里的点连续
    val slightly = resolve(following, listOf(track), 1101)!!
    assertEquals(atEnd.widthFraction * (1f + FaceTrack.HOLD_GROW_PER_SECOND * 0.001f), slightly.widthFraction, 1e-5f)
    assertEquals(atEnd.heightFraction!! * (1f + FaceTrack.HOLD_GROW_PER_SECOND * 0.001f), slightly.heightFraction!!, 1e-5f)
  }

  @Test
  fun stickersAt_keepsFixedStickersAndDropsFollowingOnesWithoutAFace() {
    // 第二条轨迹要到原视频 3 秒才出现
    val other = FaceTrack(2, listOf(FaceSample(3000, 0.2f, 0.5f, 0.2f, 0.25f)))
    val second = sticker(Follow(trackId = 2)).copy(id = "follow-2")
    val layout = StickerLayout(listOf(following, fixed, second), listOf(track, other))

    // 1050：第一条轨迹有脸，第二条还没有
    val at1050 = stickersAt(layout, 1050)
    assertEquals(listOf("follow", "fixed"), at1050.map { it.id })
    assertEquals(0.55f, at1050[0].centerX, 1e-6f)
    assertEquals(fixed, at1050[1])

    // 3000：第一条已经结束，第二条有脸
    val at3000 = stickersAt(layout, 3000)
    assertEquals(listOf("fixed", "follow-2"), at3000.map { it.id })
    assertEquals(0.2f, at3000[1].centerX, 1e-6f)

    // 499：两条轨迹都还没有脸（第一条 1000 才开始，0.5 秒的提前量也够不着），只剩固定贴纸
    assertEquals(listOf(fixed), stickersAt(layout, 499))
  }

  @Test
  fun stickersAt_resultsCompareByValue() {
    // 脸不动，两次算出来的布局内容就相同（不是同一个对象）。导出靠这个判断要不要重画
    val layout = StickerLayout(listOf(following), listOf(track))
    val a = stickersAt(layout, 1050)
    val b = stickersAt(layout, 1050)
    assertNotSame(a, b)
    assertEquals(a, b)
  }

  // ---------- 轨迹时间和裁剪时间 ----------

  @Test
  fun sourceTime_withoutTrim_isThePositionItself() {
    // 时长还不知道，没法裁
    assertEquals(1234L, FollowResolver.sourceTimeMs(null, 1234))
    // 区间是整段
    val whole = TrimRange.whole(10_000)!!
    assertEquals(4321L, FollowResolver.sourceTimeMs(whole, 4321))
  }

  @Test
  fun sourceTime_withTrim_addsTheStartOfTheKeptRange() {
    // 保留 3 秒到 7 秒：播放器走到 1.5 秒，原视频是 4.5 秒
    val trim = TrimRange.whole(10_000)!!.moveStart(3_000).moveEnd(7_000)
    assertEquals(4_500L, FollowResolver.sourceTimeMs(trim, 1_500))
    // 播放器的位置越界时夹到区间两端
    assertEquals(3_000L, FollowResolver.sourceTimeMs(trim, -100))
    assertEquals(7_000L, FollowResolver.sourceTimeMs(trim, 99_999))
  }

  @Test
  fun sourceTime_isWhatTheTrackIsLookedUpWith() {
    // 保留原视频 2 秒以后的部分。预览走到保留区间的第 0.5 秒，就是原视频的 2.5 秒：贴纸该在脸 2.5 秒时的位置上
    val trim = TrimRange.whole(10_000)!!.moveStart(2_000)
    val moving = FaceTrack(1, (2000L..3000 step 100).map { FaceSample(it, 0.5f + (it - 2000) / 1000f, 0.4f, 0.2f, 0.25f) })
    val layout = StickerLayout(listOf(following), listOf(moving))

    val sourceTime = FollowResolver.sourceTimeMs(trim, 500)
    assertEquals(2500L, sourceTime)
    assertEquals(1.0f, stickersAt(layout, sourceTime)[0].centerX, 1e-6f)
    // 用播放器的位置直接去查是查不到的：原视频 0.5 秒时这张脸还没出现
    assertTrue(stickersAt(layout, 500).isEmpty())
  }

  // ---------- 跟随贴纸的手势 ----------

  // 画面 1000×2000 像素
  private val frameW = 1000f
  private val frameH = 2000f

  @Test
  fun dragged_drag_changesTheOffsetOnly() {
    // 1050：脸在 (0.55, 0.45)，宽 0.15、高 0.09。往右下拖 (100, 200) 像素，就是画面的 (0.1, 0.1)
    val drag = TransformGesture(550f, 900f, 100f, 200f, 1f, 0f)
    val moved = FollowResolver.dragged(following, listOf(track), drag, frameW, frameH, 1050)!!
    // 还是原来那张贴纸，只换了 follow
    assertEquals(following.copy(follow = moved.follow), moved)
    assertEquals(1, moved.follow!!.trackId)
    // 偏移以脸的宽高为单位（默认那点往下留的偏移两边抵消）
    assertEquals(0.1f / 0.15f, moved.follow!!.offsetX, 1e-5f)
    assertEquals(0.1f / 0.09f, moved.follow!!.offsetY, 1e-5f)
    assertEquals(Follow.DEFAULT_SCALE, moved.follow!!.scale, 1e-5f)
  }

  @Test
  fun dragged_stickerKeepsFollowingTheFaceWithTheNewOffset() {
    val moved = FollowResolver.dragged(following, listOf(track), TransformGesture(550f, 900f, 100f, 200f, 1f, 0f), frameW, frameH, 1050)!!
    val at1050 = resolve(moved, listOf(track), 1050)!!
    assertEquals(0.65f, at1050.centerX, 1e-5f)
    assertEquals(0.55f + Follow.COVER_CENTER_DROP * 0.09f, at1050.centerY, 1e-5f)
    // 脸挪到 (0.6, 0.5)、缩小到原来的三分之二之后，贴纸跟着过去，拖出来的偏移也按比例缩小
    val at1100 = resolve(moved, listOf(track), 1100)!!
    assertEquals(0.66667f, at1100.centerX, 1e-5f)
    assertEquals(0.56667f + Follow.COVER_CENTER_DROP * 0.06f, at1100.centerY, 1e-5f)
  }

  @Test
  fun dragged_pinch_changesTheScaleAndKeepsTheOffset() {
    // 1050 时贴纸中心就在脸上 (550, 900) 像素（1.4.3 去掉了往下的偏移），两指中点也在那儿：放大一倍，位置不动
    val pinch = TransformGesture(550f, 900f, 0f, 0f, 2f, 0f)
    val moved = FollowResolver.dragged(following, listOf(track), pinch, frameW, frameH, 1050)!!
    assertEquals(Follow.DEFAULT_SCALE * 2, moved.follow!!.scale, 1e-5f)
    assertEquals(0f, moved.follow!!.offsetX, 1e-5f)
    assertEquals(0f, moved.follow!!.offsetY, 1e-5f)
    // 再解析出来宽高都是默认的两倍，贴纸的脸框形状比例没变
    val twice = resolve(moved, listOf(track), 1050)!!
    val once = resolve(following, listOf(track), 1050)!!
    assertEquals(once.widthFraction * 2, twice.widthFraction, 1e-5f)
    assertEquals(once.heightFraction!! * 2, twice.heightFraction!!, 1e-5f)
  }

  @Test
  fun dragged_ignoresRotation() {
    // 两指同时转了 90°：跟随贴纸始终是正的，结果和不转一样
    val plain = TransformGesture(550f, 900f, 100f, 200f, 1.5f, 0f)
    assertEquals(
      FollowResolver.dragged(following, listOf(track), plain, frameW, frameH, 1050),
      FollowResolver.dragged(following, listOf(track), plain.copy(rotation = 90f), frameW, frameH, 1050),
    )
  }

  @Test
  fun dragged_isNotClampedInsideTheFrame() {
    // 拖出画面：固定贴纸会被钳回画面里，跟随贴纸不会。它的位置由脸决定，钳回来反而会偏离脸
    val far = TransformGesture(550f, 900f, 2000f, 0f, 1f, 0f)
    val moved = FollowResolver.dragged(following, listOf(track), far, frameW, frameH, 1050)!!
    assertEquals(2.55f, resolve(moved, listOf(track), 1050)!!.centerX, 1e-5f)
    val onFace = resolve(following, listOf(track), 1050)!!
    assertEquals(1f, StickerGeometry.applyGesture(onFace, far, frameW, frameH).centerX, 1e-4f)
  }

  @Test
  fun dragged_withoutAFaceOrForAFixedSticker_isNull() {
    val drag = TransformGesture(550f, 900f, 100f, 0f, 1f, 0f)
    // 这一刻脸不在：轨迹还没开始（而且离开始超过 0.5 秒），或者结束之后已经停够了 1.5 秒
    assertNull(FollowResolver.dragged(following, listOf(track), drag, frameW, frameH, 499))
    assertNull(FollowResolver.dragged(following, listOf(track), drag, frameW, frameH, 1100 + FaceTrack.HOLD_AFTER_END_MS + 1))
    // 找不到它跟的那条轨迹
    assertNull(FollowResolver.dragged(following, emptyList(), drag, frameW, frameH, 1050))
    // 固定贴纸不走这条路
    assertNull(FollowResolver.dragged(fixed, listOf(track), drag, frameW, frameH, 1050))
  }

  @Test
  fun dragged_smallIncrementsAddUp() {
    // 贴纸层传来的是每次移动的增量：分两次各拖 50 像素，和一次拖 100 像素一样
    val first = FollowResolver.dragged(following, listOf(track), TransformGesture(550f, 900f, 50f, 0f, 1f, 0f), frameW, frameH, 1050)!!
    val twice = FollowResolver.dragged(first, listOf(track), TransformGesture(600f, 900f, 50f, 0f, 1f, 0f), frameW, frameH, 1050)!!
    val once = FollowResolver.dragged(following, listOf(track), TransformGesture(550f, 900f, 100f, 0f, 1f, 0f), frameW, frameH, 1050)!!
    assertEquals(once.follow!!.offsetX, twice.follow!!.offsetX, 1e-6f)
    assertEquals(once.follow!!.offsetY, twice.follow!!.offsetY, 1e-6f)
    assertEquals(once.follow!!.scale, twice.follow!!.scale, 1e-6f)
  }

  // ---------- 贴纸按脸框宽高分别贴合 ----------

  // 几张脸：宽 0.2、高 0.12（不高）；宽 0.2、高 0.2（竖屏上又高又长）；远处的小脸；凑得很近的大脸
  private val faces =
    listOf(
      FaceSample(0, 0.5f, 0.4f, 0.2f, 0.12f),
      FaceSample(0, 0.5f, 0.4f, 0.2f, 0.2f),
      FaceSample(0, 0.5f, 0.4f, 0.08f, 0.05f),
      FaceSample(0, 0.5f, 0.5f, 0.6f, 0.4f),
    )

  // 几种贴纸的像素尺寸：正方形、遮挡条、竖图、相册里的横长图和竖长图
  private val shapes = listOf(108 to 108, 120 to 40, 108 to 192, 2000 to 300, 300 to 2000)

  @Test
  fun coverWidthAndHeight_areFaceBoxTimesMargin() {
    for (face in faces) {
      assertEquals(face.w, FollowResolver.coverWidth(face), 1e-6f)
      assertEquals(face.h, FollowResolver.coverHeight(face), 1e-6f)
    }
    // 带余量的脸框再按 (1 + slack) 放大
    val uncertain = faces[0].copy(slack = 0.3f)
    assertEquals(uncertain.w * 1.3f, FollowResolver.coverWidth(uncertain), 1e-6f)
    assertEquals(uncertain.h * 1.3f, FollowResolver.coverHeight(uncertain), 1e-6f)
  }

  @Test
  fun resolve_stretchesStickerToFaceBoxRegardlessOfImageShape() {
    // 不管位图是正方形、横条还是竖条，露出来的矩形宽、高都只按脸框算；瘦长的竖脸不再被正方形贴纸撑到超过画面宽
    val frameW = 1080f
    val frameH = 1920f
    for (face in faces) {
      for ((w, h) in shapes) {
        val onFace = track.copy(samples = listOf(face.copy(timeMs = 1000), face.copy(timeMs = 1100)))
        val sticker = following.copy(imageWidth = w, imageHeight = h)
        val resolved = FollowResolver.resolve(sticker, listOf(onFace), 1050)!!
        val rect = StickerGeometry.rectIn(resolved, frameW, frameH)
        val context = "face ${face.w}x${face.h}, sticker ${w}x$h: $rect"
        assertEquals(context, face.w * frameW, rect.width, 0.001f)
        assertEquals(context, face.h * frameH, rect.height, 0.001f)
        // 贴纸矩形完整盖住脸框本身；中心与脸框中心一致
        assertEquals(context, face.cx * frameW, rect.centerX, 0.001f)
        assertEquals(context, (face.cy + Follow.COVER_CENTER_DROP * face.h) * frameH, rect.centerY, 0.001f)
        assertTrue(context, rect.left <= (face.cx - face.w * 0.5f) * frameW + 0.01f)
        assertTrue(context, rect.right >= (face.cx + face.w * 0.5f) * frameW - 0.01f)
        assertTrue(context, rect.top <= (face.cy - face.h * 0.5f) * frameH + 0.01f)
        assertTrue(context, rect.bottom >= (face.cy + face.h * 0.5f) * frameH - 0.01f)
      }
    }
  }

  @Test
  fun resolve_longThinSticker_noLongerStretchesWiderThanTheFace() {
    // 旧行为：相册里的长条图（宽是高的 6 倍）为了保持宽高比会拉到 3 倍多脸宽；
    // 现在按脸框拉伸，宽高就分别是脸框的倍数，不会超过固定贴纸上限
    val big = track.copy(samples = listOf(FaceSample(1000, 0.5f, 0.5f, 0.4f, 0.3f), FaceSample(1100, 0.5f, 0.5f, 0.4f, 0.3f)))
    val strip = following.copy(imagePath = "strip.png", imageWidth = 6000, imageHeight = 1000)
    val resolved = FollowResolver.resolve(strip, listOf(big), 1000)!!
    assertEquals(0.4f, resolved.widthFraction, 1e-5f)
    assertEquals(0.3f, resolved.heightFraction!!, 1e-5f)
    assertTrue(resolved.widthFraction < Sticker.MAX_WIDTH_FRACTION)
  }

  @Test
  fun followFor_scaleIsRelativeToTheCoverSize() {
    // 捏到「盖住脸的大小」的 2 倍：scale 是 2。脸变小之后贴纸跟着小下去，还是 2 倍
    val onFace = resolve(sticker(Follow(1, scale = 2f)), listOf(track), 1000)!!
    assertEquals(2f, followFor(onFace, track, 1000)!!.scale, 1e-5f)
    val later = resolve(onFace.copy(follow = Follow(1, scale = 2f)), listOf(track), 1100)!!
    assertEquals(onFace.widthFraction / 2, later.widthFraction, 1e-6f)
    assertEquals(onFace.heightFraction!! / 2, later.heightFraction!!, 1e-6f)
  }

  // ---------- 相机实时遮挡和录后补画用的绝对贴纸 ----------

  @Test
  fun coverStickers_placesOneAbsoluteStickerOnEveryFace() {
    val template = Sticker("camera-cover-template", "res:sticker_mosaic", 108, 108, 0.5f, 0.5f, 0.3f, 0f)
    val faces =
      listOf(
        FaceSample(0, 0.3f, 0.4f, 0.2f, 0.12f),
        FaceSample(0, 0.7f, 0.6f, 0.2f, 0.2f),
      )
    val stickers = FollowResolver.coverStickers(template, faces)
    assertEquals(2, stickers.size)
    for ((i, face) in faces.withIndex()) {
      val sticker = stickers[i]
      assertEquals(face.cx, sticker.centerX, 1e-6f)
      assertEquals(face.cy + Follow.COVER_CENTER_DROP * face.h, sticker.centerY, 1e-6f)
      assertEquals(0f, sticker.rotation, 0f)
      assertEquals(null, sticker.follow)
      // 只露出贴脸的那一块
      assertTrue(sticker.faceShaped)
      assertEquals(template.imagePath, sticker.imagePath)
      assertEquals(FollowResolver.coverWidth(face), sticker.widthFraction, 1e-6f)
      assertEquals(FollowResolver.coverHeight(face), sticker.heightFraction!!, 1e-6f)
    }
    // 第二张脸高 0.2：高按脸高算，不再因为正方形贴纸把宽撑到 0.2 × 画面高/宽
    assertEquals(0.2f, stickers[1].heightFraction!!, 1e-6f)
    assertEquals(0.2f, stickers[1].widthFraction, 1e-6f)
    assertTrue(FollowResolver.coverStickers(template, emptyList()).isEmpty())
  }

  @Test
  fun coverStickers_followTheRollAndTheSlackOfEachFace() {
    // 一张侧了 90° 的脸（手机横着拿）带余量，一张正着的脸刚检测到：各按各的转、放大
    val template = Sticker("camera-cover-template", "res:sticker_love", 108, 108, 0.5f, 0.5f, 0.3f, 0f)
    val sideways = FaceSample(0, 0.3f, 0.4f, 0.2f, 0.12f, roll = 90f, slack = 0.2f)
    val upright = FaceSample(0, 0.7f, 0.6f, 0.2f, 0.12f)
    val stickers = FollowResolver.coverStickers(template, listOf(sideways, upright))
    assertEquals(90f, stickers[0].rotation, 0f)
    assertEquals(0.2f * 1.2f, stickers[0].widthFraction, 1e-6f)
    assertEquals(0f, stickers[1].rotation, 0f)
    assertEquals(0.2f, stickers[1].widthFraction, 1e-6f)
    // 模板上没有这个标记：是解析的时候才加上的，固定贴纸不受影响
    assertTrue(stickers.all { it.faceShaped })
    assertTrue(!template.faceShaped)
  }

  @Test
  fun coverStickers_stretchesAnyStickerToTheFaceBox() {
    // 相机遮挡用长条图（120×40）也按脸框拉伸，宽高还是脸框的倍数，不按图自己的 3:1
    val strip = Sticker("camera-cover-template", "strip.png", 120, 40, 0.5f, 0.5f, 0.3f, 0f)
    val face = FaceSample(0, 0.5f, 0.5f, 0.2f, 0.12f)
    val sticker = FollowResolver.coverStickers(strip, listOf(face)).single()
    assertEquals(0.2f, sticker.widthFraction, 1e-6f)
    assertEquals(0.12f, sticker.heightFraction!!, 1e-6f)
  }

  // ---------- 可见形状（脸的轮廓） ----------

  @Test
  fun outline_isTheFaceOutlineAndLeansToTheUncertainShapeWithSlack() {
    val outline = polygonOutline(0.4f)
    val uncertain = FaceOutline.uncertain
    // 刚检测到的脸（余量 0）：轮廓原样交给贴纸
    val fresh = resolve(following, listOf(FaceTrack(1, listOf(FaceSample(1000, 0.5f, 0.4f, 0.2f, 0.12f, outline = outline)))), 1000)!!
    assertEquals(outline, fresh.outline)
    // 余量是「不确定」的一半：每个方向上都向「不确定」的形状走一半
    val half = FaceSample(1000, 0.5f, 0.4f, 0.2f, 0.12f, slack = StickerGeometry.UNCERTAIN_SLACK / 2, outline = outline)
    val leaned = resolve(following, listOf(FaceTrack(1, listOf(half))), 1000)!!
    assertOutline(List(72) { outline[it] + (uncertain[it] - outline[it]) / 2 }, leaned.outline)
    // 余量到顶（漏检缺口里、检测卡住）：完全是「不确定」的形状，框同时按 (1 + 余量) 放大
    val stalled = resolve(following, listOf(FaceTrack(1, listOf(half.copy(slack = 0.7f)))), 1000)!!
    assertEquals(uncertain, stalled.outline)
    assertEquals(0.2f * 1.7f, stalled.widthFraction, 1e-6f)
    // 不知道脸的形状（样本里没有轮廓）：也按「不确定」的形状
    assertEquals(uncertain, resolve(following, listOf(track), 1000)!!.outline)
  }

  @Test
  fun coverStickers_carryEachFacesOutline() {
    val template = Sticker("camera-cover-template", "res:sticker_love", 108, 108, 0.5f, 0.5f, 0.3f, 0f)
    val outline = polygonOutline(0.45f)
    val face = FaceSample(0, 0.5f, 0.5f, 0.2f, 0.12f, outline = outline)
    assertEquals(outline, FollowResolver.coverStickers(template, listOf(face)).single().outline)
    assertEquals(FaceOutline.uncertain, FollowResolver.coverStickers(template, listOf(face.copy(outline = emptyList()))).single().outline)
  }

  // ---------- 导出时的时间 ----------

  @Test
  fun exportedSourceTime_withoutTrim_isThePresentationTimeInMs() {
    assertEquals(12_345L, FollowResolver.exportedSourceTimeMs(null, 12_345_678))
  }

  @Test
  fun exportedSourceTime_withTrim_startsAtTheStartOfTheKeptRange() {
    // Transformer 交给叠加层的时间从保留区间的起点起算：第一帧是 0，对应原视频的 3 秒
    val trim = TrimRange.whole(10_000)!!.moveStart(3_000).moveEnd(7_000)
    assertEquals(3_000L, FollowResolver.exportedSourceTimeMs(trim, 0))
    assertEquals(4_500L, FollowResolver.exportedSourceTimeMs(trim, 1_500_000))
    assertEquals(6_999L, FollowResolver.exportedSourceTimeMs(trim, 3_999_999))

    // 保留原视频 2 秒以后的部分。成片的第 0.5 秒就是原视频的 2.5 秒：贴纸该贴在脸 2.5 秒时的位置上。
    // 拿 Transformer 给的时间直接去查轨迹是查不到的：原视频 0.5 秒时这张脸还没出现
    val from2s = TrimRange.whole(10_000)!!.moveStart(2_000)
    val moving = FaceTrack(1, (2000L..3000 step 100).map { FaceSample(it, 0.5f + (it - 2000) / 1000f, 0.4f, 0.2f, 0.25f) })
    val layout = StickerLayout(listOf(following), listOf(moving))
    assertEquals(1.0f, stickersAt(layout, FollowResolver.exportedSourceTimeMs(from2s, 500_000))[0].centerX, 1e-6f)
    assertTrue(stickersAt(layout, FollowResolver.exportedSourceTimeMs(null, 500_000)).isEmpty())
  }
}
