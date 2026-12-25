package com.blockface.app.model

import kotlin.math.min

/**
 * 裁剪区间：只保留原视频里 [startMs, endMs) 这一段。时间都是原视频的时间，和分辨率、屏幕大小无关。
 * 带上原视频时长，是为了让夹紧的规则（最少保留 1 秒、不能超出原视频）都落在这一个类里，界面和导出不用各写一遍。
 * 只通过 [whole]、[moveStart]、[moveEnd] 得到区间，这样任何时候起止都是合法的。
 */
data class TrimRange(val startMs: Long, val endMs: Long, val sourceDurationMs: Long) {

  /** 保留多长 */
  val durationMs: Long
    get() = endMs - startMs

  /** 是不是整段原视频。是的话不需要裁剪，播放和导出都和没有这个功能时一样 */
  val isWhole: Boolean
    get() = startMs == 0L && endMs >= sourceDurationMs

  /** 最短保留时长。视频本身不足 1 秒时就是整个视频，也就是没法再裁 */
  val minDurationMs: Long
    get() = min(MIN_DURATION_MS, sourceDurationMs)

  /** 区间内的播放位置 → 原视频时间。播放器带上裁剪配置之后报的就是区间内的位置 */
  fun toSourceTime(positionMs: Long): Long = startMs + positionMs.coerceIn(0L, durationMs)

  /** 原视频时间 → 区间内的播放位置，区间外的时间夹到最近的边上 */
  fun toPosition(sourceTimeMs: Long): Long = (sourceTimeMs - startMs).coerceIn(0L, durationMs)

  /** 拖左把手：起点跟到 startMs，但不早于 0，也不给终点留得少于最短时长 */
  fun moveStart(startMs: Long): TrimRange = copy(startMs = startMs.coerceIn(0L, endMs - minDurationMs))

  /** 拖右把手：终点跟到 endMs，但不晚于原视频结尾，也不给起点留得少于最短时长 */
  fun moveEnd(endMs: Long): TrimRange = copy(endMs = endMs.coerceIn(startMs + minDurationMs, sourceDurationMs))

  companion object {
    /** 最短保留时长：再短就没法把两个把手分开拖了 */
    const val MIN_DURATION_MS = 1_000L

    /** 整段原视频。时长还不知道（不大于 0）时返回 null，这时不能裁 */
    fun whole(sourceDurationMs: Long): TrimRange? =
      if (sourceDurationMs <= 0L) null else TrimRange(0L, sourceDurationMs, sourceDurationMs)
  }
}
