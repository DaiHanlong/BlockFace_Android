# blockFace 1.4.0 / 1.4.1 / 1.4.2 / 1.4.3 / 1.4.4 / 1.4.5 / 1.4.6：相机录制实时遮挡人脸 + 遮挡收紧 + 按脸框宽高分别贴合 + 脸轮廓检测收紧 + 实时录制漏帧修复 + 手机旋转不漏遮挡 + 遮挡贴脸 + 按脸部描点裁剪 — 交付报告

- 日期：2026-12-23（1.4.0–1.4.4）、2026-12-24（1.4.5、1.4.6）
- 手机：vivo V2232A，Android 14，`api=34`
- 最新版本：**1.4.6**，`versionCode = 13`、`versionName = 1.4.6`（1.4.0–1.4.5 的交付记录保留在下面）
- 1.4.6 交付包（干净构建 `:app:clean :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`）：
  - 路径：`D:\myApps\blockFace\app\build\outputs\apk\debug\app-debug.apk`（同一份还存了 `device-test/v146-final/blockFace-1.4.6-debug.apk`）
  - 大小：**26,790,357 字节**
  - SHA-256：**`D4AE0AFAA7AA413175073D00A23DE034F981E9065BBD8AAA410B4E8FA222F977`**
  - `aapt2 dump badging`：`versionCode='13' versionName='1.4.6'`、`native-code: 'arm64-v8a'`，权限里没有 `INTERNET`
  - 构建/测试：`compileDebugKotlin` 通过；`testDebugUnitTest` **239/239 全过**（干净构建那次跑的是 238 个；之后补了一条布局 JSON 的轮廓字段兼容用例，整套重跑 239/239，测试代码不进包，APK 没变）；`lintDebug` **0 错误 30 警告**（基线 31，没有新增）
  - 这一轮按协调者的要求**没有**拷到 `D:\apk安装包`；包已经装在 V2232A 上
- 1.4.5 交付包（干净构建）：26,773,973 字节，SHA-256 `74331EFCEADB176A3243FB0B6568C6A848EFF09721B0A39072E593A4C5331D18`，`testDebugUnitTest` 226/226，`lintDebug` 0 错误 31 警告（没有拷到 `D:\apk安装包`）
- 历史交付包：1.4.4 `C07338561DFB3FCF7FC2111FE83638B659BA158C3969CF255055570E512669CB`（versionCode 11，194 测试）；1.4.3 `09BB084A3BE5F04CB3D899433231D27CA1255577AE676FFEB2F3004922BBA9AA`（versionCode 10，192 测试）；1.4.2 `8F1E50AC9C4C5D8161AF9A3AC78F6E186EC5379BA4EF729B4879CA935D4D22CB`（versionCode 9，185 测试）。记录保留在下面。

## 0. 1.4.6 更新（2026-12-24，遮挡形状改成脸部描点连成的多边形）

龙哥试完 1.4.5 后的反馈：「现在遮挡人脸比之前强，但是还是那个问题，就是遮挡的部分过多。我看了之前你的一些描点的范围，我觉得直接按照你描点的范围去遮挡就很好了，多的部分直接裁剪掉。」他看的是 `v145-design/contours.png` 里那圈 ML Kit `FaceContour.FACE` 的轮廓点。代码、真机验证和文档由同一个 worker 完成（前一个 worker 的 1.4.5 收尾见下一节）。

### 0.1 先说结论（给龙哥看）

1. **遮挡贴纸现在只露出脸部描点连成的多边形**：额头沿发际线、两颊贴着脸颊、下沿到下巴，不再有外面那圈圆角矩形。a.mp4 上贴纸面积占画面的中位数从 46.0% 降到 **34.1%**（小 26%）；贴纸像素 ÷ 脸轮廓面积从 1.31 降到 **0.93**。
2. **代价是会露出皮肤（龙哥拍板接受）**：ML Kit 的描点在额头两角、下颌两侧偏在皮肤里面，这两处各露出一条；下巴以下的脖子也露出来。按 1.4.3–1.4.5 的口径（脸框内的皮肤没盖住超过 4% 算露脸），a.mp4 的 249 帧里有 **106 帧算露脸**，露出像素合计 155 万、最差一帧 11.5%（1.4.5 是 0 帧、1,513 像素）。这是如实量出来的，不是回归。
3. **漏检缺口里（a.mp4 那段 1.1 秒完全没有检测）和实时检测卡住时，贴纸仍是 1.4.5 那个圆角矩形并按余量放大**，余量回落后大约一秒内逐点过渡回描点。协调者转达龙哥同意这样做：那里没有描点可用，要保住「缺口里不露脸」（第 96 帧在 1.4.6 仍是 0 像素露出）。
4. 旋转（手机横着、倒着拿）、漏帧修复、默认爱心眼笑脸、导出后回首页、导出取消留在编辑页、固定贴纸、前后摄、录后补画退路都在最终干净包上回归过（0.5）。检测耗时没有变化。

### 0.2 为什么会露、当时量了什么

- 把 a.mp4 的 65 次 ML Kit 描点叠到原片上逐点量（`v146/py/profile.py`）：描点在头顶正中、脸颊最宽处、下巴最低点是贴着皮肤的；**下颌两侧**偏在里面，90 分位 0.05–0.15 个脸高（最差 0.22），**额头两角** 0.03–0.05（最差 0.09）。所以照描点裁，这两处会露。
- 纯描点、均匀外扩 m（外接框 × (1 + 2m)）：m = 0 时正常帧 180/185 帧露脸；要在这个口径下做到 0 帧，m 得到 0.14（比 1.4.5 还大），面积中位 35.8%（1.4.5 同一口径 34.7%）——均匀外扩没有意义。
- 还做了另一条路（方案 A）：取脸框附近**肤色像素的凸包**当形状，描点偏里的地方被真实皮肤顶出去。离线把生产代码在 a.mp4 上重放 54 组（1 组真实 + 52 组丢帧扰动 + 1 组旧检测）露脸 0 帧；上真机试过两版：余量 1% 时贴纸面积中位 41.6%（比 1.4.5 小 9.6%），但脸框内露出 26,305 像素（1.4.5 是 1,524）；余量 2% 时 42.5%（小 7.6%）、2,627 像素。也就是在「不露脸」的约束下最多只能小 8%–10%。
- 两条路报给协调者（方案 A：守住 0 露脸、面积小 8%–10%；方案 B：纯描点、面积小约 26%、下颌和近侧脸颊露一条），**龙哥拍板选 B**：「露下颌线/近侧脸颊的一小条皮肤他接受，他认为这样更精准」。方案 A 的代码（肤色判定、凸包、裁剪范围）全部拆掉，最终包里没有。

### 0.3 改法

**轮廓的数据链路（新文件 `model/FaceOutline.kt`）**

- `DetectedFace.outline` → `FaceSample.outline` → `Sticker.outline`：`List<Float>`，u0,v0,u1,v1…，是 ML Kit 的轮廓点换到**脸框坐标**里的位置（原点是脸框中心，u 以脸框半宽为单位、v 以半高为单位，四条边在 ±0.5），顺序照 ML Kit 给的（第 0 个头顶正中、第 18 个下巴正中，从头顶起顺时针）。记在脸的坐标里，脸挪动、变大、转个角度，轮廓跟着脸框走。
- `MlKitFaceDetector.toDetected()`：正面检测和转 45° 重检的结果都先换回原来的画面，再把轮廓点摆正、减去脸框中心、除以脸框宽高（和框、倾角用同一组数，所以三者永远对得上）。没有轮廓点（ML Kit 退回 `boundingBox`）时轮廓是空的。
- `FaceTrack.sampleAt()`、`TrackPolisher.fillGaps()`：相邻两个采样点之间**逐点**线性插值（点的顺序固定，才是同一处皮肤对同一处皮肤；有一头没有轮廓，结果也为空）。
- 倾角被翻回来时（`rollAfter`：ML Kit 把倒着的脸当成正脸标了）轮廓也要翻：`FaceOutline.alignRoll()` → `flipped()` 把每个点绕脸框中心转 180°，**并且把序号挪半圈**——ML Kit 的「第 k 个点」物理上是第 k + 半圈个点，只取反不挪序号，和相邻正常检出的点逐点插值时额头会和下巴错配。`TrackPolisher.alignRolls()` 和 `LiveFaceSession.onDetected()` 都改走 `alignRoll()`。
- `AnalysisMapping.toViewport()` 没改：轮廓以脸框为单位，脸框换到 ViewPort 坐标之后它原样能用（`CameraViewModel` 把 `face.outline` 带过去）。
- `Sticker.outline` 是 `@Transient`（`FollowResolver` 解析出来才有，不存盘）；`FaceSample.outline` 有默认值空，旧文件照样读得出来。

**解析和绘制**

- `FollowResolver.resolve()` / `coverStickers()`：跟随贴纸的框就是脸框（宽 = 脸框宽 × (1 + 余量)，高同理；`Follow.COVER_WIDTH_SCALE` / `COVER_HEIGHT_SCALE` 已删），`faceShaped = true`，`outline = FaceOutline.towardUncertain(face.outline, StickerGeometry.uncertainShare(face.slack))`。
- `StickerGeometry.facePoints()` 把轮廓点按贴纸的框放大、放到框的中心上，**不转倾角**；`StickerRenderer` 先 `canvas.rotate(贴纸倾角)` 再 `clipPath(facePath())`，位图和形状一起转。贴纸层的选中框也沿着这条路径画。三个宿主（编辑页贴纸层、导出的 `AnimatedOverlay`、相机的 overlayCanvas）都是软件或普通 Canvas 上的 `clipPath`，同一个形状。
- 位图仍按框的 `FACE_BITMAP_SCALE = 1.6` 倍画（1.4.5 是 1.5）：「不确定」的圆角矩形的角离中心 1.40 个半框，圆底位图（可见圆半径是位图半边的 100/108）至少要 1.52 倍才盖得住；正常的帧贴纸是脸的轮廓，用不到这么大。所以默认爱心眼笑脸的五官比 1.4.5 大 6.7%。
- 「不确定」的形状（`FaceOutline.uncertain`）= 脸框 × 1.14 的圆角矩形（圆角是半宽、半高的 45%，每 10° 一个点），就是 1.4.5 的贴纸。余量到 `StickerGeometry.UNCERTAIN_SLACK = 0.15` 就完全是它，再小按比例靠近：每个点沿「中心到它自己」的方向往圆角矩形的边上走。没有轮廓（ML Kit 没给轮廓点）时也按它画。
- 命中：`StickerGeometry.hitTest()` 对遮挡贴纸改用 `FaceOutline.contains()`（射线法），框里、轮廓外面的地方点不中。跟随贴纸的拖动、缩放手势没变（仍然只平移、缩放，不旋转）。

### 0.4 量化对比（最终干净包，V2232A，Android 14）

**a.mp4 导出**（同一段视频、同一个黄色笑脸；1.4.5 用交付时的成片 `v145-final/final-a.mp4`，1.4.6 用 `v146-final/exports/a-smile.mp4`；各 249 帧，540×960；`v146-final/final-a-metrics.txt`、`final-a-extra.txt`）

| 指标 | 1.4.5 | 1.4.6 |
|---|---|---|
| **贴纸实际盖住的面积占画面：中位 / 90 分位 / 最大** | **46.0% / 71.5% / 88.8%** | **34.1% / 72.8% / 87.7%** |
| **贴纸像素 ÷ 脸轮廓面积（中位；脸轮廓 = 脸框附近肤色的凸包）** | **1.31** | **0.93**（10 分位 0.88） |
| 贴纸外接框占画面：中位 / 90 分位 / 最大 | 52.1% / 76.0% / 94.5% | 40.8% / 76.1% / 94.7% |
| 可见贴纸宽 / 高 ÷ 轮廓框里的皮肤宽 / 高（中位） | 1.23 / 1.20 | 1.04 / 1.01 |
| 脸轮廓口径露脸帧（>4% 且 ≥120 px@270×480） | 0 | **106** |
| 脸轮廓口径露出的皮肤像素合计（最差的一帧） | 1,513（1.24%，第 214 帧） | **1,551,910（11.48%，第 42 帧）** |
| 放宽框口径露脸帧（含下巴以下 5% 的脖子） | 0 | 141（最差 22.93%，第 145 帧） |
| 没有贴纸的帧 | 0 | 0 |

- 90 分位两边几乎一样，是因为缺口及其后约一秒的帧都按「不确定」的形状画（和 1.4.5 相同）：第 96 帧 330×875、露出 0 像素。
- 露出在哪里（帧差法 `cover_diff.py` 的规则，报警像素按位置分类，249 帧合计）：贴纸图案之内（笑线、眼睛的棕色和暗肤色重合，误报）36.7 万；**贴纸之外、脸框之内 122.6 万**（单帧最多 15,698）；下巴以下的脖子、领口 54.9 万；脸框外的两侧、上方（耳朵、太阳穴）104.0 万；画面别处 0.7 万。按成片看，露出最多的是**额头上沿**（发际线比描点的弧度平，两角各一条）、**下颌两侧**和**下巴以下**（`v146/view/exposed-v146b-a-smile.png` 是同一逻辑的测试包成片，最终包成片的分类数字见上）。
- 爱心眼笑脸（`a-love.mp4`）：面积中位 34.1%、90 分位 71.6%、最大 88.8%；贴纸 ÷ 脸轮廓 0.92；同一口径露脸 123 帧、最差 11.66%。
- 检测耗时没有变化：a.mp4 扫描 18.2 / 18.6 秒（1.4.5 是 18.5 / 16.7 秒），rot90 10.0 秒（10.0），rot180 11.9 秒（11.9 / 12.3）。1.4.6 的检测路径没有增加像素处理。

**旋转视频**（把 a.mp4 的画面侧转 90° / 倒置 180° 再缩到 960×540 / 540×960，模拟相机页锁竖屏时把手机转过去；导入 → 遮挡（笑脸）→ 扫描 → 导出；参考脸框取 1.4.5 探针在同一段视频上的检测；`v146-final/final-rot-metrics.txt`、`final-rot180-metrics.txt`）

| 视频 | 版本 | 露脸帧 | 露出像素合计（最差） | 贴纸面积占画面中位 | 没有贴纸的帧 |
|---|---|---|---|---|---|
| rot90 | 1.4.5 | 0 | 1,963（1.00%） | 50.5% | 0 |
| rot90 | **1.4.6** | 90 | 1,216,009（11.46%，第 145 帧） | **41.8%** | 0 |
| rot180 | 1.4.5 | 0 | 684（0.72%） | 45.9% | 0 |
| rot180 | **1.4.6** | 119 | 1,396,995（11.49%，第 145 帧） | **33.6%** | 0 |

轮廓多边形跟着脸转，位置对；露出比例和竖屏的 a.mp4 是同一量级（最差 11% 左右），都是额头两角、下颌两侧、下巴以下。

**相机实时（合成脸过生产链路）**：相机前没有人脸，用临时注入把一条真实轮廓（a.mp4 开头的 36 个描点）直接交给 `LiveFaceSession`，跳过 ML Kit；`AnalysisMapping`、`LiveFaceSession`、`coverStickers`、预览贴纸层、`OverlayEffect` 都是生产代码。时间轴：0–2.5 秒正着不动，2.5–5 秒原地转 25°，之后左右移动（周期 1.6 秒、幅度 0.16 个视口宽）并歪 15°。默认爱心眼笑脸，前后摄各录一段（`v146/device/cam2/`）：

| 阶段 | 后置（576 帧） | 前置（340 帧） |
|---|---|---|
| 正着不动 | 49 帧，期望的轮廓没盖住 0 像素 | 44 帧，0 像素 |
| 原地转 25° | 75 帧，每帧最多 22 像素（边缘抗锯齿） | 75 帧，最多 4 像素 |
| 左右移动、歪 15° | 452 帧，没盖住最多 3.35%（深 4 像素） | 221 帧，最多 3.30%（深 4–5 像素） |

移动段那几个像素是检测结果晚到造成的滞后，和 1.4.5 同一量级。两段都是 `liveCover=true`、`exact` 几乎等于分析帧数、`missing=0`、`failed=false`，成片保存正常。**这个注入只用于验证，最终包里没有**（`app/src/debug/` 里只剩 `ProbeActivity`，主代码里没有 `TmpFaces`）。

### 0.5 最终干净包回归（V2232A，Android 14）

- 版本 1.4.6 / versionCode 13，干净构建 `:app:clean :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`；APK 26,790,357 字节，SHA-256 `D4AE0AFAA7AA413175073D00A23DE034F981E9065BBD8AAA410B4E8FA222F977`，已装在手机上。
- **a.mp4 导入 → 遮挡人脸（笑脸 / 爱心眼笑脸）→ 扫描 `tracks=1, frames=83, framesWithFaces=69, bridged=1, bridgedMs=1100` → 导出 `animated=true, frames=249` → 回首页**；rot90、rot180 同样走通（`framesWithFaces=67 / 68`，导出 249 帧）。
- **相机、开着遮挡、镜头前没有人脸**：后置 `liveCover=true, analysis=55, withFaces=0, missing=154`、前置（切到前置再开遮挡）`front=true, liveCover=true, analysis=104, withFaces=0, missing=402`，都 `saved:`，没有崩溃（无人脸时 `missing` 等于总帧数）。
- **退路**：写 `live_effect_broken=true` 后进相机页是 `fallback=true`，开遮挡录 5.3 秒 → `cover fallback scan start` → 成片 `blockFace_20261224_123831.mp4`（5.34 秒、160 帧）保存成功，`cache/record`、`cache/export` 清空；之后把 `shared_prefs/camera.xml` 恢复成原来的空内容。
- **固定贴纸**：加红心 → 拖动 → 导出中点「取消」→ 没有 `export done`，仍在编辑页、贴纸还在（`v146-final/camera/fixed-cancelled.png`）；再点导出 → `export start … animated=false` → `export done: 1920x1080, frames=249` → 回首页。
- **手机清理**：这一轮在 `/sdcard/Movies/blockFace/` 生成 22 个录像，按名单逐个删掉；删之前 81 个原有文件、删之后还是这 81 个，一个没少。上一轮（1.4.5）留下的 `blockFace_20261224_02…06…` 没动，`files/tmp_synth.txt`（上一轮的）没动。

**开发中查出来并修掉的一个真 bug**：`StickerRenderer` 先 `canvas.rotate(倾角)` 再 `clipPath`，而一开始 `StickerGeometry.facePoints()` 返回的顶点已经按倾角转过了——**形状被转了两次**。a.mp4 里脸最多歪 22°，肉眼几乎看不出来；侧转 93° 的测试视频里形状翻了个个（最差一帧露出 43%），实时合成脸转 25° 的那一段也对不上。改成顶点不转、只由画布转之后，rot90 最差回到 11.46%，实时三个阶段都对上。教训写在 AGENTS.md 的「已知坑」里。

### 0.6 代价与已知限制

- **会露皮肤**（龙哥接受）：额头两角、下颌两侧各一条，下巴以下的脖子；按旧口径 a.mp4 一半的帧算露脸，最差 11.5%。转头时近一侧的脸颊也会露一条。别的脸型（下颌更窄的）露出会少一些，没有数据。
- 描点跟着 ML Kit 走：ML Kit 没给轮廓点时（别的机型、侧脸太狠）退回「不确定」的圆角矩形，比描点大一圈。
- 一条轨迹一开始就是倒着的（手机倒着拿时脸才进画面）：贴纸图案上下是反的（1.4.5 起就有），盖住的范围不受影响。
- 缺口及其后约一秒仍是 1.4.5 的大贴纸（见 0.1 第 3 条）。
- 上一轮记录的「取消扫描时回收位图的竞态」没有变化。

### 0.7 仍需龙哥真人验

1. **真人看效果**：额头两角、下颌两侧、下巴以下露出的这一条，是否真是他要的「更精准」；太紧的话可以把轮廓整体外扩 1%–2%（`FaceOutline` 里加一个常量，面积多 2%–4%），或者退回方案 A（肤色凸包，露脸 0 帧，面积只小 8%–10%）。
2. **相机页真人**（前后摄）：正脸、转头、快速移动、暗光。相机实时这条路径只用合成脸验了形状、位置、倾角和前后摄坐标，真人的检测稳定性、移动时的滞后没有验。
3. 用相机页录的真人视频再导入编辑页遮挡（画面里脸是侧的、倒的）。
4. 戴眼镜、刘海、胡子等非肤色物体压在脸的边缘：它们不在描点上，贴纸只盖到描点，眼镜腿、镜框外沿会露出来（1.4.5 每边多 7% 时是盖住的）。
5. 其它机型；Android 12L 及以下的前置镜像。

### 0.8 改动文件、测试、产物

- 主代码：`model/FaceOutline.kt`（新）、`model/FaceTrack.kt`（`FaceSample.outline`；`Follow` 去掉 `COVER_WIDTH_SCALE` / `COVER_HEIGHT_SCALE`）、`model/Sticker.kt`（`@Transient outline`）、`vision/FaceDetector.kt`（`DetectedFace.outline`）、`vision/MlKitFaceDetector.kt`（返回轮廓点）、`vision/TrackPolisher.kt`（缺口里逐点插值、`alignRolls` 连轮廓一起翻）、`vision/LiveFaceSession.kt`（带着轮廓、翻转）、`geometry/FollowResolver.kt`（框就是脸框；`shaped()`）、`geometry/StickerGeometry.kt`（`facePoints`、`faceContains`、`uncertainShare`、`UNCERTAIN_SLACK`；删 `FACE_CORNER`、`faceCornerRadii`）、`render/StickerRenderer.kt`（`facePath()`）、`ui/editor/StickerLayerView.kt`（选中框沿轮廓画）、`ui/camera/CameraViewModel.kt`（把 `face.outline` 交给 `DetectedFace`）；`app/build.gradle.kts`（`versionCode 13`、`versionName 1.4.6`）。`RollSearch.kt`、`VideoExporter.kt`、`EditorViewModel.kt`、`AnalysisMapping.kt`、两个 `AndroidManifest.xml` 都没动。
- 单测：`FaceOutlineTest`（新）、`TestOutlines.kt`（测试用的轮廓构造），`FollowResolverTest`、`StickerGeometryTest`、`FaceTrackTest`、`TrackPolisherTest`、`LiveFaceSessionTest`、`LayoutCodecTest`（轮廓字段的存盘和兼容）更新，合计 **239/239**（1.4.5 是 226）。
- 产物（不在工程里）：`C:\Users\NINGMEI\AppData\Roaming\orca\chat-scratch\33e1eea4192ffd97f820ee19a8047511\device-test\v146-final\`——`blockFace-1.4.6-debug.apk`、`exports\`（`a-smile.mp4`、`a-love.mp4`、`rot90-smile.mp4`、`rot180-smile.mp4` 及日志、截图）、`frames\`（`compare-{20,96,143,248}.png` 原片 / 1.4.5 / 1.4.6，`*-half.png`，`compare-all-quarter.png`）、`frames-rot\`（`compare-rot90.png`、`compare-rot180.png`）、`final-a-metrics.txt`、`final-a-extra.txt`、`final-a-love-extra.txt`、`final-rot-metrics.txt`、`final-rot180-metrics.txt`、`camera\`（无人脸前后摄、退路、固定贴纸的录像/截图/日志）、`phone-before\`（测试前后的手机文件清单、本轮生成的文件名单）。离线标定和脚本在 `…\chat-scratch\a975614f522c74f75074deeca8cca2e1\v146\`（`py\`、`view\`），实时合成脸的录像在 `…\v146\device\cam2\`。

## 0. 1.4.5 更新（2026-12-24，手机旋转不漏遮挡 + 遮挡贴脸）

龙哥试完 1.4.4 后提了两条：「手机旋转就漏遮挡」「遮挡范围还是太大」。代码和真机验证是前一个 worker 做的（最后一次改代码 06:08，06:10 干净构建后跑的真机回归），它没来得及写文档；这一节、最终干净构建和交付核对由接手的 worker 收尾。收尾时只改了 3 处和最终参数对不上的注释，重新干净构建出来的 APK 和 06:10 那个逐字节相同（SHA-256 一致），所以下面的真机结果就是交付包的结果。

### 0.1 先说结论（给龙哥看）

1. **旋转：修好了。** 手机横着、倒着拿的时候脸在画面里是侧的、倒的，现在也检得到、盖得住，贴纸跟着脸转。导入画面里脸是侧的、倒的视频也一样（比如用相机页录到一半把手机转过去）。
2. **遮挡范围：贴得更贴脸，但盖住的面积和 1.4.4 基本一样。** 贴纸超出脸轮廓的比例从每边 14%–18% 降到 7%，露出的皮肤像素少了 95%；可是同一段 a.mp4 上，贴纸实际盖住的面积占画面的中位数是 44.5% → 46.0%，并没有变小（0.4）。再往下调就会露出脸颊（1.10 倍时有 38 帧露出一条脸颊）。
3. **需要龙哥确认的一处外观变化：遮挡的形状从圆形改成了贴脸的圆角矩形，贴纸的眼睛和嘴也比以前大。** 这是前一个 worker 的设计决定，龙哥还没确认过。效果图见 0.5；不接受的话回退办法见 0.6。

### 0.2 根因（已核实）

- **旋转漏遮挡**：相机页锁竖屏（`CameraFragment.onAttach`），手机横过来、倒过来时画面不跟着转，脸在画面里就是转了 90°、180° 的。ML Kit 只认倾角大约 ±45° 以内的脸。真机探针把合成画面转到 14 个角度、各正面检一次（`v145/roll360.txt`）：倾斜 0–45° 的 24 个样本检出 23 个；60° 以上的 48 个样本只检出 4 个，其中倒着的那个（第 60 帧）轮廓点是按「脸朝上」标的，直接拿它贴会露 12%。1.4.4 每帧只正面检一次，检不到就没有轨迹，那一段完全没有贴纸。
- **遮挡为什么大**（四层叠在一起）：
  1. 检测框偏大：1.4.3/1.4.4 的检测框是脸轮廓的包围盒再左右各放宽 10%、上 10%、下 5%，贴纸再乘 1.08 / 1.14。
  2. 脸是歪的：a.mp4 检出的 69 个采样点里，脸的倾角中位 4.7°、90 分位 19°、最大 22°。水平的外接框要把歪着的脸装进去，只能更大。
  3. 圆盖不住额头的两个上角：脸是额头那一边平、下巴圆，圆要盖住两个上角就得比脸框大到 1.22–1.27 倍。
  4. 正常帧也被放大：离线扫描把真实检测点的大小取前后各 3 个里最大的（a.mp4 65 个真实点里 44 个的宽被放大 3% 以上，中位 6.8%、最多 25%）；实时录制从落后 50ms 起就按 0.8/秒加余量，而正常排队等检测结果的帧本来就落后几十毫秒，等于一卡就涨。

### 0.3 改法

**A. 多角度重试，并记下脸的倾角**（`vision/RollSearch.kt` 新、`MlKitFaceDetector.kt`、`FaceDetector.kt`、`model/FaceTrack.kt`）

- 正面检不到，就把画面依次转 45° 的整数倍再检，结果换回原来的画面，找到就停。8 个角度（`RollSearch.TURNS`），每帧按「离上一回找到的倾角」从近到远排：手机横着、倒着拿的时候第一个角度就命中，耗时和 1.4.4 的单次检测一样。
- 检出的脸离「在这个角度上正过来」还差 30° 以上（`REFINE_ABOVE_DEGREES`）时，换最近的 45° 复检一次：临界角度上检出的框偏大一圈、倾角差十来度。
- 画面里没有脸时省检测：刚丢（查全了也没有，连着不超过 3 回）隔一帧就查全；之后每查全一次，接着几帧只查一个角度。实时 1 帧，离线 3 帧（`FaceDetector.LOST_SHALLOW_RUN`）。只查一个角度的帧没找到也一定回到查全，不然脸换个角度回来就永远找不回来（开发中写错过一次：侧着录的视频后半段 4 秒没有贴纸，真机上复现过）。
- 脸的倾角 `FaceSample.roll`（顺时针度数，(-180, 180]，0 是头朝上）：ML Kit 的 36 个轮廓点顺序固定，第 0 个在头顶正中、第 18 个在下巴正中；头顶三个点和下巴四个点各自的中心连起来就是脸的上下轴。
- 检测框：轮廓点先按倾角摆正再取外接框，不再左右 / 上 / 下放宽。宽高是脸自己「左右 × 上下」两条轴上的尺寸；没有轮廓点时退回 ML Kit 的 `boundingBox`。
- 倒脸被标颠倒：ML Kit 对小一点、运动模糊的倒脸有时会直接检出，但轮廓点、眼睛、嘴按「脸朝上」标，倾角差 180°，只看这一帧分不出来。脸不会在两帧之间转 180°，所以 `LiveFaceSession`（和上一次检测隔不超过 `ROLL_CONTINUITY_MS = 1000`）和 `TrackPolisher.alignRolls`（和上一个点隔不超过 `MAX_GAP_MS`）拿上一回的倾角对照，差 90° 以上就翻回来（`Float.rollAfter`）。框的位置、大小不受影响。
- 贴纸跟着脸转：`FollowResolver.resolve()` / `coverStickers()` 给贴纸 `rotation = face.roll`；轨迹上两个点之间倾角走短弧（`lerpRoll`）。跟随贴纸仍然不跟手势旋转。

**B. 遮挡贴脸**（`Sticker.faceShaped`、`StickerGeometry`、`StickerRenderer`、`FollowResolver`、`TrackPolisher`、`LiveFaceSession`）

- **形状**：遮挡贴纸只露出一个「贴脸的圆角矩形」，贴纸的位置和宽高就是这块圆角矩形。圆角半径是半宽、半高的 45%（`StickerGeometry.FACE_CORNER`），四角相同、上下对称，倾角偶尔标颠倒 180° 时盖住的范围一模一样。位图按 1.5 倍（`FACE_BITMAP_SCALE`）画再裁：内置贴纸是直径 100 的圆（画布 108），圆要盖住圆角矩形的四个角至少得 1.33 倍。所以**眼睛和嘴比 1.4.4 大 1.5 倍**；用相册图当遮挡贴纸时，看到的是图片中间约三分之二被放大。
- **大小**：`Follow.COVER_WIDTH_SCALE` 1.08 → **1.14**，`COVER_HEIGHT_SCALE` 1.14 不变，`COVER_CENTER_DROP = 0`。检测框去掉了放宽量，所以可见范围从每边比脸轮廓宽 14%–18% 降到 7%。宽取 1.14 的依据是在原片 249 帧上逐帧量：1.10 倍有 38 帧露出一条脸颊（最差约 4% 脸面积），1.14 倍 5 帧（最差约 2%），1.18 倍 2 帧。
- **余量只在不确定的时候留**（`FaceSample.slack`，贴纸按 (1 + slack) 放大）：
  - 离线（`TrackPolisher`）：有检测的帧余量是 0，位置、大小就用检测到的；只挡「单个点比两边都小了 7% 以上」（`DIP_RATIO = 0.93`，`guardDips`），不再取前后各 3 个里最大的。缺口里补的点带余量 `(1 + 2 × gapMargin) × GAP_COVER_SCALE(1.22) − 1`，`smoothSlack` 让它向两边每个取样点衰减到 82%（`SLACK_DECAY_PER_SAMPLE`），缺口边界上不会一帧大、一帧小。原来的 `smoothReal`、`limitSizeChanges`、`REAL_SIZE_WINDOW`、`REAL_SIZE_CAP`、`SIZE_DECAY_PER_SAMPLE` 已删。
  - 实时（`LiveFaceSession.staleSlack`）：两部分取大的，余量最多加到 70%（`SLACK_MAX`）。① 脸在动：检测结果要晚几十毫秒才到，这段时间里脸能挪多远就留多少（`MOTION_SLACK_PER_FACE = 1`，按最近两次检测估的速度算）；② 卡住：离最近一次检测超过 `STALE_DELAY_MS = 150` 才算，之后预览 0.35/秒、录制中 1.5/秒（`RECORD_STALE_GROW_PER_SECOND`）。1.4.4 的 `KEEP_STALE_DELAY_MS = 50`、`KEEP_STALE_GROW_PER_SECOND = 0.8`、`KEEP_STALE_GROW_MAX = 1.5`、`MAX_STALE_GROW = 1.25` 已删。卡住到上限时贴纸是脸框的 1.14 × 1.7 ≈ 1.94 倍，和 1.4.4 卡住时的绝对大小一样（1.296 × 1.5）。
  - 轨迹结束后的停留（`FaceTrack.coverAt`）：还是停 1.5 秒，停留期间的放大改成加在余量上（最多 +125%），叠在最后一个点自己的余量上。

**C. 没改的**：相机页仍然锁竖屏（`CameraFragment` 和主 `AndroidManifest.xml` 没动；`app/src/debug/AndroidManifest.xml` 的改动只是把 1.4.5 调试期间的临时探针删掉）。相机的其它常量不变（`LIVE_EFFECT_QUEUE_DEPTH = 2` 等）。

### 0.4 量化对比

**a.mp4 导出**（同一段视频、同一个黄色笑脸贴纸；1.4.4 用交付时的成片 `v144-final/final-a-144.mp4`，1.4.5 用最终包导出的 `final-a.mp4`；各 249 帧，540×960；`v145-final/a-export-metrics.txt`）

| 指标 | 1.4.4 | 1.4.5 |
|---|---|---|
| 脸轮廓口径露脸帧（>4% 且 ≥120 px@270×480） | 0 | 0 |
| 脸轮廓口径露出的皮肤像素合计（最差的一帧） | 29,929（0.98%，第 209 帧） | 1,513（1.24%，第 214 帧） |
| 放宽框口径（1.4.3/1.4.4 报告里「露脸 0/0」的口径）露脸帧 / 露出像素合计 | 0 / 144,310 | 0 / 48,332 |
| 贴纸超出脸轮廓（中位）左 / 右 / 上 / 下 | 14% / 16% / 18% / 14% | 7% / 7% / 7% / 7% |
| 可见贴纸面积 ÷ 脸轮廓面积（中位；只算脸完整、贴纸没被画面切到的帧） | 1.58（5 帧） | 1.51（7 帧） |
| **贴纸实际盖住的面积占画面（中位，全部 249 帧）** | **44.5%** | **46.0%** |
| 没有贴纸的帧 | 0 | 0 |

怎么读这张表：

- 贴得更贴脸了：超出脸轮廓的比例从每边 14%–18% 降到 7%，露出的皮肤像素少了 95%。最差的一帧从 0.98% 变成 1.24%，离 4% 的判据还远。
- **面积没有变小**：全部帧里贴纸实际盖住的中位面积反而是 44.5% → 46.0%。1.4.4 可见的圆只占它外接框的 78.5%，1.4.5 的圆角矩形（圆角是半宽的 45%）占 95.7%：外接框每边从 15% 收到 7%，盖住的面积却大了一点（按公式正常的帧大约 +9%）；漏检缺口里的帧比 1.4.4 还宽 6%–7%（1.4.5 缺口帧是脸框的 (1 + 2 × gapMargin) × 1.39 倍，1.4.4 是 × 1.31）。第 20 帧外接框 526×639 → 506×589，第 143 帧 464×560 → 469×519，第 248 帧 413×542 → 404×510；缺口开头的第 96 帧 308×765 → 330×876。
- `export_eval.py` 的「外接框占画面」（中位 53.4% → 52.1%，最大 87.7% → 94.5%）和「宽高 ÷ 皮肤宽高」1.4.5 不能直接和 1.4.4 比：它量的是贴纸像素的水平外接框，贴纸跟着脸转了，倾角只有 5° 时外接框就比贴纸本身大 8% 左右。要看大小用「实际盖住的面积」那一行。
- 离线重放（`v145/eval-final.txt`）：54 组扫描（2 组真实 + 52 组非空扰动）过一遍最终的后处理，放宽框口径露脸 0 组 0 帧（最差 3.42%），脸轮廓口径 0 组 0 帧、露出 0 px。

**相机实时**（合成脸：把 a.mp4 当作相机画面送进分析流，检测结果是真的 ML Kit；stall 模式第 3–4 秒不给检测结果。「1.4.4 对照」是调试包里按 1.4.4 的规则同时算出来的贴纸，不是 1.4.4 的包。`v145-live/fin2-live-compare.txt`，fin2 轮 3 段共 729 帧）

| 指标 | 1.4.4 对照 | 1.4.5 |
|---|---|---|
| 脸露出 > 2% 的帧（全部） | 66（9.1%） | 76（10.4%） |
| 其中动作平缓的 0–3 秒（fin 轮，228 帧） | 2 | 2 |
| 其中快速移动、检测常丢的 3 秒以后（fin 轮，502 帧） | 65（12.9%） | 81（16.1%） |
| 可见贴纸面积 ÷ 脸框面积（中位 / 90 分位） | 1.23 / 2.07 | 1.20 / 1.81 |
| 没有贴纸的帧（`missing`） | — | 0 |

实时这边是取舍：贴纸小了一点（中位 −2%，卡顿时的大贴纸 90 分位 −13%），代价是快速移动加检测丢失的那几秒，脸露出 2% 以上的帧多了 1.3–3.2 个百分点；站着不动、慢慢走的时候两边一样。前一个 worker 试过把底从 1.14 加到 1.18 或 1.22（`fin-live-tradeoff.txt`）：露出只回到 10.0% / 9.6%，面积要到 1.29 / 1.38，还是换不回 1.4.4 对照的 9.2%（面积 1.25），所以保持了 1.14。

### 0.5 效果图

- `v145-design/cover-shape-mock.png`：设计时的对照，5 列依次是原片、1.4.4 的圆、收到 1.14 倍的圆（额头两角盖不住）、贴脸的圆角矩形、跟着脸转的圆角矩形。
- `v145-final/compare-{20,96,143,248}-half.png`（原片 / 1.4.4 / 1.4.5；`compare-all-quarter.png` 是四帧拼图）。第 20、143、248 帧是正常的帧：1.4.5 是一个略微歪着的圆角方块，宽度和 1.4.4 的圆差不多，上边比 1.4.4 低一点（露出更多头发），眼睛和嘴大 1.5 倍。第 96 帧在漏检缺口里，1.4.5 的贴纸比 1.4.4 大。
- 相机页预览（合成脸）：`v145-live/fin2-rot-rear-preview.png`（后置，脸在画面里是斜的，贴纸跟着转）、`fin2-move-front-preview.png`（前置）。

### 0.6 需要龙哥拍板

1. **遮挡形状：圆角矩形还是圆形。** 现在是圆角矩形（贴脸，每边超出 7%，眼睛和嘴大 1.5 倍）。如果要保持圆形：代码里没有开关，要改两处 `FollowResolver`（`resolve()`、`coverStickers()` 里的 `faceShaped = true` 改成 `false`，`StickerRenderer` 里原来的画法还在），并把 `Follow.COVER_WIDTH_SCALE / COVER_HEIGHT_SCALE` 从 1.14 提到约 1.22–1.27（检测框已经不含放宽量，圆要盖住额头两角至少要这么大），缺口帧的 `TrackPolisher.GAP_COVER_SCALE` 相应调回约 1.25；`FollowResolverTest`（5 处）、`StickerGeometryTest`（4 处）里用到 `faceShaped` 的地方要跟着改。改完的圆和 1.4.4 看到的大小差不多，只多了「跟着脸转」和新的余量规则。
2. **如果还是觉得大**：正常的帧 1.14 再往下调就会露出脸颊。能动的只有漏检缺口里的余量：`TrackPolisher.GAP_COVER_SCALE` 从 1.22 降到约 1.17，缺口帧就和 1.4.4 一样大；要重跑离线 54 组重放确认不露脸。

### 0.7 真机验证（V2232A，Android 14）

**最终干净包**（06:10 的构建，和交付包逐字节相同）

- a.mp4：导入 → 遮挡人脸（黄色笑脸）→ 扫描 `tracks=1, frames=83, framesWithFaces=69, bridged=1, bridgedMs=1100, elapsed=18549ms` → 导出 `animated=true, frames=249` → 回首页。`final-a.mp4` 10,362,852 字节，指标见 0.4。
- 脸侧转 90°、倒置 180°（把 a.mp4 的画面转过去再缩到 960×540 / 540×960，模拟相机页锁竖屏时把手机转过去）：`fin-rot90.mp4`、`fin-rot180.mp4`。扫描都是 `tracks=1, frames=83, framesWithFaces=67 / 68, bridged=1`，导出 249 帧；转回竖屏后按同一套口径评估，249 帧都有贴纸，脸轮廓口径露脸 0 帧（最差 0.81% / 1.11%）。1.4.4 只正面检一次，探针里倾斜 60° 以上的样本 48 个里 44 个检不到。这两个成片和早先评估过的 `rot\rot90-smile.mp4`、`rot\rot180-smile.mp4`（`rot\rot-metrics.txt`）逐帧解码结果相同。
- 相机页（镜头前没有人脸，只验链路）：后置、前置开着遮挡各录一段，`liveCover=true`、`missing=103 / 131`（无人脸时等于总帧数）、`saved:`，没有崩溃；不开遮挡录制 `live effect is running`；强制走录后补画（`live_effect_broken`）开着遮挡录 3.7 秒 → 扫描 `tracks=0` → `export done: frames=109` → `saved:`。
- 固定贴纸回归：加一个红心（固定贴纸）→ 导出中点「取消」→ 没有 `export done`，停留在编辑页，贴纸还在（`fixed-cancel-pair.png`）。

**相机实时遮挡**（合成脸，临时注入的调试包，验完已拆掉并干净重编；注入点只替换相机画面、按需压住检测结果，跟脸、算余量、画贴纸走的都是生产代码。fin2 轮之后实时这条路径的代码没再动过，只改了离线扫描省检测的参数）

- 平移 / 卡顿（fin2 轮）：后置 move `analysis=132, withFaces=121, exact=78, fallback=203, missing=0, grown=204, maxSlack=0.7, detectAvgMs=69`；后置 stall `155, 120, 107, 176, 0, 200, 0.7, 58`；前置 move `146, 135, 67, 239, 0, 233, 0.7, 67`。对比见 0.4。
- 旋转（合成脸在画面里转）：后置 `analysis=222, withFaces=222, missing=0, maxSlack=0.059`（fin2 轮），前置 `384, 384, 0, 0.133`（fin 轮）。每帧都检到脸。
- **最终干净包上的相机测试都是无脸场景**，有脸的实时遮挡只在注入包上用合成脸验过。

### 0.8 代价与已知限制

- 画面里没有脸时分析变慢：最终包实测 `detectAvgMs` 后置 106、前置 123（1.4.4 是 21–23），因为要把多个角度查一遍。有脸并且上一帧也检到时第一个角度就命中，耗时和以前一样。脸重新入画最多晚一两帧找到。
- 离线扫描变慢：a.mp4 扫描 18.5 秒（1.4.4 的记录是 13.8 秒）；3.7 秒的无脸录像扫了 11.8 秒（37 个采样点）。没有脸的段落每查全一次（8 个角度）接着 3 帧只查一个角度。
- 快速移动加检测丢失时露脸比 1.4.4 略多（0.4 的实时表）。
- 一条轨迹一开始就是倒着的（比如手机倒着拿时脸才进画面）：没有上一回的倾角可以对照，贴纸图案的上下会一直是反的；盖住的范围不受影响。
- 扫描中途离开页面时回收位图的竞态（1.4.3 起就有，1.4.5 多了一处，没改）：`RetrieverFrameSource` 在 `onFrame` 返回或抛出之后 `recycle()` 帧位图，1.4.5 的 `MlKitFaceDetector.detectTurned` 同样在 `finally` 里回收转过角度的临时位图；ML Kit 的 `InputImage.fromBitmap` 不拷贝像素（vision-common 17.2.0 的字节码看过，只存引用），协程被取消时它可能还在读。只在「扫描中途离开页面、并且恰好停在转角度重检的那一拍」才会碰到，没有复现过。

### 0.9 仍需龙哥真人验

1. **相机页真人旋转手机**（前后摄）：横着拿、倒着拿、录到一半转过去再转回来。合成脸只验了逻辑和坐标，真人侧着、倒着时的检出率和倾角稳不稳没有验过。
2. 快速转头、暗光、逆光、多人同框：实时遮挡在快速移动段的露出比 1.4.4 略多（0.4），真人体感要龙哥判断。
3. 用相机页录的真人视频再导入编辑页遮挡（画面里脸是侧的）。
4. 其它机型；Android 12L 及以下的前置镜像。
5. 长视频扫描的等待时间（没脸的段落变慢）。

### 0.10 改动文件、测试、产物

- 主代码：`vision/RollSearch.kt`（新）、`vision/MlKitFaceDetector.kt`、`vision/FaceDetector.kt`、`vision/TrackPolisher.kt`、`vision/LiveFaceSession.kt`、`model/FaceTrack.kt`、`model/Sticker.kt`、`geometry/FollowResolver.kt`、`geometry/StickerGeometry.kt`、`geometry/AnalysisMapping.kt`（`toViewport` 多带一个 `roll`）、`render/StickerRenderer.kt`、`ui/camera/CameraViewModel.kt`（`live cover stats` 多了 `grown`、`maxSlack`）；`app/build.gradle.kts`（`versionCode 12`、`versionName 1.4.5`）。`EditorViewModel.kt`、`VideoExporter.kt` 在 1.4.5 期间只加过临时日志，已清掉。
- 单测：`RollSearchTest`（新，10 个）及 `FollowResolverTest`、`StickerGeometryTest`、`FaceTrackTest`、`TrackPolisherTest`、`LiveFaceSessionTest`、`AnalysisMappingTest` 的更新，合计 **226/226**（1.4.4 是 194）。
- 调试期间注入的临时代码（合成脸注入 `TmpSynth`、1.4.4 对照 `TmpLegacy`、探针 `TmpProbeActivity`、重放测试 `TmpReplayTest`、临时日志）已全部拆掉；`app/src/debug/` 里只剩 `ProbeActivity`。
- JSON：轨迹的点多了 `"roll"`、`"slack"`，贴纸多了 `"faceShaped"`，都有默认值，旧文件照样读得出来。
- 产物（不在工程里）：`C:\Users\NINGMEI\AppData\Roaming\orca\chat-scratch\33e1eea4192ffd97f820ee19a8047511\device-test\` 下的 `v145-final\`（最终包：`final-a.mp4`、`final-a-metrics.txt`、`a-export-metrics.txt`、`a-tightness.txt`、`fin-rot90*`、`fin-rot180*`、`compare-*.png`、`rot\rot-metrics.txt`、`camera\`）、`v145-live\`（实时合成：`fin2-*`、`fin-*` 的录像、预览截图、日志，`fin2-live-compare.txt`、`fin2-live-eval.txt`、`fin-live-tradeoff.txt`、`fin-live-motion-slack.txt`）、`v145-design\`（`cover-shape-mock.png`、`contours.png`）；脚本和离线重放在 `…\chat-scratch\75595e2cc3afd2dc0c4f8d6ebb82abba\v145\`（`py\`、`bin\`、`eval-final.txt`、`roll360.txt`、`replay-in\`、`replay-out\`、`replay-rot\`）。

## 0. 1.4.4 更新（2026-12-23，实时录制漏帧排查与修复）

龙哥反馈：1.4.3-livefix（`09BB084A…9AA`）比之前好很多，但实时录制仍会出现漏帧。

### 0.1 真实录像排查情况（如实说明）

- 本任务期间**手机上找不到 22:44 之后的新录制视频**：`Movies/blockFace` 最新仍是 `blockFace_20261223_135633.mp4`（13:56，旧贴纸测试录像）；MediaStore 视频查询最新是 `/sdcard/sr.mp4`（16:22，2.06s 屏幕录制，1080×2400），`find /sdcard -iname "*.mp4" -mmin -120/-60` 无结果；`logcat -d -s BLOCK_FACE` 只有 22:41 的导出测试日志。证据在 `device-test/v144-final/user-video-search.txt` / `user-video-search-note.txt`。没有删除/修改任何手机原有文件（10:59–13:56 的旧录像都保留）。
- 因此真实录像的逐帧统计（哪段视频哪几帧、当时贴纸与脸差多少）无法给出；下面用**真机日志时序 + 源码核实 + 合成脸复现**定位和量化，并列出需要龙哥用新录像复核的项。

### 0.2 根因（已核实）与本次改法

- **队列满不会跳过绘制**：CameraX 1.7.0 `SurfaceProcessorImpl` 字节码确认 `queueDepth=2` 有 2 个纹理槽，队列满时旧帧在 `onFrameAvailable` 里 `drawFrameAndMarkEmpty → drawOverlay(旧时间戳)` 仍会调监听器并输出；分析线程随后 `drawFrameAsync(时间戳)` 若该帧已自动放行返回 2，不再重复画。1.4.3 修掉的空白帧根因是 `HOLD_MS=800` 把唯一轨迹过期，已由 `keepTracks` 覆盖。
- **片头等待 700ms 不够（1.4.4 主要修复）**：真机日志 `bind → live face analysis` 首帧 0.669–0.912s，第一帧 ML Kit 初始化/检测还要约 0.3s（如 23:13 最终包：bind 12.905 → 首帧分析日志 13.579 → 首帧检测完成 13.903）。1.4.3 的 `START_WAIT_FOR_FACE_MS=700` 只等 `hasLiveTrack`，用户开遮挡后马上点录制时会在首帧检测结果回来前超时开始录，片头约 0.2–0.3s（6–9 帧）没有贴纸。1.4.4 改为最多等 `1500ms`，并且只要「有脸」**或**「第一帧分析处理完（`analysisDone>=1`）」就立刻开始，不再死等无人脸场景满 1.5s。
- **漏检变长后安全余量不足**：1.4.3 录制期间预测最多外推 300ms 后冻结，停留放大只到 1.25 倍；检测连续漏掉几百毫秒且脸在移动时贴纸还在但盖不住脸边缘。1.4.4 加录制专用安全余量：`age ≤ 50ms` 不加（避免正常排队帧大小抖动），超过后按 0.8/s 额外放大，封顶 1.5 倍；预测窗口仍 300ms（试过 400ms，正弦折返场景误差中位 0.678→0.806 个脸框宽，已回退）。
- **更深队列不可行（实测）**：同场景 q2 输出 173 帧/5.77s（30fps，1.7MB）；q4 只有 113 帧/5.77s（19.6fps，1.27MB）；q3 只有约 121 帧、文件 17MB 且解码异常（129 次 draw）。V2232A 上 `queueDepth` 必须保持 2，不能靠加深队列等检测结果。
- 未改实时检测器配置：仍用 1.4.3 的 `CONTOUR_MODE_ALL` + 640×480 分析流；没有真实人脸视频无法可靠比较轮廓模式与原始框的 fps/漏检，且原始框偏大偏一侧会破坏 1.4.3 的贴脸尺寸，不贸然切换。

### 0.3 合成验证指标（临时注入，已移除并干净重编）

场景：分析线程每帧 55ms（模拟真实检测耗时），合成脸 `cx=.5+.22sin(2πt/2.4)`、`cy=.4+.08sin(2πt/1.8)`（最大约 2.9 个脸宽/秒），录制开始 1.2s 后卡 1000ms；开遮挡后 120ms 就点录制；`queueDepth=2`。
- 1.4.3-livefix 对照（此前的快速正弦 1000ms 卡顿）：`missing=7`，第 60–66 帧空白（`v143-livefix/before-blank-56.png`）。
- 1.4.4：`missing=0`、184 帧全程有贴纸；片头等待到首帧分析结果后开始录制，首帧 `n=1`；非卡顿段中心误差中位 0.014 / 90 分位 0.033 个脸框宽（最大 0.050，小于皮肤轮廓余量 0.12）；1000ms 卡顿段仍有 24 帧（>2% 单边）超出脸轮廓——0–300ms 2 帧、300–600ms 9 帧、600–1000ms 12 帧、恢复后 1 帧；相比不加 50ms 死区的版本 25 帧（0–300ms 4 帧）。极端 1 秒完全检测不到 + 持续快速移动仍有露出，属实时检测上限（见 0.5）。
- 最终包无脸录制（压测 gate）：bind 23:13:12.905 → 首帧分析 13.579 → record start 13.918（等首帧检测完成才开录）→ `analysis=94, withFaces=0, exact=92, fallback=0, missing=92, detectAvgMs=21, failed=false`，saved 无崩溃（无人脸时 missing=总帧数属预期）。`v144-final/final-noface-logcat.txt`。
- 单测新增/更新：`LiveFaceSessionTest`（录制长缺失安全放大到 1.5、50ms 死区、原有 keepTracks/速度预测/大跳复用）+ `CameraCoverDefaultTest`（默认爱心眼贴纸、片头等待 1500ms），共 **194/194** 通过；`lintDebug` 0 错误 31 警告。

### 0.4 最终干净包回归（1.4.4）

- 版本 1.4.4 / versionCode 11，干净构建 `:app:clean :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`；APK 26,757,589 字节，SHA-256 `C07338561DFB3FCF7FC2111FE83638B659BA158C3969CF255055570E512669CB`。
- a.mp4 导入→遮挡人脸（笑脸）→扫描 `tracks=1, framesWithFaces=65, bridged=1`→导出 `animated=true, frames=249`→自动回首页；`final-a-144.mp4` 10,714,043 字节；脸轮廓口径露脸 **0 帧**（轮廓框最差 3.87% 第 126 帧、内切椭圆 3.41%），帧差内切椭圆真露肤 0 px；导出可见贴纸尺寸/整屏指标与 1.4.3 相同（`v143-final/a-metrics.txt`、`metrics-v144.txt`）。
- 固定贴纸、导出取消、退后补画、默认爱心眼贴纸等路径本次未改代码（沿用 1.4.3 的真机验证记录）；最终包无脸实时遮挡可正常保存。
- 证据目录 `device-test/v144-final/`：`v144-metrics.txt`、`user-video-search*.txt`、`live144-q2-delay50.txt`（最终 1.4.4 合成）、`live144-q2-gate.txt`、`live144-q2-p400.txt`、`live144-q3-gate.txt`、`live144-q4-gate.txt`、`q2.mp4` / `q4.mp4`、`final-a-144.mp4`、`metrics-v144.txt`、`final-noface-logcat.txt`；1.4.3 的对照录像/抽帧在 `v143-livefix/`。

### 0.5 不可避免的漏帧与兜底方案（待决定，未默认启用）

- 原理上无法提前知道的：录制开始后才从画面外突然出现的脸，出现后的前 1–3 帧（检测器至少要看一帧并返回，30–150ms）；检测器在暗光/严重运动模糊/遮挡下长时间（>300ms）完全返回空且脸同时大幅快速移动时，预测冻结 + 放大到 1.5 倍只能兜住中等位移；贴近镜头/极端侧脸超出 ML Kit 能力时同理。合成里 1 秒检测完全中断 + 2.9 脸宽/秒持续移动，`missing=0` 但轮廓露出 24 帧。
- 兜底方案（若要「成片绝对不漏」，需龙哥/协调者拍板）：遮挡开着时**不再实时烧进成片**，改成录原视频到缓存，停止后自动跑离线 `VideoScanner` + `VideoExporter` 补画（就是现有退路路径）。可行性复用现有代码，但 8.3s 的 a.mp4 离线扫描约 13.8s、导出约 2s，后续按录制时长线性增长（60s 会更久）；失去「停止即得」，且需要处理取消/失败/后台中断；或者做双路录制（同时保留无贴纸原件）成本更高。本次**没有**默认改成录后处理。
- 若保留实时录制：建议龙哥用新录像（放到 `Movies/blockFace`）再复测，重点看片头是否不再空白、漏检时贴纸是否至少还在并在 0.3 秒后略放大、快速转头/暗光下是否仍有边缘露出；真实录像可用 `v144-final` 的统计口径逐帧复核。

龙哥要求把遮挡贴纸再收紧到贴合真实脸部皮肤轮廓，去掉 1.4.2 为下巴/脖子留的额外高度，同时缺口不再把贴纸撑满整屏。1.4.3 的核心改动是把 ML Kit 检测框从原始 `boundingBox` 换成脸轮廓点包围盒，并重新校准宽高系数。

### 0.1 根因与改法

- **检测框偏大且转头时偏一侧**：ML Kit 原始 `boundingBox` 在 a.mp4 上比真实皮肤轮廓宽约 1.46 倍，转头时位置偏一侧；1.4.2 的 1.20/1.32 系数是在这个大框上再放大。
- **`MlKitFaceDetector`**：打开 `FaceDetectorOptions.CONTOUR_MODE_ALL`（关键点保持关闭，避免额外耗时），取 `FaceContour.FACE` 点的包围盒，左右各放宽 10%、顶部放宽 10%、底部放宽 5% 作为检测框；没有轮廓点时退回原始 `boundingBox`。离线扫描和相机实时共用这一条路径。a.mp4 上轮廓模式检出 65 张脸（旧模式约 62 张），扫描耗时 14.3s（旧约 13.0s，硬件差异内）。放宽后的检测框中位约为皮肤宽的 1.17 倍、高的 1.01 倍，中心对齐。
- **`Follow` 系数**：`COVER_WIDTH_SCALE = 1.08`、`COVER_HEIGHT_SCALE = 1.14`、`COVER_CENTER_DROP = 0.0`（1.4.2 为 1.20/1.32/0.06）。公式不变：跟随贴纸宽 = 检测框宽 × 1.08、高 = 检测框高 × 1.14，不再按位图宽高比/画面宽高比；去掉下巴/脖子专用下移，顶部只留轮廓框外 10% 的检测垫边。
- **`TrackPolisher`**：
  - 去掉真实检测点的 ±200ms 中心平均（快速转头时平滑会滞后，收紧后直接露脸）；真实帧中心直接用检测值，大小仍取前后各 3 个真实点最大并封顶 1.25 倍。
  - 缺口位置：横向线性插值，纵向用两端相邻检测速度做三次 Hermite 插值；大小两头线性插值再乘 `1 + 2 × gapMargin`。
  - 新 `gapMargin`：`min(1.0, 0.05 + 1.2×jump + 0.115×max(0, speed−1.8) + 0.3×max(0, gapSec−1.0))`，`jump` 为两头中心位移/脸尺寸，`speed` 为两端相邻检测移动速度（脸大小/秒，300ms 窗口内取最大）。短而稳的缺口只放大 10%–20%，快速甩头或超过 1 秒的长缺口才明显放大（上限 3 倍）。
- **结束停留/在线停留**：`FaceTrack.HOLD_AFTER_END_MS = 1500` 不变，`HOLD_GROW_PER_SECOND` 0.5→0.35、`HOLD_GROW_MAX` 1.4→1.25；`LiveFaceSession.HOLD_MS` 1000→800（只用于普通预览；录制期间 `keepTracks` 不设上限，见 0.4），停留放大引用同一组 0.35/1.25。
- 测试：`FollowResolverTest`、`FaceTrackTest`、`LiveFaceSessionTest`、`TrackPolisherTest` 更新并新增用例，加上实时漏贴修复/默认贴纸测试共 **192** 个用例全过（原 186 + 新增 6）。

### 0.2 离线重放与真机导出指标

- **离线重放**（检测框用新轮廓模式扫描结果 `v143-contour2-log`，脸参考区域为原片皮肤落在放宽轮廓框内的像素；判据 >4% 且 ≥120 px）：15 组有效真实扫描 + 52 组非空扰动（57 组名义中 `perturb-011/031/032/036/043` 原始文件为空）= **67 组扫描、露脸 0 组 0 帧、总未遮 1,551,023 px、最差 3.7%**，跳过无贴纸帧 18。对比试算：`1.05/1.12` 会 32 组 139 帧露脸（最差 4.6%），`1.02/1.10` 会 42 组 260 帧（5.66%），`1.00/1.08` 会 48 组 461 帧（6.73%），所以 1.08/1.14 是维持离线 0/0 的最小一档。`v143-final/offline-metrics.txt`。
- **a.mp4 干净包真机导出**（`v143-final/final-a.mp4`，10,714,043 字节，SHA-256 `ec5b0979426df0bb409e9fc4735154a8cced1a48820d86f8ce1b03b8d48f59bc`，249 帧）：
  - 旧 `cover.py --sticker yellow` 全肤色口径：无贴纸 0 帧；报「脸露出」30 帧（150–168、201–205、211–216，最差第 159 帧 12%）——逐帧看全在下颌以下的脖子/领口，阈值把脖子算进了「脸」。1.4.3 明确只保脸轮廓、脖子不特意遮，这是预期取舍。
  - **脸轮廓口径**（`FaceContour.FACE` 检测框去掉放宽量后的装箱区域）：判据 >4% 且 ≥120 px 时 **0 帧**，最差 3.87%（第 126 帧 604/15594 px）；轮廓内切椭圆口径 **0 帧**，最差 3.41%（第 126 帧 493/14469 px）。
  - **帧差法分类**（`cover_diff.py` 报 112 帧未变肤色，共 184,015 px）：52,613 px 是贴纸自带的棕眼睛/笑线 `#4E342E` 与原片暗肤色重合造成的误报；真实未遮 120,552 px 中在轮廓内切椭圆内 **0 px**、伸入轮廓框四角（下颌/脖子边缘）11,253 px、轮廓框外（脖子/领口）109,299 px。没有脸轮廓上的成片露肤。
  - **可见贴纸规模**（270×480 分析，贴纸黄色+棕五官填充）：bbox 面积中位/90 分位/最大 **54.4% / 75.6% / 87.0%**，≥90% **0 帧**，≥70% 38 帧，整屏 0 帧（1.4.2 为 70.6%/100%/100%，≥90% 72 帧、整屏 66 帧）；贴纸本身填充面积中位 43.2%、90 分位 66.1%、最大 75.9%（≥90% 0 帧）。
  - 可见椭圆相对轮廓：未贴边脸帧上宽/轮廓宽中位 1.22（10 分位 1.08）、高/轮廓高中位 1.28（10 分位 1.01）；可见填充面积/轮廓框面积中位 1.25。注：这里的「轮廓」是皮肤像素在轮廓框内的实际范围（不含头发/眼镜/嘴唇暗区），比例天然略大于 1；再收紧会破坏离线 0/0。
  - 抽帧（缩略图宽高）：第 20 帧 266×325（面积 66.7%）、第 96 帧 152×398（46.7%，不再整屏）、第 143 帧 230×277（49.2%）、第 248 帧 204×277（43.6%）；1.4.2 第 96 帧是 270×480 整屏。
  - 三栏对比图（原片 / 1.4.2 / 1.4.3）：`v143-final/frames/compare-{20,96,143,248}.png`，半尺寸 `compare-*-half.png`，单帧 `src-*.png` / `v142-*.png` / `v143-*.png`。
- 指标表：`v143-final/a-metrics.txt`、`metrics-v143.txt`、`metrics-final-v143.csv`、`cover-final.txt`、`diff-final.txt`。

### 0.3 真机验证（V2232A，Android 14，最终干净包）

- **a.mp4 编辑页导出**：导入→遮挡人脸→选黄色笑脸→扫描 `tracks=1, framesWithFaces=65, bridged=1, maxBridgedMs=1100`→导出 `export start: animated=true`、`export done: 1920x1080, frames=249`→自动回首页（`v143-07-after-export.png`）。
- **相机合成已知脸（临时注入调试包，验完已还原并干净重编，最终包不含注入）**：注入视口归一化 `cx=0.25, cy=0.35, w=0.25, h=0.2`：
  - 后置预览马赛克 bbox `[147,524]–[421,936]`、大小 **275×413**、中心 `(284,730)`（预测 275.1×413.1、中心 284.75/730.2）；后置成片 `synth-rear.mp4` 抽帧 bbox `[124,453]–[415,890]`、**292×438**、中心 `(269.5,671.5)`（预测 291.6×437.8、中心 270/672），`live cover stats: analysis=79, withFaces=79, exact=70, fallback=42, failed=false`。
  - 前置预览同样 **275×413**、中心 `(284,730)`（`mirrorX=false`, `front=true`, `analysis rotation=270`）；前置成片 `synth-front.mp4` 抽帧 bbox `[126,454]–[415,889]`、中心 `(270.5,671.5)`、大小约 290×436（边缘压缩容差 1–2 px），`live cover stats: analysis=61, withFaces=61, exact=46, fallback=40, failed=false`。前后摄均不崩。详见 `v143-final/synth-camera.txt`。
- **无脸实时遮挡**：最终包后置开遮挡无人脸，录制 2.4 秒：`analysis=85, withFaces=0, exact=82, fallback=0`，`saved: content://...`，无崩溃（`v143-noface-*.png`）。
- **退路（`live_effect_broken=true`）**：进相机页 `fallback=true`、`bound: liveEffect=false, liveCover=false, fallback=true`；开遮挡录 2.4 秒→`cover fallback scan start`→`face scan done: tracks=0, framesWithFaces=0`→`export start animated=false`→`export done: 1920x1080, frames=68`→`saved:`，无崩溃（`v143-fallback-*.png`）。
- **固定贴纸/导出回归**：编辑页添加红心（固定贴纸）→导出 `export start animated=false`→`export done: 1920x1080, frames=249`→自动回首页；60 秒视频导出中点「取消」→无 `export done`、无新文件、停留在编辑页且贴纸仍在（`v143-cancel2-after.png`、`v143-fixed-05-after-export.png`）。
- **仍需龙哥真人验的**：
  1. 相机实时遮挡真人（前后摄，正脸/侧脸/快速转头/靠近远离/多人/逆光/暗光/发热）：本机镜头前无人脸，合成脸只验证了坐标、宽高、预测/保持链路和回退不崩；新轮廓模式在真实相机流上的检测稳定性和录制期间 `keepTracks` + 速度外推（最大 300ms）+ 0.35/s、封顶 1.25 的停留余量需真人确认。
  2. 真人视频导出观感：1.4.3 只保脸轮廓、下巴以下脖子会露出，请确认这是龙哥要的效果；若某类脸/发型觉得两侧或额头太紧，微调 `COVER_WIDTH_SCALE/COVER_HEIGHT_SCALE` 或轮廓垫边比例（`CONTOUR_SIDE_PADDING/TOP_PADDING/BOTTOM_PADDING`），但离线 0/0 需要重跑确认。
  3. 其他机型：只在 vivo V2232A（Android 14）验证了 ML Kit 轮廓模式；别的机型若无轮廓点会退回旧检测框，贴合会回到偏大状态。
  4. 录制中检测失败再转录后补画的真人场景、Android 9 及以下文件路径（沿用 1.4.0–1.4.2 未验清单）。
- 1.4.3 主要产物（`device-test/v143-final/`）：`final-a.mp4`、`cover-final.txt`、`cover-final-per-frame.csv`、`diff-final.txt`、`diff-final-diff.csv`、`a-metrics.txt`、`metrics-v143.txt`、`metrics-final-v143.csv`、`offline-metrics.txt`、`synth-camera.txt`、`frames/compare-{20,96,143,248}.png`、`synth-rear.mp4` / `synth-front.mp4` 及 `synth-*-15.png`、`v143-synth-*-preview.png`、`v143-noface-*.png`、`v143-fallback-*.png`、`v143-fixed-05-after-export.png`、`v143-cancel2-after.png`；实时漏贴修复的合成对比在 `device-test/v143-livefix/`（见 0.4）。

### 0.4 补充（实时录制漏贴修复 + 默认贴纸换爱心眼笑脸）

协调者转达龙哥两条补充：① 实时录制仍会出现漏贴（某些帧没贴纸/贴纸没跟上、脸露出来）；② 相机实时遮挡默认贴纸不要马赛克，换好看的内置贴纸，换贴纸里仍可选马赛克/其它内置/相册图。

**漏贴根因（源码 + 合成复现）**
- 查了 CameraX 1.7.0 `camera-effects` 的 `SurfaceProcessorImpl` / `TextureFrameBuffer` / `GlRenderer` 字节码：`queueDepth = 2` 时纹理缓冲有 2 个槽；队列满时最旧帧在 `onFrameAvailable` 里走 `drawFrameAndMarkEmpty()` → `drawOverlay(旧帧时间戳)` 再输出，**自动放行的帧仍会调 `onDraw` 监听器，不会跳过绘制**；分析线程随后 `drawFrameAsync(时间戳)` 若该帧已自动放行则返回 2，不会再画一次，但那一帧已经用当时的实时状态画过了。所以「队列满自动放行导致没有贴纸」不成立。
- 真正根因是 `LiveFaceSession` 的 800ms `HOLD_MS` 过期 + 录制时没有让轨迹保活：检测一旦卡顿/连续漏检超过 800ms（1.4.3 还把停留从 1000 收紧到 800、放大从 0.5/1.4 收紧到 0.35/1.25），唯一轨迹被 `removeAll` 删掉，之后所有录制帧 `facesForFrame()` 返回空 → `drawOverlay` 清掉画布不画任何贴纸，直到下一次检测成功。另外检测结果没回来时只停在上次位置不预测，快速移动时会滞后；首次检测结果回来前（启用遮挡后马上点录制）片头也可能没有轨道。
- 合成复现（临时注入，验完已还原并干净重编）：固定轨道注入会移动的合成脸（`w=.20,h=.18`，x 振幅 0.28、周期 1.6s，y 振幅 0.10、周期 1.1s，分析约 45ms/帧），录制开始 1.2s 后再让分析线程卡 1000ms。**修复前**：`live cover stats: analysis=117, withFaces=117, exact=107, fallback=82, missing=7`，第 60–66 帧（stall 后 800ms–1000ms）为空白帧（`v143-livefix/before-blank-56.png`），stall 期间贴纸停在旧位置最大偏离 2.85 个脸宽；`v143-livefix/before-logcat.txt`、`before-stall.mp4`。**修复后**：`analysis=106, withFaces=106, exact=97, fallback=76, missing=0`，全程 174 帧都有贴纸（`after-sticker-56.png`），stall 后恢复跟踪的误差 p90 从 0.173→0.053 个脸宽；`v143-livefix/after-logcat.txt`、`after-stall.mp4`。换贴纸默认「爱心眼笑脸」也在这次合成成片里直接可见（第 56 帧）。
- 片头等待：启用遮挡后 120ms 内马上点录制，`bind` 到首次脸 34.134→34.860s，挂起逻辑等到 34.872s 才开始 `record start`，首帧 34.972s 就有贴纸（`synth draw n=1`），`missing=0`；`v143-livefix/gate-logcat.txt`。不等待时首次脸回来前 0.68s 会是空白帧。

**修复**
- `LiveFaceSession`：新增 `setKeepTracks(Boolean)`，录制 `Start` 时打开、`Finalize`/失败/清理时关闭；录制期间轨迹不因 `HOLD_MS` 过期，`facesForFrame` 对不早于最近检测 `LOOK_BACK_MS` 的帧都返回脸，框继续按 0.35/s 封顶 1.25 放大。
- 速度预测：记录相邻两次检测速度（间隔 ≤`VELOCITY_WINDOW_MS=300ms` 才估，限速 `MAX_SPEED_FACES_PER_SEC=5` 个脸宽/秒，0.5 平滑，间隔太长清速度）；`activeAt()` 中心按速度外推，未来帧最多推 `PREDICT_MS=300ms`，排队里比检测早的旧帧最多往回推 `LOOK_BACK_MS=500ms`，位置夹在 `[-0.25,1.25]`；`w/h` 只在检测之后按年龄放大。
- 单脸大跳复用：录制中仅一张脸时，漏检后挪得很远也把旧轨迹直接挪到新位置，不再留下旧位置的过期贴纸（预览多脸/非录制行为保持原样，原单测 `farAwayFaceWithoutTrackingId_isNotMergedWithTheOldOne` 仍过）。
- 片头等待：`CameraViewModel.toggleRecording()` 在开遮挡+实时遮挡已绑定+`liveSession.hasLiveTrack()` 为空时挂起 `pendingStartJob`，最多等 `START_WAIT_FOR_FACE_MS=700ms`（每次 15ms 检查）再 `startRecording()`；等待中再点一次按钮取消；`disableCover`/改贴纸/切摄像头/`onCleared` 会取消等待。
- 诊断日志：`live cover stats` 增加 `missing=N`（开遮挡但没有脸可画、没有贴纸的录制帧数；有脸时修复后应为 0，无人脸录屏则等于总帧数）。
- 默认贴纸：`CameraViewModel.DEFAULT_COVER_PATH` 从 `res:sticker_mosaic` 改为 **`res:sticker_love`（爱心眼笑脸，108×108 圆底、黄底粉红爱心眼、棕色笑线）**；`StickerPicker` 内置列表不变，马赛克/沙发其他内置/相册图仍可换；`CameraCoverDefaultTest` 锁住默认值。
- 测试：`LiveFaceSessionTest` 新增 5 个用例（录制保活不丢帧、单脸大跳复用、向前外推封顶、旧排队帧往回推、长间隔清速度）+ `CameraCoverDefaultTest`，合计 **192/192** 通过；`lintDebug` 0 错误 31 警告。

**最终干净包回归（V2232A）**
- 版本仍 1.4.3 / versionCode 10，干净构建 `:app:clean :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`；APK 26,757,589 字节，SHA-256 `09BB084A3BE5F04CB3D899433231D27CA1255577AE676FFEB2F3004922BBA9AA`。
- 无脸实时遮挡（最终包）：`live cover stats: analysis=87, withFaces=0, exact=85, fallback=0, missing=85, detectAvgMs=23, failed=false`、`saved:`，无崩溃（无人脸时无贴纸可画属正常）。
- a.mp4 导入→遮挡人脸（笑脸）→扫描 `tracks=1, frames=65`→导出 `animated=true, frames=249`→自动回首页；新导出用脸轮廓口径复查仍是 **0 帧**（轮廓框最差 3.87% 第 126 帧、内切椭圆最差 3.41%），帧差内切椭圆真露肤 0 px。
- 实时漏贴合成对比（修复前/后）与抽帧在 `device-test/v143-livefix/`：`before-stall.mp4`、`before-blank-56.png`、`after-stall.mp4`、`after-sticker-56.png`、`before-logcat.txt`、`after-logcat.txt`、`gate-logcat.txt`、`livefix-metrics.txt`。
- 龙哥相册原有视频（`Movies/blockFace` 里 10:59–13:56 的旧录制）抽查了 120904（蓝色星星）和 135633（爱心眼笑脸）等：都是旧贴纸的近距离录制，不是本次马赛克漏贴样本，未删除。

## 0. 1.4.2 更新（2026-12-23，历史）

龙哥试用 1.4.1 后：「遮挡的范围还是太大了，而且大了很多的感觉。」1.4.2 让跟随/遮挡贴纸宽、高分别贴合脸框，不再为了保持贴纸自身的正方形宽高比把竖脸横向撑满整屏。1.4.1 的导出后自动回主页保持不变，没有改动。

### 0.1 根因（量化确认）

1.4.1 的 `FollowResolver.coverWidth = max(face.w × 1.42, face.h × 画面高/宽 × 1.17 × 贴纸宽高比)`：a.mp4 是竖屏近景，脸在画面上很高（脸高常占画面高 50%–75%），而贴纸（笑脸、马赛克）是正方形，第二项（脸高换算成宽度单位）常常大于第一项。贴纸边长被按「脸高 × 1.17」取成正方形边长，横向自然远大于脸宽，甚至盖满整屏。比如旧版第 20 帧可见贴纸区域 270×375（270×480 缩略图，宽度已经顶满画面），第 248 帧整屏 270×480；改后同两帧是 270×342、261×287。

### 0.2 改法

- `Sticker` 新增可选 `heightFraction: Float? = null`（占画面高的比例）。`StickerGeometry.rectIn()` 有 `heightFraction` 时高直接按 `heightFraction × 画面高`，没有时（固定贴纸、1.4.1 及以前写的旧文件）仍按图片宽高比由宽推出；JSON 旧文件缺这个字段读成 null，新文件写出 null 旧版本会忽略，固定贴纸、相机 `camera_layout.json` 行为不变。`StickerGeometry` 的手势 `move()` 在缩放时同时按同一比例缩放 `heightFraction`。
- `FollowResolver`：
  - `coverWidth(face) = face.w × 1.20`、`coverHeight(face) = face.h × 1.32`（宽高各自跟脸框走，和贴纸位图宽高比无关）。
  - 中心在脸框中心基础上向下偏 `COVER_CENTER_DROP = 0.06 × face.h`：顶部/两侧只留 1.20 倍脸框的余量，底部留 1.44 倍半高（总高 1.32）。多出来的 0.12 倍高度给下巴/脖子：脸框检测框只到下巴，a.mp4 里脸往上走时下巴下面露出的皮肤会被黄色贴纸色掩码 `cover.py` 算成露脸；不留这一段，`cover.py --sticker yellow` 会在第 151–160 帧报 9 帧露脸。不是回到旧的大正方形：横向仍然只有 1.20 倍脸宽，顶部也没有多留。
  - 头发口径（龙哥补充「只要盖住脸，头发不用遮挡」）：顶部没有再为发际/头发额外留余量；顶部半高 1.20 相对 ML Kit 脸框只外扩 0.10 个脸高。实测 a.mp4 第 20 帧贴纸顶 y=138、源片最上方肤色 y=139（贴纸顶已贴着额头），第 143 帧贴纸顶 185、脸框顶 209（外扩的 0.10 脸高也在脸框外沿）。离线重放把顶部半高从 0.60 收到 0.59（总高 1.31）还是 0/0，但再收到 0.58（总高 1.30）真实组第 244–245 帧、扰动组同帧就出现真露脸（最多 30 px），所以保留 0.60 不再收；底部多出的 0.12 是下巴/脖子，不是头发。
  - `resolve()` / `stickersAt()` / `coverStickers()` 都同时算出 `widthFraction` 和 `heightFraction`，不再需要画面高宽比参数；`followFor()` 的 `offsetY` 扣掉默认的向下偏移，拖动/捏合手势按原语义工作（拖动增量两边抵消，捏合绕手势中心缩放且不旋转）；`coverStickers()` 对任何贴纸（方形、长条、相册图）都拉伸到脸框对应的矩形。
  - 编辑页贴纸层预览、`VideoExporter` 导出（含录后补画）、相机 `CameraFragment` 预览实时遮挡、`CameraViewModel` 的 `OverlayEffect` 录制都走同一个 `StickerRenderer.draw()` 和同一份解析结果，所以预览、成片、相机实时使用的矩形一致。
- `TrackPolisher` 缺口放大：`GAP_MARGIN_MIN` 0.15→0.05、`GAP_MARGIN_PER_SECOND` 0.3→0.5、`GAP_MARGIN_CAP` 0.7→0.55，短缺口不再无谓放大，长缺口仍能盖住漏检期间最坏位置（离线 57 组扰动含一组 900ms 向上甩头漏检）。1.4.1 的 `smoothReal`（真实检测点 ±3 最大、封顶 1.25 倍）、`fillGaps`（仅缺口内部 span × 1+2×margin）、`limitSizeChanges`（每 100ms 最多缩 0.82）都保留，全部按脸框宽高分别作用。
- `FaceTrack.coverAt()` 结束停留仍 1.5 秒、每秒 0.5 倍放大、封顶 1.4 倍；`LiveFaceSession` 仍 `HOLD_MS=1000`、`STALE_GROW_PER_SECOND=0.5`、`MAX_STALE_GROW=1.4`；两处都是宽高各自按比例放大，再由新的按脸框宽高公式换算，所以宽高分别收紧。
- 测试：`FollowResolverTest`、`StickerGeometryTest`、`FaceScanTest`、`TrackPolisherTest` 更新/新增覆盖宽高分别贴合、`heightFraction` 绘制和手势、旧 JSON 兼容、长条图不再按位图比例放大、缺口新余量；合计 185 个用例全过。

### 0.3 量化对比（1.4.1 改前 → 1.4.2 改后）

**离线重放**（`raw/scan-16.txt` 无 `face t=` 行，有效真实扫描 15 组；扰动 57 组全有效；矩形贴纸按完整位图矩形覆盖，脸框 1.1 倍椭圆内肤色算真露脸）：
- 真露脸（脸框 1.1 倍内）：真实 1.4.1 0 帧/0 px → 1.4.2 **0 帧/0 px**；扰动 1.4.1 0/0 → 1.4.2 **0/0**。
- 旧 `evaluate.py` 口径（全画面肤色，只把底部 60 行当脖子）：真实组 1.4.1 `face`=0 帧、1.4.2 75 帧（最差 4 px）；扰动组 1.4.1 0 帧、1.4.2 251 帧（最差 4 px）——这些 4 px 级像素全在脸框外，是收紧后露出的脖子/下颌边缘；真露脸口径仍是 0/0。
- 缺口塌陷（100ms 内缩 20% 又涨回）：真实 11→0，扰动 10→0。
- 几何矩形（未裁切）宽/脸宽=1.20、高/脸高=1.32（顶部余量 1.20、底部 1.44），对旧版 `square=1.42/1.17` 的横向爆炸是根本修正。

**a.mp4 干净包真机导出**（`v142-final/final-a.mp4`，7,795,442 字节，SHA-256 `AEF14684EF7DE92F0E9E06F03D69A3D87809D573EAC65AB15BF1E3D5D158EDCD`，249 帧，8.302 秒）：
- `cover.py --sticker yellow`：`frames with no sticker at all: 0`、`frames with part of the face showing: 0`（1.4.1 最终干净包也是 0/0）。
- 贴纸面积占画面（`cover.py` 逐帧 `sticker_pct`）：中位 76.9%→**67.5%**，≥90% 帧 90→**67**，≥70% 帧 172→**82**。
- 可见贴纸 bbox（按 270×480 缩略图，旧 `v141-final/final-clean-a.mp4` vs 新 `final-a.mp4`）：
  - bbox 面积中位/90 分位：78.5%/100% → **70.6%/100%**，面积≥90% 帧 82→**72**；可见椭圆面积中位 61.7%→**55.5%**。
  - 每帧 bbox 宽/共识脸框宽（受画面左右裁切影响）中位/90 分位：1.05/1.36→**1.03/1.34**；高/脸高：1.43/1.94→**1.24/2.06**（2.06 主要来自第 92–131、197–222 帧缺口放大和脸部本身贴边；正常帧见下表）。
  - 抽帧：第 20 帧 270×375→270×342（高 −33 px）；第 143 帧 270×322→268×295（高 −27 px）；第 248 帧 270×480（整屏）→261×287（整屏→57.8% 面积）。第 96 帧仍在 1.4 秒漏检缺口里（该帧附近检测器连续漏检，没有脸的位置可跟），缺口框仍按最坏情况盖满整屏——这是离线 57 组扰动要求不露脸的代价，单列说明。
  - 抽帧对比大图（原片 / 1.4.1 / 1.4.2 三栏）：`v142-final/frames/compare-20.png`、`compare-96.png`、`compare-143.png`、`compare-248.png`；单帧图在 `v142-final/frames/src-*.png`、`v141-*.png`、`v142-*.png`。
- 帧差法 `cover_diff.py` 报 31 帧（共 25,129 px，最差第 140 帧 1,587 px / 4.6%）。逐像素分类：**13,638 px 是贴纸自带的深棕笑线/眼睛（输出像素等于 #4E342E，原片同位置恰好是暗肤色）**；**9,967 px 在脸框下方，是脖子/领口**；剩余 1,524 px 是深色阴影/贴纸边缘过渡像素（多数每帧 <100 px），没有成片的亮肤色脸部露出。`cover.py` 的贴纸色掩码结果仍是 0 帧露脸。

### 0.4 真机验证（V2232A，Android 14，最终干净包）

- **a.mp4 编辑页导出**：导入→遮挡人脸（笑脸，扫描 `tracks=1, framesWithFaces=62, bridged=3, maxBridgedMs=1300`）→导出，249 帧/8.302s；导出完成自动回首页，Snackbar 完整显示「已保存到 Movies/blockFace/blockFace_20261223_200940.mp4」+「打开」；首页按返回直接到系统桌面（`topResumedActivity=com.bbk.launcher2/.Launcher`），编辑页不在返回栈。截图 `v142-final/home-after-export.png`。
- **导出取消**：再次进入编辑页点导出，进度中覆盖层点「取消」，`export start` 后没有 `export done`、没有新文件，停留在编辑页（`btn_cover_faces`/`btn_export` 仍在）。失败路径代码未改（`ExportUi.Failed` 只显示失败覆盖层，不自动返回）。
- **固定贴纸回归**：编辑页添加红心→拖到新位置（截图 `v142-final/fixed-heart-drag.png` 中心约 725,1050）→点删除钮后红色像素消失（`fixed-after-delete.png`）→重新添加并导出成功（`export done`、回首页）。
- **相机实时遮挡（合成已知脸调试包，验完已删，最终包不含注入）**：注入视口归一化 `cx=0.25, cy=0.35, w=0.25, h=0.2` 的脸：
  - 后置预览马赛克 bbox（屏幕）`306×478`、中心 `(284.5,751.5)`（按 1.20/1.32 + 中心下移 0.06×0.2 预测 `(284.75,752.0)`、`306×479`）；录制成片抽帧 bbox `324×506`、中心 `(269.5,694.5)`（预测 `324×506`、`(270,695)`）；相对注入脸宽高分别是 1.20 / 1.32。
  - 切前置再录：帧内马赛克同样落在预期矩形（期望区域内 100% 为马赛克灰，预览/录制日志 `live cover stats analysis=49/50, failed=false`），前后摄都不崩。
- **相机无脸场景**：清空 `camera.xml`/`camera_layout.json` 后进相机页，后置手动加红心贴纸、录制 1.8 秒再停，`record start live=true, cover=false` → `live effect is running` → `saved:`，成片保存；切前置摄像头（`bound: front=true`）再录 2 秒成功，预览/录制方向正常；开着遮挡（`liveCover=true, analysis=true`）在无人脸的前置再录 2 秒，日志 `live cover stats: analysis=39, withFaces=0, exact=12, fallback=57, failed=false`，`saved:`，无崩溃。截图 `cam-fixed.png`、`cam-recording.png`（录制中按钮红底、红点/时长提示存在）、`cam-stopped.png`。
- **相机退路（`live_effect_broken` 强制录后补画）**：停应用后写 `shared_prefs/camera.xml` 的 `live_effect_broken=true`，进相机页日志 `live effect is marked broken; fall back to post-processing`、`camera page created: fallback=true`、`bound: liveEffect=false, liveCover=false, fallback=true`；开启遮挡录 1.8 秒（无人脸），停止后走补画：`cover fallback scan start` → `face scan done: tracks=0` → `cover fallback scan done: tracks=0` → `export done: 1920x1080, frames=54` → `saved:`；中途截图 `fallback-processing.png`，日志 `v142-final/fallback-logcat.txt`。
- **仍需龙哥真人验的**：
  1. 相机实时遮挡真人效果（前后摄，脸部转动/靠近/远离/多人/光线/发热），新的贴合比例和 `HOLD_MS=1000`+最大 1.4 倍停留实际观感与漏检余量；本机无人脸条件，合成脸只验证了坐标、宽高和链路不崩。
  2. 真人视频导出：黄色笑脸/马赛克贴纸现在横向贴合脸宽、纵向顶部贴合脸高、底部多留一点下巴/脖子余量，请确认观感是否合适；如果某机型检测框本身偏小，可微调 `COVER_WIDTH_SCALE/COVER_HEIGHT_SCALE/COVER_CENTER_DROP`。
  3. 相机退路真人脸，以及录制中检测失败后转补画（沿用 1.4.0 未验清单）；导出失败路径未人为构造。
- 1.4.2 主要产物（`device-test/v142-final/`）：`final-a.mp4`、`cover-final.txt`、`cover-final-per-frame.csv`、`bbox-final.csv`、`bbox-stats.txt`、`diff-final.txt`、`diff-final-classify.txt`、`frames/compare-{20,96,143,248}.png`、`home-after-export.png`、`final-logcat.txt`、`synth2-rear*.png` / `synth2-front*.png`、`fallback-logcat.txt`、`offline-metrics.txt`；`camera` 测试截图 `cam-fixed.png`、`cam-recording.png`、`cam-stopped.png`。

## 1. 1.4.1 更新（2026-12-23）

### 1.1 遮挡收紧（龙哥：「遮挡的范围感觉太大了一些，是不是还不够精准？」）

**改前/改后量化**（脚本和逐帧表在 `device-test/v141-final/`；`raw/scan-16.txt` 是空文件，真实扫描按有效的 15 组统计，扰动 57 组全有效）：

| 指标 | 1.4.0（改前） | 1.4.1（改后） |
| --- | --- | --- |
| 15 组真实扫描重放：露脸帧（脸框 1.1 倍范围内的肤色）/ 最差 | 0 / 0 px | **0 / 0 px** |
| 57 组扰动重放：露脸帧（同一口径）/ 最差 | 0 / 0 px | **0 / 0 px** |
| 旧 `evaluate.py` 口径（全画面肤色，只把底部 60 行当脖子）：真实 15 组 `face` 帧 / 最差 | 0 / 0 px | 6 帧 / 47 px（全在脸框 1.1 倍之外，是收紧后露出的颈部/下巴边皮肤） |
| 旧口径扰动 57 组 `face` 帧 / 最差 | 0 / 0 px | 2 帧 / 47 px（同上，脸框外） |
| 只算脖子/衣领的帧（旧口径 neck）真实 / 扰动 | 31 / 3 | 161 / 170 |
| 缺口塌陷（`shape_check.py`，100ms 内缩 20% 又涨回）真实 / 扰动 | 11 / 10 | **0 / 0** |
| 贴纸盖满整帧的帧数（`check_replay.py` covers_all，249 帧里）：15 组平均 / 最大 | 136.6 / 145 | **67.5 / 70**（约减少一半） |
| 贴纸宽度 ÷ 脸框宽度的中位 / 90 分位 / 最大 | 3.18 / 4.94 / 6.42 | **1.76 / 3.64 / 4.13** |
| 贴纸面积占画面比例（几何方框被画面裁后）中位 / 90 分位 | 1.00 / 1.00 | **0.82 / 1.00** |
| a.mp4 真机导出（黄色笑脸贴纸色掩码 `cover.py` 统计贴纸面积）：中位 / ≥90% 帧数 / ≥70% 帧数 | 92.0% / 139 帧 / 212 帧 | 76.9% / 90 帧 / 172 帧（最终干净包导出见 0.3） |
| a.mp4 真机导出 `cover.py --sticker yellow`：无贴纸帧 / 露脸帧 | 0 / 0 | **0 / 0**（最终干净包 `final-clean-a.mp4`，249 帧） |

**改了什么**

- `Follow.COVER_WIDTH_SCALE` 1.4 → **1.42**、`COVER_HEIGHT_SCALE` 1.2 → **1.17**。说明：原本按任务方向试过 1.25 / 1.1（真机导出 `cover.py` 报 10 帧露脸）和 1.35 / 1.15（报 2 帧，都是脸凑近时下巴下面/脸侧的皮肤露出来被黄色掩码算成露脸），离线 15 组真实扫描的「脸框 1.1 倍内肤色」一直是 0；1.4 / 1.15 在另一次真机导出里刚好 0 帧，取 1.42 / 1.17 留约 2% 余量更稳。收紧的主要来源不是基础倍数（基础倍数只从 1.4/1.2 动了一点），而是下面缺口/平滑/停留的改动。
- `TrackPolisher`：
  - 去掉 `spreadSize`（原来每个点取前后各 3 个点的最大，把缺口里放大的框平铺到前后 300ms 的所有真实检测帧，149 帧里 87 帧整屏是它撑的）。
  - 新增 `smoothReal`：中心仍在连着检测点里做无滞后的居中平均；大小只取**真实检测点**前后各 `REAL_SIZE_WINDOW=3` 个里最大的、并且最多比当前框大 `REAL_SIZE_CAP=1.25` 倍（处理检测器偶发给小框），不再把缺口里估的框算进来。
  - `fillGaps`：只有缺口内部按两头框的 span × `1 + 2×gapMargin` 放大；两头真实检测点不再顺带放大。`GAP_MARGIN_MIN` 0.2→0.15、`GAP_MARGIN_PER_SECOND` 0.5→0.3、新增上限 `GAP_MARGIN_CAP=0.7`（原来硬编码 cap 1.0）；缺口越长才越大，最长到 2.4 倍封顶。
  - 新增 `limitSizeChanges`：相邻两个取样点（约 100ms）大小最多缩 `SIZE_DECAY_PER_SAMPLE=0.82`（18%），缺口里的大框按这个比例向两边平滑衰减，既不塌陷也不再把真实帧全局撑大。
- `FaceTrack.coverAt()` 结束后 1.5 秒停留不变，停留期间框按 `HOLD_GROW_PER_SECOND=0.5/s` 放大、封顶 `HOLD_GROW_MAX=1.4`（原来原地不变，靠外部把整条轨迹撑大来盖末尾；现在自己补一点，不变量还小）。对应 `FollowResolver.coverWidth` 和编辑器/导出/相机退路都一起生效。
- `LiveFaceSession`（相机实时）：`HOLD_MS` 1500 → **1000**，`STALE_GROW_PER_SECOND` 1.0 → **0.5**，`MAX_STALE_GROW` 2.0 → **1.4**；`LOOK_BACK_MS` 仍 500。实时贴纸的新鲜帧按新的 `COVER_WIDTH_SCALE/HEIGHT_SCALE` 算，漏检停留时不再一秒涨到两倍。
- 更新了 `FollowResolverTest`、`FaceTrackTest`、`LiveFaceScanTest`、`LiveFaceSessionTest`、`TrackPolisherTest` 里按旧行为写的断言；`TrackPolisherTest` 新增 2 个（缺口放大随缺口时长涨到上限、缺口大框向外衰减不撑大远处真实帧）。总单测 185 全过。
- 离线重放用临时 Kotlin 重放测试跑完 15 组真实 + 57 组扰动，输出和 Python 评估一致（临时测试已从工程删掉）。

**取舍和说明**

- 旧 `evaluate.py` / `eval_replay.py` 把「贴纸外的所有肤色（除底部 60 行）」都算露脸。1.4.0 靠把贴纸撑到几乎整屏，把下巴下面的脖子也盖住，所以旧口径 face=0；1.4.1 贴纸只盖脸的一圈，脖子/衣领露出来会被旧口径计入 `face`（真实 6 帧、扰动 2 帧，最差 47 px，且全部在脸框 1.1 倍范围之外）。另用「有效真实扫描共识脸框 × 1.1」的椭圆口径统计，真实脸区域露出在所有 15+57 组里都是 **0 帧、0 px**；a.mp4 真机导出的 `cover.py --sticker yellow` 也是 **0 帧露出、0 帧无贴纸**（最终干净包 `final-clean-a.mp4`）。`cover_diff.py` 报 30 帧（最差第 138 帧 7%），逐帧看是贴纸外的颈部/领口，以及深棕笑线压在阴影肤色上（导出像素就是贴纸的深棕线，不是皮肤）。
- a.mp4 里脸贴在镜头前，有些帧脸框本身宽就超过一个画面宽（raw w 最高 1.33），这时任何 >1 倍的贴纸都会盖满画面宽度，盖满整帧的帧数不可能降到 0；能降的是缺口/抖动导致的额外放大：整屏帧从平均 136.6 降到 67.5（约一半），贴纸宽度相对脸框中位从 3.18 降到 1.76。
- 基础倍数没有降到 1.1–1.2：降下去真机导出的黄色圆贴纸会在脸凑近时露出下巴下方一圈皮肤，达不到 `cover.py` 的 0 帧要求。这是实测边界，不是保守拍脑袋。

### 1.2 导出成功后自动回主页（龙哥：「当导出完毕后，感觉可以直接退回到主页」）

- `EditorFragment`：`export` 状态到 `Done` 时，把 `location`（`Movies/blockFace/文件名`）和成品 `uri` 通过 `parentFragmentManager.setFragmentResult(HomeFragment.REQUEST_EXPORT_SAVED)` 交给首页，再 `popBackStack()` 把编辑页从返回栈弹掉（`exportReturned` 防重入；万一没有返回栈条目还在本页显示原来的结果覆盖层）。
- `HomeFragment`：在 `onViewCreated` 注册 `FragmentResultListener`，在首页用 Material `Snackbar` 显示完整文案 `已保存到 Movies/blockFace/文件名`（两行完整显示，不截断）并带「打开」按钮（复用 `MediaSaver.open`）。没有用 Toast，避开 vivo Toast 两行截断文件名的问题。
- 只改编辑页导出成功的走向：导出失败 (`ExportUi.Failed`) 仍留在编辑页显示失败覆盖层；取消 (`cancelExport()`) 仍回 Idle 留在编辑页；扫描失败/遮挡扫描消息不变；相机页停止录制仍留在相机页显示 `camera_stopped_processing` / `camera_record_saved`，未改相机页行为。
- 真机验证（V2232A，最终干净包）：
  - 导入 `a.mp4` → 遮挡人脸（笑脸）→ 导出，`export done` 后自动回首页：`topResumedActivity` 由编辑页回到 `MainActivity`，UI 显示首页两个按钮；截图 `v141-final/home-after-export-final2.png`（WIP 同版代码也截了 `home-after-export.png`）里 Snackbar 完整显示「已保存到 Movies/blockFace/blockFace_20261223_184533.mp4」+「打开」。
  - 在首页按返回直接退到系统桌面（`topResumedActivity=com.bbk.launcher2/.Launcher`），不再回到编辑页，确认编辑页已从返回栈移除。
  - 取消：导入 `a.mp4` 后点导出，进度中按覆盖层「取消」，留在编辑页（`btn_export` 等仍在），没有 `export done`、没有生成新成片。失败路径代码和 1.4.0 一致（覆盖层显示失败原因，不清返回栈），没有人为构造失败。
  - 相机页停止录制仍留在相机页；未改相机页文案/行为。

### 1.3 1.4.1 真机验证与产物（V2232A，Android 14，`docs` 里其余真机项照旧）

- 相机实时遮挡（临时合成已知脸调试包，验完已删，最终包不含注入）：同样注入视口归一化 `cx=0.25, cy=0.35, w=0.25, h=0.2` 的脸，后置预览马赛克 bbox 实测屏幕 `[73,518]–[496,941]`，中心 `(284.5,729.5)`、大小 `424×424`；按 1.4.1 参数（`max(.25×1.42, .2×1920/1080×1.17)=.4159`）预期中心 `(284.75,730.2)`、边长 `416×1019=423.8`，对得上。录 2 秒成片抽帧马赛克 bbox `[42,444]–[497,899]`、中心 `(269.5,671.5)`；1.4.0 同一合成脸测的是预览 435、成片 460（视觉与公式上收紧约 2% 线性 / 4–5% 面积，另外漏检停留从 1.5s×2 倍收紧到 1.0s×1.4 倍）。实时链路统计正常（`live cover stats: analysis=50, exact=43, fallback=25, failed=false`），无崩溃。真人脸仍见下面清单。
- 最终干净包 a.mp4 导出：`final-clean-a.mp4`（6,539,979 字节，SHA-256 `6323D9A9427EEF95C18078A7927939F2E5CCF891FE9DAD08C85ED67FC7FDF111`，249 帧、8.302 秒）；`cover.py --sticker yellow`：无贴纸帧 0、露脸帧 0；`cover_final` 面积中位/≥90%/≥70% 见 1.1 表。
- 仍需龙哥真人验的：
  1. 相机实时遮挡的真人效果（前后摄、走动/侧脸/靠近、多人、光线、发热），尤其新停留 1.0s/增长 1.4 倍在真实漏检时够不够；本机无人脸条件同上，合成脸只验证了坐标/尺寸/不崩。
  2. 真人视频导出时黄色笑脸/马赛克贴纸只是盖住脸的一圈、观感是否合适；如果某些机型检测框偏小导致边缘露出，基础倍数 1.42 / 1.17 可能需要按真机再回调（本机边界是 1.4）。
  3. 相机退路真人脸和录制中检测失败转补画（沿用 1.4.0 未验清单）。
- 1.4.1 主要产物：`device-test/v141-final/` 里的 `final-clean-a.mp4`、`cover-final-clean.txt`、`cover-final-per-frame.csv`、`cover-cw140.txt`（1.4/1.15 试验）、`cover-cw142.txt`（1.42/1.17 试验）、`export-area-compare.txt`、`offline-metrics.txt`、`offline-metrics-valid.txt`、`home-after-export-final2.png`、`export-home-final2-logcat.txt`、`synth141c-rear.mp4` / `synth141c-rear-15.png` / `synth141c-rear-preview.png`（最终系数合成脸验证）；`replay-kotlin/` 在临时目录。

## 2. 1.4.0 交付记录（下面保留原值）
  - 路径：`D:\myApps\blockFace\app\build\outputs\apk\debug\app-debug.apk`
  - 大小：**26,757,589 字节**
  - SHA-256：**`4D8918A02E45BB8F251B326B1C905870F545E52BF6F6BC4D90F98AEFDF7F0E2C`**
  - `aapt2 dump badging`：`versionCode='7' versionName='1.4.0'`、`native-code: 'arm64-v8a'`，权限里没有 `INTERNET`
- 1.3.0 小修先单独出过一版（`versionCode=6/versionName=1.3.0`，26,723,277 字节，SHA-256 `B0A7DF2DBF8ACBE331309D8B9898D5FBD33FB2EB74F8A7E8DCEF9AA146749862`，另存在 `C:\Users\NINGMEI\AppData\Local\Temp\opencode\blockFace-1.3.0+coverbefore.apk`，没进工程）；最终交付以上面的 1.4.0 干净包为准，两项改动都在里面。
- 两条命令结果：`compileDebugKotlin` 通过（0 错误 0 警告）；`testDebugUnitTest` **183/183 全过**（1.3.0 是 160，新增 23 个）；`lintDebug` **0 错误 31 警告**（和 1.3.0 持平，新增代码没有多出警告）。最终包是 `:app:clean` 之后重新 `:app:assembleDebug` 出来的。

## 1. 第一件事：轨迹开始前 0.5 秒提前盖

### 1.1 规则和改动

- 龙哥定的规则：**轨迹第一次检测到脸之前，离轨迹开始不超过 0.5 秒也提前按第一个点盖住；更早的不盖。**
- `model/FaceTrack.kt`：新增 `COVER_BEFORE_START_MS = 500L`；`coverAt(timeMs)` 在 `timeMs < startMs` 且 `startMs - timeMs <= 500` 时返回轨迹第一个点，再往前返回 null；轨迹结束后的 1.5 秒停留 (`HOLD_AFTER_END_MS = 1500`) 不变。
- 两条轨迹的停留重叠时各自按自己的最后/第一个点盖（可能同时出现两张，宁可多遮）；和别的轨迹之间不再出现「该盖没盖」的缝。
- 单测：
  - `FaceTrackTest`：起点前 0.5 秒内盖、正好 0.5 秒那一帧盖、超过 0.5 秒 1ms 就不盖、轨迹从第 0 帧开始时第 0 帧吻合、结束后 1.5 秒停留不变。
  - `FaceScanTest`：把原来「开始前不出现」的用例改成起点前 0.5 秒内盖、更早不出现；5 秒以上不接的缺口用例按新规则把后段起点前 0.5 秒算进盖住区间。
  - `FollowResolverTest`：轨迹还没开始（超过 0.5 秒）返回 null；正好 0.5 秒前能解析出贴纸；原来「都没有脸」的时间点挪到 499ms；预览和导出同一时刻一致 (`previewAndExport_giveTheSameStickerForTheSameMoment`) 保持通过。
- 文档：`docs/phase-face-follow-fix.md` 的结论、2.1 表格、3.5 第 1 条和 `AGENTS.md` 的 `coverAt()` 说明已更新。

### 1.2 V2232A 真机回归（最终 1.4.0 干净包）

- 手机装最终包，用 `a.mp4`（推到 `/sdcard/Download/blockface_test/a.mp4`）走：首页「导入视频」→ 选 `a.mp4` →「遮挡人脸」→ 选「爱心眼笑脸」→ 扫描完成 →「导出」。
- 日志（`device-test/v140-final/v140-task1-logcat.txt`）：
  - `face scan done: tracks=1, frames=83, framesWithFaces=62, detectorInitMs=31, firstDetectMs=331, bridged=2, bridgedMs=1900, maxBridgedMs=1300, droppedShort=1, maxNoFaceMs=700, maxUncoveredMs=0, elapsed=13269ms`
  - `export start: input=1080x1920, frame=1080x1920, bitmap=1080x1920, trim=none, animated=true`
  - `export overlay first frame: presentationTimeUs=0, sourceTimeMs=0ms`
  - `export done: 1920x1080, frames=249`
- 成片 `device-test/v140-final/final-a.mp4`：4,572,407 字节，SHA-256 `1BDEE3C1F6E10D0FFA6109416684600CAAA210F84ADD36A8D841B76D4322050C`，249 帧、8.302 秒，和原片帧数一致。
- 掩码/抽帧核对：
  - 贴纸色掩码（`cover.py --sticker yellow`，`device-test/v140-final/cover.txt`）：`frames with no sticker at all: 0`；`frames with part of the face showing: 0`。开头 0–29 帧也都在盖住，没有任何一帧没有贴纸。
  - 帧差法（`cover_diff.py`，`device-test/v140-final/diff.txt`）：报 6 帧（第 143–146 帧，最差 1,033 px / 3%；第 156–157 帧，最差 443 px / 1%）。和 1.3.0 报告（`docs/phase-face-follow-fix.md` 3.3）逐帧核对过的是同一类误报：位置在画面底边下巴以下的脖子/衣领或贴纸深棕笑线，不是脸；贴纸色掩码的「露脸帧」是 0。逐帧表在 `cover-per-frame.csv`。
  - 第一版 1.3.0 小修包也单独跑过一次同样流程（封面数据存在临时目录 `v130fix-a.mp4`，4,625,233 字节）：掩码 0 帧无贴纸，9 帧报「露脸」全在 151–159 帧（最差 8%，眼睛/额头都在贴纸下，是底边脖子/领口），和当时 1.3.0 基准同量级；最终包这次扫得更好，所有帧都过了。

## 2. 第二件事：相机录制时贴纸实时跟脸（方案 A + 保留方案 B）

### 2.1 界面（`fragment_camera.xml`、`CameraFragment.kt`）

- 底栏 256dp 没塞第四个按钮。画面区下面、麦克风提示上面加一行遮挡人脸按钮：
  - `btn_cover_face`：关着显示「遮挡人脸」，点一下用默认贴纸 **`res:sticker_mosaic`**（马赛克；**1.4.3 起默认改为 `res:sticker_love` 爱心眼笑脸**）开启；开着显示「关闭遮挡」，点一下关掉。
  - `btn_cover_pick`：只在开着时出现，文案「换贴纸」，打开和编辑页一样的 `StickerPicker`（标题 `cover_pick_sticker`），可选内置贴纸或「从相册选图」；相册图走 `StickerEditor.copyIn()` 复制进 `files/stickers`，和编辑页一键遮挡同一条导入路径。
  - `cover_hint`：实时效果不可用、只能录后补画时显示「实时遮挡在这台手机上不可用，录完后会自动补上」。
  - 录制中两个按钮禁用、处理期间被覆盖层挡住，不会中途换绑定。
- 预览里的遮挡贴纸画在 `StickerLayerView.overlayStickers`：只画在最上层，不参与命中/选中/删除，手指点到它等于点到下面的贴纸层（不会把跟随贴纸拖走）。固定贴纸（手动添加）照旧可选中拖动，绘制在遮挡贴纸下面。贴纸的选中框/删除钮只给固定贴纸。
- 开关遮挡会调 `CameraViewModel.bind()` 重新绑定（加/去 `ImageAnalysis` 和效果队列）；开着时只换贴纸不重绑，只换模板和位图。切前后摄像头仍可用，切完会重新清空在线轨迹。

### 2.2 实时链路和坐标

- 实时效果可用且开着遮挡时，分组是 `Preview + VideoCapture(FHD) + ImageAnalysis(640×480, STRATEGY_KEEP_ONLY_LATEST)`，再加只作用于 `VIDEO_CAPTURE` 的 `OverlayEffect`。V2232A 实测绑上：分析 `640x480, crop=Rect(0, 60 - 640, 420), rotation=90`（后置）/`rotation=270`（前置），录制 `crop=1080×1920, rotation=0`。
- 每帧分析（`LiveFaceAnalyzer`，单线程 `blockFaceFaceAnalysis`）：
  1. `ImageProxy.toBitmap()` 取缓冲区位图；
  2. `LiveFaceBitmap.upright()` 按 `ImageInfo.rotationDegrees` 整帧转正（矩阵和 `FrameTransform.toUpright` 对整张缓冲区的映射一致，四个角度都有单测）；
  3. `MlKitFaceDetector(enableTracking = false).detectBlocking(bitmap)` 同步检测，返回整张转正画面的归一化框；
  4. `AnalysisMapping.toViewport()` 减掉 `cropRect` 转正后的偏移、按裁切尺寸归一化，得到和预览/录制同一个坐标系（测试覆盖探针的真实参数 640×480/crop 640×288/rot90、任意偏置 crop 四个旋转、无旋转、非法 crop 兜底）；
  5. `LiveFaceSession.onDetected(timestampNanos, faces)` 更新在线状态；`_liveFaces` 发布给预览；
  6. 录制中按这一帧的 `ImageInfo.getTimestamp()` 调 `overlayEffect.drawFrameAsync(timestamp)` 放行对应录制帧。
- 检测器用 `enableTracking=false`：V2232A 上实测发现开着 `enableTracking()` 时，**对全黑/极暗的分析帧 ML Kit 会报 3–4 张假脸**（同一帧关掉 tracking 是 0 张）；实时跟脸不需要检测器 id，`LiveFaceSession` 按位置归轨迹。离线 `VideoScanner` 仍用默认的 `enableTracking=true`（1.3.0 行为未改）。
- 实时检测统一走 Bitmap，不用 `InputImage.fromMediaImage`：后者在 V2232A 上对黑帧 + 90° 旋转也出现过假检测（和 tracking 的假脸现象一起观察到的）；把同一帧转成 Bitmap 走 `InputImage.fromBitmap` 路径和离线扫描完全同一条，且 V2232A 上 0 张就是 0 张。实测 `ImageProxy.toBitmap + 转正 + ML Kit 检测` 平均 46–54ms/帧（`detectAvgMs`）。

### 2.3 时间戳、队列和「宁可多遮」

- `OverlayEffect` 的 `queueDepth = 2`（约 66ms）。实测平均检测 46–54ms：两帧的等待刚好让检测完的帧能按 `drawFrameAsync(timestamp)` 精确放行（合成测试里 `exact=41`/`exact=29~32`），跟不上的帧到队列满自动放行（`fallback`），用最近一次检测结果继续画。队列只有一帧时（试过）检测 47ms 赶不上 33ms 一帧，`exact` 只有 1 帧，所以定成 2。
- 录制帧和检测结果的时间戳：`frametimeNanos`/`ImageInfo.timestamp` 是同一个相机单调时钟。实测有精确命中的 `exact`（见日志）；没命中的帧走在线停留。`drawFrameAsync` 只在收到 `VideoRecordEvent.Start` 到 `Finalize` 之间调用（`recordingActive`），预览阶段 VIDEO_CAPTURE 没有帧缓冲，提前调用会碰空指针。
- 实测还发现一个时间差风险：如果分析帧比同时间戳的录制帧先到并直接调用 `drawFrameAsync(T)`，`TextureFrameBuffer.getFrameToRender(T)` 会把队列里比 `T` 早的帧标成空（丢弃不渲染），极端时整段录不出有效帧，收尾 `ERROR_NO_VALID_DATA`。生产的检测耗时（46ms+）远大于流间交付差，正常不会抢跑；代码里又加了一道保险：检测耗时不足 `MIN_DETECT_TO_DRAW_MS=20ms` 时先等到 20ms 再放行（实测中只有把检测人为变成立即返回时才触发过这个保护）。
- `LiveFaceSession`（纯 Kotlin，有单测）：按最近位置（`MAX_JUMP=1.5` 个脸宽）把检测结果归到同一条在线轨迹或新起一条；`HOLD_MS=1500`（= `FaceTrack.HOLD_AFTER_END_MS`）内没检测到也用最后的框盖住；停留期间框以 `STALE_GROW_PER_SECOND=1.0/s` 放大、封顶 2 倍（宁可多遮）；无检测结果的时间戳最多往回 `LOOK_BACK_MS=500` 拿最近一次检测盖；同一时刻多张脸各盖一张（每条轨迹一张 `FollowResolver.coverStickers()` 算出的绝对贴纸）；精确帧时间戳只留最近 16 帧，`facesForFrame` 查不到就用当前还活着的轨迹。
- 检测失败处理：分析里的异常全接住（camera-effects/分析线程上抛出去会让线程退出），打 `live face detect failed`；没在录制就 `markEffectBroken()`、关效果、立即重绑成录后补画（界面显示 `cover_hint`）；录制中则记 `liveCoverFailedDuringRecording`，录完拿这条录到的记录重扫补画（见 2.4）。`OverlayEffect` 的 GL 线程未捕获异常保护、`live_effect_running`/`live_effect_broken` 标记沿用原有机制。
- **修了旧 bug**：`processDiedDuringLiveEffect()` 原来只读 `live_effect_running`，没读 `live_effect_broken`，所以「一旦置上以后都不再试实时效果」实际上没生效。现在启动时先看 `live_effect_broken`，为 true 打 `live effect is marked broken; fall back to post-processing` 并走录后补画。这也让 `DEBUG_FORCE_FALLBACK`/标记回退的验证可用。

### 2.4 退路（方案 B）

- 什么时候走录后补画：`effectBroken`（带效果绑定失败、GL 异常、上次进程在效果里崩、`live_effect_broken`、`DEBUG_FORCE_FALLBACK`）时 `bind()` 只绑 `Preview + VideoCapture`，不挂效果也不挂分析；录制落 `cache/record`（`live=false`）。实时检测在录制途中失败时 `live=true` 但 `liveCoverFailedDuringRecording=true`，收尾也不当成品。
- 收尾判定抽成纯逻辑 `CameraCoverPolicy.finish(live, coverEnabled, liveCoverFailed)`（单测 5 个）：直接保存 / 补固定贴纸不扫脸 / 先扫脸配跟随贴纸再补。正常带效果录制的成品路径 `SAVE_LIVE` 不变；不带效果且没开遮挡的旧路径仍是只补固定贴纸。
- 开着遮挡的补画（`CameraViewModel.postProcess`）：
  1. `MediaMetadataRetriever` 读录制文件时长和转正后的宽高比（Android 10+ 读旋转元数据，Android 9 及以下解一帧量）；
  2. `VideoScanner` 扫整段录制得 `FaceTrack`（进度映射到 40%）；
  3. 临时布局用 `StickerLayout.withCoverStickers(tracks, coverTemplate)`：保留固定贴纸、丢掉旧的跟随贴纸，每条轨迹配一张遮挡贴纸模板的跟随贴纸（`Follow(track.id)`、默认偏移/缩放）；位图合并遮挡贴纸位图；
  4. `VideoExporter` 导出到相册（进度映射到 40%–100%），`animated=true` 的逐帧重画沿用编辑页导出的 `AnimatedOverlay`；成功提示 `export_saved` + `Movies/blockFace/文件名`；
  5. 取消 `cancelProcessing()` 取消同一个协程：扫描的取帧按协程取消，导出由 `VideoExporter` 取消；成功、失败、取消都在 `finally` 删掉输入（缓存中间文件；实时检测失败时那条待定相册记录）。
  - 扫描失败提示沿用 `face_scan_frames_failed` / `face_scan_detector_failed`，导出失败沿用 `ExportFailedException.messageRes`。扫描没找到脸时仍然导出固定贴纸视频（不卡住用户）。
  - **相机布局文件始终不写跟随贴纸**：`camera_layout.json` 里仍只有固定贴纸；临时补画的跟随布局不写回文件。

### 2.5 关键取舍

| 取舍 | 选择 | 原因 |
| --- | --- | --- |
| 检测输入 | 分析帧转正 Bitmap 再送 ML Kit，不开 tracking；位置归轨迹 | V2232A 上开启 tracking 对极暗帧报假脸；Bitmap 路径和离线扫描一致，实测 46–54ms 可接受 |
| 队列深度 | 2 | 47ms 检测 ≈ 1.4 帧；1 帧等不到检测结果（exact=1），2 帧能精确放行；再深增延迟还可能留尾帧 |
| 漏检/延迟 | 停留 1.5 秒 + 框随时间放大封顶 2 倍 + 旧帧回看 0.5 秒 | 宁可多遮，不能因检测跟不上或漏检一帧露脸 |
| 实时失败 | 预览阶段失败立刻回退并置 `live_effect_broken`；录制中失败则录完整段重扫 | 不静默失败；录制中硬切会影响录像，整段重扫最稳 |
| 退路流程 | 复用 `VideoScanner` + `VideoExporter` + 处理中覆盖层 | 编辑页 1.3.0 已验证的扫描/跟随导出代码，进度/取消/失败文案一致 |
| 相机布局 | 实时遮挡单独存 `Cover`/`LiveFaceSession`，不进 `camera_layout.json` | 相机页固定贴纸/手动贴纸行为和持久化不变，也不破坏「相机布局不含 follow」的约束 |

## 3. 真机验证记录（V2232A，Android 14）

### 3.1 最终干净包：任务 1 回归

见第 1.2 节；产物 `device-test/v140-final/`。

### 3.2 最终干净包：相机主路径（实时效果 + 遮挡开）

现场环境限制：这台手机屏幕朝上放在桌上，后置摄像头对着桌面/近黑画面，前置摄像头对着天花板/墙面，**镜头前没有人脸**；也没法把手机或显示器挪到镜头前。因此最终包上做了无脸主路径、界面、选择器和退路验证；人脸坐标/跟随渲染用 3.3 的临时合成脸调试包验证。

- 清掉 `shared_prefs/camera.xml` 和 `files/camera_layout.json` 后进相机页，开遮挡（默认马赛克），日志：
  - `bind: front=false, withEffect=true, withAnalysis=true, cover=true, viewPort=1019/1812, rotation=0`
  - `bound: front=false, liveEffect=true, liveCover=true, analysis=true, fallback=false, api=34`
  - `analysis: 640x480, crop=Rect(0, 60 - 640, 420), rotation=90`
  - `live face analysis: size=640x480, crop=Rect(0, 60 - 640, 420), rotation=90, t=30650509466671`
- 录 2 秒：`record start: live=true, cover=true, liveCover=true, file=null` → `first frame: cropRect=Rect(0, 0 - 1080, 1920), rotationDegrees=0, size=1080x1920, isMirroring=false, cover=true, t=…` → `live effect is running` → `recorded: 1080x1920, cropRect=Rect(0, 0 - 1080, 1920), rotation=0` → `live cover stats: live=true, analysis=45, withFaces=0, exact=29, fallback=42, detectAvgMs=54, failed=false` → `saved: content://media/external/video/media/1000068147`。录完直接成品，没进处理覆盖层，无崩溃。
- 切到前置摄像头再开遮挡：`bind: front=true, withEffect=true, withAnalysis=true, cover=true`、`analysis: … rotation=270`、`liveCover=true`；也能正常绑和分析（无脸场景 `withFaces=0`）。

### 3.3 临时合成脸调试包（验证坐标/预览/录制，不随最终包交付）

为了在没有真人的情况下量坐标，临时在分析器最前面注入一张已知位置的脸（转正前整帧归一化 `cx=0.3125, cy=0.35, w=0.1875, h=0.2`，经生产代码同一个 `AnalysisMapping.toViewport()` 换算后视口坐标正好是 `cx=0.25, cy=0.35, w=0.25, h=0.2`），并 `Thread.sleep(46)` 模拟真实检测耗时；跑完已把注入代码删干净，最终包不含它。其余链路（预览组合、`StickerLayerView.overlayStickers`、`OverlayEffect`、`drawFrameAsync`、渲染、保存、Bitmaps）全是生产代码。

- 默认模板是正方形马赛克，`FollowResolver.coverWidth` 算出的贴纸宽 = `max(0.25×1.4, 0.2×(1920/1080)×1.2) = 0.42667` 个画面宽（正方形）。
- **后置预览**（截图 `synth-rear-preview.png`）：马赛克灰块实测屏幕 bbox `[67,513]–[501,947]`，中心 `(284, 730)`，大小 `435×435`；按 `FrameBox` `[30,96]–[1049,1908]` 期望中心 `(284.75, 730.2)`、边长 `434.8`，对得上。
- **后置录制**（`synth-rear.mp4`，1080×1920，60 帧、2.000 秒）：抽第 0 帧和第 30 帧，马赛克灰块像素 bbox 都是 `[40,442]–[499,901]`，中心 `(269.5, 671.5)`、大小 `460×460`；期望中心 `(270, 672)`、边长 `460.8`，对得上，且 2 秒两端位置不漂。日志 `live cover stats: analysis=48, exact=41, fallback=26, detectAvgMs=0`（`detectAvgMs=0` 是合成路径没走检测，时间戳/放行是真链路）。
- **前置预览与录制**（`synth-front-preview.png`、`synth-front.mp4`，1080×1920，60 帧、1.995 秒）：`bind: front=true`、`analysis: rotation=270`；马赛克在同一处左上区域（目视截图/抽帧 `synth-front-0.png` 位置一致），`live cover stats: analysis=49, exact=32, fallback=37`。Android 14 预览不镜像（`mirrorX=false`），前置的检测/预览/录制坐标一致。
- 说明：合成脸只证明「已知归一化框 → 预览/成片位置」和「按时间戳放行、叠加、保存」；真实 ML Kit 在相机上的检测质量和侧脸/走动/多人表现需要真实验证，见第 5 节。

### 3.4 最终干净包：退路（录后补画）

- 用 `run-as` 写 `shared_prefs/camera.xml` 的 `live_effect_broken=true`（等价于 `markEffectBroken`/`DEBUG_FORCE_FALLBACK=true`；`DEBUG_FORCE_FALLBACK` 常量保持 false），启动相机页：
  - `live effect is marked broken; fall back to post-processing`
  - `camera page created: fallback=true, api=34`
  - `bind: front=false, withEffect=false, withAnalysis=false, cover=false`
  - `bound: front=false, liveEffect=false, liveCover=false, analysis=false, fallback=true`
- 开遮挡（按钮行出现「关闭遮挡」「换贴纸」，`cover_hint` 显示「实时遮挡在这台手机上不可用，录完后会自动补上」），录 2 秒停止：
  - `record start: live=false, cover=true, liveCover=false, file=/data/user/0/com.blockface.app/cache/record/blockFace_20261223_170151.mp4`
  - `recorded: 1920x1080, cropRect=Rect(0, 0 - 1920, 1080), rotation=90`
  - `cover fallback scan start: duration=1800ms, aspectRatio=0.5625`
  - `frames by index: delivered=18, stride=3, batch=6, stoppedAt=54 of 54` → `face scan done: tracks=0, frames=18, framesWithFaces=0, detectorInitMs=25, firstDetectMs=291, … elapsed=1761ms` → `cover fallback scan done: tracks=0`
  - `export start: input=1080x1920, frame=1080x1920, bitmap=1080x1920, trim=none, animated=false` → `export done: 1920x1080, frames=54` → `saved: content://media/external/video/media/1000068149`
  - 完整日志 `device-test/v140-final/v140-fallback-logcat.txt`；中间文件在收尾后已删。
- 这次录到的全是黑/无脸画面，扫出 `tracks=0`，所以「扫出轨迹→配跟随贴纸→导出」这一段在真机上没有走到；它的两个组成部分（`withCoverStickers` 配贴纸、离线扫描、跟随导出）都有单测，后两者在 1.3.0 真机验证过。真实人脸录像的退路请龙哥用下面清单补验。
- 取消也验了：退路开着遮挡录 8 秒，停止后约 1 秒在扫描进度中拍「取消」（覆盖层按钮中心约 (540, 1315)），之后日志只有 `cover fallback scan start: duration=7833ms, aspectRatio=0.5625`，没有 `face scan done`/`export start`/`saved`，`cache/record` 为空（中间文件已删），相机页回到可录制状态。

### 3.5 最终干净包：选择器和旧功能

- 「遮挡人脸」点开（默认马赛克）→「换贴纸」→ 选内置「爱心眼笑脸」：面板关闭，页面仍显示「关闭遮挡」「换贴纸」，无报错；再开面板选「从相册选图」，系统选择器选中推到手机的一张 PNG，返回后 `files/stickers` 新增一个 2,469 字节的复制文件，说明相册图导入/加载成功（`run-as ls files/stickers` 核过）。
- 关掉遮挡会重新绑定去掉效果队列和分析流（`withEffect=true, withAnalysis=false, cover=false`）；切换前后摄像头、开始/停止录制、录制完成保存、`live effect is running`（10 帧后）、录制红点/时长提示的界面逻辑未改，真机走通过录制的起停和成片保存。
- 相机布局文件里没有写入任何 `tracks`/`follow`（测试中清空过 `files/camera_layout.json`；实时遮挡的 `Cover`/`LiveFaceSession` 不持久化，退路的跟随布局只在内存里临时用，不写 `camera_layout.json`）。

## 4. 未验证 / 需要龙哥验的清单

手机现场没有人脸也不能移动/摆位，以下没在最终包上用真人验过：

1. **真实人脸实时检测/遮挡**（前后摄、脸走动/靠近/远离/侧脸/低头、多人同框、强光/逆光/暗光）：请龙哥对着后置和前置各录一段（走动、靠近、侧脸、两个人），确认预览贴纸跟着脸、成片逐帧看贴纸盖住脸；重点看检测漏检时停留期间贴纸是否够大、移动快时有没有边缘露出（可能需要调 `LiveFaceSession.STALE_GROW_PER_SECOND`、`HOLD_MS` 或 `COVER_WIDTH_SCALE/COVER_HEIGHT_SCALE`）。
2. **真实人脸走退路**：清 `camera.xml` 后把 `DEBUG_FORCE_FALLBACK` 改 true（或写 `live_effect_broken=true`）再录一段有脸的，确认录完出现处理进度、取消可用、成片 `animated=true` 且跟随贴纸盖住每张脸；另外可试取消和扫描失败提示。
3. **录制中检测失败转补画**：正常很难人为触发，需要造异常时核实 `live cover failed during recording; post-processing the recording` 路径（当前代码走待定相册记录作输入，补完删原记录，未真机走到）。
4. **前置 Android 12L 及以下的镜像**：V2232A 是 Android 14（预览不镜像，`mirrorX=false`），旧系统前摄预览镜像时靠 `StickerLayerView.mirrorX` 翻转贴纸层；预览里贴纸应跟脸对齐，成片是录制流坐标（不镜像）。没在 API<33 机器上试过。
5. **其它机型/低版本**：三路流绑不上或 `OverlayEffect` 失败的自动回退（V2232A 能绑上，靠 `live_effect_broken` 验证了回退路径本身）；Android 9 及以下录后补画的文件路径和旋转元数据读取；4K/长视频发热、掉帧、内存。
6. **相机页贴纸手势和旧的手动贴纸**：实时遮挡贴纸不参与拖动/删除（设计如此）；固定贴纸仍可加/拖/删。这次没有对固定贴纸的拖拽和删除再做一轮，复用了原代码。
7. **录后补画扫出人脸后的跟随导出**：真实人脸录像的退路，见第 2 点。

## 5. 改动文件

- `model/FaceTrack.kt`：`COVER_BEFORE_START_MS=500`、`coverAt()` 起点前 0.5 秒提前盖。
- `model/StickerLayout.kt`：`withCoverStickers(tracks, template)`（相机退路配遮挡跟随贴纸）。
- `geometry/FollowResolver.kt`：`coverStickers(template, faces, frameHeightToWidth)`。
- `geometry/AnalysisMapping.kt`（新）：分析帧整帧归一化框 → ViewPort 裁切归一化框。
- `vision/LiveFaceBitmap.kt`（新）：分析帧位图按旋转量转正（矩阵对应 `FrameTransform.toUpright`）。
- `vision/LiveFaceSession.kt`（新）：在线轨迹、停留/放大/回看、多脸。
- `vision/MlKitFaceDetector.kt`：构造参数 `enableTracking`；`detectBlocking(Bitmap)`；注释记录真机假脸发现；`detect(Bitmap)` 行为不变。
- `ui/camera/CameraViewModel.kt`：遮挡状态/接口、实时分析流和分析线程、`OverlayEffect(queueDepth=2)`、预览 `liveFaces`、`drawOverlay` 叠画跟随贴纸、录制失败标记与收尾判定、录后补画扫描+跟随导出+进度/取消、`readVideoInfo`、修复 `live_effect_broken` 启动读取。
- `ui/camera/CameraCoverPolicy.kt`（新）：收尾去向纯逻辑。
- `ui/camera/CameraFragment.kt`、`res/layout/fragment_camera.xml`、`res/values/strings.xml`：遮挡人脸按钮行、提示、贴纸选择/相册选图、预览 `overlayStickers`。
- `ui/editor/StickerLayerView.kt`：`overlayStickers`（只画、不命中/选中）。
- `app/build.gradle.kts`：`versionCode 7`、`versionName 1.4.0`。
- 单测：`geometry/AnalysisMappingTest.kt`（新，5）、`vision/LiveFaceSessionTest.kt`（新，9）、`ui/camera/CameraCoverPolicyTest.kt`（新，5）、`geometry/FollowResolverTest.kt`（+2）、`model/StickerLayoutTest.kt`（+1）、`model/FaceTrackTest.kt`/`vision/FaceScanTest.kt`/`geometry/FollowResolverTest.kt` 里起点前 0.5 秒规则的调整（总 183）。
- 文档：`docs/phase-camera-face-follow.md`（本文件）、`docs/phase-face-follow-fix.md` 规则说明、`AGENTS.md`。

## 6. 测试产物（`device-test/v140-final/`，不在工程里）

- `v140-task1-logcat.txt`、`final-a.mp4`、`cover.txt`、`cover-per-frame.csv`、`diff.txt`（任务 1 回归）。
- `v140-fallback-logcat.txt`（退路）。
- 合成脸验证（临时调试包）：`synth-rear.mp4`、`synth-rear-0.png`、`synth-rear-preview.png`、`synth-front.mp4`、`synth-front-0.png`、`synth-front-preview.png`（另有缩略图版本）。
- 临时目录 `C:\Users\NINGMEI\AppData\Local\Temp\opencode\` 里有 1.3.0 小修包副本、过程测试录像 `q0/q1/q2.mp4` 等，不属于工程。
