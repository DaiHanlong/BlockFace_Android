package com.blockface.app.ui.editor

import android.content.Context
import android.os.Bundle
import android.widget.Button
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.StringRes
import com.blockface.app.R
import com.blockface.app.render.StickerBitmaps
import com.google.android.material.bottomsheet.BottomSheetDialog

/**
 * 内置贴纸的 drawable，也是选择器里的顺序。布局里记的是 "res:文件名"。
 * 遮挡条和马赛克排在最后：它们是「工具」，不像笑脸、星星这些是个图案。
 */
private val BUILTIN_STICKERS =
  listOf(
    R.drawable.sticker_smile,
    R.drawable.sticker_heart,
    R.drawable.sticker_cool,
    R.drawable.sticker_love,
    R.drawable.sticker_star,
    R.drawable.sticker_flower,
    R.drawable.sticker_block,
    R.drawable.sticker_mosaic,
  )

/** 选择器里一行放几个。四列时 320dp 宽的屏幕上每格也有 66dp，再多就挤了 */
private const val COLUMNS = 4

/**
 * 贴纸选择器：Material 底部弹层，内置贴纸的网格 + 「从相册选图」。
 * 内置的只有几张，直接往 GridLayout 里加 ImageView，不用 RecyclerView。
 * 「添加贴纸」和「遮挡人脸」都用它，只是标题不一样（[titleRes]）。相机页的「添加贴纸」也用它。
 */
class StickerPicker(
  context: Context,
  private val onPickSticker: (String) -> Unit,
  private val onPickImage: () -> Unit,
) : BottomSheetDialog(context) {

  /** 弹层顶上的标题。默认是「选择贴纸」；遮挡人脸要换成它自己的，在 show() 之前赋值 */
  @StringRes
  var titleRes: Int = R.string.picker_title

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setContentView(R.layout.dialog_sticker_picker)
    requireNotNull(findViewById<TextView>(R.id.picker_title)).setText(titleRes)
    val density = context.resources.displayMetrics.density
    val margin = (8 * density).toInt()
    val grid = requireNotNull(findViewById<GridLayout>(R.id.sticker_grid))
    grid.columnCount = COLUMNS
    for (resId in BUILTIN_STICKERS) {
      val image =
        ImageView(context).apply {
          setImageResource(resId)
          scaleType = ImageView.ScaleType.FIT_CENTER
          layoutParams =
            GridLayout.LayoutParams().apply {
              width = 0
              height = (96 * density).toInt()
              columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
              setMargins(margin, margin, margin, margin)
            }
          setOnClickListener {
            onPickSticker(StickerBitmaps.RES_PREFIX + resources.getResourceEntryName(resId))
            dismiss()
          }
        }
      grid.addView(image)
    }
    // 先关掉弹层再打开系统选图器
    requireNotNull(findViewById<Button>(R.id.btn_pick_image)).setOnClickListener {
      dismiss()
      onPickImage()
    }
  }
}
