package com.blockface.app.ui.editor

import android.content.Context
import android.util.AttributeSet
import android.widget.FrameLayout

/**
 * 画面框：一个按宽高比约束自身尺寸的 FrameLayout。
 * 里面叠放 PlayerView 和贴纸层，两者都和它一样大，所以「容器就是画面」：没有黑边，归一化坐标直接乘容器尺寸。
 * 在父布局里要放在有确定大小的地方（wrap_content + 居中），它才能在可用空间里挑出最大的、符合宽高比的矩形。
 */
class FrameBox @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : FrameLayout(context, attrs) {

  /** 画面宽高比（宽 / 高），来自播放器的 videoSize。还不知道时按 16:9 占位 */
  var aspectRatio: Float = 16f / 9f
    set(value) {
      if (value == field) return
      field = value
      requestLayout()
    }

  override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
    val availableW = MeasureSpec.getSize(widthMeasureSpec)
    val availableH = MeasureSpec.getSize(heightMeasureSpec)
    var w = availableW
    var h = (w / aspectRatio).toInt()
    if (h > availableH) {
      h = availableH
      w = (h * aspectRatio).toInt()
    }
    // 用 EXACTLY 让子 View 刚好铺满：贴纸层上的像素就是画面上的像素
    val childW = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY)
    val childH = MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)
    for (i in 0 until childCount) getChildAt(i).measure(childW, childH)
    setMeasuredDimension(w, h)
  }
}
