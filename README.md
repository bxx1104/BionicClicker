# 仿生点击器（BionicClicker）v1.6（Rust 内核版）

Android 自动点击器：无障碍手势 / Root（su）两种点击方式 + 悬浮窗控制 + 多点位轮询。

v1.6 变更（新增 Root 点击方式，点击随机逻辑不变）：
- **点击方式可选**：主界面新增「点击方式」卡片 ——「无障碍手势（免 Root）」（默认）或「Root（su 注入）」。
- **Root 方式**：`RootShell` 持有一个常驻 `su` shell（只需授权一次），每次点击执行 `input tap x y`（短按）或
  `input swipe x y x y pressMs`（有按压时长时原地按住），**无需开启无障碍服务**，只需悬浮窗权限。
- 点击坐标、按压时长、间隔/抖动/停顿全部仍由 Rust 内核计算，`ClickChannel` 只替换「注入」这一层，Root 与无障碍共用同一套随机逻辑与节拍目标。
- Root 路径会测量 `input` 命令自身耗时并从目标周期中扣除：非等待模式目标周期 = 算法 sleep；等待模式（普通模式）目标周期 = press + sleep。
  若算法间隔短于命令耗时（每次 `input` 约 0.1–0.3s），实际节奏以命令返回为准；慢速完全随机（0–2 秒）不受影响。
- 权限准备卡新增「Root 权限（su）」行与「检测」按钮（后台线程执行 `su -c id` 验证 uid=0，结果本地缓存）；
  选择 Root 方式时「开始任务」不再要求无障碍服务，但仍校验悬浮窗权限与点位。
- 首次点 ▶ 时由 `FloatingService` 在 IO 线程打开 su shell（触发 root 授权弹窗，最多等待 20s）；失败/中断会提示并停止任务，不盲点。
- 测试：Android 侧 27 项 Robolectric 用例（新增 6 项：Root 通道无无障碍点击、慢速 0–2s 随机、Root 不可用停止、通道中断关闭、
  Root 方式跳过无障碍门禁、Root 方式仍需悬浮窗 / 选择持久化）。

v1.5 变更（Rust 重构，点击逻辑不变）：
- **点击决策全部迁入 Rust 内核 `libbionic_core.so`**：三种模式、随机源、坐标抖动、间隔算法、点位轮询、结束判定、点击计数。
- Kotlin 侧退化为壳层：只保留 Activity UI、悬浮窗 WindowManager 操作、无障碍 `dispatchGesture`、配置串存取。
  AccessibilityService 与悬浮窗必须由 Android 框架的 Java 类实现，因此这两处不可能放进 Rust。
- 随机源复刻 Kotlin `Random(seed)` 的 xorwow 实现，**同一 seed 下与 Kotlin 逐位一致**（`rust/tests/rng_parity.rs` 用固定期望值锁定）。
- 测试：Rust 侧 15 项（引擎断言与原 Kotlin `EngineTest` 一一对应 + 调度器 + 序列一致性），Android 侧 20 项
  Robolectric 用例直接加载宿主 `.so`，跑真实内核。
- 配置与点位改由内核持有，Kotlin 只存一条 `core_v15` 串；首启自动迁移 v1.4 的散装键，无需重设。

构建：
前置：JDK 17、Android SDK（platform 34 + build-tools 34）、Android NDK r27、Rust stable。

```bash
# 1. 装 NDK 后，把 rust/.cargo/config.toml 里三个 linker 路径改成你本机的 NDK 路径
#    <NDK>/toolchains/llvm/prebuilt/<host>/bin/aarch64-linux-android26-clang 等

# 2. 加交叉编译目标
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android

# 3. 内核单测（纯宿主，不需要设备）
cd rust && cargo test

# 4. 打包：preBuild 会调 cargo 交叉编译三种 ABI 并写入 app/src/main/jniLibs
cd .. && ./gradlew :app:assembleDebug
```

产物为 `app/build/outputs/apk/debug/app-debug.apk`（debug 签名，仅供自用与测试）。


v1.4 变更（需求调整）：
- 「开始任务」只拉起悬浮窗待命，不自动点击；点控制条 ▶ 才倒计时开跑。
- 新增间隔方案（默认慢速完全随机）：每次点击周期在 1–2000ms 内连续均匀随机（2 秒内完全随机），
  按压时长压缩到不超过周期以保证手势完整；可选「跟随模式节奏」恢复原算法间隔。
- 回归测试 20 项：含不自动开始、0–2s 均匀间隔分布与周期精确性。

v1.3 变更（真机反馈修复）：
- 修复「靶标显示时点击无效、隐藏后才正常」：注入手势会命中坐标处最上层可触摸窗口（即靶标自身）。
  运行中靶标窗口动态加 FLAG_NOT_TOUCHABLE（保持显示、触摸穿透）；暂停/停止恢复可触摸供拖动校准。
- 回归测试：运行中靶标不可触摸、暂停后可触摸（17 项测试）。

v1.2 变更（自测修复）：
- 修复并发竞态：连续「开始」/倒计时残留协程可能产生双点击循环；现在 startJob/runJob 统一取消。
- 修复普通模式手势等待挂死：回调 3s 超时后继续节奏，不再卡死任务。
- 新增运行中配置同步：主界面改点位/加载方案后通过 ACTION_REFRESH 同步到悬浮服务。
- 修复低倍率丢点击：速度倍率 ≠1 时按压时长随倍率缩放且休眠不短于按压，避免手势互相取消。
- 悬浮窗权限被收回时不再"盲点"：直接提示并退出服务。
- 点位全部禁用/删除时运行中任务给出提示并停止。
- 自测方式：Robolectric 在 JVM 真实启动 Activity/Service、推进主 Looper 跑点击循环（16 项测试）。

v1.1 变更：
- 修复靶标与点击落点不一致：悬浮窗加 `FLAG_LAYOUT_IN_SCREEN`，布局原点与手势坐标系统一为整屏物理坐标；中心放置/分辨率校验改用真实屏幕尺寸。
- 新增「点击速度倍率」滑杆（0.25×–4×，1× = 原版节奏）与「坐标偏移范围」滑杆（0–100px，默认 20）。
- 数字输入框加固定标签（开始倒计时秒数、目标数量、点击间隔），避免有值时看不懂含义。

## 三种点击模式

| 模式 | 坐标 | 间隔 | 按压 |
|---|---|---|---|
| 普通 | 固定 | 用户设定（≥20ms），等手势完成后计时 | 100ms |
| 仿生 | ±20px 整数均匀随机偏移 | 110ms 起步，每满 300 次 +30ms，基础值封顶 510ms，再叠加 ±15ms 均匀抖动 | 固定 100ms，发起后立即计时 |
| 超级仿生 | 高斯 σ=7px + 手部漂移游走，截断 ±22px | 疲劳基线 + 均值回归游走(±25ms) + 高斯抖动 σ=10ms；3% 概率 4–8 次 0.78× 加速连击；1.2% 概率 0.6–1.8s 微停顿；0.4% 概率 2.5–5s 长停顿 | 高斯 N(90,18)ms，截断 55–160ms |

仿生模式与开源项目 **FingerLike（MIT）** 的仿生逻辑逐字一致，源码出处：
- `lib/providers/clicker_state.dart` → `_executeClickTask()`
- `lib/constants/clicker_constants.dart`
- `android/.../ClickerAccessibilityService.kt`、`MainActivity.kt`
项目地址：https://github.com/shichen437/FingerLike

多点位规则：按序号 1→2→…→N 轮询，每点每轮 1 次；疲劳计数 i 全局累计（跨点位不重置）；
「开始」归零，暂停/继续不重置。坐标不做边界裁剪（与原版一致）。
速度倍率与偏移范围可调：默认（1.0×、20px）下仿生模式与原版逐字一致；偏离默认值即为用户自定义节奏。

## 功能
- 悬浮控制条：开始/暂停、停止、添加/删除点位、显示/隐藏靶标、设置、收起为悬浮球、关闭；可拖动。
- 悬浮球：显示已点次数，拖动移动，点击展开控制条；大小/不透明度可调。
- 编号靶标：拖动改坐标（运行中改动下一轮生效），长按禁用/删除。
- 结束条件：无限循环 / 总点击次数 / 总轮数；开始倒计时 0–10 秒。
- 方案保存/加载（本地 JSON，多套命名）。
- 深色/浅色/跟随系统主题。
- 可选运行日志（CSV：序号/时间戳/坐标/按压/间隔），目录 `Android/data/com.liuxi.bionicclicker/files/logs`。
- 息屏自动暂停；分辨率变化提示重新校准；前台服务通知栏一键停止。

## 编译
环境：JDK 17、Android SDK（platform 34 + build-tools 34.0.0）、Gradle 8.9。

```bash
# local.properties 写入 sdk.dir=/你的/sdk 路径
gradle assembleDebug          # 产物 app/build/outputs/apk/debug/app-debug.apk
gradle testDebugUnitTest      # 引擎参数单元测试
```

## 安装与授权
1. 安装 APK（debug 签名，可直接侧载）。
2. 首次启动按引导开启：无障碍服务（本应用）、悬浮窗权限；Android 13+ 允许通知。
3. 添加点位 → 选模式 → 开始；退到后台后拖动靶标校准，悬浮条控制运行。

## 声明
随机算法参考 FingerLike（MIT 协议），详见应用内「关于」；原版权声明保留于仓库根目录 `NOTICE` 文件。请遵守目标应用的使用条款。