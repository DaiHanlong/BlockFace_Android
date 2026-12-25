# blockFace 第 1 期：裁头去尾 — 交付报告

- 日期：2026-12-23
- 结论：四条命令全部通过，49 个单测全过，lint 0 错误 30 警告，APK 已出。
- **重要前提：这次没有手机，所有运行时行为都没有在设备上跑过。** 第 4 节的清单是第一次真正运行。
- 版本：`versionCode` 2、`versionName` 1.1.0。手机上用它和新旧包区分。

## 1. 做了什么

编辑页多了一条裁剪时间轴：缩略图带代表整段视频，拖两端的把手裁掉头尾，琥珀色的线是播放位置。保留区间循环播放，导出只导保留的那一段。

| 文件 | 改动 |
| --- | --- |
| `model/TrimRange.kt`（新） | 裁剪区间：起止毫秒和原视频时长；「区间内播放位置 ↔ 原视频时间」的换算；夹紧规则（最少 1 秒、不超出原视频、两个把手不交叉） |
| `src/test/…/model/TrimRangeTest.kt`（新） | 13 个单测：换算往返和越界夹紧、最短时长、把手不交叉、终点不超出原时长、不足 1 秒的视频、整段的判断 |
| `data/ThumbnailLoader.kt`（新） | 按时间均分取 24 张缩略图，`flowOn(IO)`，用 Flow 逐张吐；取不到的那张发 null |
| `ui/editor/TrimRangeView.kt`（新） | 裁剪时间轴，自定义 View：缩略图带、压暗、播放头、两个把手；触摸写法照 `StickerLayerView` |
| `ui/editor/EditorViewModel.kt` | 裁剪区间、缩略图；`REPEAT_MODE_ONE`；松手后 `setMediaItem` 换区间；拖播放头时暂停、松手恢复；导出带上区间 |
| `ui/editor/EditorFragment.kt` | 用 `TrimRangeView` 替换 `SeekBar`；时间显示成「播放位置 / 保留时长」；轮询更新播放头 |
| `ui/export/VideoExporter.kt` | `export()` 多一个 `trim: TrimRange?`；裁剪配置的构造抽成 `TrimRange.toClippingConfiguration()`；日志加 `trim=` |
| `ui/camera/CameraViewModel.kt` | 只改了一处：调用 `export()` 时传 `null`（相机页其余没碰） |
| `res/layout/fragment_editor.xml` | 播放行去掉 `SeekBar`，下面加一行 `TrimRangeView` |
| `res/values/colors.xml`、`strings.xml` | 时间轴的 4 个颜色；一条给无障碍读的说明 |
| `app/build.gradle.kts` | `versionCode` 2、`versionName` 1.1.0 |
| `AGENTS.md` | 新模块、裁剪的写法、`replaceMediaItem` 的坑、常量、日志 |
| `docs/research-face-follow-and-trim.md` | 3.4 节和 3.7 节更正了一处（见第 2 节第 1 条） |

用户没动过把手时，区间是整段，播放器和导出都不带裁剪配置，行为和上一版完全一样。裁剪不改画面大小，贴纸的归一化坐标不受影响，贴纸相关的代码没动。

## 2. 和调研设计的出入

1. **松手后用 `setMediaItem(mediaItem, 起始位置)`，不是 `replaceMediaItem`。** 实现时读 Media3 1.11.1 的源码发现：新旧 `MediaItem` 地址相同时，`replaceMediaItem` 会就地改写素材（`ExoPlayerImpl.canUpdateMediaSourcesWithMediaItems` → `ProgressiveMediaSource.canUpdateMediaItem`，只比较地址、图片时长和缓存键，不看裁剪配置），不会给素材套上 `ClippingMediaSource`。按这条路径，第一次设裁剪时播放器其实还在播整段。`setMediaItem` 每次都重新建素材。这是调研时没查到的错误，调研报告已更正。**这条是按源码推断的，真机上要确认松手后确实在按新区间循环（第 4 节 T6）。**
2. **多做了「拖播放头定位」。** `SeekBar` 拿掉以后，用户得能把画面停在某一帧上摆贴纸，所以按在缩略图带上拖动就是定位，轻点也能定位；拖动期间暂停，松手恢复成原来的播放状态。调研里没写这一条。
3. **`ThumbnailLoader` 放在 `data/`**，没有新建 `media/` 包（目前只有这一个类，`data/` 就是放这类 IO 的地方）。它的 `load()` 是返回 Flow 的普通函数，不是挂起函数：要逐张吐，只能用 Flow。
4. **缩略图固定取 24 张**，按时间均分，不依赖屏幕宽度，旋转屏幕不用重取。时间轴上一格的宽高比和画面一样，缩略图不裁也不变形；格子比缩略图多时相邻的格子重复用同一张。调研里没定张数和格子的形状。
5. **`TrimRange` 带上了原视频时长**（调研写的是在 ViewModel 里加 `sourceDurationMs`）。夹紧规则要用时长，放进区间对象里，界面和导出都不用再传一遍。
6. **时间轴把自己从系统手势里排除了**（`systemGestureExclusionRects`，API 29 起）。它横贯屏幕底部，把手离屏幕边缘近，全屏手势下从边缘起手会被当成「返回」。调研里没有。
7. **`export()` 的裁剪参数没有默认值**，相机页显式传 `null`，调用处只改了那一行。

## 3. 验证结果

| 命令（Git Bash，带 `JAVA_HOME=D:/android_install/jdk-21.0.2`） | 结果 |
| --- | --- |
| `./gradlew :app:compileDebugKotlin` | 通过，Kotlin 0 错误 0 警告。另跑了一次关掉两种缓存并 `--rerun-tasks` 的全量编译，16 个任务全部真实执行，同样 0 错误 0 警告 |
| `./gradlew :app:testDebugUnitTest` | 通过，49 个测试全过（原来 36 个，`TrimRangeTest` 新增 13 个），0 失败 |
| `./gradlew :app:assembleDebug` | 通过 |
| `./gradlew :app:lintDebug` | 通过，**0 错误 30 警告**（上一版 27 条） |

新增的 3 条警告都在新代码里，都不是错误：

| 位置 | 警告 | 说明 |
| --- | --- | --- |
| `data/ThumbnailLoader.kt:59` | `UseKtx`：建议用 `Bitmap.scale` | 工程一直用框架 API 不用 KTX 扩展（`StickerImporter` 也是这么写的，同样有这条警告） |
| `ui/editor/TrimRangeView.kt:197` | `UseKtx`：建议用 `Canvas.withClip` | 同上 |
| `ui/editor/TrimRangeView.kt:240` | `ClickableViewAccessibility`：重写了 `onTouchEvent` 但没重写 `performClick` | 和 `StickerLayerView` 同样的写法。点击的位置只有手指知道，无障碍的「点击」动作表达不了 |

其余 27 条和上一版相同（「有新版本可用」、KTX 写法建议、相机页强制竖屏等），没有处理。

**最终包**（干净构建 `./gradlew :app:clean :app:assembleDebug`）：

- 路径：`D:\myApps\blockFace\app\build\outputs\apk\debug\app-debug.apk`
- 大小：**13,517,686 字节（约 12.9 MB）**，比上一版（13,500,530）多 17 KB
- SHA-256：`45019c30e76aa5d17b3c13d84dd3cedb334e8d1e6126f96e818fe6c0740c8d62`
- 用 `aapt2 dump badging` 核对过：`versionCode='2' versionName='1.1.0'`；`TrimRange`、`ThumbnailLoader`、`TrimRangeView`、`toClippingConfiguration` 都在 dex 里。
- 安装：`E:/androidsdk/platform-tools/adb install -r app/build/outputs/apk/debug/app-debug.apk`

**构建缓存**：工程开着 Gradle 的 build cache，`clean` 之后不少任务显示 `FROM-CACHE`。缓存里只存成功执行的结果，而且输入没变才会命中；上面的全量重跑和 49 个单测是关掉缓存真实执行的。

## 4. 需要真机验证的清单

日志用 `adb logcat -s BLOCK_FACE` 过滤。测试素材用之前的 60 秒视频（它有多个关键帧）；6 秒的合成素材很可能整段只有第一帧是关键帧，验证不了 T1。

| 编号 | 验证什么 | 步骤 | 预期 | 不对时看哪里 |
| --- | --- | --- | --- | --- |
| T1 | **起点落在两个关键帧之间** | 把左把手拖到任意非关键帧的位置（比如 7.3 秒），右把手拖到 20 秒，导出 | 成片时长约 12.7 秒；第一帧是原视频 7.3 秒附近的画面，没有黑帧、没有花屏；最后一帧不超过 20 秒 | 日志 `export start: … trim=7300-20000ms` 和 `export done: WxH, frames=N`（N ≈ 12.7 × 帧率）；把成片首尾两帧截图和原视频对应位置对比 |
| T2 | **声音在不在、端点对不对** | 同上，导出后播放成片 | 有声音，声音和画面对得上；成片开头不缺一截声音（音频可能比画面晚不到约 20 毫秒，听不出来） | 没声音：看 `export done` 有没有音轨；差得多：记录差多少毫秒 |
| T3 | **时长对不对** | 导出 10–20 秒的区间，用系统播放器看时长 | 时长 = 终点 − 起点，误差在一帧以内 | 差得多的话把 `trim=` 那行日志和成片时长记下来 |
| T4 | **拖把手的手感** | 拖左把手、右把手；把两个把手拖到相距 1 秒；往两边拖出界；不足 1 秒的视频 | 把手跟手、不跳动；到 1 秒间隔时停住；到视频两头时停住；不足 1 秒的视频两个把手都拖不动 | 跳动或跟不准：`TrimRangeView.drag()`、`grabOffsetFor()`；夹紧不对：`TrimRange.moveStart()` / `moveEnd()` |
| T5 | **缩略图能不能出来** | 导入横拍、竖拍、4K 各一段 | 时间轴上 1–2 秒内铺满缩略图，横拍是宽格、竖拍是窄格，画面不变形、方向正确；取不到的地方是深灰色 | 全灰：日志里有没有 `open video for thumbnails failed` / `read thumbnail failed`；竖拍的缩略图被拉扁或躺着：`ThumbnailLoader.frameAt()` 取到的帧没有按预期转正，要按帧自己的宽高比修正 |
| T6 | **松手后按新区间循环**（验证第 2 节第 1 条） | 把左把手拖到视频中间，松手 | 画面从原来那一帧（不在新区间里就是离它最近的边上）继续播放，播到右把手处回到左把手处循环，不会越过把手 | 还在播整段：`EditorViewModel.applyTrim()` 的 `setMediaItem` 没生效，把这时的日志和现象告诉我 |
| T7 | **贴纸位置不变** | 摆两三张贴纸（含旋转过的、贴边的），裁一段，导出 | 成片里贴纸的位置、大小、旋转和编辑页一致，和没裁剪时导出的一样 | 见上一版 `docs/phase2-report.md` 4.2 的排查方法 |
| T8 | **裁剪加贴纸一起导出** | T7 的成片，核对首尾帧 | 贴纸从第一帧到最后一帧都在，位置不变 | 同上 |
| T9 | 拖回整段 | 两个把手都拖回两头，导出 | 日志 `trim=none`，成片和原视频等长 | 不是 `none`：`TrimRange.isWhole` |
| T10 | 拖播放头定位 | 暂停时拖琥珀色的线、播放时拖、轻点缩略图带 | 暂停时拖：画面停在松手的位置；播放时拖：拖动中暂停、松手继续播；轻点：跳到点的地方 | 播放头不跟手或松手后跳：`TrimRangeView.scrubTo()`、`EditorFragment` 的 `scrubbing` |
| T11 | 时间显示 | 拖把手前后看时间文本 | 始终是「播放位置 / 保留时长」，松手那一刻不会闪成 `0:00` | 闪了：`EditorViewModel.durationMs` |
| T12 | 进度按保留时长算 | 裁掉一半再导出 | 进度条的 0–100% 对应保留的那一段，导出比整段快 | — |
| T13 | 全屏手势下的把手 | 手势导航的手机上，从时间轴最左端、最右端拖把手 | 拖得动，不触发系统返回 | 触发返回：`TrimRangeView.excludeSystemGestures()` |
| T14 | 旋转屏幕 | 拖好把手后转屏，再转回来 | 播放不中断，把手和区间还在，时间轴重画正确 | — |
| T15 | 行为变化：循环播放 | 不动把手，让视频播到结尾 | 回到开头继续播（上一版是停在最后一帧）。这是有意的变化 | — |
| T16 | 相机页不受影响 | 进相机页录一段（实时效果和 `DEBUG_FORCE_FALLBACK` 两种） | 和上一版一样，成片是整段、带贴纸 | 见 `docs/device-test-report.md` |
| T17 | 长视频 | 几分钟的视频 | 把手间隔小但还能拖；缩略图仍能出来 | — |

**没有设备能验证的**：Android 8.0（API 26）上「先解整帧再缩放」的缩略图路径（`ThumbnailLoader.frameAt()` 的 `else` 分支）；Android 9 上全屏手势排除（API 29 才生效）。

## 5. 已知限制

- 一期时间轴是固定的，代表整段视频。几分钟的视频上两个把手离得很近时不容易分别拖动，要做缩放才能解决。
- 两个把手的可点范围有重叠时（区间很短），按下点离哪个把手近就拖哪个。
- 播放头每 200 毫秒刷新一次（沿用原来的轮询间隔），移动时是一格一格跳的，不是平滑移动。想更顺可以把 `EditorFragment` 里的 `delay(200)` 改小。
- 拖把手的过程中，时间文本显示的时长还是旧区间的（播放器在松手之前一直按旧区间播）。
