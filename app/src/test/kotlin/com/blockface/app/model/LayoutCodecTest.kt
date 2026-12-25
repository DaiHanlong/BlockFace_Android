package com.blockface.app.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LayoutCodecTest {
  private val stickers =
    listOf(
      Sticker("id-1", "res:sticker_smile", 1024, 1024, 0.25f, 0.75f, 0.3f, 45f),
      Sticker("id-2", "abc.png", 1024, 768, 0.5f, 0.5f, 0.05f, 359.5f),
    )
  private val layout = StickerLayout(stickers)

  // 一条跟随人脸的轨迹，和一张跟着它走的贴纸
  private val track =
    FaceTrack(
      1,
      listOf(
        FaceSample(0, 0.5f, 0.4f, 0.2f, 0.25f),
        FaceSample(100, 0.52f, 0.41f, 0.21f, 0.26f),
      ),
    )
  private val following =
    StickerLayout(
      stickers =
        listOf(
          // 跟随贴纸身上原来的位置字段没有意义，故意填 0
          Sticker("id-3", "res:sticker_block", 120, 40, 0f, 0f, 0f, 0f, Follow(1, offsetX = -0.5f, scale = 1.4f)),
          stickers[1],
        ),
      tracks = listOf(track),
    )

  @Test
  fun jsonRoundTrip_keepsEverything() {
    assertEquals(layout, StickerLayout.fromJson(StickerLayout.toJson(layout)))
  }

  @Test
  fun jsonRoundTrip_emptyLayout() {
    assertEquals(StickerLayout(), StickerLayout.fromJson(StickerLayout.toJson(StickerLayout())))
  }

  @Test
  fun defaultsAreWrittenOut() {
    // 默认值也要写进文件，文件的结构才完整
    assertEquals("""{"stickers":[],"tracks":[],"version":1}""", StickerLayout.toJson(StickerLayout()))
  }

  @Test
  fun jsonRoundTrip_keepsTracksAndFollowingStickers() {
    assertEquals(following, StickerLayout.fromJson(StickerLayout.toJson(following)))
  }

  @Test
  fun fileWrittenByTheOldVersion_loads() {
    // 上一版写的文件：没有 tracks，贴纸上也没有 follow 和 heightFraction（高度按图片宽高比推出）
    val oldText =
      """{"stickers":[{"id":"id-1","imagePath":"res:sticker_smile","imageWidth":1024,"imageHeight":1024,""" +
        """"centerX":0.5,"centerY":0.5,"widthFraction":0.3,"rotation":0}],"version":1}"""
    val loaded = StickerLayout.fromJson(oldText)
    assertEquals(StickerLayout(listOf(Sticker.centered("id-1", "res:sticker_smile", 1024, 1024))), loaded)
    assertNull(loaded.stickers[0].heightFraction)
  }

  @Test
  fun explicitHeightFraction_roundTrips() {
    // 1.4.2 新加的字段：有单独高度的贴纸写出去读回来不丢；没有的（固定贴纸）还是 null
    val stretched = Sticker("id-4", "res:sticker_smile", 1024, 1024, 0.5f, 0.5f, 0.3f, 0f, heightFraction = 0.42f)
    val loaded = StickerLayout.fromJson(StickerLayout.toJson(StickerLayout(listOf(stretched, stickers[0]))))
    assertEquals(stretched, loaded.stickers[0])
    assertEquals(0.42f, loaded.stickers[0].heightFraction!!, 0f)
    assertNull(loaded.stickers[1].heightFraction)
  }

  @Test
  fun fileWrittenByThisVersion_loadsInTheOldModel() {
    // 模拟上一版的数据模型：没有 follow，也没有 tracks。它读这一版写的文件，应该跳过不认识的字段，其余照常读出来
    assertEquals(
      OldLayout(
        listOf(
          OldSticker("id-3", "res:sticker_block", 120, 40, 0f, 0f, 0f, 0f),
          OldSticker("id-2", "abc.png", 1024, 768, 0.5f, 0.5f, 0.05f, 359.5f),
        ),
        1,
      ),
      oldModel.decodeFromString<OldLayout>(StickerLayout.toJson(following)),
    )
  }

  @Test
  fun fixedStickersHaveNoFollow() {
    assertNull(Sticker.centered("id", "res:sticker_heart", 1024, 1024).follow)
    assertNull(StickerLayout.fromJson(StickerLayout.toJson(layout)).stickers[0].follow)
    assertTrue(StickerLayout().tracks.isEmpty())
  }

  @Test
  fun corruptedContentFallsBackToEmpty() {
    assertEquals(StickerLayout(), StickerLayout.fromJson("{ 不是 JSON"))
    assertEquals(StickerLayout(), StickerLayout.fromJson(""))
  }

  @Test
  fun wrongFieldTypesFallBackToEmpty() {
    assertEquals(StickerLayout(), StickerLayout.fromJson("""{"version":1,"stickers":[{"id":1}]}"""))
    assertEquals(StickerLayout(), StickerLayout.fromJson("""{"stickers":"oops"}"""))
  }

  @Test
  fun missingRequiredFieldFallsBackToEmpty() {
    assertEquals(StickerLayout(), StickerLayout.fromJson("""{"stickers":[{"id":"id-1"}]}"""))
  }

  @Test
  fun unknownFieldsAreIgnored() {
    // 以后版本又加了字段，这一版读到也不该整份作废
    val newText =
      """{"version":1,"tracks":[],"futureFlag":true,"stickers":[{"id":"id-1","imagePath":"res:sticker_smile",""" +
        """"imageWidth":1024,"imageHeight":1024,"centerX":0.5,"centerY":0.5,"widthFraction":0.3,"rotation":0,""" +
        """"follow":null,"addedLater":"x"}]}"""
    assertEquals(
      StickerLayout(listOf(Sticker.centered("id-1", "res:sticker_smile", 1024, 1024))),
      StickerLayout.fromJson(newText),
    )
  }

  @Test
  fun missingOptionalFieldsUseDefaults() {
    assertEquals(StickerLayout(), StickerLayout.fromJson("""{"version":1}"""))
    assertEquals(StickerLayout(), StickerLayout.fromJson("{}"))
  }

  @Test
  fun centeredStickerIsCenterAnd30Percent() {
    val sticker = Sticker.centered("id", "res:sticker_heart", 1024, 1024)
    assertEquals(0.5f, sticker.centerX, 0f)
    assertEquals(0.5f, sticker.centerY, 0f)
    assertEquals(0.3f, sticker.widthFraction, 0f)
    assertEquals(0f, sticker.rotation, 0f)
    assertTrue(sticker.widthFraction >= Sticker.MIN_WIDTH_FRACTION)
  }

  // 菱形轮廓（右、下、左、上四个点）
  private val diamond = listOf(0.3f, 0f, 0f, 0.3f, -0.3f, 0f, 0f, -0.3f)

  @Test
  fun jsonOutline_isStoredOnTrackSamplesOnly() {
    // 1.4.6 起轨迹的点带着脸的轮廓，跟着布局存盘；Sticker.outline 是解析出来才有的（@Transient），不存盘
    val shaped =
      following.copy(
        tracks = listOf(FaceTrack(1, listOf(FaceSample(0, 0.5f, 0.4f, 0.2f, 0.25f, outline = diamond), FaceSample(100, 0.5f, 0.4f, 0.2f, 0.25f)))),
        stickers = listOf(following.stickers[0].copy(outline = diamond), following.stickers[1]),
      )
    val decoded = StickerLayout.fromJson(StickerLayout.toJson(shaped))
    // 轨迹上的轮廓存了、读得回来；贴纸上的轮廓没存，读回来是空的
    assertEquals(shaped.tracks, decoded.tracks)
    assertTrue(decoded.stickers[0].outline.isEmpty())
    val json = Json.parseToJsonElement(StickerLayout.toJson(shaped)).jsonObject
    val storedSticker = json["stickers"]!!.jsonArray[0].jsonObject
    val storedSample = json["tracks"]!!.jsonArray[0].jsonObject["samples"]!!.jsonArray[0].jsonObject
    assertTrue(!storedSticker.containsKey("outline"))
    assertTrue(storedSample.containsKey("outline"))
    // 1.4.5 写的文件（点里没有 outline）照样读得出来，轮廓是空的（画的时候按「不确定」的形状）
    val old = StickerLayout.fromJson(StickerLayout.toJson(following))
    assertEquals(following, old)
    assertTrue(old.tracks[0].samples.all { it.outline.isEmpty() })
  }

  /** 上一版的数据模型：Sticker 没有 follow，StickerLayout 没有 tracks */
  @Serializable
  private data class OldSticker(
    val id: String,
    val imagePath: String,
    val imageWidth: Int,
    val imageHeight: Int,
    val centerX: Float,
    val centerY: Float,
    val widthFraction: Float,
    val rotation: Float,
  )

  @Serializable
  private data class OldLayout(val stickers: List<OldSticker> = emptyList(), val version: Int = 1)

  private companion object {
    /** 上一版的 JSON 配置和这一版一样：不认识的字段跳过 */
    val oldModel = Json { ignoreUnknownKeys = true }
  }
}
