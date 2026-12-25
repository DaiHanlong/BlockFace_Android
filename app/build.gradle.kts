plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.android)
  alias(libs.plugins.kotlin.serialization)
}

android {
  namespace = "com.blockface.app"
  compileSdk = 36

  defaultConfig {
    applicationId = "com.blockface.app"
    minSdk = 26
    targetSdk = 36
    versionCode = 13
    versionName = "1.4.6"

    // 只带 arm64 的原生库。CameraX 和 ML Kit 的 AAR 里都是四个 ABI 全有，全打进去包会大好几倍
    ndk {
      abiFilters += listOf("arm64-v8a")
    }
  }

  buildTypes {
    release {
      isMinifyEnabled = false
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
    }
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }

  buildFeatures {
    aidl = false
    buildConfig = false
    shaders = false
  }
}

kotlin {
  jvmToolchain(17)
}

dependencies {
  // UI：传统 View 体系，写法同 LongGeMusic（不用 ViewBinding，直接 findViewById）
  implementation(libs.androidx.appcompat)
  implementation(libs.material)
  implementation(libs.androidx.fragment.ktx)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.ktx)

  // 视频：Media3 ExoPlayer + PlayerView
  implementation(libs.androidx.media3.exoplayer)
  implementation(libs.androidx.media3.ui)

  // 导出：Media3 Transformer 把贴纸烧录进视频（OverlayEffect、Presentation 在 media3-effect 里）
  implementation(libs.androidx.media3.transformer)
  implementation(libs.androidx.media3.effect)

  // 相机页：CameraX（PreviewView、录制、把贴纸实时画进录制流的 OverlayEffect）
  implementation(libs.androidx.camera.core)
  implementation(libs.androidx.camera.camera2)
  implementation(libs.androidx.camera.lifecycle)
  implementation(libs.androidx.camera.video)
  implementation(libs.androidx.camera.view)
  implementation(libs.androidx.camera.effects)

  // 人脸检测（贴纸跟随人脸）：ML Kit 的 bundled 版，模型在包里，不需要 Google 服务。
  // 它的依赖会把 INTERNET 权限带进清单，应用不需要联网，在 AndroidManifest.xml 里摘掉了
  implementation(libs.mlkit.face.detection)

  implementation(libs.kotlinx.serialization.json)
  implementation(libs.kotlinx.coroutines.android)
  // 从相册选图时读取 EXIF 方向
  implementation(libs.androidx.exifinterface)

  // 本地单测只跑纯逻辑（几何、编解码），用 JUnit 4
  testImplementation(libs.junit)
}
