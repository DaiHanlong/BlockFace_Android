package com.blockface.app.ui.common

import android.view.View
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import androidx.annotation.StringRes
import com.blockface.app.R

/**
 * 「处理中」覆盖层：进度条加取消按钮，盖住整个页面，期间下面的东西点不到。
 * 编辑页还用它显示导出结果（打开 / 关闭）。布局是共享的 overlay_processing.xml。
 */
class ProcessingOverlay(
  private val root: View,
  onCancel: () -> Unit,
  onDismiss: () -> Unit,
) {

  private val title = root.findViewById<TextView>(R.id.overlay_title)
  private val progress = root.findViewById<ProgressBar>(R.id.overlay_progress)
  private val percent = root.findViewById<TextView>(R.id.overlay_percent)
  private val cancelButton = root.findViewById<Button>(R.id.overlay_cancel)
  private val message = root.findViewById<TextView>(R.id.overlay_message)
  private val openButton = root.findViewById<Button>(R.id.overlay_open)
  private val dismissButton = root.findViewById<Button>(R.id.overlay_dismiss)

  init {
    cancelButton.setOnClickListener { onCancel() }
    dismissButton.setOnClickListener { onDismiss() }
  }

  fun hide() {
    root.visibility = View.GONE
  }

  /** 显示进度。percent 为 null 表示暂时拿不到百分比，进度条改成来回滚动 */
  fun showProgress(@StringRes titleRes: Int, percent: Int?) {
    show()
    title.visibility = View.VISIBLE
    progress.visibility = View.VISIBLE
    this.percent.visibility = View.VISIBLE
    cancelButton.visibility = View.VISIBLE
    message.visibility = View.GONE
    openButton.visibility = View.GONE
    dismissButton.visibility = View.GONE
    title.setText(titleRes)
    progress.isIndeterminate = percent == null
    if (percent != null) progress.progress = percent
    this.percent.text = if (percent == null) "" else "$percent%"
  }

  /** 显示一条结果信息。onOpen 为 null 时没有「打开」按钮 */
  fun showResult(text: String, onOpen: (() -> Unit)?) {
    show()
    title.visibility = View.GONE
    progress.visibility = View.GONE
    percent.visibility = View.GONE
    cancelButton.visibility = View.GONE
    message.visibility = View.VISIBLE
    dismissButton.visibility = View.VISIBLE
    message.text = text
    openButton.visibility = if (onOpen == null) View.GONE else View.VISIBLE
    openButton.setOnClickListener { onOpen?.invoke() }
  }

  private fun show() {
    root.visibility = View.VISIBLE
  }
}
