package com.blockface.app.geometry

import com.blockface.app.model.FaceOutline
import com.blockface.app.model.Follow
import com.blockface.app.model.polygonOutline
import com.blockface.app.model.spikedOutline
import com.blockface.app.model.Sticker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot
import kotlin.math.sqrt

class StickerGeometryTest {
  // 200×100 的图，中心在画面正中，宽度占画面 1/4
  private val sticker = Sticker("a", "res:x", 200, 100, 0.5f, 0.5f, 0.25f, 0f)
  private val frameW = 1000f
  private val frameH = 2000f

  /** 断言矩形的四条边，容差 0.001 像素 */
  private fun assertBounds(rect: Bounds, left: Float, top: Float, right: Float, bottom: Float) {
    assertEquals(left, rect.left, 0.001f)
    assertEquals(top, rect.top, 0.001f)
    assertEquals(right, rect.right, 0.001f)
    assertEquals(bottom, rect.bottom, 0.001f)
  }

  /** 断言归一化后的中心点，容差 0.0001 */
  private fun assertCenter(actual: Sticker, centerX: Float, centerY: Float) {
    assertEquals(centerX, actual.centerX, 0.0001f)
    assertEquals(centerY, actual.centerY, 0.0001f)
  }

  // ---------- 矩形计算 ----------

  @Test
  fun rectIn_unrotatedBounds() {
    // 画面 1000×2000：宽 250，高 250 × 100/200 = 125，中心 (500, 1000)
    assertBounds(StickerGeometry.rectIn(sticker, frameW, frameH), 375f, 937.5f, 625f, 1062.5f)
  }

  @Test
  fun rectIn_followsCenterAndFrameSize() {
    // 换一个画面：位置和大小都跟着画面尺寸走，和分辨率无关
    val rect = StickerGeometry.rectIn(sticker.copy(centerX = 0.25f, centerY = 0.75f, widthFraction = 0.5f), 400f, 200f)
    assertBounds(rect, 0f, 100f, 200f, 200f)
  }

  @Test
  fun rectIn_explicitHeightFraction_stretchesIndependentlyOfImageAspect() {
    // 跟随贴纸：宽按画面宽、高按画面高分别给（和位图 200×100 的宽高比无关）
    val stretched = sticker.copy(widthFraction = 0.3f, heightFraction = 0.2f)
    val rect = StickerGeometry.rectIn(stretched, frameW, frameH)
    // 宽 300 像素、高 400 像素，中心 (500, 1000)
    assertBounds(rect, 350f, 800f, 650f, 1200f)
  }

  // ---------- 命中 ----------

  @Test
  fun hitTest_insideRectReturnsSticker() {
    assertSame(sticker, StickerGeometry.hitTest(listOf(sticker), 500f, 1000f, frameW, frameH))
  }

  @Test
  fun hitTest_outsideRectReturnsNull() {
    assertNull(StickerGeometry.hitTest(listOf(sticker), 500f, 1200f, frameW, frameH))
  }

  @Test
  fun hitTest_rotatedStickerUsesRotatedShape() {
    val rotated = listOf(sticker.copy(rotation = 90f))
    // 转了 90° 之后贴纸变成竖的长条：x 437.5..562.5，y 875..1125
    // 这两点在「没转的矩形」和「转过的矩形」里恰好一个在内一个在外
    assertNull(StickerGeometry.hitTest(rotated, 400f, 1000f, frameW, frameH))
    assertSame(rotated[0], StickerGeometry.hitTest(rotated, 500f, 1100f, frameW, frameH))
  }

  @Test
  fun hitTest_returnsTopmostSticker() {
    val top = sticker.copy(id = "b")
    assertSame(top, StickerGeometry.hitTest(listOf(sticker, top), 500f, 1000f, frameW, frameH))
  }

  @Test
  fun hitTest_emptyLayoutReturnsNull() {
    assertNull(StickerGeometry.hitTest(emptyList(), 500f, 1000f, frameW, frameH))
  }

  // ---------- 手势 ----------

  @Test
  fun applyGesture_zoomAroundCentroid() {
    // 手势中心 (400, 900)，放大一倍：中心离手势中心的偏移 (100, 100) 也跟着变成 (200, 200)
    val result =
      StickerGeometry.applyGesture(sticker, TransformGesture(400f, 900f, 0f, 0f, 2f, 0f), frameW, frameH)
    assertCenter(result, 0.6f, 0.55f)
    assertEquals(0.5f, result.widthFraction, 0.0001f)
  }

  @Test
  fun applyGesture_rotateAroundCentroid() {
    // 中心在手势中心正右方 100 像素，顺时针转 90° 后应该到正下方 100 像素处
    val result =
      StickerGeometry.applyGesture(
        sticker.copy(centerX = 0.6f),
        TransformGesture(500f, 1000f, 0f, 0f, 1f, 90f),
        frameW,
        frameH,
      )
    assertCenter(result, 0.5f, 0.55f)
    assertEquals(90f, result.rotation, 0.0001f)
  }

  @Test
  fun applyGesture_scalesAndRotatesAboutCentroid() {
    // 缩放和旋转同时发生：中心相对手势中心的偏移先转 40° 再乘 1.5
    val result =
      StickerGeometry.applyGesture(
        sticker.copy(centerX = 0.6f, centerY = 0.45f, widthFraction = 0.3f, rotation = 30f),
        TransformGesture(500f, 1000f, 40f, -60f, 1.5f, 40f),
        frameW,
        frameH,
      )
    assertCenter(result, 0.75132f, 0.46076f)
    assertEquals(0.45f, result.widthFraction, 0.0001f)
    assertEquals(70f, result.rotation, 0.0001f)
  }

  @Test
  fun applyGesture_panMovesStickerOnly() {
    // 单指拖动就是 zoom = 1、rotation = 0：只平移，大小和角度都不变
    val result =
      StickerGeometry.applyGesture(sticker.copy(rotation = 30f), TransformGesture(500f, 1000f, 100f, -200f, 1f, 0f), frameW, frameH)
    assertCenter(result, 0.6f, 0.4f)
    assertEquals(0.25f, result.widthFraction, 0.0001f)
    assertEquals(30f, result.rotation, 0.0001f)
  }

  @Test
  fun applyGesture_centerClampedInsideFrame() {
    val far = TransformGesture(500f, 1000f, 5000f, 5000f, 1f, 0f)
    assertCenter(StickerGeometry.applyGesture(sticker, far, frameW, frameH), 1f, 1f)
    val back = TransformGesture(500f, 1000f, -5000f, -5000f, 1f, 0f)
    assertCenter(StickerGeometry.applyGesture(sticker, back, frameW, frameH), 0f, 0f)
  }

  @Test
  fun applyGesture_widthClampedToLimits() {
    val atCentroid = TransformGesture(500f, 1000f, 0f, 0f, 100f, 0f)
    assertEquals(Sticker.MAX_WIDTH_FRACTION, StickerGeometry.applyGesture(sticker, atCentroid, frameW, frameH).widthFraction, 0.0001f)
    val shrink = TransformGesture(500f, 1000f, 0f, 0f, 0.001f, 1f)
    assertEquals(Sticker.MIN_WIDTH_FRACTION, StickerGeometry.applyGesture(sticker, shrink, frameW, frameH).widthFraction, 0.0001f)
  }

  @Test
  fun applyGesture_clampedZoomMovesCenterByRealScale() {
    // 缩放被上限截断在 3.0（实际 12 倍）。位置也要按 12 倍算，而不是按要求的 100 倍，
    // 否则手指捏住的那个点和贴纸会错开
    val result =
      StickerGeometry.applyGesture(sticker.copy(centerX = 0.51f), TransformGesture(500f, 1000f, 0f, 0f, 100f, 0f), frameW, frameH)
    assertEquals(Sticker.MAX_WIDTH_FRACTION, result.widthFraction, 0.0001f)
    assertCenter(result, 0.62f, 0.5f)
  }

  // ---------- 跟随贴纸的手势 ----------

  @Test
  fun applyFollowGesture_zoomsAroundCentroidAndPans_neverRotates() {
    // 几何和 applyGesture 一样：绕手势中心放大 1.5 倍，再跟着手势平移 (40, -60)。
    // 手势带着 40° 的旋转，但跟随贴纸不转，所以中心只缩放、不绕手势中心转
    val result =
      StickerGeometry.applyFollowGesture(
        sticker.copy(centerX = 0.6f, centerY = 0.45f, widthFraction = 0.3f, rotation = 30f),
        TransformGesture(500f, 1000f, 40f, -60f, 1.5f, 40f),
        frameW,
        frameH,
      )
    assertCenter(result, 0.69f, 0.395f)
    assertEquals(0.45f, result.widthFraction, 0.0001f)
    assertEquals(30f, result.rotation, 0f)
  }

  @Test
  fun applyFollowGesture_isNotClampedInsideTheFrame() {
    // 脸走到画面边上时贴纸跟着出去一点是对的，所以不钳在画面里（applyGesture 会钳到 1）
    val far = TransformGesture(500f, 1000f, 5000f, 5000f, 1f, 0f)
    assertCenter(StickerGeometry.applyFollowGesture(sticker, far, frameW, frameH), 5.5f, 3f)
    // 宽度照旧有上下限，只是上限比固定贴纸的高得多（又宽又扁的图要盖住脸，本来就很宽）
    val huge = TransformGesture(500f, 1000f, 0f, 0f, 100f, 0f)
    assertEquals(Follow.MAX_WIDTH_FRACTION, StickerGeometry.applyFollowGesture(sticker, huge, frameW, frameH).widthFraction, 0.0001f)
    assertEquals(Sticker.MAX_WIDTH_FRACTION, StickerGeometry.applyGesture(sticker, huge, frameW, frameH).widthFraction, 0.0001f)
  }

  @Test
  fun applyFollowGesture_scalesExplicitHeightToo() {
    // 跟随贴纸解析出来有单独的高度：捏合缩放时宽高按同一个比例变，被脸框拉成的形状不会变回图片宽高比
    val resolved = sticker.copy(widthFraction = 0.3f, heightFraction = 0.2f)
    val result = StickerGeometry.applyFollowGesture(resolved, TransformGesture(500f, 1000f, 0f, 0f, 1.5f, 0f), frameW, frameH)
    assertEquals(0.45f, result.widthFraction, 0.0001f)
    assertEquals(0.3f, result.heightFraction!!, 0.0001f)
    // 宽度撞到上限时高度也按实际生效的倍数（不是要求的倍数）缩放
    val clamped = StickerGeometry.applyFollowGesture(resolved, TransformGesture(500f, 1000f, 0f, 0f, 100f, 0f), frameW, frameH)
    assertEquals(Follow.MAX_WIDTH_FRACTION, clamped.widthFraction, 0.0001f)
    assertEquals(0.2f * (Follow.MAX_WIDTH_FRACTION / 0.3f), clamped.heightFraction!!, 0.001f)
  }

  // ---------- 遮挡贴纸（Sticker.faceShaped）的形状 ----------

  // 贴纸的框：200×400 像素，中心在 (200, 400)
  private val faceRect = Bounds(100f, 200f, 300f, 600f)

  @Test
  fun faceBitmapRect_scalesTheBoxAboutItsCentre() {
    // 位图画得比框大一圈，中心不动；露出来多少由轮廓决定
    val bitmap = StickerGeometry.faceBitmapRect(faceRect)
    assertEquals(faceRect.centerX, bitmap.centerX, 0.001f)
    assertEquals(faceRect.centerY, bitmap.centerY, 0.001f)
    assertEquals(faceRect.width * StickerGeometry.FACE_BITMAP_SCALE, bitmap.width, 0.001f)
    assertEquals(faceRect.height * StickerGeometry.FACE_BITMAP_SCALE, bitmap.height, 0.001f)
  }

  @Test
  fun faceBitmapScale_isLargeEnoughForAroundStickerToFillTheUncertainShape() {
    // 内置的笑脸、爱心眼笑脸位图里，可见的圆半径是位图半边的 100/108（画布 108，圆的直径 100）。
    // 位图按 FACE_BITMAP_SCALE 放大之后，「不确定」的形状（1.4.5 的圆角矩形）的角要落在可见的圆里，不然四个角会露出一点脸
    val uncertain = FaceOutline.uncertain
    // 圆角矩形离中心最远的点在角的 45° 方向上：外接框半宽 0.57、圆角半径是半宽的 0.45，离中心 0.70。
    // 形状每 10° 一个点，最近的点在 40°、50° 上，离中心 0.695
    val farthest = (0 until 36).maxOf { hypot(uncertain[2 * it], uncertain[2 * it + 1]) }
    assertEquals(0.695f, farthest, 0.001f)
    // 半径以框的半边（0.5）为单位，换成位图半边的倍数
    assertTrue(farthest / 0.5f <= StickerGeometry.FACE_BITMAP_SCALE * 100f / 108f)
    // 留了一点富余：位图边缘的抗锯齿不至于让角上透出一点脸
    assertTrue(farthest / 0.5f < StickerGeometry.FACE_BITMAP_SCALE * 100f / 108f - 0.04f)
  }

  @Test
  fun uncertainShare_growsWithSlackAndStopsAtOne() {
    assertEquals(0f, StickerGeometry.uncertainShare(0f), 0f)
    assertEquals(0.5f, StickerGeometry.uncertainShare(StickerGeometry.UNCERTAIN_SLACK / 2), 1e-6f)
    assertEquals(1f, StickerGeometry.uncertainShare(StickerGeometry.UNCERTAIN_SLACK), 0f)
    assertEquals(1f, StickerGeometry.uncertainShare(0.7f), 0f)
  }

  @Test
  fun facePoints_placeTheOutlineOnTheBox_withoutTurning() {
    // 半径都是 0.5 的轮廓（以框为单位的一个圆）：在 200×400 的框上是半个宽 100、半个高 200 的椭圆
    val round = polygonOutline(0.5f)
    val shaped = sticker.copy(faceShaped = true, outline = round, centerX = 0.2f, centerY = 0.2f, widthFraction = 0.2f, heightFraction = 0.2f)
    val points = StickerGeometry.facePoints(shaped, frameW, frameH)
    assertEquals(72, points.size)
    // 框是 200×400，中心 (200, 400)；第 0 个点朝右，第 9 个朝下，第 18 个朝左，第 27 个朝上
    assertEquals(300f, points[0], 0.01f)
    assertEquals(400f, points[1], 0.01f)
    assertEquals(200f, points[18], 0.01f)
    assertEquals(600f, points[19], 0.01f)
    assertEquals(100f, points[36], 0.01f)
    assertEquals(400f, points[37], 0.01f)
    assertEquals(200f, points[54], 0.01f)
    assertEquals(200f, points[55], 0.01f)
    // 倾角不在这里转（画布会按贴纸的倾角转，位图和形状一起转；这里再转一遍就转了两次）
    val turned = StickerGeometry.facePoints(shaped.copy(rotation = 90f), frameW, frameH)
    assertEquals(300f, turned[0], 0.01f)
    assertEquals(400f, turned[1], 0.01f)
    // 没有轮廓（不知道脸的形状）：按「不确定」的形状画
    val fallback = StickerGeometry.facePoints(shaped.copy(outline = emptyList()), frameW, frameH)
    assertEquals(200f + 0.57f * 200f, fallback[0], 0.01f)
  }

  @Test
  fun faceShapedSticker_hitTestFollowsTheOutlineAndGesturesKeepIt() {
    // 遮挡贴纸只认它的可见形状：框里、轮廓外面的地方点不中；轮廓跟着贴纸的倾角转
    val bump = spikedOutline(0, 0.9f, 0.3f) // 只有第 0 个点（朝右）伸到 0.9 个框，别的点在 0.3 上
    val shaped = sticker.copy(faceShaped = true, outline = bump, widthFraction = 0.2f, heightFraction = 0.1f, rotation = 0f)
    // 框是 200×200 像素（宽占画面宽 0.2、高占画面高 0.1），中心 (500, 1000)
    assertSame(shaped, StickerGeometry.hitTest(listOf(shaped), 580f, 1000f, frameW, frameH))
    assertNull(StickerGeometry.hitTest(listOf(shaped), 540f, 1050f, frameW, frameH))
    assertNull(StickerGeometry.hitTest(listOf(shaped), 420f, 1000f, frameW, frameH))
    // 转了 90°：伸出的一侧转到了下面
    val turned = shaped.copy(rotation = 90f)
    assertSame(turned, StickerGeometry.hitTest(listOf(turned), 500f, 1080f, frameW, frameH))
    assertNull(StickerGeometry.hitTest(listOf(turned), 580f, 1000f, frameW, frameH))
    // 没有轮廓的遮挡贴纸按「不确定」的形状：框外 7%（200 像素的框是 14 像素）以内点得中，再外面点不中
    val fallback = shaped.copy(outline = emptyList())
    assertSame(fallback, StickerGeometry.hitTest(listOf(fallback), 610f, 1000f, frameW, frameH))
    assertNull(StickerGeometry.hitTest(listOf(fallback), 620f, 1000f, frameW, frameH))
    // 手势之后还是遮挡贴纸，形状和倾角不变（跟随贴纸不跟手势旋转）
    val moved = StickerGeometry.applyFollowGesture(shaped, TransformGesture(500f, 1000f, 0f, 0f, 1.5f, 0f), frameW, frameH)
    assertTrue(moved.faceShaped)
    assertEquals(bump, moved.outline)
    assertEquals(0f, moved.rotation, 0f)
  }
}
