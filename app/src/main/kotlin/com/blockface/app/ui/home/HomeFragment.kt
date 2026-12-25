package com.blockface.app.ui.home

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.Button
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import com.blockface.app.R
import com.blockface.app.ui.camera.CameraFragment
import com.blockface.app.ui.editor.EditorFragment
import com.blockface.app.ui.export.MediaSaver
import com.google.android.material.snackbar.Snackbar

private const val TAG = "BLOCK_FACE"

/** 首页：两个入口，「导入视频」和「相机录制」 */
class HomeFragment : Fragment(R.layout.fragment_home) {

  // 用系统选择器（SAF）选视频：拿到的是 URI 授权，不需要任何存储权限
  private val pickVideo =
    registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
      if (uri == null) return@registerForActivityResult
      // 持久化授权：进程被杀后恢复编辑页、以后导出时，都还能读这个视频。
      // 持久化的数量有上限，超了会抛 SecurityException；失败不影响本次使用
      try {
        requireContext().contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
      } catch (e: SecurityException) {
        Log.w(TAG, "persist uri permission failed", e)
      }
      parentFragmentManager
        .beginTransaction()
        .replace(R.id.container, EditorFragment.newInstance(uri))
        .addToBackStack(null)
        .commit()
    }

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    view.findViewById<Button>(R.id.btn_import_video).setOnClickListener { pickVideo.launch(arrayOf("video/*")) }
    view.findViewById<Button>(R.id.btn_camera).setOnClickListener { openCamera() }
    // 编辑页导出成功后自动回到首页，把「已保存到 …」的完整位置带过来在首页底部显示（不会被切换页面吞掉）
    parentFragmentManager.setFragmentResultListener(REQUEST_EXPORT_SAVED, viewLifecycleOwner) { _, result ->
      val location = result.getString(KEY_EXPORT_LOCATION) ?: return@setFragmentResultListener
      val uri = result.getString(KEY_EXPORT_URI)?.let(Uri::parse)
      val snackbar = Snackbar.make(view, getString(R.string.export_saved, location), Snackbar.LENGTH_LONG)
      if (uri != null) snackbar.setAction(R.string.export_open) { MediaSaver.open(requireContext(), uri) }
      snackbar.show()
    }
  }

  private fun openCamera() {
    parentFragmentManager
      .beginTransaction()
      .replace(R.id.container, CameraFragment())
      .addToBackStack(null)
      .commit()
  }

  companion object {
    /** 编辑页导出成功后发给首页的 FragmentResult key */
    const val REQUEST_EXPORT_SAVED = "export_saved"

    /** 「已保存到 …」的位置文本，例如 Movies/blockFace/xxx.mp4 */
    const val KEY_EXPORT_LOCATION = "location"

    /** 成品的 content Uri（字符串），给提示里的「打开」用 */
    const val KEY_EXPORT_URI = "uri"
  }
}
