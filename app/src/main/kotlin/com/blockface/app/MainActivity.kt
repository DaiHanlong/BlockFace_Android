package com.blockface.app

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.blockface.app.ui.home.HomeFragment

/** 单 Activity：只有一个 Fragment 容器，页面之间靠 Fragment 返回栈切换 */
class MainActivity : AppCompatActivity() {

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setContentView(R.layout.activity_main)

    // Android 15+ 强制 edge-to-edge：把状态栏/导航栏高度转成根布局 padding，内容不再顶进系统栏
    ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { v, insets ->
      val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
      v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
      WindowInsetsCompat.CONSUMED
    }

    // 显式接管系统栏外观（深色主题配浅色图标）；不接管的话部分 ROM 会按启动图标色给状态栏上色
    WindowCompat.getInsetsController(window, window.decorView).apply {
      isAppearanceLightStatusBars = false
      isAppearanceLightNavigationBars = false
    }

    if (savedInstanceState == null) {
      supportFragmentManager.beginTransaction().replace(R.id.container, HomeFragment()).commit()
    }
  }
}
