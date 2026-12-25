package com.blockface.app.geometry

import com.blockface.app.model.FaceOutline
import com.blockface.app.model.FaceSample
import com.blockface.app.model.FaceTrack
import com.blockface.app.model.Follow
import com.blockface.app.model.Sticker
import com.blockface.app.model.StickerLayout
import com.blockface.app.model.TrimRange

/**
 * 跟随贴纸的位置换算。贴纸里存的是「相对脸的偏移和缩放」（[Follow]），画面上要的是绝对位置，
 * 预览、导出都从这里取；界面上把跟随贴纸拖到别处之后，再从这里换回去存进贴纸。
 * 全部是纯函数，坐标和贴纸一样是竖直画面的归一化坐标，时间一律是原视频的时间。
 *
 * 跟随贴纸的框就是脸框（宽、高分别按脸框的宽、高算），不再为了保持位图自己的宽高比而按较大的那一项把贴纸撑大：
 * 近景竖脸不再因为正方形贴纸被迫盖满整屏。
 * 脸框带余量（[FaceSample.slack]）时再按它放大，形状也按余量向「不确定」的形状靠近：刚检测到的脸不留余量，
 * 只露出脸的轮廓（[FaceSample.outline]）；缺口里、停留时才放大。
 * 贴纸跟着脸转（[FaceSample.roll]），只露出轮廓那一块（[Sticker.faceShaped]）。
 * 贴纸的宽是画面宽的比例，高是画面高的比例，所以纯几何换算不需要知道画面的宽高比；只有手势像素坐标才需要。
 */
object FollowResolver {

  /**
   * 整份布局在 timeMs 的样子，可以直接交给 StickerRenderer 画：
   * 固定贴纸原样保留，跟随贴纸换成这一刻的绝对位置和宽高，这一刻没有脸的跟随贴纸不出现。
   * 返回的列表按值比较（不是按引用）：内容没变时两次的结果相等。
   */
  fun stickersAt(layout: StickerLayout, timeMs: Long): List<Sticker> =
    layout.stickers.mapNotNull { resolve(it, layout.tracks, timeMs) }

  /**
   * 一张贴纸在 timeMs 的绝对位置。不是跟随贴纸就原样返回；
   * 是跟随贴纸但这一刻没有脸（找不到它跟的那条轨迹，或者按 [FaceTrack.coverAt] 这一刻不该出现）返回 null。
   */
  fun resolve(sticker: Sticker, tracks: List<FaceTrack>, timeMs: Long): Sticker? {
    val follow = sticker.follow ?: return sticker
    val track = tracks.find { it.id == follow.trackId } ?: return null
    val face = track.coverAt(timeMs) ?: return null
    val (width, height) = coverSize(face, follow.scale)
    return sticker.copy(
      centerX = face.cx + follow.offsetX * face.w,
      centerY = face.cy + (follow.offsetY + Follow.COVER_CENTER_DROP) * face.h,
      widthFraction = width,
      heightFraction = height,
      // 贴纸跟着脸转，也只露出脸的轮廓那一块
      rotation = face.roll,
      faceShaped = true,
      outline = shaped(face),
    )
  }

  /** 刚好盖住这张脸时贴纸的宽（占画面宽的比例）：脸框的宽 × 余量（[FaceSample.slack]）。轮廓以这个框为单位 */
  fun coverWidth(face: FaceSample): Float = face.w * (1f + face.slack)

  /** 刚好盖住这张脸时贴纸的高（占画面高的比例）：脸框的高 × 余量（[FaceSample.slack]） */
  fun coverHeight(face: FaceSample): Float = face.h * (1f + face.slack)

  /** 这一刻遮挡贴纸的可见形状：脸的轮廓按余量向「不确定」的形状靠近（见 [StickerGeometry.uncertainShare]） */
  private fun shaped(face: FaceSample): List<Float> =
    FaceOutline.towardUncertain(face.outline, StickerGeometry.uncertainShare(face.slack))

  /**
   * 脸框宽、高分别乘余量和 [scale] 之后的贴纸宽高（占画面宽、高的比例）。
   * 宽有上下限；被截断时高按同一个倍数一起缩放，贴纸拉长的比例不变。旧文件里缺省的高度也由这里统一给出。
   */
  private fun coverSize(face: FaceSample, scale: Float): Pair<Float, Float> {
    val rawWidth = coverWidth(face) * scale
    val rawHeight = coverHeight(face) * scale
    val width = rawWidth.coerceIn(Follow.MIN_WIDTH_FRACTION, Follow.MAX_WIDTH_FRACTION)
    val ratio = if (rawWidth > 0f) width / rawWidth else 1f
    return width to rawHeight * ratio
  }

  /**
   * [resolve] 的反方向：贴纸摆在某个绝对位置上（centerX、centerY、widthFraction），换算成相对 timeMs 这一刻那张脸的
   * 偏移和缩放，timeMs 这一刻没有脸返回 null。
   */
  fun followFor(sticker: Sticker, track: FaceTrack, timeMs: Long): Follow? {
    val face = track.coverAt(timeMs) ?: return null
    return Follow(
      trackId = track.id,
      offsetX = (sticker.centerX - face.cx) / face.w,
      offsetY = (sticker.centerY - face.cy) / face.h - Follow.COVER_CENTER_DROP,
      scale = sticker.widthFraction / coverWidth(face),
    )
  }

  /**
   * 跟随贴纸的手势（拖动、缩放）：贴纸层拿到的是这一刻的绝对位置，手势也作用在它上面；
   * 算出新的绝对位置之后，再换算回相对脸的偏移和缩放，返回换好了 [Follow] 的贴纸，其它字段不变。
   * 这一刻没有脸、找不到轨迹时返回 null，这时不响应手势。
   */
  fun dragged(sticker: Sticker, tracks: List<FaceTrack>, gesture: TransformGesture, frameW: Float, frameH: Float, timeMs: Long): Sticker? {
    val follow = sticker.follow ?: return null
    val track = tracks.find { it.id == follow.trackId } ?: return null
    val moved =
      StickerGeometry.applyFollowGesture(
        resolve(sticker, tracks, timeMs) ?: return null,
        gesture,
        frameW,
        frameH,
      )
    return followFor(moved, track, timeMs)?.let { sticker.copy(follow = it) }
  }

  /**
   * 相机实时跟脸和录后补画共用：把 [template]（带 imagePath/图片宽高的贴纸模板）按 [faces] 这一刻的每张脸
   * 各摆一张，宽高分别贴合脸框宽高。返回的贴纸是绝对位置和宽高（follow 为 null），跟着脸转、只露出脸的轮廓那一块；
   * 没有脸返回空列表。
   */
  fun coverStickers(template: Sticker, faces: List<FaceSample>): List<Sticker> =
    faces.map { face ->
      val (width, height) = coverSize(face, Follow.DEFAULT_SCALE)
      template.copy(
        follow = null,
        centerX = face.cx,
        centerY = face.cy + Follow.COVER_CENTER_DROP * face.h,
        widthFraction = width,
        heightFraction = height,
        rotation = face.roll,
        faceShaped = true,
        outline = shaped(face),
      )
    }

  /**
   * 播放器的位置换算成原视频的时间。轨迹的时间都是原视频的时间，而播放器带上裁剪配置之后报的是保留区间内的时间。
   * trim 是 null（时长还不知道，没法裁）时两者相同。
   */
  fun sourceTimeMs(trim: TrimRange?, positionMs: Long): Long = trim?.toSourceTime(positionMs) ?: positionMs

  /**
   * 导出时的时间换算。Transformer 交给叠加层的 presentationTimeUs 是相对本段起点的微秒数，裁剪之后从裁剪起点起算
   * （按 Media3 1.11.1 的源码推断），所以原视频时间 = 裁剪起点 + presentationTimeUs ÷ 1000。
   * 真机上靠导出的第一条日志核对这一点，见 VideoExporter。
   */
  fun exportedSourceTimeMs(trim: TrimRange?, presentationTimeUs: Long): Long =
    sourceTimeMs(trim, presentationTimeUs / 1000)
}
