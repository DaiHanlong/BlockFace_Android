# blockFace 第 2 期下：导入视频跟脸的界面和导出 — 交付报告

- 日期：2026-12-23
- 版本：`versionCode` 3、`versionName` 1.2.0
- 结论：四条命令全部通过，117 个单测全过（新增 16），lint 0 错误 32 警告（没有新增），包已出。
- **重要前提：没有手机，也没有模拟器。这一步的界面、扫描、预览跟脸、导出，一项都没在真机上跑过**，ML Kit 在这台 vivo 上能不能用也还不知道。清单在第 4 节。

## 1. 做了什么

| 文件 | 内容 |
| --- | --- |
| `res/drawable/sticker_mosaic.xml`（新） | 一键遮挡的默认贴纸：108×108 的正方形，6×6 的灰色格子，不透明 |
| `res/layout/fragment_editor.xml`、`res/values/strings.xml` | 「添加贴纸」旁加「遮挡人脸」按钮；6 条文案 |
| `ui/editor/EditorViewModel.kt` | `coverFaces()`：扫描、取消、结果消息；状态 `CoverUi` |
| `ui/editor/EditorFragment.kt` | 按钮接上；覆盖层给导出和扫描共用；改成每帧刷新（播放头、贴纸位置、时间文本） |
| `ui/common/StickerEditor.kt` | `followTracks()`：给轨迹配贴纸；`transform()` 能改跟随贴纸 |
| `model/StickerLayout.kt` | `withFollowingStickers()`：一键遮挡时怎么配贴纸 |
| `geometry/StickerGeometry.kt`、`FollowResolver.kt` | `applyFollowGesture()`、`dragged()`、`exportedSourceTimeMs()` |
| `ui/export/VideoExporter.kt` | `AnimatedOverlay`：有跟随贴纸时逐帧重画 |
| `vision/VideoScanner.kt` | 结束日志多两个数：`detectorInitMs`、`firstDetectMs` |
| `ui/editor/StickerPicker.kt` | 内置贴纸里加了马赛克 |
| `app/build.gradle.kts` | 版本号 |
| 单测 | 新增 16 个：`FollowResolverTest` 9、`StickerGeometryTest` 2、`StickerLayoutTest`（新文件）5 |

没碰的：`ui/camera/` 下的所有文件、`StickerLayerView`。

**数据怎么流**

```
点「遮挡人脸」 → VideoScanner 扫整段视频 → 轨迹 + 每条轨迹一张贴纸（Follow：不偏移、1.4 倍）→ 存进布局
预览（每帧）   → 播放位置换成原视频时间 → FollowResolver.stickersAt() → 这一刻的绝对位置 → 贴纸层
手势           → 按贴纸层显示的那一刻解析 → 缩放、平移（不旋转）→ FollowResolver.followFor() → 存回 Follow
导出           → 裁剪起点 + presentationTimeUs ÷ 1000 → stickersAt() → 位置变了才重画整帧位图
```

## 2. 和设计的出入

1. **每帧刷新用的是 `Choreographer`，不是 `withFrameNanos`。** 任务给的两个选项里，`withFrameNanos` 在工程依赖的 kotlinx-coroutines 1.10.2 里不存在：把 `kotlinx-coroutines-core-jvm` 和 `kotlinx-coroutines-android` 两个 jar 解开搜过，都没有这个名字。`EditorFragment.awaitFrame()` 用 `Choreographer.postFrameCallback` 包了一个挂起函数，放在 `repeatOnLifecycle(STARTED)` 里。
2. **编辑页不再把原始布局直接交给贴纸层。** 原来有一个收集器把 `stickers.layout` 直接给 `StickerLayerView`，跟随贴纸身上的位置是占位值，会被画错，所以去掉了。现在只走每帧解析这一条路。相机页的那个收集器没动。
3. **扫描期间暂停预览**，扫完恢复成点按钮之前的状态（原来在播就接着播）。扫描中退到后台的话，扫完不恢复，免得声音在后台响；退后台不取消扫描。
4. **拖动跟随贴纸时不暂停播放。** 贴纸层交出来的手势是增量，每来一个增量就把它加到「相对脸的偏移」上，边播边拖在数学上是自洽的。好不好用要在真机上看（第 4 节 U4）。
5. **再点一次「遮挡人脸」，所有跟随贴纸都会重置**，包括拖过、缩放过的；手动加的固定贴纸保留。贴纸上没有「自动生成的还是用户改过的」这个标记，按任务原文「上一次自动生成的先清掉」处理。
6. **马赛克也放进了手动贴纸选择器。** 任务只说了遮挡条要保留、手动加贴纸时还能选；把马赛克一起列进去是我加的（一行，不用额外代码）。
7. **扫描的时长取原视频时长**（`TrimRange.sourceDurationMs`）。裁剪之后播放器报的时长只是保留区间的，不能拿来扫。
8. **视频还没准备好时点按钮没有反应**（时长或画面尺寸还不知道）。这时页面本来也没法正常用。
9. **贴纸图解不出来时一张都不加**，布局不变，提示用的是「有 N 张脸没贴上」那条文案。这只在内置的马赛克图解不出来时才会发生，没见过。
10. **导出和调研 2.6 一致**，没有自己另起一套：`AnimatedOverlay` 继承 `BitmapOverlay`，一张和输出帧等大的透明位图，`stickersAt()` 的结果按值比较，变了才清屏重画。`export start` 日志末尾多了 `animated=true/false`。
11. **检测器初始化多记了一个数。** 任务点名的是「检测器初始化花了多久」（`detectorInitMs`，创建检测器的耗时）。我推断 ML Kit 的模型加载发生在第一帧检测里，创建检测器本身可能只有几毫秒，所以又记了 `firstDetectMs`（第一帧光检测的耗时）。两个数在真机上一比就知道推断对不对。

## 3. 验证结果

| 命令（Git Bash，带 `JAVA_HOME=D:/android_install/jdk-21.0.2`） | 结果 |
| --- | --- |
| `./gradlew :app:compileDebugKotlin` | 通过，0 错误 0 警告。关掉两种缓存并 `--rerun-tasks` 全量重跑过，24 个任务全部真实执行 |
| `./gradlew :app:testDebugUnitTest` | 通过，**117 个测试全过**（上一版 101，新增 16），0 失败 |
| `./gradlew :app:assembleDebug` | 通过 |
| `./gradlew :app:lintDebug` | 通过，**0 错误 32 警告**（上一版 32，没有新增） |

lint 的 32 条：`UseKtx` 16、「有新版本可用」5、`ClickableViewAccessibility` 2，其余 9 条各 1。本任务改到的文件里，警告都在原来的位置上（`EditorFragment.kt` 的 `Uri.parse`、`VideoExporter.kt` 的 `Bitmap.createBitmap`）。

单测覆盖：

- 一键遮挡配贴纸：每条轨迹一张、跟自己的轨迹、固定贴纸保留且排前面、旧的跟随贴纸被替换、贴纸满了全放不下、只剩一个位置时只配第一条、没有轨迹时清空。
- 跟随贴纸的手势：拖动只改偏移；拖完继续跟着脸走，偏移按脸的大小缩放；捏合只改缩放；忽略旋转；不钳在画面里（固定贴纸会钳）；没有脸、找不到轨迹、固定贴纸都返回 null；分两次拖和一次拖结果一样。
- 导出的时间换算：不裁时就是 `presentationTimeUs` 换成毫秒；裁剪后从裁剪起点起算；用它去查轨迹查得到，拿 Transformer 给的时间直接查查不到。

**过程中发现并修掉的两个问题**

- 布局里把导出按钮的文字写成了 `@string_export`（少了冒号）。构建不报错，lint 多出一条 `UnusedResources` 才暴露出来。已修，并用 `aapt2 dump xmltree` 核对过打包后的布局：三个按钮引用的是 `editor_add_sticker`、`editor_cover_faces`、`export`。
- 第一版每帧刷新写的是 `withFrameNanos`，编译报 `Unresolved reference`，查了 jar 才知道工程依赖里没有它（第 2 节第 1 条）。

**包**

- 干净构建 `./gradlew :app:clean :app:assembleDebug`（加了 `--no-build-cache`）：`app/build/outputs/apk/debug/app-debug.apk`
- 大小：**26,683,279 字节（约 25.4 MB）**，上一版 26,679,798，大了 3,481 字节
- SHA-256：`71b84f9a351fcf04c5c9ed212ec7fd5363cd2e9c32de280fc9c59e4eb699fb7e`

`aapt2 dump badging` 的结果：

```
package: name='com.blockface.app' versionCode='3' versionName='1.2.0'
uses-permission: name='android.permission.CAMERA'
uses-permission: name='android.permission.RECORD_AUDIO'
uses-permission: name='android.permission.ACCESS_NETWORK_STATE'
uses-permission: name='android.permission.WAKE_LOCK'
uses-permission: name='com.blockface.app.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION'
native-code: 'arm64-v8a'
```

没有 `INTERNET`。原生库还是那 3 个，只有 arm64-v8a。

## 4. 要在真机上验证的

T0 到 T10 是 2 期上留下的，现在有了「遮挡人脸」按钮，不用再加临时探针（只有 T3 要改一行，见那一行）。U 开头的是这一步新增的。

**扫描（2 期上留下的）**

| 编号 | 验证什么 | 怎么验 | 预期 | 不对时 |
| --- | --- | --- | --- | --- |
| T0 | 装上新包后应用还能启动 | 装包，打开应用，进编辑页、相机页各一次 | 不崩，和上一版一样 | 崩了先取 `files/crash.log` |
| T1 | **ML Kit 在这台手机上能不能用** | 导入一段有脸的视频，点「遮挡人脸」 | 出现「正在检测人脸」和进度，结束后每张脸上一块马赛克。日志有 `face scan start`、`face scan done` | 提示「这台手机上人脸检测用不了」，日志 `create face detector failed` 或 `detect faces failed`：ML Kit 起不来，要换方案 |
| T2 | 检测要多久 | 60 秒视频扫一次 | 记下 `face scan done: … detectorInitMs=…, firstDetectMs=…, elapsed=…ms`。`elapsed ÷ frames` 是每个检测间隔「取帧 + 检测」的耗时 | 很慢：先看 T3 |
| T3 | 按帧序号取帧（D）能不能用 | 默认就是 D。要比按时间点取（A），把 `EditorViewModel` 里的 `VideoScanner(app)` 临时改成 `VideoScanner(app, byIndex = false)` | 日志 `frames by index: delivered=N, …`，N 约等于「时长 ÷ 100」 | 出现 `getFramesAtIndex(…) failed`，或 delivered 明显偏少：这台机器上 D 不行，默认改成 A |
| T4 | 取出来的帧是不是转正的 | 竖拍的视频扫一次 | 贴纸在脸上 | 竖拍扫不出脸或贴纸位置不对而横拍正常：帧没有转正，要在 `RetrieverFrameSource` 里按宽高比转正 |
| T5 | 跟踪 id 稳不稳定 | 一个人正对镜头 10 秒不动 | 一块贴纸 | 变成几块轮流出现：ML Kit 中途换了 id，调 `TrackPolisher.MAX_RECONNECT_JUMP` |
| T6 | 轨迹对不对 | 单人、两人、走动、侧脸、中途遮住脸，各扫一次 | 每个人一块贴纸；遮住脸 0.5 秒内不断；消失 2 秒以上贴纸消失 | 归错人调 `FaceTracker`，断得不合适调 `TrackPolisher` |
| T7 | 整段耗时和内存 | 60 秒 1080p、4K、几分钟的长视频各一次 | 记下 `elapsed`；不卡死不崩 | 内存崩：调小 `RetrieverFrameSource.MAX_BATCH_BYTES` |
| T8 | 摘掉 `INTERNET` 之后 ML Kit 的行为 | T1 通过后多扫几次，前后台切换几次 | 不卡、不崩 | 卡在初始化：把摘权限那行去掉再试，能好就要报给龙哥 |
| T9 | 取消扫描 | 扫描中途点覆盖层的「取消」 | 覆盖层消失，贴纸没变，播放恢复成点按钮之前的状态；再点一次正常 | 崩了看 `files/crash.log` |
| T10 | Android 8.0 的取帧路径 | 没有设备 | — | — |

**界面和导出（这一步新增的）**

| 编号 | 验证什么 | 怎么验 | 预期 | 不对时 |
| --- | --- | --- | --- | --- |
| U1 | 三个按钮放得下 | 最窄的窗口下进编辑页（320dp 宽） | 「添加贴纸」「遮挡人脸」「导出」文字都不被截断 | 调 `fragment_editor.xml` 里的间距，或者去掉「添加贴纸」的图标 |
| U2 | **一键遮挡后贴纸在脸上** | 横拍、竖拍各一段；近景、远景各一次 | 每张脸被一整块方形的灰色格子盖住 | 偏了：看 T4；只盖住一部分：马赛克是正方形，`Follow.DEFAULT_SCALE` 是 1.4，脸很瘦长时上下可能露一点 |
| U3 | **预览里贴纸跟着脸动** | 播放，看脸走动、靠近、远离 | 贴纸始终盖在脸上，不抖、不和画面错开；暂停时不动 | 明显滞后或错位：预览的位置按播放器报告的时间算，画面是 Surface 上最新的一帧，两者可能差一两帧。记下现象再定 |
| U4 | 拖动 | 暂停和播放中各拖一次跟随贴纸 | 贴纸跟手；拖完脸继续走，贴纸保持拖出来的相对位置 | 播放中拖不好用：改成拖跟随贴纸时暂停 |
| U5 | 缩放、不旋转 | 两指捏合；两指转动 | 捏合改大小；转动时贴纸不转 | — |
| U6 | **脸消失后贴纸消失** | 扫一段脸中途出画的视频 | 出画时贴纸消失，回来时贴回脸上；消失时正好选中它，选中框一起消失 | 一直显示：看轨迹的时间范围 |
| U7 | 再点一次「遮挡人脸」 | 拖过几张贴纸、删掉一张之后再点 | 贴纸全部重置成盖在脸上，删掉的回来，固定贴纸不动 | — |
| U8 | 贴纸上限 | 手动加 19 张固定贴纸，再对有 3 张脸的视频点遮挡 | 只贴上 1 张，提示「贴纸最多只能放 20 张，有 2 张脸没贴上」 | — |
| U9 | 没有脸的视频 | 一段没有脸的视频点遮挡 | 提示「没有检测到人脸」，已有的贴纸不动 | — |
| U10 | 扫描中退后台再回来 | 扫描到一半按 Home，等一会儿再回来 | 不崩；回来时要么还在扫、要么已经贴好；声音不会在后台响 | — |
| U11 | **导出的成片里贴纸跟住脸** | 一键遮挡后直接导出 | 成片里贴纸和预览里一样：位置、大小、前后遮挡关系都一致 | 不一致：看 U12、U13 的日志 |
| U12 | 不裁时的导出时间 | 同上，看日志 | `export overlay first frame: presentationTimeUs=…, sourceTimeMs=…ms`，`sourceTimeMs` 等于 `presentationTimeUs ÷ 1000` | 不相等：「`presentationTimeUs` 从本段起点起算」这个推断错了，改 `FollowResolver.exportedSourceTimeMs()` |
| U13 | **裁剪加跟随一起导出** | 保留区间取视频中段（比如 3 秒到 7 秒），一键遮挡后导出 | 成片里贴纸在脸上；日志里 `sourceTimeMs − presentationTimeUs ÷ 1000` 等于裁剪起点（3000） | 贴纸整体错后或提前：同 U12 |
| U14 | 没有跟随贴纸时导出和以前一样 | 只放固定贴纸，导出 | `export start` 里 `animated=false`，成片和 1.1.0 一样 | — |
| U15 | 导出的速度和内存 | 有跟随贴纸时导出 1080p、4K 各一次 | 能导完，速度可以接受，不崩 | 很慢或崩：调研 2.6 估过每帧多 5–12 毫秒（估计）。不行就换成「每张贴纸一个叠加层」 |
| U16 | 横拍和竖拍各导出一段 | 同 U11 | 都对 | — |

## 5. 待龙哥拍板

1. **马赛克要不要留在手动贴纸选择器里**（第 2 节第 6 条）。不要的话去掉一行。
2. **边播边拖跟随贴纸不暂停**（第 2 节第 4 条）。等 U4 的结果再定也行。
3. **再点「遮挡人脸」会重置所有跟随贴纸**（第 2 节第 5 条）。要保留用户调过的那几张，得给贴纸加一个「自动生成」的标记。
4. **马赛克的样子**：现在是纯灰色的方格，不透出下面的画面，格子固定 6×6。脸很小时格子很细，脸占了半个屏幕时每格有上百像素。要不要改成真马赛克（把画面糊掉），或者随脸的大小换格子数。

## 6. 已知限制和留给以后的

- 这一步只做了导入视频。相机页实时跟脸是第 3 期，没做。相机页的布局里不能有跟随贴纸：它的贴纸层和录后补画的导出还是直接画 `layout.stickers`。
- `camera_layout.json` 里仍然会带两个空字段 `"tracks":[]`、`"follow":null`（2 期上就有的），里面不会有内容。
- 导出的时间基准和 ML Kit 的可用性都还是推断，真机清单跑完之前不要发给别人用。
