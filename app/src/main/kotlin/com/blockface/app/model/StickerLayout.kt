package com.blockface.app.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 贴纸布局。列表顺序即层叠顺序，后面的盖住前面的。
 * tracks 是扫描视频得到的人脸轨迹，跟随贴纸靠它才知道每个时刻该在哪儿；只有固定贴纸时是空的。
 */
@Serializable
data class StickerLayout(
  val stickers: List<Sticker> = emptyList(),
  val tracks: List<FaceTrack> = emptyList(),
  val version: Int = 1,
) {

  /**
   * 一键遮挡：丢掉布局里已有的跟随贴纸，给每条轨迹配一张新的；固定贴纸原样保留，排在前面（画在跟随贴纸下面）。
   * 贴纸有上限，放不下的轨迹不配贴纸。返回新布局，和没配上贴纸的轨迹数。
   *
   * @param sticker 给一条轨迹配一张贴纸
   */
  fun withFollowingStickers(tracks: List<FaceTrack>, sticker: (FaceTrack) -> Sticker): Pair<StickerLayout, Int> {
    val fixed = stickers.filter { it.follow == null }
    val added = tracks.take((Sticker.MAX_COUNT - fixed.size).coerceAtLeast(0)).map(sticker)
    return copy(stickers = fixed + added, tracks = tracks) to (tracks.size - added.size)
  }

  /**
   * 相机录后补画：给扫出来的每条人脸轨迹配一张遮挡贴纸（大小由 FollowResolver.coverWidth 按脸算），
   * 固定贴纸保留、已有的跟随贴纸丢掉。贴纸模板只取 imagePath 和图片宽高，id 按轨迹编号固定下来。
   */
  fun withCoverStickers(tracks: List<FaceTrack>, template: Sticker): Pair<StickerLayout, Int> =
    withFollowingStickers(tracks) { track ->
      Sticker.centered("cover-${track.id}", template.imagePath, template.imageWidth, template.imageHeight)
        .copy(follow = Follow(track.id))
    }

  companion object {

    /**
     * 存文件用的配置：不认识的字段跳过，默认值也写出来。
     * 以后给 Sticker 加字段，旧版本写的文件照样读得出来，新版本写的文件结构也完整。
     */
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /**
     * 解码。文件内容损坏时回到空布局，不让一张坏贴纸拖垮整个页面。
     * 不绑定任何页面：相机页、导出都用它。
     */
    fun fromJson(text: String): StickerLayout =
      try {
        json.decodeFromString<StickerLayout>(text)
      } catch (e: SerializationException) {
        StickerLayout()
      }

    fun toJson(layout: StickerLayout): String = json.encodeToString(layout)
  }
}
