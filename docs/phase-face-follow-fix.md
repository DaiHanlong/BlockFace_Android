# blockFace 1.3.0：遮挡人脸漏帧修复和三路流探针 — 真机验证报告

- 日期：2026-12-23
- 手机：vivo V2232A，`api=34`（Android 14；补充任务里写的 Android 15，设备上 `Build.VERSION.SDK_INT` 和日志打出来都是 34）
- 素材：`a.mp4`，1080×1920 竖拍，30 帧/秒，8.302 秒，249 帧，H.264 + AAC（48 kHz 双声道），21,309,840 字节。只在电脑测试目录和手机 `/sdcard/Download/blockface_test/` 放过，没有进工程目录；手机上那份验证完已删，电脑测试目录里留着。
- 结论：
  - **1.2.2 上能复现漏帧**：同一段视频，单张脸被扫成 4 条轨迹；导出的成片里，第 209–218 帧（6.97–7.30 秒）额头和眼睛露在马赛克上方，第 247–248 帧（8.23–8.30 秒）整张脸露出。
  - **1.3.0 修复后同一段视频通过**：贴纸色掩码法 0 帧露脸；帧差法报的 11 帧经核对都是底边脖子/领口或贴纸深棕笑线与阴影肤色同色造成的误报，不是露脸。抽 4 帧看大图，贴纸都盖在脸上。
  - **相机三路流探针在 V2232A 上三步全过**：预览 + 录制 + 人脸分析能同时绑；再加上只作用于录制流的实时效果也能绑；录 3 秒正常收尾，同时人脸分析约 30.1 帧/秒。调研报告 2.4 节按源码推断「多数手机绑不上」，至少这台手机不成立。
  - 1.4.0 按龙哥定的规则更新了轨迹开始前的处理：第一次检测到脸之前 0.5 秒内也提前按第一个点盖住，更早的不盖（`FaceTrack.COVER_BEFORE_START_MS = 500`，见 3.5 第 1 条和 `docs/phase-camera-face-follow.md`）。

测试产物都在电脑测试目录（`device-test/`），不在工程里。工程里只加了本报告、修了 1.3.0 的代码/单测并加了 debug 探针。

## 1. 1.2.2 上的复现

### 1.1 操作

手机上装的是 1.2.2（`versionCode` 5、`versionName` 1.2.2）。用 adb 把 `a.mp4` 推到 `/sdcard/Download/blockface_test/` 并发媒体扫描，在编辑页走：导入 `a.mp4` → 点「遮挡人脸」→ 等扫描完成 → 点「导出」。1.2.2 的「遮挡人脸」没有选贴纸，直接扫并配马赛克。

### 1.2 日志（`out/v122-logcat.txt`）

```
12-23 10:58:48.381 I/BLOCK_FACE(29823): face scan start: duration=8301ms, aspectRatio=0.5625
12-23 10:59:02.016 I/BLOCK_FACE(29823): frames by index: delivered=83, stride=3, batch=6, stoppedAt=249 of 249
12-23 10:59:02.047 I/BLOCK_FACE(29823): face scan done: tracks=4, frames=83, framesWithFaces=63, detectorInitMs=24, firstDetectMs=283, elapsed=13666ms
12-23 10:59:35.052 I/BLOCK_FACE(29823): export start: input=1080x1920, frame=1080x1920, bitmap=1080x1920, trim=none, animated=true
12-23 10:59:35.188 I/BLOCK_FACE(29823): export overlay first frame: presentationTimeUs=0, sourceTimeMs=0ms
12-23 10:59:37.130 I/BLOCK_FACE(29823): export done: 1920x1080, frames=249
```

- 一张脸扫出 **4 条轨迹**（`tracks=4`）。
- 成片 `out/v122.mp4`：6,751,104 字节，249 帧，和原片帧数一致。

### 1.3 漏帧量化（两种独立方法互相印证）

| 方法 | 判定口径 | 结果 |
| --- | --- | --- |
| 贴纸色掩码（`cover.py --sticker mosaic`，统计贴纸外仍露出肤色的像素） | 露出肤色 >4% 且 ≥120 px | **11 帧、2 段**：第 209–217 帧（9 帧，6.97–7.27 秒；最差第 215 帧，露出 20% / 5,103 px）；第 247–248 帧（2 帧，8.23–8.30 秒；最差第 248 帧，露出 101% / 37,464 px） |
| 帧差法（`cover_diff.py`，原片和成片逐像素比较，原片是肤色且成片几乎没变=露出） | 露出 >1% 且 ≥120 px | **13 帧、3 段**：第 202 帧（6.73–6.77 秒，1,320 px / 3%）；第 209–218 帧（6.97–7.30 秒，最差第 215 帧 4,717 px / 19%）；第 247–248 帧（8.23–8.30 秒，最差第 247 帧 34,268 px / 91%）。另有第 201、203、208 帧 112–370 px 的小条 |

- 两种方法都没有「整帧没有贴纸」的帧（`frames with no sticker at all: 0`），贴纸在，只是没跟住脸。
- 接触表 `frames/v122-tile-01..05.png` 把 249 帧全拼在一起看过；单帧大图看了第 214 帧和第 247 帧（`frames/v122-big-214.png`、`frames/v122-big-247.png`）：
  - 第 209–218 帧：马赛克整块偏低，压在嘴和下巴上，额头和眼睛从上方露出来（第 214 帧最明显）。
  - 第 247–248 帧：整张脸露在画面里，马赛克不在脸上。
- 漏帧位置：**6.73 秒（1 帧）、6.97–7.30 秒（10 帧）、8.23–8.30 秒（2 帧，末两帧）**；后两段两种方法都报了（贴纸色掩码报 6.97–7.27 秒 9 帧和 8.23–8.30 秒 2 帧）。

### 1.4 原因

1.2.2 的扫描日志（同一张脸 `tracks=4`）和当时的设计值（`docs/phase-face-follow-core.md`）对得上：跟踪 id 一跳、漏检一多，同一张脸就被断成多条；旧后处理接回窗口只有 2 秒、只接两头相距 1.5 个脸宽以内的断口，短轨迹直接丢，缺口里的框不放大，轨迹一结束贴纸立刻消失。结果是：

- 6.97–7.30 秒：漏检缺口里贴纸沿用偏旧、偏小的框，脸一抬头或一动，额头/眼睛就露出来（推断，现象和日志一致）；
- 8.23–8.30 秒（末尾）：轨迹提前结束，最后两帧脸上没有贴纸。

## 2. 改了什么（1.2.2 → 1.3.0）

### 2.1 代码

| 文件 | 改动 |
| --- | --- |
| `vision/FaceTracker.kt` | 同一跟踪 id 断开多久另起一条：`MAX_BREAK_MS` 从 2 秒改成 5 秒（取 `TrackPolisher.MAX_RECONNECT_MS`）。`finish()` 不再丢短于 0.5 秒的轨迹，全部交给后处理；去误检挪到接回之后再做，免得被截断的小段再也接不回去。 |
| `vision/TrackPolisher.kt` | 重写归并和补缺口：接回窗口 2 秒→5 秒；两段能不能接要看大小（`MAX_SIZE_RATIO=3`，宽高相差不超过 3 倍）和位置（中心距离 ≤ `max(1.5 个脸宽, 4 脸宽/秒 × 缺口秒数)`，`MAX_RECONNECT_JUMP=1.5`、`MAX_RECONNECT_SPEED=4`），有多个候选取最近的；缺口里按 100ms 插值，并把缺口里和两头的框放大到能装下两头的框再向四周放宽（`gapMargin = min(1, 0.2 + 0.5 × 缺口秒数)`，`GAP_MARGIN_MIN=0.2`、`GAP_MARGIN_PER_SECOND=0.5`）；新增 `spreadSize`（宽高取前后各 3 个点里最大的，`SIZE_HALF_WINDOW=3`），防止放大后一下子缩回去再放大；平滑只在连续的真实检测点里做、不跨缺口、头尾保持原值、宽高取窗口最大、中心取平均无滞后；`dropStrayFlashes` 放开最后，只丢持续不到 `MIN_DURATION_MS=300ms`、且前后 5 秒内没有大小相近轨迹的孤立短轨迹。新增 `Stats` 统计（接回几个缺口、总长、最长、丢了几条短轨迹、最长无轨迹空档）。 |
| `vision/VideoScanner.kt` | `face scan done` 日志补上 `bridged`、`bridgedMs`、`maxBridgedMs`、`droppedShort`、`maxNoFaceMs`、`maxUncoveredMs` 六项诊断数；另外 `detectorInitMs`、`firstDetectMs` 是上一版就有的。 |
| `model/FaceTrack.kt` | 新增 `coverAt()`：轨迹结束后贴纸在原地再停 1.5 秒（`HOLD_AFTER_END_MS=1500`）；1.3.0 时轨迹开始前不出现，1.4.0 改成开始前 0.5 秒内提前按第一个点盖住（`COVER_BEFORE_START_MS=500`，更早的不出现）；`sampleAt()` 仍是插值。`Follow` 改成按「刚好盖住整张脸」为基准：`DEFAULT_SCALE=1`（原来 1.4 直接乘脸宽）、`COVER_WIDTH_SCALE=1.4`、`COVER_HEIGHT_SCALE=1.2`、`MAX_WIDTH_FRACTION=12`。 |
| `geometry/FollowResolver.kt` | `resolve()` 取位置改用 `coverAt`；`coverWidth()` 同时顾脸的宽和高以及贴纸自己的宽高比：`max(脸宽 × 1.4, 脸高 × 画面高/宽 × 1.2 × 贴纸宽高比)`。这样又窄又高或又宽又扁的贴纸也能盖住整张脸。`EditorFragment`、`VideoExporter` 解析时传画面的高/宽，手势换算也走同一套。 |
| `geometry/StickerGeometry.kt` | 跟随贴纸的手势宽度上限改用 `Follow.MAX_WIDTH_FRACTION`（12），固定贴纸上限不变；跟随贴纸仍不旋转、不钳在画面里。 |
| `ui/editor/StickerPicker.kt`、`EditorFragment.kt`、`EditorViewModel.kt`、`strings.xml` | 点「遮挡人脸」先弹选贴纸面板（标题「用哪个贴纸遮挡人脸」），选内置贴纸或从相册选图后才开始扫描；已有轨迹时只换贴纸不重扫。`EditorViewModel.coverFaces(imagePath)` 接收选的贴纸，去掉写死的马赛克。 |
| `app/build.gradle.kts` | `versionCode` 5 → 6，`versionName` 1.2.2 → 1.3.0。 |
| `app/src/debug/kotlin/com/blockface/app/ProbeActivity.kt`、`app/src/debug/AndroidManifest.xml`（新） | 只在 debug 构建里有的三路流探针，release 不带；见第 4 节。 |

### 2.2 单测和构建

- 单测从 117 个增到 **160 个，全过**（新增 43 个）：
  - `FaceScanTest`（新，19 个）：从逐帧检测结果一路走到每一帧贴纸该盖哪儿，覆盖 3 秒缺口接回、超过 5 秒不接、移动中的脸、远离不接、短头短尾保留、孤立误检丢弃、轨迹间隙放大、不再缩小放大、轨迹开始前不出现/结束后停 1.5 秒、预览和导出同一时刻结果一致等。
  - `TrackPolisherTest` 29 个（+12）：5 秒接回、大小匹配、缺口放大、放大后不塌、大脸缺口里的小误检丢弃等。
  - `FollowResolverTest` 32 个（+9）：按宽高和贴纸比例算覆盖大小、末尾停留、偏移/缩放以覆盖大小为基准等。
  - `FaceTrackerTest` 14 个（+1）、`FaceTrackTest` 6 个（+2）：5 秒断开、保留短轨迹、`coverAt` 的停留和开始前不出。
- 最终代码上四条命令全过：`compileDebugKotlin` 0 错误 0 警告；`testDebugUnitTest` 160/160；`assembleDebug` 通过；`lintDebug` 0 错误 31 警告。交付包是干净构建（`clean` + `assembleDebug`）。

### 2.3 参数是怎么定的

重放当时的 14 组真实扫描（离线重放真机录下的原始检测结果），扫过缺口放宽幅度（`sweep.sh`）：

| 缺口放宽 | 露脸的组数 / 最差 | 贴纸盖住整个画面的帧数（249 帧里） |
| --- | --- | --- |
| 现行（`0.2` + 每秒 `0.5`，再加 ±3 点大小取最大） | 0 组 / 0 px | 99–118 帧（约 40%） |
| 减半（`0.1` + 每秒 `0.25`，大小取最大保留） | 0 组 / 0 px | 64–97 帧 |
| 完全不放宽 | 10 组露脸 / 最大 268 px | 0 帧 |

另外把「大小在前后各 3 个点里取最大」去掉，14 组里有 12 组出现下巴边缘露出 100 多像素（包括第 96 帧那种大小塌陷）。结论是放宽和大小取最大都是必要的；代价是近景（脸本身就占画面大部分）时贴纸会把整个画面盖住，这是「宁可多遮、不能露脸」的有意取舍。最终 16 组和 57 组扰动数据都用的是现行参数。

## 3. 1.3.0 的验证结果（同一段视频）

### 3.1 安装与操作

13:55 用 adb 装上干净构建的 1.3.0 交付包（`versionCode` 6、`versionName` 1.3.0，`app/build/outputs/apk/debug/app-debug.apk`，26,723,277 字节，SHA-256 `0aa4c48883d7e5bdd8ff61fe00163545fa10229beb1e015a70533765f4159bae`；`aapt2 dump badging` 没有 `INTERNET`，原生库只有 `arm64-v8a`）。同样的导入流程：首页选 `a.mp4` → 编辑页点「遮挡人脸」→ 这次先弹贴纸面板，选「爱心眼笑脸」→ 扫描完成 → 导出到相册 → `adb pull` 回 `out/final-love.mp4`（4,723,096 字节，SHA-256 `71b11912a1cb60fcbc1bb7e6430418b6620117c577ed852d2eb858aa8eac653b`，249 帧，8.302 秒）。

### 3.2 日志（`out/final-love-logcat.txt`）

```
12-23 13:56:19.029 I/BLOCK_FACE(28544): face scan start: duration=8301ms, aspectRatio=0.5625
12-23 13:56:31.715 I/BLOCK_FACE(28544): frames by index: delivered=83, stride=3, batch=6, stoppedAt=249 of 249
12-23 13:56:31.756 I/BLOCK_FACE(28544): face scan done: tracks=1, frames=83, framesWithFaces=60, detectorInitMs=31, firstDetectMs=318, bridged=3, bridgedMs=2200, maxBridgedMs=1300, droppedShort=1, maxNoFaceMs=700, maxUncoveredMs=0, elapsed=12725ms
12-23 13:56:33.316 I/BLOCK_FACE(28544): export start: input=1080x1920, frame=1080x1920, bitmap=1080x1920, trim=none, animated=true
12-23 13:56:33.491 I/BLOCK_FACE(28544): export overlay first frame: presentationTimeUs=0, sourceTimeMs=0ms
12-23 13:56:35.823 I/BLOCK_FACE(28544): export done: 1920x1080, frames=249
```

诊断数的意思和这次的值：

| 字段 | 含义 | 1.2.2 | 1.3.0 |
| --- | --- | --- | --- |
| `tracks` | 最后剩下的轨迹数 | 4 | 1 |
| `frames` / `framesWithFaces` | 检测帧数 / 其中检测到脸的帧数 | 83 / 63 | 83 / 60 |
| `detectorInitMs` / `firstDetectMs` | 创建检测器耗时 / 第一帧检测耗时 | 24 / 283 | 31 / 318 |
| `bridged` / `bridgedMs` / `maxBridgedMs` | 接回的缺口个数 / 总时长 / 最长一个 | — | 3 / 2200 / 1300 |
| `droppedShort` | 当成误检丢掉的孤立短轨迹个数 | — | 1 |
| `maxNoFaceMs` | 检测到过脸之后，最长一段没检测到脸的空档 | — | 700 |
| `maxUncoveredMs` | 第一条到最后一条轨迹之间，最长一段一条轨迹都没有的时间（算上轨迹结束后的停留） | — | 0 |
| `elapsed` | 从开始到扫描结束总耗时 | 13666 ms | 12725 ms |
| `frames by index` | 取帧方式：按帧序号，83 个检测帧，步长 3，每批 6 帧，取到原片第 249/249 帧 | 同左 | 同左 |

- 同一张脸从 4 条轨迹合成 1 条，中间接回 3 个缺口（共 2.2 秒，最长 1.3 秒）。
- `firstDetectMs`（318ms）比 `detectorInitMs`（31ms）大很多，和上一版推断的「模型加载发生在第一帧检测里」一致。
- `detectorInitMs`、`framesWithFaces` 两次扫描略有不同（24/31 ms、63/60 帧），是检测器本身每次跑不完全一样，不是代码不确定。

### 3.3 不露脸的验证

两种方法和 1.2.2 复现时完全一样：

| 方法 | 结果 |
| --- | --- |
| 贴纸色掩码（`cover.py --sticker yellow`，爱心眼笑脸是黄色圆形贴纸） | `frames with no sticker at all: 0`；`frames with part of the face showing: 0` |
| 帧差法（`cover_diff.py`） | 报 11 帧：第 143、146 帧，第 151–159 帧（9 帧），最差第 155 帧 638 px / 2% 肤色 |

帧差法这 11 帧逐个查过位置和颜色（并抽了大图核对第 143、155 帧），**都不是脸**：

- 第 143 帧（4.77 秒，1,048 px）：标出的位置在贴纸的深棕色笑线上。成片那里的 RGB 是 78,51,46，原片阴影里的肤色约 74–96,48–72,40–58，差 ≤24，帧差法就当成「肤色没变」了，其实被笑线盖着（`frames/check-f143.png`，原图/成片/标记三栏并排）。
- 第 146、151–159 帧：全部在画面底边（y=364..479，共 480 行，最差 638 px），是贴纸圆形下缘之外的脖子/领口肤色。第 155 帧的标记图（`frames/final-love-check-155.png`）里，标出的红点都在左下角衣领和下巴以下的脖子处，脸本身完整地在贴纸底下。第 0–29 帧另有 19–90 px 的小条，也是贴纸边缘的压缩/抗锯齿误差。

**抽大图核对**（原片 | 成片并排，`frames/final-love-big-*.png`）：

| 帧 | 时刻 | 画面内容 | 结论 |
| --- | --- | --- | --- |
| 20 | 0.67s | 正脸居中，贴纸（黄色笑脸）盖住整张脸 | 贴纸在脸上 |
| 96 | 3.20s | 脸在画面左侧，贴纸盖满画面 | 贴纸在脸上 |
| 143 | 4.77s | 帧差法报警那帧，贴纸盖满整帧 | 贴纸在脸上 |
| 248 | 8.27s | 片尾脸在左侧，贴纸盖满画面 | 贴纸在脸上 |

249 帧总览 `frames/final2-tile-01..05.png` 也看过：每一帧贴纸都在脸上（很多帧贴纸几乎盖满整个画面）。没有一帧出现「脸露出来」或「整帧没有贴纸」。

### 3.4 离线压力测试（最终代码，测试目录 `raw/`、`out/`）

- **16 组真实扫描重放**：在手机上同一段视频重复扫 16 次，用临时 raw 日志把每次的原始检测结果存下来（`raw/scan-1..16.txt`；临时日志和重放测试代码验证完已从工程里拆干净），离线重放最终 `TrackPolisher`，逐帧量肤色：
  - 没有贴纸的帧：16 组全是 0。
  - 露脸帧（脸区域肤色）：16 组全是 0，最差 0 px。
  - 只有底边脖子露出的帧：每组 0–11 帧。
  - 形状检查（贴纸比前后 100ms 都小 20% 以上）在多数组各报 1 帧；看具体数值是缺口放大后的「坑」，那一帧贴纸仍是真实脸框的 1.6 倍以上，肤色检查确认没露脸，只能当参考。
- **57 组扰动数据**（在真实检测结果上随机再删掉 15%–45% 的检测点，模拟更严重的漏检）：
  - **露脸帧：57 组全是 0**。
  - 只有底边脖子露出的：5 组，最多 10 帧。
  - 形状检查：14 组有 1–2 帧，同样没露脸。
  - **16 组出现完全没有贴纸的帧**：3–15 帧，**全在视频最开头**（0.1–0.5 秒），没有一组在中间或结尾。原因是被随机删掉的检测点正好包含最开头几帧，轨迹晚开始，按现行规则「轨迹开始之前不提前出现」前面就没有贴纸。实测的 1.3.0 成片（第 3.1 节）没有出现这个问题（`no sticker: 0`），因为真实扫描第 0 帧就检测到了脸。
- 同一段视频的 16 次扫描里，检测器在同一时刻给出的框会抖：65 个两次以上扫到的时刻里，检测框宽度中位差 1.08 倍，最大差 1.5 倍（5.4 秒处 0.88 和 1.35 个画面宽）。缺口放大、大小取最大就是给这种不确定留的余量。

### 3.5 需要龙哥定 / 没覆盖的

1. **轨迹开始前要不要提前盖**（1.4.0 已由龙哥拍板并实现）：现行规则改成第一次检测到脸之前 0.5 秒内的时刻，用轨迹第一个点的位置和大小盖住；再往前返回 null 不出现。`COVER_BEFORE_START_MS = 500`，和结束后的 1.5 秒停留一起都在 `FaceTrack.coverAt()` 里。压力测试里开头几帧刚好漏检造成的前 0.1–0.5 秒无贴纸因此被补上；更早的（比如开头超过 0.5 秒的纯空镜）仍然不盖。单测在 `FaceTrackTest`、`FaceScanTest`、`FollowResolverTest` 里补了起点前 0.5 秒内盖、超过 0.5 秒不盖、第 0 帧吻合、结束后 1.5 秒停留不变、预览和导出同一时刻一致等。
2. **覆盖范围有限**：真机只验证了这一段单人、近景、竖拍视频的导入 → 扫描 → 预览/导出；多人同框、远景小脸、侧脸、快速移动、横拍和 4K 视频还没在真机上过。相机页的实时跟脸还没做（探针只验证了三路能同时绑和录）。
3. **包大小**：1.3.0 debug 包 26,723,277 字节，和 1.2.2 同量级；ML Kit 仍在包里，没有新增依赖。

## 4. 相机三路流探针（vivo V2232A，Android 14 / api=34）

### 4.1 目的、位置和启动

调研报告 2.4 节按 CameraX 1.7.0 源码推断「预览 + 录制 + ImageAnalysis」三路在多数手机上绑不上，没在真机上试过。这次在 `app/src/debug/` 加了只在 debug 构建里有的 `ProbeActivity`（`app/src/debug/kotlin/com/blockface/app/ProbeActivity.kt`）和只导出它的 debug 清单（`app/src/debug/AndroidManifest.xml`），release 包没有。

启动方法（已写进 `AGENTS.md`）：

```bash
adb shell am start -n com.blockface.app/.ProbeActivity
```

看 tag 为 `BLOCK_FACE_PROBE` 的日志。探针约 10 秒后自己结束；四步依次做，哪步失败就停在哪步：

1. 用 `PreviewView` 的 `viewPort` 把 `Preview` + `VideoCapture<Recorder>`（FHD）+ `ImageAnalysis`（640×480 分辨率策略）三路绑成一组，记成功或异常；空闲 3 秒数 `ImageAnalysis` 出了多少帧。
2. 在这个分组里再加只作用于 `VIDEO_CAPTURE` 的 `OverlayEffect`，重新绑定，记成功或异常；2 秒后看效果线程有没有崩溃。
3. 用带效果的这组录 3 秒到缓存目录，同时数 `ImageAnalysis` 帧数；记 `VideoRecordEvent` 的 Start/Finalize 和错误码。
4. 解绑所有用例、关闭效果、删掉录制文件、关页面。

建法和 `CameraViewModel` 里真机验证过的写法一致：后置摄像头、FHD Recorder、Preview 选 16:9 回退策略并关镜像、分析 640×480；权限用手机上已给的相机和麦克风。

### 4.2 每一步的结果

| 步骤 | 结果 |
| --- | --- |
| 1. 预览 + 录制 + 人脸分析 | **成功**。`viewPort=9/20, rotation=0`（屏幕比例），`preview=864x1920, crop=864x1920, rotation=0`，`video=864x1920, crop=864x1920, rotation=0`，`analysis=640x480, crop=640x288, rotation=90`。空闲 3 秒分析出 74 帧（约 24.7 帧/秒） |
| 2. 再加 VIDEO_CAPTURE 实时效果 | **成功**。三个用例的尺寸同上；绑定 2 秒后效果线程崩溃=false，没有异常。 |
| 3. 录 3 秒 + 数分析帧率 | **成功**。`record event: Start` 14:32:31.367 → `Finalize: hasError=false, error=ERROR_NONE, cause=null, bytesRecorded=135494, recordedDurationMs=2900` → 14:32:34.476；缓存文件 534,807 字节。录制这约 3 秒里 `ImageAnalysis` 交出 89 帧，探针算出 **30.1 帧/秒**（空闲约 24.7 帧/秒，录制时反而更高）。 |
| 4. 清理 | 成功：`unbound all use cases, closed the effect, deleted the recording (true); finishing` |

补充说明：

- 探针里 `step 3 done` 那行日志的 `recorded %.2fs` 打成了字面量（探针里 `.format(seconds)` 只挂在用 `+` 拼接的后半段，没把前半段的 `%.2f` 格式化）。录了多久看 Finalize 的 `recordedDurationMs=2900`，以及 Start→Finalize 时间戳 3.109 秒。这只是展示问题，不影响本节的结论，也没有为它重打交付包。
- 录制结束时日志里有 `CameraUseCaseAdapter: Unused effects: [OverlayEffect@…]`（14:32:34.482，Finalize 之后、`unbindAll()`/关闭效果时），页面 finish 后（14:32:35.995、14:32:36.338）又出现两次。它在**绑定和录制期间没有出现**，是解绑时的提示，不是步骤 2 失败（步骤 2 绑定没有抛异常，期间也没有 `overlay thread crashed`/异常日志）。
- 本次录制 `bytesRecorded=135494` 偏小，是因为手机当时拍的场景基本不动（探针只验证能不能绑、能不能正常收尾，不验证画面内容）。完整 logcat 已存到测试目录的 `probe-logcat-full.txt`，进程没有崩溃或其他未捕获异常。

### 4.3 原始日志

`BLOCK_FACE_PROBE` 的日志共 100 行：下面是 12 行实质日志（逐字照抄），另有 88 条录制进度回调 `record event: Status` 连续夹在 `Start` 和 `Finalize` 之间，未贴出（完整原文件在测试目录的 `probe-logcat.txt`）。第一条的 `api=34` 就是这台手机的 API 级别。

```
12-23 14:32:25.950 28544 28544 I BLOCK_FACE_PROBE: api=34, model=V2232A, viewPort=9/20, rotation=0
12-23 14:32:25.954 28544 28544 I BLOCK_FACE_PROBE: step 1: bind preview + videoCapture + imageAnalysis, back camera
12-23 14:32:26.161 28544 28544 I BLOCK_FACE_PROBE: step 1 OK: bound. preview=864x1920, crop=864x1920, rotation=0, video=864x1920, crop=864x1920, rotation=0, analysis=640x480, crop=640x288, rotation=90
12-23 14:32:29.165 28544 28544 I BLOCK_FACE_PROBE: step 1: while idle for 3s, imageAnalysis delivered 74 frames
12-23 14:32:29.187 28544 28544 I BLOCK_FACE_PROBE: step 2: bind the same three plus the overlay effect (VIDEO_CAPTURE only), back camera
12-23 14:32:29.319 28544 28544 I BLOCK_FACE_PROBE: step 2 OK: bound with the effect. preview=864x1920, crop=864x1920, rotation=0, video=864x1920, crop=864x1920, rotation=0, analysis=640x480, crop=640x288, rotation=90
12-23 14:32:31.321 28544 28544 I BLOCK_FACE_PROBE: step 2: 2s after binding, overlay thread crashed=false
12-23 14:32:31.322 28544 28544 I BLOCK_FACE_PROBE: step 3: record 3 seconds into the cache dir, with audio if the mic permission is granted
12-23 14:32:31.367 28544 28544 I BLOCK_FACE_PROBE: record event: Start
12-23 14:32:34.476 28544 28544 I BLOCK_FACE_PROBE: record event: Finalize: hasError=false, error=ERROR_NONE, cause=null, bytesRecorded=135494, recordedDurationMs=2900
12-23 14:32:34.479 28544 28544 I BLOCK_FACE_PROBE: step 3 done: recorded %.2fs, finalized with hasError=false, error=ERROR_NONE, file=534807 bytes; imageAnalysis delivered 89 frames while recording = 30.1 fps
12-23 14:32:34.486 28544 28544 I BLOCK_FACE_PROBE: step 4: unbound all use cases, closed the effect, deleted the recording (true); finishing
```

### 4.4 结论和后续

- 至少在这台 vivo V2232A（Android 14，相机硬件级别 Level 3）上，**预览 + 录制 + ImageAnalysis 三路能同时绑，加上只作用于录制流的 `OverlayEffect` 也能绑，录制正常收尾**，录制期间还能以 30 帧/秒供人脸分析。调研报告 2.4 节按源码得出的「多数手机绑不上」不能直接套在这台手机上。
- 探针只验证了绑定、录制收尾和分析帧率，没有在效果里画东西，也没有验证效果输出真的写进成片的画面（相机页现有的实时效果已经单独验证过）。相机页要做成「录制时实时跟脸并直接录进成片」，可以直接按这个路子做，但仍要保留现有的「绑不上就回退录后补画」路径给别的机型。
- 探针代码留在 `app/src/debug/` 里，换一台手机可直接用同一命令试；启动方法已记在 `AGENTS.md`。

## 5. 验证产物（电脑测试目录 `device-test/`，不进工程）

- 复现和成片：`out/v122.mp4`、`out/final-love.mp4`，对应日志 `out/v122-logcat.txt`、`out/final-love-logcat.txt`，每帧数据 `out/v122-per-frame.csv`、`out/v122-diff.csv`、`out/final-love-per-frame.csv`、`out/final-love-diff.csv`。
- 总览图和大图：`frames/v122-tile-01..05.png`、`frames/final2-tile-01..05.png`、`frames/v122-big-214.png`、`frames/v122-big-247.png`、`frames/final-love-big-020/096/143/248.png`、`frames/check-f143.png`、`frames/final-love-check-155.png`。
- 压力测试：`raw/scan-1..16.txt`、`raw/perturb-001..057.txt`、`results-real.txt`、`results-perturbed.txt`、`replay.sh`、`eval_replay.py`、`check_replay.py`、`shape_check.py`、`run_all.sh`、`run_perturbed.sh`、`sweep.sh`。
- 探针：`probe-logcat.txt`（`BLOCK_FACE_PROBE` 原始日志）、`probe-logcat-full.txt`（同时段完整 logcat）。
