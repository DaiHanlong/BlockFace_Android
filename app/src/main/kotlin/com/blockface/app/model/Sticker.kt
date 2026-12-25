package com.blockface.app.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

/**
 * 一张贴纸。位置和大小都用「占画面的比例」表示，和视频分辨率、屏幕大小无关，
 * 所以编辑页看到的和成片里的是同一份数据。
 * 固定贴纸的位置写在 centerX、centerY、widthFraction 里，高度由 [heightFraction] 给出；[heightFraction] 为 null 时
 * 按图片宽高比由宽度推出，所以旧的固定贴纸和相机 layout 都保持原样。跟随贴纸（[follow] 不为 null）真正的位置和
 * 大小由跟踪的轨迹和时刻决定，要经过 FollowResolver 换算，这些字段在它身上没有意义。
 */
@Serializable
data class Sticker(
  val id: String, // UUID
  val imagePath: String, // 内置: "res:sticker_smile"；自定义: filesDir/stickers 下的文件名
  val imageWidth: Int,
  val imageHeight: Int, // 图片宽高，决定固定贴纸的宽高比
  val centerX: Float, // 中心 x，0..1 × 画面宽（以竖直显示方向的画面为基准）
  val centerY: Float, // 中心 y，0..1 × 画面高
  val widthFraction: Float, // 贴纸宽 / 画面宽
  val rotation: Float, // 顺时针度数
  val follow: Follow? = null, // 不为 null 表示这是跟随人脸的贴纸，见 Follow。固定贴纸是 null
  val heightFraction: Float? = null, // 贴纸高 / 画面高；null = 按图片宽高比由宽推出（固定贴纸），跟随贴纸解析后按脸框高单独给
  // 遮挡人脸的贴纸为 true（跟随贴纸解析出来之后、相机实时遮挡的贴纸）：只露出脸的轮廓那一块（见 outline），贴得紧；
  // 位图本身画得比它大一圈，见 StickerRenderer。固定贴纸是 false
  val faceShaped: Boolean = false,
  // 遮挡贴纸的可见形状：轮廓点在贴纸的框的坐标里的位置（u0,v0,u1,v1…，见 FaceOutline），由 FollowResolver 解析出来。
  // 不存盘：布局里存的跟随贴纸只有相对脸的偏移和缩放，解析之后才有形状。空的表示不知道脸的形状，按「不确定」的形状画
  @Transient val outline: List<Float> = emptyList(),
) {
  companion object {
    const val MAX_COUNT = 20
    const val MIN_WIDTH_FRACTION = 0.05f
    const val MAX_WIDTH_FRACTION = 3f

    /** 新贴纸默认居中、宽度占画面 30% */
    fun centered(id: String, imagePath: String, imageWidth: Int, imageHeight: Int) =
      Sticker(id, imagePath, imageWidth, imageHeight, 0.5f, 0.5f, 0.3f, 0f)
  }
}
