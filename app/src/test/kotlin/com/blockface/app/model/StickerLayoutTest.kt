package com.blockface.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StickerLayoutTest {
  // 手动加的两张固定贴纸
  private val fixed =
    listOf(
      Sticker("fixed-1", "res:sticker_smile", 1024, 1024, 0.25f, 0.75f, 0.3f, 45f),
      Sticker("fixed-2", "abc.png", 1024, 768, 0.5f, 0.5f, 0.05f, 0f),
    )

  /** 一条从第 id 秒开始的轨迹 */
  private fun track(id: Int) = FaceTrack(id, listOf(FaceSample(id * 1000L, 0.5f, 0.4f, 0.2f, 0.25f)))

  /** 和一键遮挡一样的方式给一条轨迹配贴纸 */
  private fun mosaic(track: FaceTrack) =
    Sticker.centered("sticker-${track.id}", "res:sticker_mosaic", 1024, 1024).copy(follow = Follow(track.id))

  @Test
  fun withFollowingStickers_oneStickerPerTrack() {
    val tracks = listOf(track(1), track(2), track(3))
    val (layout, skipped) = StickerLayout(fixed).withFollowingStickers(tracks, ::mosaic)
    assertEquals(0, skipped)
    assertEquals(listOf("fixed-1", "fixed-2", "sticker-1", "sticker-2", "sticker-3"), layout.stickers.map { it.id })
    // 跟随贴纸宽高分别按脸框的 1.20 / 1.32 倍算，用默认的偏移和缩放
    assertEquals(listOf(1, 2, 3), layout.stickers.drop(2).map { it.follow!!.trackId })
    assertEquals(Follow(3), layout.stickers.last().follow)
    // 轨迹存进了布局
    assertEquals(tracks, layout.tracks)
  }

  @Test
  fun withFollowingStickers_replacesTheOldOnesAndKeepsFixedStickers() {
    // 上一次自动生成的贴纸（一张被拖过）和手动加的固定贴纸混在一起
    val old =
      StickerLayout(
        listOf(fixed[0], mosaic(track(1)).copy(follow = Follow(1, offsetX = 2f)), mosaic(track(2))),
        listOf(track(1), track(2)),
      )
    val (layout, skipped) = old.withFollowingStickers(listOf(track(1), track(2)), ::mosaic)
    assertEquals(0, skipped)
    assertEquals(listOf("fixed-1", "sticker-1", "sticker-2"), layout.stickers.map { it.id })
    assertEquals(Follow(1), layout.stickers[1].follow)
    assertEquals(fixed[0], layout.stickers[0])
  }

  @Test
  fun withFollowingStickers_noRoomAtAll_skipsEveryTrack() {
    // 固定贴纸已经放满：一张跟随贴纸都放不下
    val full = StickerLayout((1..Sticker.MAX_COUNT).map { Sticker("$it", "res:x", 1, 1, 0.5f, 0.5f, 0.1f, 0f) })
    val tracks = listOf(track(1), track(2))
    val (layout, skipped) = full.withFollowingStickers(tracks, ::mosaic)
    assertEquals(2, skipped)
    assertEquals(full.stickers, layout.stickers)
    // 轨迹照样存下来
    assertEquals(tracks, layout.tracks)
  }

  @Test
  fun withFollowingStickers_oneSlotLeft_onlyTheFirstTrackGetsASticker() {
    val almostFull = StickerLayout((1 until Sticker.MAX_COUNT).map { Sticker("$it", "res:x", 1, 1, 0.5f, 0.5f, 0.1f, 0f) })
    val (layout, skipped) = almostFull.withFollowingStickers(listOf(track(1), track(2), track(3)), ::mosaic)
    assertEquals(2, skipped)
    assertEquals(Sticker.MAX_COUNT, layout.stickers.size)
    assertEquals(listOf(1), layout.stickers.filter { it.follow != null }.map { it.follow!!.trackId })
  }

  @Test
  fun withCoverStickers_usesTheTemplateForEveryTrackAndKeepsFixedStickers() {
    val template = Sticker("camera-cover-template", "res:sticker_mosaic", 108, 108, 0.5f, 0.5f, 0.3f, 0f)
    // 布局里可能残留旧的跟随贴纸：要被替换掉，固定贴纸保留
    val layout =
      StickerLayout(listOf(fixed[0], mosaic(track(9))), listOf(track(9)))
    val tracks = listOf(track(1), track(2))
    val (out, skipped) = layout.withCoverStickers(tracks, template)
    assertEquals(0, skipped)
    assertEquals(listOf("fixed-1", "cover-1", "cover-2"), out.stickers.map { it.id })
    assertEquals(fixed[0], out.stickers[0])
    val cover = out.stickers[1]
    assertEquals("res:sticker_mosaic", cover.imagePath)
    assertEquals(108, cover.imageWidth)
    assertEquals(108, cover.imageHeight)
    assertEquals(Follow(1), cover.follow)
    assertEquals(Follow(2), out.stickers[2].follow)
    assertEquals(tracks, out.tracks)
  }

  @Test
  fun withFollowingStickers_noTracks_clearsTheOldOnes() {
    val old = StickerLayout(listOf(mosaic(track(1)), fixed[0]), listOf(track(1)))
    val (layout, skipped) = old.withFollowingStickers(emptyList(), ::mosaic)
    assertEquals(0, skipped)
    assertEquals(listOf(fixed[0]), layout.stickers)
    assertTrue(layout.tracks.isEmpty())
  }
}
