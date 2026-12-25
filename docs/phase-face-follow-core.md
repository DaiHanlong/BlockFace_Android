# blockFace 第 2 期上：导入视频跟脸的核心逻辑 — 交付报告

- 日期：2026-12-23
- 结论：四条命令全部通过，101 个单测全过，lint 0 错误 32 警告，包已出。
- **重要前提：没有手机，也没有模拟器。ML Kit 在这台 vivo 上能不能用、扫描要多久，一项都没验证过。**
- **这一步的代码在真机上还没有触发入口**（界面是 2 期下）。装上新包后唯一会自动跑到的是 ML Kit 的启动初始化，所以第 4 节 T0 现在就能验，其余的要么等 2 期下的界面，要么按第 4 节末尾的办法加一个临时探针。

## 1. 做了什么

| 文件 | 内容 |
| --- | --- |
| `gradle/libs.versions.toml`、`app/build.gradle.kts` | 加 `com.google.mlkit:face-detection:16.1.7`；`abiFilters` 只留 `arm64-v8a` |
| `AndroidManifest.xml` | 用 `tools:node="remove"` 摘掉 ML Kit 依赖带进来的 `INTERNET` |
| `model/FaceTrack.kt`（新） | `FaceSample`（一张脸某一刻的位置）、`FaceTrack`（一条轨迹，带按时间插值的 `sampleAt()`）、`Follow`（贴纸跟哪条轨迹、偏移、缩放） |
| `model/Sticker.kt`、`StickerLayout.kt` | `Sticker.follow`（可空）、`StickerLayout.tracks`（默认空）。旧文件读得出来，旧版本读新文件也不出错 |
| `vision/FaceDetector.kt`、`MlKitFaceDetector.kt`（新） | 检测器接口和 ML Kit 实现：`PERFORMANCE_MODE_FAST`、开跟踪、不开轮廓/关键点/分类；帧宽于 720 像素时先缩小 |
| `vision/FaceTracker.kt`（新） | 归轨迹：按跟踪 id；id 缺失时按外接框重合度和中心点距离；短于 0.5 秒的丢掉 |
| `vision/TrackPolisher.kt`（新） | 离线后处理：断开、接回、重取样成每秒 10 个点、双向平滑、去短 |
| `data/FrameSource.kt`、`RetrieverFrameSource.kt`（新） | 取帧接口和实现：先按帧序号取（D，API 28 起），不行退到按时间点取（A） |
| `vision/VideoScanner.kt`（新） | 把取帧、检测、归轨迹、后处理串起来；报进度，可取消，失败带原因 |
| `geometry/FollowResolver.kt`（新） | 跟随贴纸位置的正反换算；播放器位置到原视频时间的换算 |
| `data/ThumbnailLoader.kt`、`LogTag.kt`、`StickerImporter.kt` | 取帧的那段代码抽出来给缩略图和扫描共用；日志 tag 抽到单独的文件 |
| 单测 5 个文件 | 新增 52 个（`FaceTrackerTest` 13、`TrackPolisherTest` 17、`FollowResolverTest` 14、`FaceTrackTest` 4，`LayoutCodecTest` 多 4 个） |

没碰的：`ui/` 下所有文件、`camera_layout.json` 的内容（见第 2 节第 9 条）。

**数据怎么流**

```
视频 → FrameSource（每秒 10 帧，按时间先后）→ MlKitFaceDetector（脸的归一化框 + 跟踪 id）
     → FaceTracker（逐帧归到轨迹）→ TrackPolisher（整理成每秒 10 个点的轨迹）
     → StickerLayout.tracks + 每条轨迹一张 Follow 贴纸
     → FollowResolver.stickersAt(layout, 原视频时间) → 这一刻的绝对位置
```

## 2. 和调研设计的出入

1. **取帧放在 `data/`**，没有新建 `media/` 包。`VideoScanner` 放在新包 `vision/`。
2. **`FrameSource` 是挂起回调式的接口**（`forEachFrame(uri, durationMs, aspectRatio, maxWidthPx, onFrame)`），不是 Flow。`onFrame` 返回之前不取下一帧，返回之后这一帧就回收：帧的生死一目了然，取消的时候不会有帧漏在缓冲区里没人回收。
3. **D 和 A 是同一个类的两条路**，先 D 后 A。D 一帧都给不出来就整个换成 A：系统太早、读不到总帧数、画面太大、第一批就是空的。已经交出过帧之后 D 再失败，就带着已取到的帧提前结束，并打一条日志，不重头再取（否则调用方会重复处理前面的帧）。
4. **D 的批大小按内存预算自动算**（上限 64 MB）。批大一点，定位关键帧的次数就少；但一批里的帧是一起解出来的整帧大图，1080p 一张 8.3 MB。1080p 30fps 下每批 6 帧，其中 2 帧送检测。4K 视频一批连一个检测间隔都放不下，直接走 A（A 取的是缩好的小图）。
5. **`byIndex = false` 可以只用 A**（`VideoScanner(context, byIndex = false)`）。调研里说真机探针要比较两种取法，这个开关是给探针用的。
6. **D 取的是整帧大图**，由检测器缩到 720 像素宽；A 取的时候就缩好。所以 A 更省内存，D 可能更省定位关键帧的时间，哪个快没有实测。
7. **检测器不记时间。** 它输出 `DetectedFace(trackingId, cx, cy, w, h)`，帧的时间在 `VideoFrame.timeMs` 上，由取帧方给。
8. **几个任务里没定的阈值，是我定的**（都是常量，真机上可调）：
   - 归轨迹时，id 缺失的脸离已有轨迹的中心不超过 1.5 个脸宽才算同一张（先比外接框重合度，不重叠时才比距离）；
   - 同一个 id 断了不超过 2 秒还接得上；
   - 后处理接回断开的段时，两头中心相距不超过 1.5 个脸宽；
   - 平滑用前后各 2 个点（共 5 个）。中心取平均，但每条轨迹头尾各 2 个点保持原值：居中平均在头尾会偏向内侧，贴纸会在轨迹一开始就出现在脸还没走到的地方。宽高取这 5 个点里最大的，不让框被平均抹小。
9. **`camera_layout.json` 会多出两个空字段**：`"tracks":[]` 和每张贴纸上的 `"follow":null`。相机页不会往里写轨迹或跟随贴纸，只是新版本写文件时默认值也写出来（原来的设计就是这样）。旧版本读这个文件会跳过它们。
10. **`Follow` 的偏移以脸为单位**：`offsetX` 以脸宽为单位，`offsetY` 以脸高为单位。脸离镜头远了，偏移跟着一起变小。
11. **缩略图失败时的日志变了**：`read thumbnail failed` → `read frame failed`（取帧代码共用了）。
12. **失败原因是枚举**：`ScanFailedException.failure` 是 `FRAMES_UNAVAILABLE`（取不到画面）或 `DETECTOR_FAILED`（检测器出错）。文案留到 2 期下。

## 3. 验证结果

| 命令（Git Bash，带 `JAVA_HOME=D:/android_install/jdk-21.0.2`） | 结果 |
| --- | --- |
| `./gradlew :app:compileDebugKotlin` | 通过，0 错误 0 警告。关掉两种缓存并 `--rerun-tasks` 全量重跑过，16 个任务全部真实执行 |
| `./gradlew :app:testDebugUnitTest` | 通过，**101 个测试全过**（上一版 49 个，新增 52 个），0 失败 |
| `./gradlew :app:assembleDebug` | 通过 |
| `./gradlew :app:lintDebug` | 通过，**0 错误 32 警告**（上一版 30） |

单测覆盖：归轨迹（id 关联、id 中途跳位置、漏检后接上、断 2 秒内外、按重合度、不重叠时按距离、太远不认、去短、编号）；后处理（补缺口、断开又接回、换了地方不接、超过 2 秒不接、跨两条原始轨迹接回、挑最近的接、对齐取样点、平滑、无滞后、宽高取最大、去短、孤帧不崩）；`FollowResolver` 正反换算、越界、`stickersAt`、按值比较；轨迹时间和裁剪时间；新旧 JSON 互读。

新增的 2 条 lint 警告，都不是错误：

| 位置 | 警告 | 说明 |
| --- | --- | --- |
| `app/build.gradle.kts:20` | `ChromeOsAbiSupport`：没有 x86_64 | 龙哥定的只留 arm64。后果是 x86 的模拟器和少数 Chromebook 装不上这个包 |
| `vision/MlKitFaceDetector.kt:51` | `UseKtx`：建议用 `Bitmap.scale` | 工程一直用框架 API，没有引入 KTX（`StickerImporter` 等已有的代码也都有这条） |

另有一条 `data/RetrieverFrameSource.kt:169` 的 `UseKtx` 不算新增：它是原来 `ThumbnailLoader.kt:59` 那条，代码共用了以后挪了过来。其余 30 条和上一版相同。

**包**

- 干净构建 `./gradlew :app:clean :app:assembleDebug`：`app/build/outputs/apk/debug/app-debug.apk`
- 大小：**26,679,798 字节（约 25.4 MB）**。上一版 13,517,686，**大了 13,162,112 字节（12.55 MB，97%）**
- SHA-256：`350c06e58c907dcddc3d9d19ed79ac8be560f9eae1f3ac2ce35efed03badf29d`
- 版本没动：`versionCode` 2、`versionName` 1.1.0

`aapt2 dump badging` 的结果：

```
package: name='com.blockface.app' versionCode='2' versionName='1.1.0'
uses-permission: name='android.permission.CAMERA'
uses-permission: name='android.permission.RECORD_AUDIO'
uses-permission: name='android.permission.ACCESS_NETWORK_STATE'
uses-permission: name='android.permission.WAKE_LOCK'
uses-permission: name='com.blockface.app.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION'
native-code: 'arm64-v8a'
```

- **没有 `INTERNET`**。清单合并报告里它是 `REJECTED from transport-backend-cct:2.3.3`，说明是我们那条 `tools:node="remove"` 摘掉的。
- **原生库只有 arm64-v8a**，3 个：`libface_detector_v2_jni.so`（8,520,960 字节，ML Kit）、`libimage_processing_util_jni.so`、`libsurface_util_jni.so`（后两个是 CameraX 的）。
- `ACCESS_NETWORK_STATE` 和 `WAKE_LOCK` 不是 ML Kit 带进来的，上一版就有（清单合并报告里它们来自 `media3-exoplayer`，`WAKE_LOCK` 还有一条来自 `emoji2`）。ML Kit 的依赖里也有同样的声明，重复无害。
- ML Kit 的依赖还带进来几个组件：`MlKitInitProvider`（应用启动时初始化 ML Kit）、`MlKitComponentDiscoveryService`、`GoogleApiActivity`、`TransportBackendDiscovery`、`JobInfoSchedulerService`、`AlarmManagerSchedulerBroadcastReceiver`。

**包为什么大了 12.55 MB**（debug 包不混淆）：ML Kit 的原生库 8.52 MB + 模型文件 14 个共 4.28 MB + 传递进来的类（play-services、firebase-components、datatransport 等）。调研里写的「应用增大约 7 MB」是 Google 文档里的数字，实测 debug 包接近它的两倍。release 包开了混淆应该会小一些，这是推断：没量过，release 构建也没跑过。

Gradle 实际解析到的版本：`face-detection:16.1.7`、`common:18.11.0`、`vision-common:17.2.0`、`vision-interfaces:16.1.0`、`play-services-mlkit-face-detection:17.1.0`、`play-services-tasks:18.2.0`、`play-services-base:18.5.0`、`firebase-components:16.1.0`、`transport-backend-cct:2.3.3`。用到的 API（`InputImage.fromBitmap`、`FaceDetector.process`、`Face.getBoundingBox/getTrackingId`、`FaceDetectorOptions.Builder` 的几个方法、`Task` 的监听器）都用 javap 对着这些版本核对过。

## 4. 要在真机上验证的

这一步没有界面入口，**扫描跑不起来**。T1 到 T7 要么等 2 期下的「遮挡人脸」按钮，要么临时加一个探针。示意（`uri`、`durationMs`、`aspectRatio` 取编辑页已有的值；这段不要进正式代码）：

```kotlin
lifecycleScope.launch {
  val tracks = VideoScanner(appContext, byIndex = true).scan(uri, durationMs, aspectRatio) { }
  Log.i("BLOCK_FACE", "probe: ${tracks.size} tracks")
}
```

`byIndex` 换成 `false` 就量的是 A。

| 编号 | 验证什么 | 怎么验 | 预期 | 不对时 |
| --- | --- | --- | --- | --- |
| T0 | **装上新包后应用还能正常启动**（现在就能验） | 装包，打开应用，进编辑页、相机页各一次 | 不崩，和上一版一样 | ML Kit 的 `MlKitInitProvider` 在进程启动时就初始化。崩了先取 `files/crash.log` |
| T1 | **ML Kit 能否初始化、检测器能否创建** | 跑一次扫描 | 日志出现 `face scan done` 或 `frames by …`，不是 `create face detector failed` | 日志 `create face detector failed`：没有 Google 服务的机器上 ML Kit 起不来，要换方案（调研 2.9 的备选是 LiteRT + BlazeFace，没调研过） |
| T2 | **单帧检测耗时** | 60 秒视频扫描一次 | 日志 `face scan done: … frames=N, elapsed=Tms`，T ÷ N 是「取帧 + 检测」每个检测间隔的耗时 | 要单独量检测，在探针里对同一张位图调 `MlKitFaceDetector.detect()` 100 次计时 |
| T3 | **D 取帧能不能用、要多久** | `byIndex = true` 和 `false` 各扫一次，比较 `elapsed` | 日志 `frames by index: delivered=N, stride=…, batch=…`。A 那次是 `frames by time: delivered=N` | `by index` 那次 delivered 明显少于「时长 ÷ 100」，或者出现 `getFramesAtIndex(…) failed`：这台机器上 D 不行，默认改成 A |
| T4 | **取出来的帧是不是转正的** | 用竖拍视频扫一次，看轨迹里的脸在不在画面里该在的位置 | 竖拍视频能扫出轨迹，贴纸（2 期下）贴在脸上 | 竖拍扫不出脸而横拍能：帧没有转正。在 `RetrieverFrameSource` 里按 `aspectRatio` 把帧转正 |
| T5 | **跟踪 id 稳不稳定** | 一个人正对镜头 10 秒不动 | 扫描结果是 1 条轨迹 | 变成好几条短轨迹：ML Kit 中途换了 id。后处理会把 2 秒内、位置连得上的接回去，接不上的要调 `TrackPolisher.MAX_RECONNECT_JUMP` |
| T6 | **轨迹对不对** | 单人、两人、走动、侧脸、中途遮住脸，各扫一次 | 每个人一条轨迹；遮住脸 0.5 秒内不断；消失 2 秒以上轨迹结束 | 归错人：`FaceTracker`；断得不合适：`TrackPolisher` 的阈值 |
| T7 | **整段耗时和内存** | 60 秒 1080p、4K、长视频（几分钟）各一次 | 记下 `elapsed`；不卡死不崩 | 很慢：看 T3 的结果决定 D 还是 A；内存崩：调小 `RetrieverFrameSource.MAX_BATCH_BYTES` |
| T8 | **摘掉 `INTERNET` 之后 ML Kit 的行为** | T1 通过后多扫几次，前后台切换几次 | 不卡、不崩。它发不出使用统计，应该只是静默失败 | 卡在初始化：把摘权限那行去掉再试，能好就说明 ML Kit 初始化依赖联网，要报给龙哥 |
| T9 | **取消扫描** | 扫描中途取消协程 | 不崩；logcat 没有 ML Kit 相关的泄漏警告；再扫一次正常 | 崩了看 `files/crash.log` |
| T10 | Android 8.0（API 26）的取帧路径（`getFrameAtTime` 整帧再缩） | 没有设备 | — | — |

## 5. 待龙哥拍板

1. **遮挡条盖不住整张脸。** `res:sticker_block` 是 120×40 的横条。默认贴纸宽是脸的 1.4 倍，算下来高只有脸宽的 0.47 倍左右，而脸高通常是脸宽的 1.2 到 1.3 倍。贴纸居中时只能盖住脸中间一段（鼻子附近），眼睛和嘴都露着。两个方向：
   - 要「遮眼」的匿名条效果：默认往上挪到眼睛的位置（`Follow.offsetY` 约 −0.3），仍然用遮挡条；
   - 要「整张脸挡住」：默认贴纸换成方形的（现有的笑脸、爱心是 108×108），或者新画一个纯色的方块或马赛克格子。

   数据模型和换算两种都支持，改的只是 2 期下生成贴纸时的默认值。
2. **包大了 12.55 MB（debug）**，比调研估的 7 MB 大近一倍。要不要接受？不接受的话，release 包开混淆会小一些（没量），再往下就是换 LiteRT + BlazeFace（调研估约 6 MB，没调研过实现）。
3. **`ACCESS_NETWORK_STATE` 和 `WAKE_LOCK` 留着**。任务说不用动，它们上一版就有，和 ML Kit 无关。

## 6. 留给 2 期下的

- 「遮挡人脸」按钮、进度、失败文案（`ScanFailure` → 字符串）。
- 预览里贴纸跟着动：`FollowResolver.stickersAt(layout, FollowResolver.sourceTimeMs(trim, positionMs))`。
- 跟随贴纸的手势：拖动和缩放之后用 `FollowResolver.followFor()` 换回去存进贴纸。
- 一键遮挡生成的贴纸受 `Sticker.MAX_COUNT` 限制。
- 导出时的逐帧叠加（调研 2.6 的 `AnimatedOverlay`）。
- 日志里 `frames` 之后可以加一条「检测器初始化花了多久」，T2 要用。
