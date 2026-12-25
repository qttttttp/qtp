# ht 服务端（安卓 4.0 兼容 + 高版本免 root）

配套手机端 `ht遥控/main.lua` 的电视端服务。纯 Java Android 项目，零第三方依赖，
`minSdkVersion 14`（安卓 4.0）可直接跑在旧电视/盒子上；在安卓 5.0+/7.0+ 上可**免 root**
实现几乎所有遥控功能。

---

## 1. 双引擎与可行性

服务端内置两套执行引擎，按「引擎模式」自动或手动选择：

| 引擎 | 适用 | 能力 |
|---|---|---|
| **root 引擎** | 已 root 的设备（含安卓 4.0） | 全功能：任意 keyevent、点击、滑动、截图、文字、应用、输入法 |
| **无障碍引擎（免 root）** | 安卓 7.0+（API 24+），无需 root | 点击/滑动/长按、媒体键、音量、HOME/返回/最近任务/电源菜单、文字输入、应用列表/打开、截图（MediaProjection） |

| 设备条件 | 可行性 |
|---|---|
| 已 root | ✅ 全部 10 类命令 |
| 无 root + 安卓 7.0+，已开启无障碍与截屏授权 | ✅ 绝大多数命令（媒体键/音量/导航/点击/滑动/截图/应用/文字） |
| 无 root，未开启无障碍 | ⚠️ 仅应用列表/打开等非输入类；其余返回明确 `ERR` 提示如何开启 |

**关于「所有功能」的诚实说明**：Android 把「注入任意硬件按键码」（电源键、Dpad 方向键、
tab、菜单键等真正的 `keyevent`）用系统签名权限 `INJECT_EVENTS` 保护，
**无 root 无法直接注入**。免 root 模式下这类键的处理：

- 媒体键（播放暂停/快进/快退/上下曲）→ `AudioManager.dispatchMediaKeyEvent` ✅ 完全可用
- 音量 ±、静音 → `AudioManager` ✅ 完全可用
- 桌面/返回/最近任务/电源菜单/锁屏 → 无障碍全局动作 ✅ 可用
- 关机 → API 28+ 弹电源菜单（用户确认）；低版本需实体电源键
- **数字键 0~9** → ✅ 走「输入」通道，见下方专门说明
- 方向键等硬件键 → 无 root 无法注入，建议用手机端「取点」视图点击屏幕对应位置代替

### 数字键为什么免 root 也能用（Tasker / ADBKeyboard 式）

数字键（客户端发来的 KEYCODE_0~9，即 `~按键~7`~`~按键~16`）不注入硬件 keyevent，
而是**把数字当文本输入进去**——这正是 Tasker / ADBKeyboard 的做法。服务端内置了一个
输入法 `HtIme`，用 `InputConnection.commitText` 上屏，三级通道依次尝试：

1. **内置输入法**（推荐）：把「ht遥控输入法」设为当前输入法 → 数字经广播交给它上屏；
   **即使当前没有输入框焦点，命令仍返回发送成功**（广播已发出），不会报 ERR。
2. **无障碍追加**：已开无障碍且窗口有焦点输入框时，用 `ACTION_SET_TEXT` 追加（多位台号不互相覆盖）。
3. **广播兜底**：以上都不满足仍广播文本并回 `OK(已发送数字…)`，提示用户设置输入法。

客户端十位拼接是逐位发送的（先十位后个位），服务端用**追加**方式保证拼出正确的多位台号。

**设置方法**：主界面点「输入法设置（数字键用）」→ 系统输入法列表里启用「ht遥控输入法」
并设为当前输入法。之后数字键即走输入法通道发送。


App 启动时自动检测 root / 无障碍 / 截屏授权 / input 各子命令，主界面实时显示；点「重新检测」刷新。

---

## 2. 主界面可调整的设置（已加入 UI）

| 设置项 | 说明 |
|---|---|
| **应用图标** | 已内置遥控器样式图标（各密度），桌面与通知栏均显示；通知栏小图标为白色剪影，兼容高版本 |
| **引擎模式**（点击循环切换） | 自动（优先 root，回退无障碍）/ 仅 root / 仅无障碍 |
| **开启无障碍服务** 按钮 | 有 root：直接写入系统启用列表，**免在列表里翻找、一键开启**；无 root：直达本服务详情页（API 24+）。状态区分「系统已勾选」与「服务已连接」 |
| **截屏授权** 按钮 | 弹系统 MediaProjection 授权；**App 打开时会自动申请一次**（仅当 screencap / 无障碍截图都不可用且未授权时），也可手动点。有 root 时自动执行 `appops set <pkg> PROJECT_MEDIA allow` 免后续弹窗，无 root 可在电脑执行一次 `adb shell appops set com.htserver PROJECT_MEDIA allow` |
| **输入通道**（点击循环切换） | 内置输入法 / 第三方广播 / 内置+广播。第三方广播走可编辑的发送 intent（默认 Trime `com.osfans.trime.Commit_tasker`），**接收端在你自己的 Lua 脚本里**，服务端只负责发 |
| **编辑第三方广播协议** 按钮 | 自定义发送的 action、extra 键名、文字前缀（默认 `text=a`+文字），适配任意广播上屏方案 |
| **截图模式** | 已固定为**会话保活**，开关已移除。授权一次后反复复用同一投影，绝不主动 stop（MIUI/华为等一次性令牌机型 stop 后就再也用不回），代价是「正在共享屏幕」通知常驻 |
| **复制日志 / 清除日志** 按钮 | 一键复制运行日志到剪贴板、清空内存日志，便于反馈问题 |
| **命令端口 / 图片端口** | 默认 8765 / 8888，保存后自动重启服务。**两个填成同一个数字 = 单端口模式**：命令与图片共用一条监听，客户端「编辑→端口配置」里把画面端口也填这个数即可 |
| 重新检测 / 重启服务 / 停止服务 | 运维操作 |
| **权限设置（后台弹窗/自启动）** 按钮 | 直达本应用的系统「应用信息」详情页，开启「后台弹出界面 / 自启动 / 关联启动 / 省电无限制」。**这是「应用开」在 MIUI/HyperOS 上生效的前提** |
| **通知栏点击退出** | 下拉点击常驻通知即「停止服务 + 退出 App 进程」，无需回主界面操作；通知文案实时显示本机 IP、命令端口 |
| 运行状态 | 已去除顶部提示区，各状态直接显示在对应按钮上：引擎按钮显示 root 有无、无障碍/截屏按钮显示已开启✓/点开启✗、输入法按钮显示是否当前、通道按钮显示当前通道 |

> 主界面为统一高度的按钮网格（无参差的提示文字），所有状态实时刷新到按钮文案里。本机 IP 同时显示在通知栏，便于手机端连接。

### `~获取应用~` 命令参数

| 发送命令 | 返回内容 |
|---|---|
| `~获取应用~` / `~获取应用~第三方` | 第三方应用（默认） |
| `~获取应用~系统` / `~获取应用~system` | 系统应用 |
| `~获取应用~全部` / `~获取应用~all` | 全部应用 |
| `~获取应用~微信`（任意文字） | 在全部应用里按**名称/包名**模糊搜索 |

返回每行 `名称 包名`（兼容客户端解析）。无需 root，走 PackageManager（兼容 Android 4.0+），按名称排序。

### 为什么无障碍列表里找不到本应用（及解决办法）

无障碍服务在系统列表里显示的是**服务名**「ht 服务端无障碍（遥控本机用）」，而非应用名，且部分国产 ROM 会折叠/过滤第三方服务。本版本做了三重保障：

1. **有 root**：点「开启无障碍服务」直接写 `Settings.Secure`，无需在列表里找到它。
2. **无 root**：点按钮直达本服务的系统详情页（API 24+），直接打开开关。
3. **状态可查**：界面显示「无障碍(系统)」= 系统里是否真的勾选（读 `Settings.Secure`），并单列「服务未连接」提示，避免误判。

### 关于截屏的「共享屏幕通知」与授权弹窗（重要：真机修复说明）

- **血泪教训**：早期版本「截完 5 秒自动 stop 投影」想让通知消失，结果在 MIUI 上出现你日志里的现象——**第一次截图成功，之后全部 `MediaProjection 截图失败`**。原因是 MIUI 的授权 token 是**一次性**的：`stop()` 后（`W 系统已停止屏幕投影`）再用旧 token 重建投影必然失败。
- **默认改为「会话保活」**：拿到授权后保持投影会话存活、反复复用同一投影截图，**永不主动 stop**——截图稳定，代价是「正在共享屏幕」通知常驻（系统级提示，无法应用层隐藏）。这是稳定性与通知的权衡，推荐保持默认。
- **「截完即停」已移除**（2025-12-11c）：它只在截图频率极低时有意义，而且会让一次性令牌机型每次都要重新授权；保活才是稳定路径。
- **免授权弹窗**：`appops set <pkg> PROJECT_MEDIA allow`（Tasker 同款）。本版本有 root 时自动执行；无 root 在电脑执行一次 `adb shell appops set com.htserver PROJECT_MEDIA allow` 即可永久免弹窗。
- **root 设备**走 `screencap -p`，完全不经 MediaProjection、无此通知、无授权流程——最省心。
- **为什么不能用「无障碍读取视图再重绘」代替截图**：无障碍 `AccessibilityNodeInfo` 只能拿到控件的**语义信息**（文字、类型、边界矩形），拿不到真实像素，也拿不到视频/图片/自绘 View/Canvas 的内容。用它能画出的只是「文字+方框」示意图，不是屏幕画面，因此截图只能走 `screencap` 或 `MediaProjection`。

### 第三方输入法广播（接收端在 Lua）

数字键/文字输入走「输入通道」，切到「第三方广播」时服务端发一个 intent（接收端是你自己 App/Lua 里的 BroadcastReceiver，服务端不含接收代码）。点「编辑第三方广播协议」可配置**完整 Intent：任意个 extra、package、category、flags、data、type**，值里用 `%TEXT%` 占位本次文字。

配置串每行一条、`|` 分隔（「编辑」弹窗里有说明，带「恢复默认」）：

```
A|com.osfans.trime.Commit_tasker      # action
PKG|包名                              # 可选，指定接收方包名
CAT|android.intent.category.DEFAULT   # 可选，可多行（多个分类）
FLAG|268435456                        # 可选，十进制 Intent flags
DATA|content://...                    # 可选，setData
TYPE|text/plain                       # 可选，setType
E|s|text|a%TEXT%                      # extra：可多行；类型 s/i/l/b/f=字符串/整数/长整/布尔/浮点
E|i|count|3                           # 例：再附加一个整数参数
E|b|force|true                        # 例：再附加一个布尔参数
```

- `%TEXT%` 发送时替换为本次数字/文字；不含占位符的 extra 作为**固定参数**每次都带上（便于一次广播传多个参数给 Lua）。
- 默认配置即 Trime：`A|com.osfans.trime.Commit_tasker` + `E|s|text|a%TEXT%`（发送 `text=a1`）。
- 旧的「action + 单 extra + 前缀」配置会自动转换成新格式，不会丢失。
- 也可选「内置+广播」两条通道同时发。

---

## 3. 与 main.lua 的协议对照

| 客户端（`main.lua`） | 服务端实现 |
|---|---|
| TCP 扫描探测 8765 端口 | 8765 监听，GET 也返回 200 |
| `POST http://<ip>:8765/` body `k=<urlencode(命令)>` | `CmdServer` 解析 `k`，UTF-8，返回 200 + 文本 |
| `POST http://<ip>:8888/shot` （可选 `?q=<1..100>`） | **内存截图一次请求直传**：`ImageServer` 调 `dispatcher.screenshotBytes(q)` → root `screencap -p` 读 stdout / 无 root MediaProjection → 图片字节直接作响应体（q=0 或省略为 PNG；q>0 为 JPEG，高频预览用）。**不落盘** |
| `GET http://<ip>:8888/file/Download/<stamp>.png` | 旧取文件方式：`ImageServer` 从 `screenshots/` 返回 PNG（客户端未升级时的回退通道） |

命令对照（`~命令~参数`），每个命令先按引擎模式选 root/无障碍实现：

| 命令 | root 引擎 | 无障碍引擎（免 root） |
|---|---|---|
| `~按键~<码/名>` | `input keyevent`，长按 `--longpress` | 媒体键/音量/HOME/返回/最近/电源菜单用公开 API；数字键走输入法输入（见上）；方向键提示用取点代替 |
| `~点击~x y` | `input tap` / `sendevent` | 无障碍 `dispatchGesture` 点击 |
| `~滑动~x1 y1 x2 y2 200` | `input swipe` / `sendevent` | `dispatchGesture` 滑动 |
| `~右击~` | 上次坐标长按 | `dispatchGesture` 长按 |
| `~输入~文本` | `input text` / ADBKeyboard（中文） | 无障碍 `ACTION_SET_TEXT` 写入焦点输入框（支持中文） |
| `~设输入~文本`（2025-12-10l 新增） | `input text`（仅追加） | 无障碍 `ACTION_SET_TEXT` 把焦点输入框**整段替换**为文本。客户端「实时同步输入」用它：一次一条命令，新增/删除/中间编辑都正确，且无多请求乱序问题（无 root 下 `KEYCODE_DEL` 注入会被拒，回删不可用，这是唯一可靠的删除手段） |
| `~截屏~<stamp>` | `screencap -p` | MediaProjection 截屏（需一次授权） |
| `~获取应用~[参数]`（参数见上节：空/系统/全部/名称关键字） | `PackageManager`（无需 root，带名称，按名称排序） | `PackageManager.getInstalledPackages` |
| `~应用开~<包名>`（也支持 `包名/Activity`） | `monkey` / `am start` | 无障碍服务上下文 `startActivity` 优先，回退应用上下文，并用前台窗口事件验证真实结果 |
| `~应用关~<包名>` | `am force-stop` | 后台直接 kill；前台先按 HOME 回桌面再 kill（关不掉才回退无障碍强停） |
| `~切换输入法~<序号>` | `ime list -s` + `ime set` | 打开输入法设置让用户选（无 root 无法静默切换） |

普通命令响应体客户端只做一行显示；应用列表必须保留换行。

> **`~应用开~` 在 MIUI/HyperOS 上不生效怎么办**：国产 ROM 会**静默拦截**后台服务发起的 `startActivity`（不抛异常），旧版因此误报 `OK` 却没真正打开。本版已改为**优先从已连接的无障碍服务上下文启动**（后台限制更宽松），启动后**用无障碍的前台窗口事件确认目标应用真的到了前台**才返回 `OK`，否则明确返回 `ERR`。若仍失败，请点主界面「权限设置」按钮，为本 App 开启 **后台弹出界面 / 自启动 / 关联启动 / 省电无限制** 四项权限后再试。TV 应用可尝试 `包名/Activity` 完整组件形式。

---

## 4. 构建与安装

### 方式 A：GitHub Actions 云端打包（推荐，无需本地环境）

工程已内置 `.github/workflows/build.yml`，把 `ht-server-android` 目录作为仓库推送即可自动构建：

1. 在 GitHub 新建仓库，把本工程全部文件（**含隐藏的 `.github` 目录与 `gradle/wrapper/gradle-wrapper.jar`**）推到 `main` 或 `master` 分支。
2. 推送后自动触发，也可在仓库 **Actions** 页手动点「Run workflow」。
3. 构建成功后，在该次运行的 **Artifacts** 里下载 `ht-server-apk`：
   - `ht-server-release-signed.apk` — 用你配置的密钥签名，**可直接安装**（配好 Secrets 后产出，推荐）。
   - `app-debug.apk` — 调试签名，可直接安装。
   - `app-release-unsigned.apk` — 未签名（未配置签名 Secrets 时才有）。
4. Workflow 使用 JDK 17 + Android SDK 34 构建 AGP 8.1.4 / Gradle 8.2；首次约 3–5 分钟，依赖会被缓存加速。

> **关于「构建时间对不上」——时区问题**：GitHub Actions 的 runner 全程使用 **UTC**，Actions 页面显示的 run 时间、日志时间戳、`schedule` cron 触发时刻都是 UTC，**比北京时间慢 8 小时**（例：页面显示 01:00 = 北京 09:00）。这是正常现象，不是构建出错。注意 job 里写 `env: TZ: Asia/Shanghai` 只影响脚本内 `date` 的打印，**不改变 GitHub 页面时间和 cron 触发时刻**（cron 由 GitHub 调度器按 UTC 计算）。
> - 想让日志里打印北京时间：脚本里用 `TZ=Asia/Shanghai date '+%F %T'`（或 `date -d '+8 hours'`）；若精简镜像无 tzdata，用 `date -u -d '+8 hours'`。
> - 想让 cron 在北京时间 09:00 触发：写成 `cron: '0 1 * * *'`（UTC 01:00）。
> - 想给 APK 文件名带北京时间：`NAME_TS="$(TZ=Asia/Shanghai date +%Y%m%d_%H%M%S)"` 再拼进文件名/artifact 名。

#### 配置 APK 签名密钥（让 release 自动签名）

签名密钥不进仓库，而是放在 GitHub Secrets：

1. 在你提供的 `signing_secrets.txt` 里拿到两项值（密钥已生成好，无需自己生成）。
2. 仓库页面 → **Settings → Secrets and variables → Actions → New repository secret**，添加两条：
   - `KEYSTORE_BASE64` = 那一长串 base64（约 3000 字符，整行完整复制，别漏字符）。
   - `KEYSTORE_PASSWORD` = 密码串。
3. 重新运行 workflow，签名步骤会把密钥解码、对 release 签名并验证，产出 `ht-server-release-signed.apk`；未配置或 fork 的 PR 中会自动跳过签名，不阻塞构建。

> 密钥别名固定为 `htserver`，已写在 workflow 里，无需配置。密钥库为 JKS / RSA 2048 / 有效期 10000 天。
> **密钥一旦丢失将无法给同一应用升级覆盖安装**，请妥善保存 `signing_secrets.txt` 与 `ht-release.jks`。

> **关于目录结构**：workflow 内置「重组工程」步骤，会自动定位 Java 源码 / Manifest / 资源并重建标准 Android 目录、写入正确的 `build.gradle`，因此即使推送时文件被平铺到仓库根目录也能编译。只要保证 **Java 源码、`AndroidManifest.xml`、`res/` 这三样都推上去**即可，目录怎么放都能识别。前提：源码里要有 `HtService.java`（作为定位锚点）。

### 方式 B：本地 Android Studio 构建

1. Android Studio 打开工程（AGP 8.1.4 + Gradle 8.2，工程已自带 Gradle Wrapper，首次联网下载依赖即可）。
2. **Build → Build APK(s)**，产物 `app/build/outputs/apk/debug/app-debug.apk` 安装到电视/盒子。
3. 打开 App：
   - 选引擎模式：有 root 选「自动」即可；无 root 选「自动」或「仅无障碍」。
   - 无 root 必做两步：点「无障碍设置」找到本 App 开启；点「截屏授权」并允许。
   - 端口默认 8765/8888，改后点「保存端口」（需与手机端「编辑→端口配置」一致）；两者填相同数字即单端口模式。
4. 允许自启动与后台运行（保证服务常驻）；服务为前台服务，通知栏常驻。
5. 手机端 `main.lua` 扫描或直接填电视 IP 即可连接。

> 工程已用 `javac` + Android SDK `android.jar` 全量编译通过（29 个 class）；
> HTTP 层通过 POST 表单 + UTF-8 端到端验证。真机 APK 构建与命令实际效果需在目标设备验证。

---

## 5. 已知限制与可调整点

- **图片路径**：客户端默认 `/file/Download/<stamp>.png`，`ImageServer.PREFIX` 固定该前缀；
  手机端改了下载路径就同步改 `ImageServer.java` 的 `PREFIX`。
- **全屏键**：`KeyMap.resolve()` 中映射到 `KEYCODE_TV`，不同厂商可改这一行。
- **中文输入（root 模式）**：需安装并启用 ADBKeyboard；无障碍模式用 `ACTION_SET_TEXT` 直接写入，无需它。
- **4.0 的 sendevent**：降级注入用绝对坐标 BTN_TOUCH（code 272），适配电阻屏/鼠标型设备；
  多点屏可能要按实际 event 码微调 `TouchInjector`。
- **无 root 的硬按键**：电源/方向等真正 keyevent 受系统权限限制，见第 1 节说明；
  数字键已改走内置输入法输入通道（见第 1 节），需设为当前输入法。
- **无认证**：协议与 main.lua 一致无鉴权，仅局域网使用，勿映射公网。

---

## 6. 工程结构

```
ht-server-android/
├── app/src/main/java/com/htserver/
│   ├── MainActivity.java         # UI：统一按钮网格，状态显示在按钮上
│   ├── HtService.java            # 前台常驻服务，启动两个 HTTP 端口；通知显示 IP/端口，点击退出
│   ├── BootReceiver.java         # 开机自启
│   ├── StopReceiver.java         # 通知点击：停止服务 + 退出 App 进程
│   ├── CmdServer.java            # 8765：POST k=<命令>
│   ├── ImageServer.java          # 8888：GET 截图
│   ├── TinyHttpServer.java       # 零依赖 HTTP 服务
│   ├── CommandDispatcher.java    # 命令解析 + 双引擎路由
│   ├── Shell.java / RootEnv.java # root 执行 / 能力检测
│   ├── TouchInjector.java        # root 触摸注入（input/sendevent）
│   ├── HtAccessibility.java      # 无障碍服务（免 root 手势/全局动作/文字追加）
│   ├── HtIme.java                # 内置输入法（数字键经 commitText 上屏，Tasker 式）
│   ├── ExternalIme.java          # 第三方输入法广播发送（Trime Commit_tasker，接收端在 Lua）
│   ├── NoRootExecutor.java       # 免 root 命令实现（媒体键/音量/数字/应用等）
│   ├── CaptureManager.java       # MediaProjection 免 root 截屏
│   ├── KeyMap.java / Prefs.java / L.java
├── app/src/main/AndroidManifest.xml          # 已声明 android:icon
├── app/src/main/res/
│   ├── mipmap-*/ic_launcher.png              # 遥控器图标（各密度）
│   ├── drawable-*/ic_stat_notify.png         # 通知栏白色小图标
│   ├── xml/accessibility_config.xml
│   ├── xml/input_method.xml                  # 输入法声明
│   └── values/strings.xml
└── app/build.gradle              # minSdk 14，无第三方依赖
```

## 稳定性修复（连续快速操作导致的卡死/闪退）

- **Shell 执行不再永久阻塞**（`Shell.java`）：旧版在主线程阻塞读进程 stdout，`input keyevent`/`su` 子进程偶发卡住时会永久持有 synchronized 锁，导致**连点几次音量 +/- 后整个服务卡死**（音量、截图、剪贴板全部无响应）。现改为后台线程读流 + 主线程 `waitFor(timeout)`，超时强杀进程树（含 su 子进程）。
- **截图资源必释放**（`CaptureManager.java`）：`capture()` / `captureBytes()` 的 `VirtualDisplay`、`ImageReader` 移入 finally 释放，异常路径不再泄漏 GraphicBuffer；两个方法加 `synchronized` 串行，避免并发截图导致 OOM 闪退。
- **命令锁与截图锁分离**（`Shell.java`）：旧版 `exec`/`execBytes` 共用 `static synchronized`（Shell.class 单锁），而 root 截图 `screencap -p` 会持锁最长 8 秒。图片端口（8888）截图期间，命令端口（8765）的音量/按键/剪贴板全部排队等待 → 表现为「传输几次后连不上」「连点音量卡死」。现拆成 `CMD_LOCK`（短命令）+ `CAPTURE_LOCK`（截图）两把锁，截图不再饿死命令；`hasRoot()` 缓存命中时无锁读。
- **取点截图节奏**（`CommandDispatcher.java`）：点击/输入/打开应用等命令（8765）与截图（8888）走两条独立连接并发，服务端常在电视画面还没刷新时就截图，导致「点完截到的还是点击前的旧画面」。现对画面变更命令打完成时间戳，截图前若距变更太近则等待画面稳定（约 450ms）再截；只在紧邻点击时生效，不影响正常定时预览。

## 授权状态与剪贴板修复（通知在却提示未授权 / 收剪贴为空）

- **授权状态一致化**（`CaptureManager.java` / `MainActivity.java`）：截屏授权令牌是进程内静态变量，服务 `START_STICKY` 被系统杀掉重启后必丢失，但系统投屏通知可能残留，导致「通知在、之前提示成功、日志却说未授权」。现增加 `authReason()` 诊断区分「从未授权/重启丢失/已撤销」；用失效令牌重建投影失败时主动清令牌；界面「截屏✓」改为实时读取真实授权状态，不再用启动缓存。仍显示通知只是「会话保活」模式的系统行为（无法隐藏）。
- **收剪贴板不再为空**（`CommandDispatcher.java`）：Android 10+ 后台服务读系统剪贴板常被拒绝。现「发剪贴」时把文本缓存到服务端，「收剪贴」优先读系统剪贴板、读不到自动回退缓存，保证发过的内容能收回；确实都为空时返回明确引导，客户端（main.lua）也会显示服务端详细提示而非笼统「为空」。

## 截图优先通道 + 授权死循环 + 剪贴板前台读（2025-12-10c）

- **截图优先 screencap**（`CommandDispatcher.java`）：旧版把 `screencap -p` 绑在 `root && canScreenshot()` 上（两者都要 root），无 root 的电视/盒子就直接跳过、硬走 MediaProjection——而 MediaProjection 在很多电视上取不到帧，导致「全部截图失败」。现改为**无条件先试本地 `screencap -p`**（`execBytes` 内部已处理有/无 root，通常无需 root），成功即用；仅失败才回退 MediaProjection。输出的 PNG 是原生分辨率，坐标映射不变。
- **移除授权死循环**（`CaptureManager.java`）：旧版截图失败会执行 `resultData=null; resultCode=0` 清令牌 → 界面立刻显示「✗点授权」→ 用户重新授权 → 仍是同一个取不到帧的 MediaProjection → 又失败又清令牌。现在失败**只停投影、不清令牌**，并靠 screencap 兜底，不再反复要求授权。
- **截屏按钮状态**（`MainActivity.java`）：screencap 可用时按钮显示「截屏 ✓免授权」，无需再点截屏授权。
- **收剪贴板前台读**（`MainActivity.java` / `CommandDispatcher.java`）：旧版用 Service context 读系统剪贴板，Android 10+ 判为后台读取而拒绝，导致「App 在前台、剪贴板有内容却读为空」。现优先用 MainActivity 的 Activity context（有窗口焦点时读不受限）+ 多级回退（service 读→发剪贴缓存），并在日志记录每一步（是否有焦点/是否有 clip/来源）。
- **构建标记自检**：启动日志第一行打印 `======== ht服务端构建 2025-12-10m ========`。**若日志里没有这一行，说明装的是旧 APK，本页所有修复均未生效**——必须重新构建并安装才有用。

## 截屏 Handler 崩溃修复（2025-12-10d）

- **根因**（`CaptureManager.java`）：`MediaProjection.registerCallback(callback, null)` 第二个参数传 `null`，系统内部会执行无参 `new Handler()`，**要求当前线程已调用过 `Looper.prepare()`**。而截图命令来自 HTTP 线程池线程（如 `pool-6-thread-1`，无 Looper），于是每次截图都抛：
  `java.lang.RuntimeException: Can't create handler inside thread Thread[...] that has not called Looper.prepare()`。
  无 root 设备上 `screencap` 又无权限（返回空 PNG），两个通道同时失效 → 所有截图失败、取点视图/实时预览全挂。
- **修复**：`registerCallback` 的 handler 改为 `new Handler(Looper.getMainLooper())`（主线程 Looper），不再依赖调用线程的 Looper。投影创建、VirtualDisplay/ImageReader 仍用原 `HandlerThread`，逻辑不变。
- **构建标记升级**：启动日志第一行应为 `======== ht服务端构建 2025-12-10d ========`。若仍是 `2025-12-10c`，说明装的是旧 APK，本修复未生效。
- **说明**：剪贴板收发（`~发剪贴~`/`~收剪贴~`）在日志中已正常工作，本次只改截图链路。

## 截图全黑修复：丢弃首帧空帧（2025-12-10e）

- **现象**：Handler 修好后日志已出现 `已创建屏幕投影` 和 `内存截图完成(MediaProjection): 9793 字节`，但客户端背景是**纯黑**、不是电视画面。
- **根因**：`MediaProjection` 创建 `VirtualDisplay` 后，系统会**先推一帧尚未合成的空帧**（RGBA 四个通道全为 0）。旧代码在 `onImageAvailable` 里拿到这一帧就当成结果保存了。全 0 像素的 PNG 压缩后只有几 KB（1920×1080 全透明 PNG 实测约 8.1KB，纯黑约 6.1KB，与日志里的 9793 字节吻合），解码后是**全透明**，客户端渲染即纯黑。
- **修复**（`CaptureManager.java`）：
  1. 新增 `hasVisiblePixels(buf)`：采样约 2048 个像素，四字节全 0 判定为空帧。纯黑界面 alpha=255 不会被误杀。
  2. `capture()` / `captureBytes()` 的 `onImageAvailable` 中，**1.5 秒内的空帧一律丢弃**，继续等系统真正合成出画面并打印 `丢弃空帧(第 N 帧，Xms)`；超过 1.5 秒仍为空才接受（防止真实黑屏时无限等待）。
  3. 等待循环内新增**重挂 Surface**（`setSurface(null)` → `setSurface(surface)`，最多 2 次）：静止画面（电视桌面不动）时系统可能只推一次空帧、之后不再回调，重挂能强制它重新合成并推帧。
  4. 屏幕尺寸获取改用 `screenMetrics()`：优先 `DisplayManager.getDisplay(DEFAULT_DISPLAY).getRealMetrics()`，比 Service context 下的 `WindowManager.getMetrics()` 更可靠，避免尺寸不匹配导致镜像异常。
- **验证方法**：启动日志第一行应为 `======== ht服务端构建 2025-12-10e ========`（仍是 `d`/`c` 即为旧 APK）。截图日志应出现 `丢弃空帧(第 1 帧…)` 后紧跟 `内存截图完成(MediaProjection): <几十万字节>`；字节数从 ~9.8KB 涨到几百 KB，即说明抓到的是真画面。

## 无障碍免授权截图：解决「每次都要点授权」（2025-12-10f）

- **现象**：服务每次重启，日志都是 `截屏授权状态（服务启动）: 未授权（请在本机 App 点「截屏授权」）`，必须重新点一次授权才能截图。
- **为什么**：`MediaProjection` 的授权令牌（`resultCode` + `Intent`）是**进程内静态变量**，Android 不允许跨进程持久化；进程被系统回收（重装 APK、手动结束、内存回收）后必然丢失，系统侧的投屏会话也随之销毁。这不是代码 bug，是 MediaProjection 的架构限制——**每次进程重启都要重新授权**，无 root 时无法绕过。
- **正解**：改用 **无障碍服务截屏**。`AccessibilityService.takeScreenshot()`（Android 11 / API 30+）由系统授予，用户只需在「设置 → 无障碍」里开启本服务**一次**，此后开机自启、服务重启都持续有效，完全不需要点截屏授权。
  - `res/xml/accessibility_config.xml` 增加 `android:canTakeScreenshot="true"`；
  - `HtAccessibility.screenshotPng()`：异步 `takeScreenshot` 转同步，`HardwareBuffer` → `Bitmap.wrapHardwareBuffer` → 拷贝成软件位图 → PNG；含 400ms 主动节流 + 频率限制重试一次；
  - 截图优先级变为：**screencap（root/有权限）→ 无障碍截屏（API 30+ 且无障碍已连接）→ MediaProjection（已授权时）**。
- **注意**：
  1. 需 **Android 11 及以上**。Android 10 及以下没有该 API，只能继续用 MediaProjection（每次重启需重新授权），或 root + screencap。
  2. 升级 APK 后，请到「设置 → 无障碍」把本服务**关闭再重新开启**，让系统重新读取 `canTakeScreenshot` 配置。
  3. 无障碍截屏同样无法截取 `FLAG_SECURE` 界面（系统限制）。
- **验证方法**：启动日志第一行应为 `======== ht服务端构建 2025-12-10f ========`；能力行新增 `api=33`、`a11y截图(系统支持)=true`；截图日志出现 `内存截图完成(无障碍免授权): <字节数>`，且**不再出现「未授权截屏」**。

## 授权令牌持久化：像 Tasker 一样只点一次（2025-12-10g）→ 已废弃（2025-12-10k）

- **参考做法**：Tasker 的「共享屏幕截图」只需授权一次，之后一直可用。它并不是绕过了系统限制，而是**把授权结果存了下来**——`resultData` 里封装的是 system_server 侧的 `IMediaProjection` binder 凭据，不属于本进程对象，序列化保存后新进程反序列化仍指向同一个系统对象。
- **实现**（`CaptureManager.java` + `Prefs.java`）：
  - `saveToken()`：`onActivityResult` 成功后，`resultData.writeToParcel()` → `marshall()` → Base64 → 存入 SharedPreferences（同时存 `resultCode`）；
  - `loadToken()`：服务启动时 `restore()` 读出 Base64 → `unmarshall()` → `Intent.CREATOR.createFromParcel()`，恢复静态令牌并**尝试重建投影**验证有效性；
  - 验证失败（系统已回收 / Android 14+ 同一 Intent 复用限制）才清除，并提示重新授权一次；
  - 「截完即停」模式、被拒绝授权、手动清除授权时同步删除持久化令牌。
- **效果**：覆盖安装、服务重启、进程被回收后，启动日志直接显示 `截屏授权恢复成功（本次启动无需重新点授权）`，**只有首次授权需要点一次**。
- **限制**：
  1. **卸载重装**会清除 SharedPreferences，需重新点一次（覆盖安装不影响）；
  2. **Android 14+** 收紧了规则（同一 Intent 只能 `getMediaProjection` 一次），复用可能抛 `SecurityException`，此时自动回退到重新授权或无障碍截屏；
  3. 系统主动撤销（锁屏、被其他投屏抢占、设置里撤销）仍会失效，需重新点一次。
- **验证方法**：启动日志第一行应为 `======== ht服务端构建 2025-12-10l ========`，并出现 `截屏授权已持久化（下次启动免重新授权，令牌 XXX 字节）`；下次重启后出现 `截屏授权恢复成功（本次启动无需重新点授权）`。

### ⚠️ 2025-12-10k 更正：该方案在原理上不可行，已移除

上面第 3 点的做法在真机上必然失败，实测日志：

```
W 持久化截屏授权失败: java.lang.RuntimeException: Tried to marshall a Parcel that contained Binder objects.
```

`resultData` 的 extras 里装的就是 `IMediaProjection` 的 **Binder 凭据**，而 `Parcel.marshall()` **明令禁止序列化 Binder**（Android 安全设计，防止授权凭据被随意复制/跨进程转发）。所以 MediaProjection 令牌**根本无法跨进程持久化**，进程一死就只能重新授权——这一点没有 API 可以绕过。

**「只点一次」的正确解法是无障碍截屏**（Android 11+，本项目已实现并位于截图链第 2 位）：

- 无障碍授权来自系统「无障碍」开关，**开一次长期有效**，开机自启、服务重启、进程回收都不影响；
- 截图顺序：`screencap` → **无障碍截屏(API 30+)** → MediaProjection；
- 因此 Android 11+ 设备上**根本不需要点「截屏授权」**，MediaProjection 只是老设备兜底。

本次同步移除了 `saveToken()` / `loadToken()` / `setMpToken()` 等全部无效代码，只保留 `clearMpToken()` 用于清理旧版本写入的垃圾数据；启动日志会明确提示 `截屏将优先走无障碍通道（免截屏授权，无需点「截屏授权」）`。

## 悬浮窗读剪贴板 + 前台读的致命 bug 修复（2025-12-10h）

### 先修一个真正的 bug

`MainActivity.readClipForeground()` 旧实现在「Activity 没有窗口焦点」时**直接返回 `sForeClip` 缓存**。调用方 `doGetClip()` 拿到非空结果就认为读到了，于是：

- 悬浮窗 / Service 通道**永远不会被执行**；
- 用户拿到的是**上一次「发剪贴」写进去的旧内容**，不是电视当前的剪贴板。

日志里的 `W 收剪贴：Activity 无窗口焦点，回退缓存(30字)` → `I 读剪贴板成功(前台Activity): 30 字符` 就是这个问题。

**修复**：无焦点时返回 `null`（表示"没读到"），缓存回退统一交给 `doGetClip()` 最后一步处理。

### 新增：悬浮窗临时取焦点读剪贴板（`ClipboardOverlay.java`）

Android 10 (API 29) 起，剪贴板只允许**前台且拥有窗口焦点**的应用读取，Service 后台读一律为空。思路：

1. 临时添加一个 **1×1、alpha=0.01、不可触摸、但可获得焦点**的 `TYPE_APPLICATION_OVERLAY` 窗口；
2. 轮询 `View.hasWindowFocus()`，等窗口真正拿到焦点（最多 350ms）；
3. 此时本应用被视为前台，`ClipboardManager` 可正常读取；
4. `finally` 中立即 `removeView`，把焦点还给电视当前界面。

**注意**：不能加 `FLAG_NOT_FOCUSABLE`——加了就永远拿不到焦点，方案失效。

### 读剪贴板优先级（更新后）

| 顺序 | 通道 | 前提 | 副作用 |
|---|---|---|---|
| 1 | Activity 前台读 | ht App 有窗口焦点 | 无 |
| 2 | **悬浮窗前台读** | 已授予「显示在其他应用上层」 | 读数期间短暂抢占焦点（几十~几百 ms） |
| 3 | Service 读 | 低版本/默认输入法 | 无 |
| 4 | 发剪贴缓存 | — | 可能是旧内容 |

**不能常驻悬浮窗**：常驻窗口会一直持有焦点，导致电视遥控器/按键全部落在悬浮窗上，界面无法操作。所以只在读数的那一瞬间弹出，读完立刻移除。

**开启方法**：电视「设置 → 应用 → ht服务端 → 权限 → 显示在其他应用上层 / 悬浮窗」允许。部分电视 ROM 隐藏了该权限项，若找不到则此通道不可用，会回退到 Activity 前台读。

- **验证方法**：启动日志第一行应为 `======== ht服务端构建 2025-12-10l ========`；收剪贴时出现 `悬浮窗前台读剪贴板成功: N 字符（焦点=true）`。

## 关闭应用失败修复：补权限 + 无障碍「强行停止」（2025-12-10i）

- **现象**：`~应用关~com.fongmi.android.tv` 返回
  `ERR: 关闭应用失败 java.lang.SecurityException: Permission Denial: killBackgroundProcesses()`。
- **根因**：清单里**没有声明 `KILL_BACKGROUND_PROCESSES`**，调用 `ActivityManager.killBackgroundProcesses()` 直接抛 `SecurityException`。
- **第二个限制**：即使补上权限，`killBackgroundProcesses()` 也**只能结束后台进程**，对正在前台的电视应用完全无效（系统会忽略）。而电视上正在看的播放器恰恰就是前台应用。
- **修复**（`NoRootExecutor.closeApp()`）：
  1. 清单补 `KILL_BACKGROUND_PROCESSES`（normal 权限，安装即授予）；
  2. 先用 `killBackgroundProcesses` 静默结束后台进程（无感、快）；
  3. **前台应用 → 先按 HOME 回桌面，再结束进程**（见下节，`2025-12-10j` 起为默认路径）；
  4. 上述都关不掉时，才回退**无障碍「强行停止」**：打开 `Settings.ACTION_APPLICATION_DETAILS_SETTINGS`
     → 轮询查找「强行停止 / 强制停止 / 强制关闭 / 结束运行 / Force stop」按钮 → `ACTION_CLICK` →
     在二次确认框点「确定」→ `GLOBAL_ACTION_BACK` 返回原界面。
- **兼容**：按钮文字按多语言/多厂商文案匹配；按钮置灰（应用本来就未运行）视为已关闭。
- **验证方法**：启动日志第一行应为 `======== ht服务端构建 2025-12-10l ========`；关闭前台应用时日志出现
  `已按 HOME 回桌面` → `目标已离开前台=true` → `关闭成功（HOME + 结束后台进程）: <包名>`。

## 关闭前台应用改为「先回桌面再结束进程」（2025-12-10j）

- **背景**：上一版前台应用走无障碍「强行停止」，需要跳系统「应用详情」页点按钮，电视会闪一下设置界面，
  再自动返回，体验较差。
- **新思路**：`killBackgroundProcesses()` 只是**对前台应用无效**，并不是关不掉。那就**先按 HOME 让它退到后台**，
  再结束它的后台进程——全程不离开桌面，无设置页闪烁。
- **流程**（`NoRootExecutor.closeApp()` + `HtAccessibility.goHome()`）：
  1. 后台应用 → 直接 `killBackgroundProcesses`，静默返回，**不会按 HOME 打扰当前画面**；
  2. 前台应用 → `GLOBAL_ACTION_HOME` 回桌面 → 轮询等它真的离开前台（最多 1.6s）→
     `killBackgroundProcesses`，隔 320ms 再补一刀（部分 ROM 在切后台过渡期会忽略首次调用）；
  3. 仍判定目标在前台（应用有守护服务/被桌面拉起）→ 才回退无障碍「强行停止」。
- **附带修正**：旧逻辑完全依赖 `lastForegroundPkg` 缓存判断前台，服务刚启动还没收到窗口事件时会误判。
  现在即使缓存说「不在前台」，`kill` 后仍会复查一次前台包名，发现其实是前台就自动转入 HOME 流程。
- **代价**：前台应用会被切回桌面（这正是预期行为），比跳设置页快很多，也不会遮住画面。
- **验证方法**：启动日志第一行应为 `======== ht服务端构建 2025-12-10l ========`；关闭正在播放的应用时出现
  `已按 HOME 回桌面: true` → `目标已离开前台=true，当前前台=<桌面包名>` → `关闭成功（HOME + 结束后台进程）: <包名>`，
  且返回 `OK(已回桌面并结束 <包名>)`。

## 悬浮窗读剪贴板崩溃修复：窗口操作必须在主线程（2025-12-10k）

- **现象**：
  ```
  W 悬浮窗读剪贴板失败: java.lang.RuntimeException: Can't create handler inside thread
    Thread[pool-6-thread-1,5,main] that has not called Looper.prepare()
  E 收剪贴失败：前台读/悬浮窗读/系统读/缓存均为空。App在前台=true 焦点=false 悬浮窗权限=true
  ```
- **根因**：`WindowManager.addView()` 内部会创建 `ViewRootImpl`，它**要求当前线程有 Looper**。收剪贴命令来自 HTTP 线程池线程（`pool-N-thread-M`，无 Looper），直接在它上面 `addView` 必然抛异常。与之前 MediaProjection `registerCallback(cb, null)` 是同一类坑。
- **修复**（`ClipboardOverlay.java`）：
  1. 整段窗口操作（`new View` → `addView` → 轮询焦点 → 读剪贴板 → `removeView`）全部 `post` 到**主线程**；
  2. 调用线程（HTTP 线程）用 `CountDownLatch` 阻塞等待结果，最多等 `waitMs + 2000`；
  3. 主线程里**用 `postDelayed` 递归轮询** `hasWindowFocus()`（每 25ms），绝不在主线程 `Thread.sleep`；
  4. 拿到焦点后读剪贴板；若读到空且已有焦点，间隔 100ms 补试最多 2 次（部分 ROM 前台状态更新滞后），期间窗口不移除；
  5. 结束（成功/失败/超时）一律 `removeView` 把焦点还给电视，`finally` 保证 `countDown` 不卡死调用线程。
- **验证方法**：启动日志第一行应为 `======== ht服务端构建 2025-12-10l ========`；收剪贴时依次出现
  `悬浮窗已添加，等待获取窗口焦点（最多 350ms）…` → `悬浮窗前台读剪贴板成功: N 字符（焦点=true）`，
  不再出现 `Can't create handler`。






## 新增 `~设输入~`：整段替换焦点输入框（2025-12-10l）

客户端「输入」按钮已改为**实时同步**：边打字边在电视输入框显示。原本想用「增量追加 + 回删」实现，但实测行不通：

```
~按键~67 -> ERR: 按键码 67 属于系统级按键，无 root 无法注入
```

无 root 下 `KEYCODE_DEL(67)` 被系统拒绝，**回删根本删不掉字**。而无障碍的 `ACTION_SET_TEXT` 是**整体替换**语义，于是改用一条新命令：

- `~设输入~<全文>` → `NoRootExecutor.setInputText()` → `HtAccessibility.setTextExact()` → `ACTION_SET_TEXT`
- 客户端每次改动只发一条命令（全文），新增/删除/中间插入全部正确，且不存在「多个请求并发导致字符错序」的问题；
- 输入法组词中（拼音未上屏）客户端不同步，避免把拼音字母打到电视；
- 无障碍未开启时退化为追加通道，并返回明确提示 `（无障碍不可用，仅追加，删除无效）`。

**验证方法**：启动日志第一行应为 `======== ht服务端构建 2025-12-10l ========`。点客户端「输入」，打字时服务端日志应连续出现
`I POST k=~设输入~<文本> -> OK(已同步输入框 N 字)`，电视输入框内容与手机输入框保持一致。

## 方向键改用无障碍实现：焦点移动 → 滚动 → 滑动（2025-12-10m）

**背景**：客户端「↑↓←→」和主页面四个方向按钮发的都是 `Dpad Up/Down/Left/Right`（keycode 19/20/21/22），
在无 root 设备上一直返回 `ERR: 按键码 19 属于系统级按键，无 root 无法注入`。
根因是 `InteractiveInput.injectInputEvent` 需要 `INJECT_EVENTS` 签名权限，普通应用和无障碍服务都拿不到——
**不是代码写错，而是权限不存在**，所以必须换实现路径。

现在改为三级降级（都在 `HtAccessibility` 里，纯无障碍、零额外授权）：

1. **焦点移动（首选）**：`View.performAccessibilityAction(ACTION_FOCUS)` 内部就是 `requestFocus()`。
   在无障碍树里收集所有 `focusable` 节点，按几何位置找「指定方向上、同轴最近」的那个并执行 ACTION_FOCUS，
   焦点就真的挪过去了——语义等同物理遥控器方向键，不是「模拟点一下屏幕」。
   算法上跳过「包住当前焦点的祖先容器」，并按 `主轴距离 + 垂直于方向的偏移×2` 打分，避免斜着跳行。
2. **滚动（次选）**：焦点项不可聚焦或界面是自绘（Compose）时，对可滚动容器发
   `ACTION_SCROLL_FORWARD/BACKWARD`（左右用 API 23+ 的 `ACTION_SCROLL_LEFT/RIGHT`），列表可翻一屏。
   先沿当前无障碍焦点的祖先链找，找不到再全树扫第一个能响应的节点。
3. **滑动（兜底）**：屏幕中部划 28% 高度，手指方向与内容方向相反（按「上」= 手指下滑）。

**确定键（Dpad Center）**：改为 `clickFocused()`——点当前焦点节点，焦点节点自身不可点时向上找可点祖先（最多 6 层）。

**长按方向键**：无 root 没有系统级 key repeat，改为连续 `focusMove` 3 格。

返回串会标明走的哪条通道，便于判断：
`OK(方向上·焦点)` / `OK(方向下·滚动)` / `OK(方向左·滑动)` / `OK(确定·点击焦点)`。

**能力边界**（必须知道，否则会误判成 bug）：
- 焦点移动只对「无障碍树里暴露 focusable 节点」的界面有效。原生 View、RecyclerView、多数 TV 应用列表都可以；
  Compose 自绘界面、SurfaceView/播放器画面覆盖层不行，会退到滚动或滑动。
- 「滚动」改变的是内容位置，不是焦点位置：影片列表、设置列表能翻，桌面图标网格、播放器按钮导航翻不动。
- 如果服务端设置里把引擎切成 **root**，则完全不走这套，仍用原生 `input keyevent 19`，与物理遥控器 100% 一致。

**验证方法**：启动日志第一行应为 `======== ht服务端构建 2025-12-10m ========`。
点客户端方向键后，服务端日志出现：
```
I POST k=~按键~Dpad Down -> OK(方向下·焦点)
I 方向键·焦点移动 成功 score=137
```
若始终是 `ERR: 方向X没找到可移动的焦点，也没有可滚动区域`，说明当前界面不暴露可聚焦节点（如播放器全屏画面），
此时用「取点」直接点目标位置；想彻底解决只能走 root 或网络 ADB（`input keyevent` 注入）。

## 安卓 9（API 28）截图：为什么必须点一次授权、以及本次怎么修（2025-12-11a）

**日志特征**：
```
I 能力: api=28 root=false ... a11y截图(系统支持)=false ... screencap=false
E 内存截图失败：screencap 无权限（本机不支持无障碍截屏），且未授权 MediaProjection
```

**结论：这不是 bug，是安卓 9 的通道限制。** 截图只有三条路，这台设备前两条都走不通：

| 通道 | 要求 | 本机 |
|---|---|---|
| `screencap` | root 或 shell 用户（App 进程受 SELinux 限制，无权限） | ✗ 不可用 |
| 无障碍 `takeScreenshot()` | **Android 11+（API 30）**，且无障碍服务已连接 | ✗ 系统不支持 |
| MediaProjection | 需要用户在电视上点一次「立即开始」 | ✓ 唯一可用，但未授权 |

所以安卓 9 无 root 设备上，**唯一的截图通道就是 MediaProjection**，必须到电视上的服务端 App 点「截屏 ✗点授权」，
系统弹窗选「立即开始」。日志里没有 `截屏授权成功` 就说明这次没点成功。

**本次针对这台设备的四处改进**：

1. **screencap 快速失败**（`CommandDispatcher.java`）：能力检测已判定 `screencap=false` 时，`screencap -p` 的超时从 8 秒降到 1.5 秒。
   之前每张图都要先白等 8 秒才回退，安卓 9 上这是截图慢/超时的主要来源。
2. **授权后立即验证**（`CaptureManager.warmUp()` + `MainActivity.onActivityResult`）：
   点完「立即开始」不再只弹「授权成功」，而是在后台真截一张小图，Toast 给出
   `截屏可用（N KB）` 或 `授权成功但取不到画面`，并写入日志。授权成功但通道不通时能立刻看出来，不用反复试。
3. **`createVirtualDisplay` 空返回检测**（`CaptureManager.java`）：投影被系统停止时该调用会返回 null，
   旧代码会一直等到 8 秒超时；现在立即失败并记录原因，配合已有的自愈重试（清投影 → 重建）生效。
4. **错误提示直达操作**：截图失败会带上 `authReason()`，并明确写「请到电视上的 App 点『截屏 ✗点授权』」，
   不再只给一句笼统的「未授权」。

**想让安卓 9「永久免点授权」**：MediaProjection 的令牌是 Binder，原理上不能存盘（`Parcel.marshall()` 会抛
`Tried to marshall a Parcel that contained Binder objects`），App 进程重启后必然要重新拿一次。
但有 Tasker 同款的办法：用电脑/ADB 执行一次

```
adb shell appops set com.htserver PROJECT_MEDIA allow
```

之后再获取授权时系统不再弹窗（`createScreenCaptureIntent` 直接返回结果），用户完全无感。
这条命令只需要执行一次，重启电视仍然有效；代价是需要开一次 ADB 调试。

**前台服务保活**：`HtService` 已经是前台服务，只要进程不被系统清掉，一次授权在本次运行期间持续有效，
不会「每截一张就要点一次」。若日志出现 `投影在但令牌丢失（服务可能已重启）`，说明进程被杀，重开 App 点一次即可。

**验证方法**：启动日志第一行应为 `======== ht服务端构建 2025-12-11a ========`。
点「截屏 ✗点授权」→ 弹窗选「立即开始」→ 日志出现：
```
I 截屏授权成功（令牌仅在本次进程内有效…）
I 已创建屏幕投影（会话保活，通知常驻）
I 截屏预热成功: 123456 字节，MediaProjection 通道可用
```
界面按钮变为「截屏 ✓已授权」，此时客户端取点/预览即可正常出图。

## 取点视图连点导致「服务端卡死」修复（2025-12-11b）

**现象**：授权成功后，在取点视图连续点几下，服务端就像卡死——点不动、命令没响应，等很久才恢复。

**根因是四个问题叠加**，都跟"截图太慢 + 请求太多"有关：

1. **HTTP 线程池被截图占满**：`TinyHttpServer` 固定 8 线程，取点连点 + 实时预览轮询会同时发多个 `/shot`，
   而每张图先要等 `screencap` 超时（无 root 时 8 秒）、再走 MediaProjection。8 个线程全被慢截图占住，
   点击、按键、`~截屏~` 等命令只能排队 → 整个服务端表现为卡死。
2. **`accept` 线程会被异常带崩**：`pool.execute()` 抛异常时旧代码只捕 `IOException`，
   `accept` 线程直接退出。此时端口还在监听，却再也没人 `accept`，客户端看到的是"连上了但永远没响应"。
3. **授权后重启服务**：`onActivityResult` 里的 `restartWithDetect()` 会 `stopService` + `startService`，
   8765/8888 端口断开数秒，客户端正轮询的预览请求全部失败，放大"卡住"的观感。
4. **每张图都重试 `screencap`**：能力检测已判定 `screencap=false`，但代码仍然每张图试一次。

**修复**：

- **截图单飞**（`CommandDispatcher.screenshotBytes`）：同一时刻只允许一个截图任务，`shotGate` + `shooting` 标志。
  预览请求（`q>0`）在有人截图时直接返回上一帧（4 秒内有效），**丢一帧远比排队卡死好**；
  定帧请求（`q=0`）最多等 8 秒，超时给旧帧或 null。
- **线程池 8 → 20**（`TinyHttpServer`）：截图单飞后，多余线程只处理点击/按键这类毫秒级命令。
- **`accept` 循环加固**：`pool.execute` 失败只关闭该 socket 并记录，`catch (Throwable)` 兜底，保证 accept 线程不死。
- **授权后不再重启服务**（`MainActivity`）：授权只影响进程内令牌，与能力检测无关，端口保持连续。
- **screencap 失败记忆**（`CommandDispatcher`）：能力检测不可用时直接跳过；检测不准时首次失败后 10 分钟内不再尝试，
  期间截图 0 等待直接走 MediaProjection。
- **超时分级**：仍保留 1.5 秒短超时作为"检测不准"时的兜底（旧值 8 秒）。

**效果**：安卓 9 已授权设备上，取点连点的每张图从「8 秒 screencap 等待 + 1~3 秒截图」降到「1~3 秒」，
且并发请求不再堆积；点击/按键命令始终能立即响应。

**验证方法**：启动日志第一行应为 `======== ht服务端构建 2025-12-11b ========`。
连点取点视图时日志不再出现成片的 `screencap 通道无有效 PNG`，只会看到一次
`I screencap 标记不可用 10 分钟（…），期间截图直接走无障碍/MediaProjection`。



## 自动授权 / 固定保活 / 单端口 / 主界面压缩（2025-12-11c）

本次针对「安卓 9 每次都要点授权」「投影开关没用」「主界面按钮占满屏、日志看不到几行」四件事。

### 1. App 打开自动申请截屏授权

`MainActivity` 新增 `autoAsk`：进入前台 600ms 后检查一次，只在**确实没有别的截图通道**时才弹系统授权框：

| 条件 | 行为 |
|---|---|
| 已有 MediaProjection 令牌 | 不弹 |
| `screencap` 可用（root / shell） | 不弹 |
| 无障碍截图可用（Android 11+ 且服务已连） | 不弹 |
| Android 11+ 且无障碍已勾选（服务稍后连上） | 不弹，避免白占投影通知 |
| 以上都不满足（典型：安卓 9 无 root） | **自动弹一次** |

- 能力检测已移到后台线程，`autoAsk` 最多等 12 秒（30×400ms）拿到 `env` 再判断，不会误判。
- 用户点了取消 → 本进程内不再自动弹，日志记 `已取消截屏授权`；需要时点「截屏 ✗点授权」重试。
- 授权成功后原有 `warmUp()` 仍会真截一张小图验证，Toast 直接给 `截屏可用（N KB）`。

### 2. 投影固定「会话保活」

- 移除「投影」按钮与 `Prefs.projectionMode` 分支，`CaptureManager.stopAfterCapture()` / `onModeChanged()` 整块删除。
- 授权一次后投影会话常驻，反复截图复用同一 `MediaProjection`，**任何路径都不再主动 `stop()`**
  （`forceStopProjection()` 只在授权被撤销/换授权时用）。
- 影响：系统「正在共享屏幕」通知常驻。这是保活的必然代价，也是 MIUI/华为一次性令牌机型唯一稳定的做法。

### 3. 双端口评估：保留，但可以合并成单端口

结论：**技术上没必要两个端口，兼容上保留双端口默认**。

| 维度 | 双端口（8765 命令 + 8888 图片） | 单端口（都用 8765） |
|---|---|---|
| 并发 | 截图长请求与命令短请求天然隔离 | 20 线程池 + 截图单飞，命令不会被饿死（11b 之后已成立） |
| 兼容 | 所有旧客户端直接可用 | 客户端需把「画面端口」也填成 8765 |
| 部署 | 路由器/防火墙要放行两个端口 | 只放行一个 |
| 排障 | 两个端口各自日志，能区分「命令不通」还是「图不通」 | 混在一起 |

实现：`Prefs.cmdPort == Prefs.imgPort` 时，`HtService` 只启动 `CmdServer`，并把 `ImageServer` 作为**纯路由**挂进去
（`POST /shot`、`GET /file/Download/*`），不再单独 `bind` 第二个端口。日志打印
`单端口模式：命令与图片共用 :8765`。默认仍是 8765/8888，老客户端零改动。

### 4. 主界面布局压缩（日志区更大）

| 项 | 旧 | 新 |
|---|---|---|
| 行高 / 行距 | 44dp / 6dp | **36dp / 4dp** |
| 按钮字号 / 最小高度 | 12.5sp / 42dp | **12sp / 30dp**（并清掉默认 minWidth、左右 padding 收到 2dp） |
| 根布局 padding | 12dp | **8dp** |
| 按钮行数 | 9 行 | **5 行** |

行合并：`引擎+无障碍+截屏` / `输入法+通道+广播协议` / `命令端口+图片端口+保存` / `重新检测+重启服务+停止服务` /
`权限自启动+复制日志+清除日志`。日志区从约 1/3 屏变成 **2/3 屏**（按 1080p 竖屏算，多出约 200dp）。

### 5. 启动不再阻塞主线程（针对 iawared / App Freeze）

你抓到的链路是对的：`App freeze timeout expired` → `iawared WorkingsetProcessCommand subCmd=357` →
`HibernationService perform_doze + close sockets`。触发点在**主线程长时间不做 input 分发**。

旧实现 `HtService.onCreate()`（主线程）里同步跑 `CaptureManager.restore()` + `env.detect()`：
`detect` 依次 exec `input` / `screencap` / `sendevent`，每条超时 3 秒，无 root 时 `hasRoot()` 的 `su` 探测还要再等，
最坏能阻塞十几秒 —— 正好撞上 5 秒的 App Freeze 阈值。

现在：

- `onCreate` 只做 `startForeground()` + 打日志，然后 `new Thread(initAll, "ht-init")`；
- `initAll()` 里完成 restore → detect → dispatcher → 起端口，`inited` 保证只跑一次；
- `env` / `dispatcher` 改 `volatile`，界面 `refresh()` 判空，初始化期间不会 NPE；
- `startServers()` / `stopServers()` / `initAll()` 全部 `synchronized`，界面点「保存端口」并发调用也安全；
- `requestPermission()` 里 `grantProjectMediaByRoot()`（可能跑 `su`）也移到后台线程，点按钮/自动弹窗都不卡 UI。

这能消除「启动瞬间被判 App Freeze」的**触发条件**。但厂商管控层（`iawared` 的评分、`hibernation` 的
`close sockets`）不看前台服务标记，光靠代码无法完全豁免，仍需在电视上做两件事：

1. 设置 → 应用 → ht服务端 → 电池/耗电管理 → **允许后台活动 / 无限制**（华为叫「应用启动管理→手动管理」，三个开关全开）；
2. 开发者选项里关闭「不保留活动」，并在「最近任务」里给本应用**加锁**，防止一键清理。

如果设备已开 ADB，还可以彻底免弹窗：

```
adb shell appops set com.htserver PROJECT_MEDIA allow
```

**验证方法**：启动日志第一行应为 `======== ht服务端构建 2025-12-11c ========`，紧接着
`服务启动，后台检测设备能力（不阻塞主线程，避免被系统判 App Freeze）…`，随后才是 `能力: api=…`。
## 截图关流噪声 / 唤醒锁 / 端口自愈（2025-12-11d）

上一版日志里出现一组「看似矛盾」的记录：

```
I 截屏预热成功: 12523 字节，MediaProjection 通道可用
E 内存截屏失败: java.lang.IllegalStateException: Image is already closed
```

**这不是截图失败**，预热是成功的。原因是 `ImageReader` 在 `finally` 里被关闭后，
`capture-mem` 线程上还排着一次 `onImageAvailable` 回调，它再 `acquireLatestImage()` 就会抛
`Image is already closed`。旧代码把这个回声当失败打成 `E`，误导排查。

**修复**：`capture()` / `captureBytes()` 各加一个 `closed` 标志，关闭后回调直接返回，
异常也不再打 `E`（只有真正在等帧期间出错才记录）。

### 同批改动

| 改动 | 目的 |
|---|---|
| `PARTIAL_WAKE_LOCK` + `WIFI_MODE_FULL_HIGH_PERF` | 服务运行期间持锁，避免 WiFi 省电导致的「进程在、端口连不上」 |
| `FLAG_KEEP_SCREEN_ON` | App 在前台时不熄屏。日志里 `front app: com.htserver goes to D screen off` 紧接着就是做 doze，熄屏是这条链的入口之一 |
| 端口巡检线程（15 秒） | `hibernation` 的 `close sockets` 会连监听 fd 一起关掉，旧代码的 `accept` 会在 `while(running)` 里空转刷日志。现在 `isAlive()==false` 就自动重建监听，不用手动点「重启服务」 |
| 日志增量刷新 + 自动滚底 | 每秒全量 `setText(300 行)` 改成内容变化才设置，省主线程开销，也方便看最新日志 |

### 关于 `App freeze timeout expired` 仍然出现

这条日志的时间点是 `04.827`，而 `04.455` 已经 `notifyAppStopped`、`04.414` 已经 `Activity slept`——
窗口正在销毁（旧进程 9287 在 `02.765` 才 `drop bc`）。它大概率是**旧进程窗口退出时**的判定，
不是新进程主线程被卡。11d 把初始化彻底移出主线程、`requestPermission` 的 `su` 也放后台，
新进程侧已经没有秒级的主线程阻塞点。

剩下的 `subCmd=351/352`（Pause/Stop）与 `delay to doze` 是 iawared 按自己的评分做的，
代码无法申诉，只能靠电视端设置：应用 → 电池/耗电 → **允许后台活动**，最近任务加锁。

**验证方法**：启动日志第一行应为 `======== ht服务端构建 2025-12-11d ========`，
并出现 `已持有 CPU / WiFi 唤醒锁（减少休眠断连）`、`端口巡检已启动（15 秒一次，休眠断连后自动重建）`。
授权后不应再看到 `Image is already closed` 的 E 行。
## 媒体会话控制播放器 + 亮屏（2025-12-11e）

### 一、OK影视（FongMi）点播时遥控器到底怎么操作

按 FongMi/TV `fongmi` 分支源码（`ui/activity/PlaybackActivity.java`、`playback/PlaybackAction.java`、
`service/PlaybackService.java`）核对，点播全屏时的键位如下：

| 遥控器按键 | 实际动作 | 源码依据 |
|---|---|---|
| **左 / 右** | 快退 / 快进 **10 秒**，连按累加，松手才真正 seek | `seekTo(deltaMs)`，步长 10s |
| **OK（DPAD_CENTER）** | 播放 / 暂停；加载失败时重新加载 | `togglePlay` |
| **上 / 下** | 呼出播放控制栏（选集、线路、**倍速**、字幕、音轨、弹幕） | 控制栏可见性 |
| **长按上** | **临时倍速 2.0x**，松手恢复 | `PlaybackAction.startSpeedPress()`，`SpeedSetting.getLongPress()` |
| **菜单 / 长按菜单** | 显示 / 隐藏控制栏；长按菜单是更多设置 | — |
| **媒体键（快进/快退）** | 与左右键同义 | `KEYCODE_MEDIA_FAST_FORWARD` / `REWIND` |

**关于亮度**：`PlayerSetting` 里确实没有亮度项、会话命令里也没有亮度——
但**不是不能调**：亮度做在播放器的触摸手势里（左侧 1/4 上下滑），
详见下面的 11g 一节，ht 用无障碍手势重放这个动作。

**关于声音**：走系统音量（`AudioManager`），不是播放器内部音量。

### 二、无 root 怎么让 ht 遥控发出这些操作

| 通道 | 能做什么 | 前提 |
|---|---|---|
| **MediaSession（本版新增，推荐）** | 播放/暂停、快进/快退（精确 10s）、上一集/下一集、倍速、音量 | 电视上开一次「通知使用权」 |
| 按键注入 | 100% 等价遥控器（含控制栏导航） | **root** 或网络 ADB |
| 无障碍 | 只能点有焦点节点的 UI；播放器全屏画布**无效** | 无障碍已开 |

为什么 MediaSession 可行：OK影视 的 `PlaybackService` 是 `MediaLibraryService`，
`android:exported="true"`，播放时会在系统里注册一个 `MediaSession`。
拿到它的 `MediaController` 后，`play/pause/seekTo/skipToNext` 全是标准 API——
**不需要 INJECT_EVENTS，也不需要无障碍**。唯一门槛是读取会话列表需要「通知使用权」：
`MediaSessionManager.getActiveSessions()` 要求调用方是已启用的 `NotificationListenerService`。

开启路径：电视上打开 ht服务端 →「权限/自启动」→ **通知使用权** → 找到「ht服务端」打开。
（系统设置里通常是：设置 → 应用 → 特殊应用权限 → 通知使用权。）

### 三、新增命令

| 命令 | 作用 | 备注 |
|---|---|---|
| `~媒体~status` | 返回当前会话：包名、播放状态、位置/时长、倍速 | 排障用 |
| `~媒体~play` / `pause` / `toggle` | 播放 / 暂停 / 切换 | 走 MediaSession |
| `~媒体~fwd10` / `back10` | 快进 / 快退 10 秒（数字可改，如 `fwd30`） | 与 OK影视 左右键同义 |
| `~媒体~next` / `prev` | 下一集 / 上一集 | `skipToNext/Previous` |
| `~媒体~speed` | 倍速循环 1 → 1.25 → 1.5 → 2 → 1 | FongMi 自定义命令「包名 + `.speed`」（11f 起按会话包名推导并读回校验） |
| `~媒体~vol+` / `vol-` | 媒体音量 ±1 | `AudioManager`，无需任何权限 |
| `~亮屏~` | 点亮屏幕 | 见下 |

**媒体键自动接管**：客户端原有的「快退 / 快进 / 播放暂停 / 上一个 / 下一个」按钮不用改，
服务端 `NoRootExecutor.key()` 会先尝试 MediaSession，成功就用会话控制，
拿不到会话才退回 `AudioManager.dispatchMediaKeyEvent`。

### 四、亮屏（`~亮屏~`）

Tasker 的 "Turn On" 在无 root 下就是两条路：`WakeLock(ACQUIRE_CAUSES_WAKEUP)`，
或者有 shell/ADB 时发 `KEYCODE_POWER(26)`。本版按前者实现，并加了电视场景的兜底：

1. `SCREEN_BRIGHT_WAKE_LOCK | ACQUIRE_CAUSES_WAKEUP | ON_AFTER_RELEASE`，持 4 秒自动释放；
2. 启动全透明 `WakeActivity`（`setTurnScreenOn(true)` + `setShowWhenLocked(true)`），600ms 后自毁——
   部分盒子只点背光不出 HDMI 画面，必须有 Activity 到前台才算真亮屏；
3. 被 Android 10+ 后台启动限制拦截时返回明确 ERR，提示手动点亮一次。

ADB 模式下客户端直接发 `KEYCODE_WAKEUP(224)`，不经过服务端。

**验证方法**：启动日志第一行为 `======== ht服务端构建 2025-12-11f ========`；
开通知使用权后日志出现 `通知使用权已连接（可用媒体会话控制播放器）`；
播放中点「快进」，服务端日志应为 `POST k=~按键~Media Fast Forward -> OK(快进 10s → …s)`。

### 五、11f 补充：倍速命令名按会话包名推导（2025-12-11f）

FongMi 源码里倍速命令是 `BuildConfig.APPLICATION_ID + ".speed"`（`PlaybackService.java`：
`COMMAND_SPEED`），官方包 `com.fongmi.android.tv` 对应 `com.fongmi.android.tv.speed`。
但 OK影视 等二改版的 `applicationId` 会被改成自己的，写死官方字符串在这些版本上会被
`onCustomCommand` 直接忽略、界面毫无反应。

11f 改成 `mc.getPackageName() + ".speed"`，并且发完等 250ms **读回 `getPlaybackSpeed()`**：

- 值变了 → `OK(倍速 1.25x)`，客户端提示栏直接显示新倍速；
- 值没变 → `ERR: 播放器没有响应倍速命令（<包名> 不支持 <动作名>）`，提示改用控制栏，
  不再假装成功。

顺带确认了源码里的倍速循环：`speed < 1 ? 1 : speed < 1.25 ? 1.25 : speed < 1.5 ? 1.5 : speed < 2 ? 2 : 1`，
与按键「长按暂停」一次一跳完全对应；长按「上」临时 2 倍是另一条路径
（`PlayerManager.setSpeed(getSpeed() == 1 ? SpeedSetting.getLongPress() : 1)`）。

**验证方法**：日志首行为 `2025-12-11f`；播放中长按「暂停」，提示栏出现 `OK(倍速 1.25x)`；
若出现 `ERR: 播放器没有响应倍速命令`，说明该版本没暴露这条命令，用控制栏里的倍速项。

## 亮度：手势重放（2025-12-11g）

上一版结论「亮度 App 不可控」是错的——漏看了触摸层。OK影视 的亮度不在设置项、不在会话命令里，
而在播放器的触摸手势里：`ui/custom/TouchInput.java`（mobile 源集）。

源码语义（逐条对应）：

| 源码 | 含义 |
|---|---|
| `selectScrollAction(dx, dy, e2)` | 总位移 < 20dp 不认；`|dx| >= |dy|` → 拖进度；否则看起点 |
| `isOuterQuarter(e)` | 起点 x 必须在**左 1/4 或右 1/4**，中间 1/2 不做亮度/音量 |
| `e.getX() > width/2 ? VOLUME : BRIGHTNESS` | 右 1/4 = 音量，左 1/4 = 亮度 |
| `adjustBrightness(deltaY)`，`deltaY = e1.y - e2.y` | **手指向上 → deltaY 为正 → 变亮**，向下变暗 |
| `brightness = deltaY * 2 / videoHeight + initial` | 系数是 2：滑 8% 屏高 ≈ 16% 亮度 |
| `isEdgeTouch(e)`（24dp） | 起点贴边 24dp 内直接不处理，必须离边 |

所以遥控器能做的只有一件事：**用系统手势注入把这个动作重放一遍**（`~亮度~+` / `~亮度~-`）。

实现：`HtAccessibility.brightnessSwipe(dir)` 取屏幕宽高，x 固定 `width*18%`（在左 1/4 内、
又避开 24dp 边缘），y 从中心向 ±4% 屏高滑，整段 `dy = height*8%`、240ms，
`dir>0` 是「手指向上」（变亮）。

客户端同时给了两个入口：工具行「亮度+ / 亮度-」，以及长按「音量+ / 音量-」。
ADB 模式没有无障碍依赖，直接 `input swipe 200 610 200 470 240`（x=200 在 1080p 是 10%、
4K 是 5%，都落在左 1/4；y 取屏幕中部，避开边缘）。

| 命令 | 作用 |
|---|---|
| `~亮度~+` | 亮一点（一次 ≈16%，连发 6 次到顶） |
| `~亮度~-` | 暗一点 |
| `~亮度~3` | 连滑 3 次（数字 1-20 有效） |

前提：**无障碍服务必须开着**（`dispatchGesture` 属于无障碍能力）；root 但没开无障碍时该命令会返回
明确 ERR，可改用 `~滑动~` 自己给坐标。播放器必须在前台且正在播放——手势是发给视频画面的。

**验证方法**：日志首行为 `2025-12-11g`；播放中按「亮度+」，提示栏 `OK(亮度+ 左侧上滑)`，
画面变亮并出现 OK影视 自己的亮度提示条。


## 复用 OK影视 的亮度方法：全局亮度通道（2025-12-11h）

上一节的结论要补一句：OK影视 的亮度**读**和**写**用的不是同一个东西。

| 环节 | 源码 | 作用范围 |
|---|---|---|
| 读初值 | `Util.getBrightness(activity)`：先看 `activity.getWindow().getAttributes().screenBrightness`；是 `BRIGHTNESS_OVERRIDE_NONE(-1)` 就退回 `Settings.System.SCREEN_BRIGHTNESS / 255` | 窗口优先，系统兜底 |
| 写 | `TouchInput.adjustBrightness()`：只写 `activity.getWindow().getAttributes().screenBrightness = brightness`，**从不回写 Settings.System** | 自己的窗口 |

看起来像「改了手机亮度」，是因为 Android 的 DisplayPowerController 会把当前可见窗口的
brightness override 施加到整块屏幕——窗口级 override，视觉上是全局的。

**能不能跨进程复用它的写法？不能。** WindowManager.LayoutParams 是当前进程自己窗口的属性，
ht服务端 拿不到 OK影视 窗口的引用，也不能替它 setAttributes。能复用的有两条：

1. **11g 的手势重放**：让 OK影视 自己执行 `adjustBrightness()`——这条已在用；
2. **写它读初值时用的系统量**（本版新增）：直接写 `Settings.System.SCREEN_BRIGHTNESS`，
   效果全局、与前台是不是播放器无关，不需要无障碍手势。

### 权限

`WRITE_SETTINGS` 是 appop 权限，光在 Manifest 声明不够，必须用户到设置里授权一次：
ht服务端 →「权限/自启动」→「修改系统设置（全局亮度）」。
有 root 时自动退化到 `settings put system ...`，无需授权。ADB 模式由客户端直接发同样命令。

### 命令

| 命令 | 作用 |
|---|---|
| `~亮度~sysget` | 读当前系统亮度（0-100） |
| `~亮度~sys60` | 设为 60%（自动写 153/255，并先关自动亮度） |
| `~亮度~sys+10` / `~亮度~sys-10` | 在当前值上增减 10 |
| `~亮度~get` | 同 `sysget` |

客户端：工具行「亮度+」「亮度-」**长按** = 系统亮度 ±10（ADB 模式长按仍走手势）；
「编辑按钮 → 选」里新增「系统亮度」模块，可填 `60` / `+10` / `-10` / `get` 绑到任意键。

注意：系统亮度是「底」，OK影视 播放时的窗口 override 是盖在上面的临时层；
播放器自己调过亮度后，退出播放器才会回到你这里设的系统值。

**验证方法**：日志首行为 `2025-12-11h`；发 `~亮度~sys60` 返回 `OK(系统亮度 60% → 153/255)`；
没授权时返回带「修改系统设置」入口的 ERR，点击权限菜单最后一项即可。


## 方向滑动按电视分辨率算（2025-12-11i）

旧客户端 `swipeDir()` 用**手机**的 `getDisplayMetrics()` 当坐标，直接发给服务端 `~滑动~`；
电视是 4K 时同样数字只划了屏幕一小段，方向手势经常不生效。

新增 `~滑动方向~上/下/左/右`：服务端用自己的 `getDisplayMetrics()` 算
`cx=w/2, cy=h/2, r=min(w,h)*0.25`，再走原来的 `~滑动~` 通道，200ms。
客户端 HTTP 模式只发方向名，不再发绝对坐标；ADB 模式没有服务端，用「控制参数」里填的
电视分辨率（默认 1920x1080）在本地算，编辑菜单最后一项可改。

配套客户端改动：

- 方向 **上/下/左/右**（Dpad）回到原来「上滑/左滑/右滑/下滑」的四个位置；
- 新增一行放 **上滑/下滑/左滑/右滑/应用**；
- IP 上面一行只留 **亮度+/亮度-/剪贴板**；
- 「编辑 → 控制参数」可改：快进值（秒，默认 30）、亮度增加值（%，默认 10）、电视分辨率。

**验证方法**：日志首行为 `2025-12-11i`；点「上滑」，服务端日志出现
`POST k=~滑动方向~上 -> OK(滑动)`，且滑动距离约为电视短边的 50%。

## 分类广播协议 + 播放器广播 + 剪贴板视频自动播放（2025-12-11j）

### 1. 修复按钮功能错位（客户端）

`K.btnDefCmd`（按钮默认命令表）在 11i 重排按钮后没同步，`makeBtn` 又优先执行它，
导致点「上」跑到「滑动上」、点「上滑」弹出方向键窗。本次按 `makeBtn` 实际创建顺序
重建 b1~b48 全部默认命令，并补齐「亮屏/倍速/快退/快进」四个模块。

### 2. 广播协议分两类，预设按钮一键填入

主界面「广播 输入法/播放器」按钮打开配置窗，顶部「分类」按钮在两类间切换：

| 分类 | 用途 | 预设按钮 |
|---|---|---|
| 输入法 | 文字上屏广播（原有能力） | Trime(已有) / Trime2 / ADB输入法 |
| 播放器 | 打开视频链接（本次新增） | MX Player / MX Player Pro |

每个预设按钮点击后把模板填进编辑框，可改后「保存」；「恢复默认」回到该类默认值。
配置串格式在原 `A/PKG/CAT/FLAG/DATA/TYPE/E` 基础上新增：

- `M|activity`：用 `startActivity` 启动播放器（推流/打开 App 必须用它）；缺省仍是 `sendBroadcast`。
- `DATA`、`PKG`、`E值` 均支持 `%TEXT%` 占位符（原来只有 E 值支持）。

MX Player 默认模板（免费版）：
```
M|activity
A|android.intent.action.VIEW
PKG|com.mxtech.videoplayer.ad
DATA|%TEXT%
TYPE|video/*
FLAG|268435456
```
Pro 版把包名换成 `com.mxtech.videoplayer.pro`。`%TEXT%` 会被替换为视频链接。

### 3. 收到剪贴板后自动用播放器打开视频链接

`~发剪贴~`（客户端把文字推到电视剪贴板）写入后，若文字是**网络视频链接**，
自动用「播放器」分类配置好的广播启动 MX Player：

- 判定：必须以 http/https 开头，且路径以常见视频扩展名结尾（mp4/mkv/avi/mov/flv/webm/m3u8/ts…），
  或命中视频站/流媒体特征（youtube/bilibili/youku/ixigua/`/video/`/m3u8…）。
- 开关：配置窗里的「剪贴板视频自动播放：开/关」按钮，默认开。
- 返回提示会附带「已用播放器广播打开视频链接」；判定为非视频或失败都不影响剪贴板写入。

**验证方法**：日志首行 `2025-12-11j`；在手机复制 `https://.../xx.mp4` 点「发剪贴」，
电视端日志出现 `剪贴板视频链接自动播放: 已发出广播` 且 MX Player 弹出播放。

## 视频链接匹配规则扩展（2025-12-11k）

上一版 `isWebVideo()` 只看「去掉查询参数后、路径**结尾**的扩展名」+ 几个固定关键字，
漏掉大量特征不在结尾的链接。本版改为四类规则并行 + URL 解码重试：

| 规则 | 说明 | 例子 |
|---|---|---|
| 扩展名任意位置 | `.mp4/.mkv/.m3u8/.ts/...` 出现在 URL 任意处，后跟 `? # / & 空格` 或到结尾即可 | `https://cdn/x/get/a.mp4/seg1?t=1` |
| 查询参数格式线索 | `format=mp4`、`type=video`、`video/mp4`、`application/vnd.apple.mpegurl` 等 | `https://api/x/play?id=1&format=mp4` |
| 视频站点域名 | youtube / bilibili / 腾讯 / 优酷 / 爱奇艺 / 芒果 / 抖音 / Vimeo / Twitch / Netflix 等 30+ | `https://b23.tv/abc` |
| 路径特征 | `/video/ /vod/ /play/ /movie/ /watch /live/ /m3u8 /hls/ /embed/ /v/` 等 | `https://x/vod/play/9988.html` |
| 解码重试 | 把 URL 解码后再跑一遍，覆盖真实视频地址被 URLEncode 塞进参数的情况 | `...?url=https%3A%2F%2Fcdn%2Fa.mp4` |

仍要求以 `http://` 或 `https://` 开头；普通网页（news/123.html、user/profile）不误判。
改的是服务端 `ExternalIme.isWebVideo()`，生效点仍是「发剪贴」后的自动播放。

## 方向滑动幅度加大、支持配置（2025-12-11l）

问题：锁屏上滑解锁时，`~滑动方向~上` 划不动——旧实现只划屏幕短边的 50%（中心 ±25%），
起点在正中、200ms 太快，达不到锁屏手势要求的「从下往上大段慢滑」。

改动：
- `~滑动方向~方向 [幅度%] [时长ms]`，缺省 **85% / 400ms**；幅度按滑动轴算（上下=屏高、左右=屏宽），
  两端各留余量避免贴边被系统手势吞掉。例：`~滑动方向~上 90 500` = 划 90% 屏高、500ms。
- 客户端 HTTP 模式把幅度/时长随命令一起发；ADB 模式本地按同规则算（用 tvres 分辨率）。
- 「编辑 → 控制参数」新增两项：**方向滑动幅度（默认 85）**、**方向滑动时长（默认 400ms）**，
  解锁划不动就把幅度调到 90、时长调到 500~600。

**验证方法**：日志首行 `2025-12-11l`；锁屏页点「上滑」，服务端日志
`滑动方向 上 跨度 <屏高*85%>px / 400ms`，随后应解锁。

## 安卓9亮屏修复 + 搜索/全屏无 root 方案（2025-12-11m）

### 1. 亮屏：改用「来电式全屏通知」，兼容安卓9+

问题：安卓9(API28) 起系统收紧后台唤醒——普通应用的 `WakeLock(ACQUIRE_CAUSES_WAKEUP)`
已基本点不亮屏幕，后台 `startActivity` 也被「后台启动限制」拦截，所以旧版在安卓9上
「点了亮屏没反应」。Tasker / 闹钟 / 来电能亮屏，靠的是系统允许的高优先级
**全屏 Intent 通知**（`fullScreenIntent`）。

新版 `~亮屏~` 四层叠加、每层写日志：

| 层 | 手段 | 说明 |
|---|---|---|
| 0 | 屏幕已亮 | `isInteractive()` 为真直接返回，不做多余动作 |
| 1 | root `input keyevent 224` | 有 root 时最直接（`KEYCODE_WAKEUP`，只亮不切换） |
| 2 | 来电式全屏通知 | **安卓9无 root 主力**：`IMPORTANCE_HIGH` 通知 + `setFullScreenIntent` 拉起透明 `WakeActivity`，系统据此点亮屏幕并顶到前台；1.2 秒后自动撤通知 |
| 3 | 唤醒锁 + 直接启动 Activity | 低版本 / 未限制后台的设备兜底 |

配套：清单加 `USE_FULL_SCREEN_INTENT` 权限（安卓14+ 需要），
`WakeActivity` 加 `showWhenLocked/turnScreenOn` 属性 + 代码内 `setTurnScreenOn`，
存活延长到 1.2 秒，并临时禁用 keyguard 再恢复，确保真正亮屏而非只点背光。

**验证方法**：日志首行 `2025-12-11m`；屏幕熄灭后点「亮屏」，日志出现
`亮屏(屏幕灭): ... 全屏通知=已发 ...`，屏幕点亮。

### 2. 搜索键 / 全屏键：无 root 也能用（需无障碍）

此前这两个键在无 root 下都落到「系统级按键无法注入」的报错，等于无效。新版用
无障碍重放 + 界面按钮点击实现（**需在电视端 ht服务端 →「权限/自启动」开启无障碍**）：

- **全屏**（`sendKey("全屏")` / keycode 311）：
  ① 按文案/描述点播放器里的「全屏 / 退出全屏 / fullscreen」按钮；
  ② 未命中则**双击画面中心**（多数播放器双击=切换全屏）。
- **搜索**（keycode 84）：
  ① 按文案/描述点界面上的「搜索 / Search」图标（视频 App 首页普遍有放大镜按钮）；
  ② 未命中则发 `ACTION_SEARCH` 拉起系统搜索界面（效果因设备而异）。

局限：两者都不是系统级 `keyevent`，依赖当前界面有无对应按钮/是否支持手势；
root 模式下仍走真实 keyevent，效果最好。失败时返回提示会说明该用哪种方式。

## 文件仓库 + apk 自动安装（2025-12-11n）

服务端新增一套文件仓库 HTTP 接口，与 ht遥控「文件」模块配套（**仅 HTTP 模式**，ADB 模式无服务端）：

### 根目录
- 有「存储权限」→ `/sdcard/Download/htFiles/`（公共目录，电视文件管理器可见）；
- 无权限 → 应用外部私有 `/sdcard/Android/data/com.htserver/files/htFiles/`（免权限）。
- 文件按「相对路径」组织成目录树（`补丁/a.apk`、`sub/x.conf`），与 GitHub上传脚本逻辑一致。

### HTTP 接口（命令端口，默认 8765，单/双端口均可）
| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `k=~文件列表~` | 返回 `{"ok":true,"files":[{"p":相对路径,"s":字节数}]}`，客户端据此建树 |
| POST | `/f/upload?p=<相对路径>` | body=原始字节，保存到 root/p（自动建父目录）；apk 按开关自动安装 |
| GET | `/f/download?p=<相对路径>` | 下载原始字节（application/octet-stream） |
| POST | `k=~文件删除~<相对路径>` | 删文件/目录（目录递归） |
| POST | `k=~文件安装~<相对路径>` | 安装 apk（有 root：`pm install -r` 静默；无 root：FileProvider content Uri 弹系统安装界面） |
| POST | `k=~文件设置~auto=0/1` | 上传 apk 后是否自动安装（默认开） |

上传 body 上限放宽到 512MB（普通命令仍 1MB）；二进制直传不走 UTF-8 解码，无损坏。
路径安全：拒绝绝对路径、`..`、反斜杠、盘符；canonical 校验确保不逃出根目录。

### apk 安装说明
- 优先 root 静默安装（成功率最高）；
- 无 root 时用自定义 `ApkProvider`（authority `com.htserver.fileprovider`）把仓库内 apk
  以 content:// Uri 授权给系统安装器——需 Manifest 的 `REQUEST_INSTALL_PACKAGES` 权限，
  安装时电视上需点「安装」确认（系统限制，无 root 无法静默）。
- 自动安装失败不影响文件已保存：可用「文件安装」命令重试。

验证：日志首行 `2025-12-11n`；`文件仓库根目录: ...` 一行显示实际存放位置。

## 文件仓库默认 sdcard 根目录 + 所有文件访问（2025-12-11o）

- **根目录改为 /sdcard/ 全盘**：不再限于 `Download/htFiles`。上传/下载/删除按相对路径作用于
  sdcard 下任意位置（如 `Download/app.apk`、`中国移动/xxx.apk`），apk 直接安装更方便。
- **权限感知 + 动态生效**：
  - Android 11+(API30+)：需「所有文件访问权限」(MANAGE_EXTERNAL_STORAGE)，
    在服务端主界面 →「权限/自启动」→「所有文件访问」点开，跳系统设置开启；
  - Android 6-10：动态申请 READ/WRITE_EXTERNAL_STORAGE；
  - 未授权时自动回退应用私有目录（功能仍可用，但只能管理应用自身文件）；
  - `root()` 为动态方法，授权后**无需重启服务**，下一条文件命令立即用 /sdcard/ 根目录。
- **入口状态可见**：权限菜单第一项显示 `✓已开 / ✗点开`；构造与列表日志带 `sdcard全盘 / 私有目录` 模式。
- **列表保护**：遍历上限 6000 个文件，防止整盘扫描把回包撑爆。
- **修复子目录 apk 安装**：无 root 走 FileProvider 时，Uri 现在携带完整相对路径（含多级目录），
  ApkProvider 用 FileManager.resolve() 精确定位并做路径安全校验；旧版只取文件名导致子目录 apk 安装失败。
- Manifest 新增 `READ_EXTERNAL_STORAGE`、`MANAGE_EXTERNAL_STORAGE`（WRITE/REQUEST_INSTALL_PACKAGES 已有）。

验证：日志首行 `2025-12-11o`；`文件仓库根目录: /storage/emulated/0（sdcard全盘）` 即权限已生效；
客户端文件视角应能看到整个 sdcard 的目录树。

## 文件通道修复：chunked 上传 / 空包拒绝 / 绝对路径回执（2025-12-12p）

客户端反馈「提示上传成功，电视上却找不到文件」「下载提示成功但手机没有文件」，逐项排查后修了三处：

1. **chunked 请求体支持（关键）**
   - 旧版 `TinyHttpServer` 只按 `Content-Length` 读 body。客户端的 `HttpURLConnection`
     在拿不到精确长度时会自动改用 `Transfer-Encoding: chunked`，此时 `contentLength=0`，
     服务端读到 0 字节仍执行 `write()` → 落一个 0 字节文件并回 `OK`，
     表现就是「上传成功但文件是空的/找不到」。
   - 现在解析 `Transfer-Encoding: chunked`，按块长度拼出完整 body（上限沿用 512MB）。
2. **空 body 明确报错**
   - `/f/upload` 收到 0 字节直接返回 `400 ERR: 收到 0 字节（请求体为空，客户端未发送文件内容）`，
     不再静默写 0 字节文件。
   - 缺少 `p` 参数也直接 400，而不是写到一个空路径。
3. **回执带绝对路径 + 落盘校验**
   - `FileManager.write()` 写完后校验 `File.length()` 与收到的字节数，不一致返回
     `ERR: 写入不完整（收到 xB / 落盘 yB）<绝对路径>`；
   - 成功回执由相对路径改为**绝对路径**：`OK(已保存 /storage/emulated/0/Download/a.apk · 12345B)`，
     客户端直接显示，用户在电视文件管理器里能按路径找到；
   - 日志新增「收到上传 p=... body=...B」「下载 p (nB)」「下载失败，文件不存在: p @根目录」，
     排查时一眼能看出是路径问题还是权限问题（根目录若为 `Android/data/com.htserver/files`
     说明没开「所有文件访问」）。
4. 下载 404 回包附带仓库根目录，便于确认是否根目录不一致。

验证：日志首行 `2025-12-12p`；上传后电视端日志出现
`收到上传 p=Download/a.apk body=12345B` 与 `文件上传 /storage/emulated/0/Download/a.apk (12345B)`。

## 列表「显示不全」修复：跳过系统缓存目录 + 浅层优先（2025-12-12q）

**现象**：电视端文件列表只显示一部分，`Download`、`Movies` 等目录里的文件看不到。

**原因**：旧 `walk()` 按字母序深度优先遍历，`Android/data`、`Android/obb` 下往往有上万个
缓存文件，先把 `MAX_LIST=6000` 的额度吃光，后面 `Download` 等目录一个都进不了列表。

**12q 改动**：
1. 遍历时跳过纯缓存/垃圾目录：`Android/data`、`Android/obb`、`.thumbnails`、`.trash`、
   `.cache`、`LOST.DIR`、`$RECYCLE.BIN`（这些目录不需要通过遥控传文件）。
2. 收集到的候选文件按**路径深度升序**排序后再截断：浅层文件（sdcard 根、一级目录）
   优先返回，深层目录不会再把额度挤光。
3. 遍历上限 30000（防极端情况内存爆），返回上限仍是 6000；超过时回包带
   `"truncated":true`，客户端会提示「已达列表上限，部分文件未显示」。

验证（沙箱实测）：`Android/data` 下 800 个缓存文件 + `Download` 5 个 + `Movies` 1 个，
旧逻辑返回的前几项全是缓存；12q 返回 `truncated=false, count=6`，
`Download/下载测试0.apk`、`Movies/电影.mkv` 均在列表内，`Android/data`、`.thumbnails` 被跳过。

客户端需 12ab+ 才会显示「列表上限」提示；只装服务端也能正常列出 Download 等目录。

## 懒加载目录接口 GET /f/list（2025-12-12r）

**背景**：客户端原来一次性拉全盘扁平列表，只能靠 6000/8000 上限保护，目录一大就「显示不全」。
12r 增加按目录列举接口，客户端改为「点开哪个目录才请求哪个目录」。

- `GET /f/list?p=<相对路径>`（`p` 为空 = sdcard 根）→ 只返回该目录的**直接子项**
- 回包：
  `{"ok":true,"path":"Download","root":"/storage/emulated/0","mode":"sdcard全盘","items":[{"n":"a.apk","d":false,"s":123,"t":1690000000000},..]}`
  - `n` 名字、`d` 是否目录、`s` 字节数、`t` lastModified 毫秒
- 单层 20000 项极端保护；继续跳过 `.thumbnails`、`.trash`、`.cache`、`LOST.DIR`、
  `$RECYCLE.BIN` 以及 `Android/data`、`Android/obb`
- 旧的 `k=~文件列表~` 全量列表仍保留（兼容旧客户端），新客户端不再调用

**这样每层都是独立请求**：没有全局数量上限，深层文件不会因为前面的目录太长而被截掉；
首屏也只需要一次 listdir，秒开。

验证：沙箱直接调用 `FileManager.listDirJson("")` / `("Download")`，返回
`sdcard` 根 3 个目录、`Download` 下 5 个中文 apk，`../etc` 返回 `{"ok":false,"err":"非法路径"}`。
## 预装批量卸载 + 保活自启动加固（2026-12-22）

### 新增命令（命令端口 8765，格式 `~命令名~参数`）

| 命令 | 作用 |
|---|---|
| `~预装卸载候选~` | 列出可卸载的预装应用，**默认已剔除白名单** |
| `~预装卸载~` | 批量卸载/禁用 |
| `~预装恢复~` | 撤销卸载/禁用 |
| `~卸载脚本~` | 生成电脑 adb 执行的脚本（无 root 用） |
| `~保活加固~` | 一键解决后台被杀/自启动问题（root） |
| `~保活状态~` | 复查加固是否真的生效 |

### 参数

- `~预装卸载候选~ sel=auto;kw=关键词;all=0;only=0`
  - `sel` 机型族：`auto` / `huawei` / `xiaomi` / `oppo` / `vivo` / `samsung` / `meizu` / `common` / `all`
  - `kw` 按名称或包名过滤；`all=1` 连非厂商前缀系统件也列出；`only=1` 只列可卸项
- `~预装卸载~ pkgs=包名1,包名2;mode=uninstall|disable;force=0;dry=1;guard=1`
- `~预装恢复~ pkgs=包名1,包名2;mode=install|enable`
- `~保活加固~ pkg=com.htserver;boot=1;vendor=1;magisk=0;fixed=1`

### 白名单三层

1. `PROTECT` 硬保护：`force=1` 也拒绝（系统界面、设置、包管理器、存储/媒体 provider、桌面、本应用）
2. `COMMON` 通用白名单：GMS、WebView、IMS/基带、STK、紧急呼叫等
3. 机型族白名单：华为(iaware/powergenie/HwAps/hwid…)、小米(powerkeeper/securitycenter…)、
   OPPO(coloros.safecenter/oplus.battery…)、vivo(vivo.pem/vivo.abe…)、三星(lool/sdhms…)、魅族(meizu.safe/power…)

卸载列表生成时：系统应用 ∩ 非白名单 ∩ 厂商前缀 → 进入候选；白名单项单独列在「保留」区便于核对。

### 保活加固做了什么（root）

1. `dumpsys deviceidle whitelist +pkg` 并回读确认
2. `cmd appops set pkg RUN_IN_BACKGROUND/RUN_ANY_IN_BACKGROUND/WAKE_LOCK allow`
3. `am set-standby-bucket pkg active` 并回读
4. `am set-fixed-app pkg true`（vivo/OPPO 反杀关键）
5. 按机型族 `pm disable-user` 已知省电管控包（华为 powergenie/iaware、小米 powerkeeper、
   OPPO oppoguardelf/oplus.battery、vivo pem/abe、三星 lool/sdhms、魅族 power）
6. 可选写 Magisk 模块 `/data/adb/modules/ht_keepalive`（`.replace` 盖空省电 APK 目录，重启生效）
7. 写 `/data/adb/service.d/ht_keepalive.sh`：开机拉起 + 每 120s 检查进程存活并重启

### 卸载固化

`~预装卸载~` 成功后会把这些包写入 `/data/adb/service.d/ht_debloat_guard.sh`，
每次开机自动重新 `pm uninstall --user 0`，防止 OTA 后预装回流。脚本幂等，不重复写同一条。
`~预装恢复~` 会自动从守护脚本里删掉对应行。

### 无 root 路径

- `~预装卸载候选~` 正常可用（读列表不需要特权）
- `~卸载脚本~` 生成含 `adb shell pm uninstall --user 0 xxx` 的脚本，复制到电脑执行
- `~保活加固~` 返回手动设置指引（电池→应用启动管理、最近任务加锁）

### 转义安全
所有落盘脚本统一走 Base64 中转（`Base64B64`），避免中文/引号/换行被 `su -c '...'` 吃掉。

---

## 16. 上传 .sh 脚本时可选由服务端立即执行

### 目的
「文件」模块上传一个 `xxx.sh` 到电视端后，可以立刻在电视端把脚本跑掉，不用再走
ADB / 手动点。典型用途：批量改系统设置、装 Magisk 模块、清缓存、改 hosts。

### 判定
按**扩展名**判定，忽略大小写：`.sh` / `.bash`（`FileManager.isSh(String)`）。
与 apk 的 `isApk()` 同一套逻辑。

### 三种触发方式（优先级从高到低）

| 方式 | 写法 | 说明 |
|---|---|---|
| 单次强制 | `POST /f/upload?p=xxx.sh&run=1` | 本次上传后立即执行，不受全局开关影响 |
| 单次禁止 | `POST /f/upload?p=xxx.sh&run=0` | 本次只保存不执行，即使全局开关是开 |
| 全局开关 | `~文件设置~ sh=1` | 之后所有 `.sh` 上传都自动执行（默认 **关**） |

`run=` 接受 `1/0`、`true/false`、`yes/no`、`on/off`，忽略大小写。

### 执行细节（`FileManager.runSh(String)`）
1. 脚本先 `cp` 到 `/data/local/tmp/htrun_<时间戳>.sh`。
   - `/sdcard` 是 fuse 挂载，默认 **noexec**，直接跑容易在脚本内部调用其它可执行文件时权限失败；
   - `/data/local/tmp` 在 shell 域可读可执行，有 root / 无 root 都能跑。
2. `chmod 0755`，用 `sh <路径>` 显式指定解释器 —— 上传的文件通常没有执行位。
3. `cd /data/local/tmp` 后执行，脚本内部可自行调用 `su`。
4. 执行完 `rm -f` 删掉临时文件，不在设备上留垃圾。
5. 超时 **180 秒**，stdout+stderr 合并。

### 回执格式
```
OK(已保存 /sdcard/xxx.sh · 1234B) | OK(已执行脚本 xxx.sh · root=有)
---- 输出开始 ----
<脚本输出，超过 3000 字符只保留末尾并注明省略了多少>
---- 输出结束 ----
```
只保存不执行时，回执尾部是：
```
| 脚本已保存（未执行，run=1 可立即执行）
```

### 已存在脚本补执行
不想重新上传，直接跑电视端已有的脚本：
```
~文件执行~Download/xxx.sh
```

### 开关查询 / 设置
| 命令 | 返回 |
|---|---|
| `~文件设置~` | `OK(当前: 上传后自动安装 apk=开 / 上传后自动执行 sh=关)` |
| `~文件设置~ sh=1` | `OK(上传后自动执行 sh=开 · 当前: …)` |
| `~文件设置~ auto=1,sh=1` | 两个开关一起设（逗号/分号/空格分隔都行） |

---

## 17. DLNA 投屏 / 播放时自动点亮屏幕

### 目的
电视/盒子待机黑屏时，手机或电脑投屏过来，屏幕是黑的看不到画面，得先找遥控器按一下。
本功能让服务端在收到投屏时**自己把屏幕点亮**。

### 触发点（`DmServer`）
| 动作 | 触发 | 说明 |
|---|---|---|
| `SetAVTransportURI` | ✅ | 收到推流地址，即将交给播放器 —— 主路径 |
| `Play` | ✅ | 部分控制端先发地址再 Play，也有直接 Play 的 |
| `Pause` / `Stop` / `Seek` / 音量 | ❌ | 不点亮（用户主动暂停/调音量时不该亮屏） |

`SetNextAVTransportURI`（下一集预存）也不点亮，避免连播时反复唤醒。

### 实现要点
`DmServer.wakeScreenIfOff(String why)`：
1. **先判断** `PowerManager.isInteractive()`，屏幕本来就亮 → 直接返回，不折腾；
2. **异步线程**执行（线程名 `dlna-wake`，daemon），不阻塞 SOAP 响应；
   亮屏内部要跑 root `keyevent`（最长 3 秒），同步跑会把控制端的 HTTP 请求拖死；
3. 实际亮屏复用 `NoRootExecutor.wakeScreen()` 的四层兜底：
   - 有 root → `input keyevent 224`（KEYCODE_WAKEUP，只唤醒不切换）
   - 无 root → 「来电式全屏通知」（`fullScreenIntent`，安卓 9+ 的关键手段）
   - 兜底 `WakeLock(ACQUIRE_CAUSES_WAKEUP)`
   - 兜底启动透明 `WakeActivity`

### 开关
| 命令 | 返回 |
|---|---|
| `~DLNA亮屏~` | `OK(DLNA/投屏收到连接或播放时自动亮屏=开)` |
| `~DLNA亮屏~ on=1` | 开启（默认就是开） |
| `~DLNA亮屏~ on=0` | 关闭 |

日志（App 内日志页可看）：
```
DLNA 投屏推流 亮屏：屏幕已亮，无需唤醒
DLNA 投屏推流 亮屏结果: OK(屏幕灭): root键=uid=0...; 全屏通知=已发; ...
```


## 开机自启兜底（厂商「应用启动管理」拦截 BOOT_COMPLETED 的修复）

**现象**：华为 / 荣耀 EMUI（以及 MIUI、ColorOS 等带「应用启动管理」的 ROM）上，
ht-server **开机后进程存在、但 8765/8766/8888 一个端口都没监听**，
`dumpsys activity services com.htserver` 里只有 `HtAccessibility`，没有 `HtService`。

**根因**：这类 ROM 的「应用启动管理」会**直接拦截并丢弃本应用的
`BOOT_COMPLETED` 静态广播**，`BootReceiver.onReceive()` 永远不执行，
`HtService.start()` 也就永远不发起——**没有任何异常、没有崩溃、日志里干干净净**，
是静默失败。证据（EMUI 9.1，华为 SmartControl 拦截记录表）：

```
SmartControlRecordTable
  _id=9  com.htserver  caller=com.htserver  startupResult=0  totalCount=8
  _id=11 com.htserver  caller=com.htserver  startupResult=0  totalCount=12
  _id=13 com.htserver  caller=com.htserver  startupResult=0  totalCount=9
```

`startupResult=0` = 被拒绝。同样的表里 Magisk、OK影视、MX Player 也都是 `0`。

**为什么进程还在**：设备上开了无障碍服务，系统开机后会主动 bind 该服务，
进程被系统拉起——这就是「进程活着、端口全不通」的原因，
**进程存在并不代表 BootReceiver 执行过**。

**两层修复**：

1. **代码层（本包，`HtAccessibility.java`）**：在 `onServiceConnected()` 里
   顺带调用 `HtService.start(this)`。无障碍服务是系统开机后主动 bind 的、
   不受「应用启动管理」拦截，因此这条路径**必然可达**，绕过广播被丢的问题。

2. **系统层（Magisk 开机脚本，不改 APK 立即生效）**：放一个脚本到
   `/data/adb/service.d/ht_autostart.sh`，开机后轮询 8765，未监听就
   `am start-foreground-service -n com.htserver/.HtService`，最多 10 次。

**验证方法**：`am stopservice com.htserver/.HtService` 确认端口消失，
再 `sh /data/adb/service.d/ht_autostart.sh`，30 秒内 8765 应重新 LISTEN。

**注意**：改了 `HtAccessibility.java` 后**必须重新编译 APK** 才能拿到代码层修复；
Magisk 脚本是立即生效的临时兜底，两者不冲突，建议都上。


## 插电自动开机（关机插充电器自动进系统）

**开关名字**：`插电开机`（界面按钮）/ 命令 `~插电开机~`

**机理**：华为/荣耀 EMUI 关机后插充电器进入充电模式，该模式下运行的是
`/sbin/charger`。它读系统属性 `ro.config.bootincharge`，为 `true` 时置位
`is_needed_reboot`，即条件满足后自动重启进系统。`ro.*` 属性只在开机时从
build.prop 加载，所以必须改 `/system/build.prop`（需 root）。

**命令**：

| 命令 | 作用 |
|---|---|
| `~插电开机~` | 查询：返回 `OK(插电自动开机=开/关（本次开机属性=…）备份=有/无)` |
| `~插电开机~ on=1` | 开启：写入 `ro.config.bootincharge=true`（重启后生效） |
| `~插电开机~ on=0` | 关闭：从 build.prop 剔除那一行 |
| `~插电开机~ restore` | 恢复原状：按行剔除 + 清掉备份文件（幂等，重复执行安全） |

**界面**：第二行三等分按钮：「投屏」「投屏地址」「插电开机 ✓/✗」「恢复」。
「插电开机」点一下切换开/关；「恢复」点一下恢复原状（同 ~插电开机~ restore）。

**安全设计**：
- 状态以 `/system/build.prop` 为准（`grep -c '^ro.config.bootincharge=true'`），
  不依赖运行时 `getprop`（setprop 的临时值会误导）。
- 恢复用的是「按行剔除」而非「拷备份回去」：备份可能是本功能写入后的快照，
  拷回去等于把开关又带回来。按行剔除幂等、任意顺序重复执行都安全。
- 改完文件后 `chmod 600` + `restorecon` 保住 `u:object_r:system_file:s0` 上下文与权限。
- 界面每秒 refresh 一次，故状态用 `reloadAsync()` 后台线程读 + `cachedOn()` 缓存，
  绝不在主线程 exec（避免厂商 ROM 的 App Freeze 判定）。


## 物理遥控器支持（方向键选按钮 / 确认键点击）

**问题**：手机处于触摸模式（touch mode）时，Android 默认不给 `Button` 焦点，
物理遥控器按方向键/确认键在主界面上毫无反应。

**修复**（`MainActivity.java`）：

1. `mkBtn()` 里 `setFocusable(true)` + `setFocusableInTouchMode(true)` —— 让按钮在触摸模式下也能获得焦点。
2. `onCreate` 里 `root.setFocusableInTouchMode(true)` + 给 `modeBtn` 请求焦点，进入界面即有一个按钮被选中。
3. `onResume` 里再检查一次（从别的界面返回时，系统可能又进入触摸模式）。
4. `log` 文本视图 `setFocusable(false)`，不抢焦点。
5. `dispatchKeyEvent` 自己处理方向键：按按钮屏幕坐标找「指定方向上最近的一个」
   （上/下/左/右，权重 primary + 0.5*secondary），找到就 `requestFocus()`；
   确认键（`DPAD_CENTER`/`ENTER`）直接 `performClick()` 当前焦点按钮；
   到边界时返回 true 不动焦点。
   输入框（`EditText`）有焦点时放行，保留光标移动。

**效果**：电视/盒子上用物理遥控器：方向键在按钮间移动选区，确认键=点按钮，
跟手机上用手指点一样。


## Android 4.4（API 19）兼容修复

真机日志（Android 4.4，api=19，无 root）暴露了 3 个「高版本 API 直接调」导致的崩溃：

| 日志 | 根因 | 修复 |
|---|---|---|
| `NoSuchMethodError: java.lang.Process.waitFor`（runSh 全部失败） | `Process.waitFor(long,TimeUnit)` 是 **API 26+** | 新增 `waitForWithTimeout()`：API≥26 走原方法，低版本用 `exitValue()` + 30ms 轮询 + 超时判断 |
| `NoSuchMethodError: Notification$Builder.setCategory`（亮屏全屏通知失败） | `setCategory()` 是 **API 21+** | `if (SDK_INT >= 21) b.setCategory(...)` |
| `NoClassDefFoundError: android.media.session.MediaSessionManager`（媒体会话崩溃） | MediaSession 系列全是 **API 21+** | `MediaControl.find()` 开头 `if (SDK_INT < 21) return null` 并记日志 |
| （顺带）`destroyForcibly()` 原本按 API 21 判 | 实际是 **API 26+** | 阈值从 21 改为 26 |

另外这些报错在 API 19 无 root 时属**预期能力边界**（不是 bug）：
- `~截屏~` → 「系统版本过低且无 root，无法截图」（MediaProjection 需 API 21+）
- `~点击~` / `~按键~` → 无可用引擎（无障碍手势需 API 24+，API 19 只能靠 root）
- `~应用开~` → 后台启动被系统拦截（需开「后台弹出界面」权限）


## 保活机制：与 Tasker 一致（不持常驻唤醒锁）

**旧实现的问题（123.8 实测，19.5 小时统计）**：

```
dumpsys power:  PARTIAL_WAKE_LOCK 'htserver:cpu' ACQ=-21m51s LONG  (uid=10219 pkg=com.htserver)
batterystats:   UID u0a219: 136mAh  (cpu=8.66mAh  wakelock=127mAh 19h30m46s)
```

`acquireLocks()` 里 `wakeLock.acquire()` 没有 timeout、`wifiLock` 用
`WIFI_MODE_FULL_HIGH_PERF` 也一直持有，导致 `mHoldingWakeLockSuspendBlocker=true`，
**CPU 从不能休眠** → 待机耗电翻倍。

**Tasker 的做法（同机实测）**：只靠「前台服务 + 常驻通知」，不持唤醒锁。
19.5 小时仅消耗 **0.446 秒**唤醒锁、整体 **0.694mAh**。

**修改**：`HtService.acquireLocks()` 不再调用 `acquire()`（`wakeLock` / `wifiLock`
字段保留以便 `releaseLocks()` 兜底释放），日志改为
「保活：仅前台服务+通知（与 Tasker 同机制），不持唤醒锁（省电）」。

**为什么还能收到命令**：前台服务（`startForeground`）让进程不被回收、
socket 保持 listen；屏幕熄灭后 CPU 休眠，但 WiFi 收到 TCP 包会唤醒 CPU 处理，
首次请求可能有几百毫秒唤醒延迟（Tasker 同样如此）。

**保留的锁**（不是常驻、或功能必需）：
- `NoRootExecutor` 亮屏：`SCREEN_BRIGHT_WAKE_LOCK + ACQUIRE_CAUSES_WAKEUP`，
  带 `acquire(4000)` 超时，只在「关机/熄屏时叫醒」那一刻用 4 秒。
- DLNA `MulticastLock`（`ht-dlna`）：SSDP 组播监听必需，不持 CPU 唤醒，
  随 DLNA 开关启停。


## 有局域网 IP 才拉起服务（WiFi/热点/有线就绪时）

**需求**：等连上 WiFi 之后才拉起服务，或者自建热点（有局域网 IP）时才拉起；
没 IP 时不该监听（端口 listen 了也没人能连，白耗电）。

**实现**：新增 `LanNet.java`：

- `LanNet.localIpv4()`：遍历 `NetworkInterface`，取第一个 **非回环 IPv4 且网卡 up** 的 IP；
  优先 `wlan*` / `eth*` / `ap*` / `swlan*` / `softap*` / `rndis*`（覆盖普通 WiFi、
  自建热点 ap0/swlan0、USB 共享网卡），其它网卡作备用。
- `LanNet.hasIp()`：`localIpv4() != null`。

**接在 4 个入口**（`HtService.java`）：

| 入口 | 行为 |
|---|---|
| `initAll()` | 初始化完不直接 `startServers()`；`LanNet.hasIp()` 为真才起，否则日志「尚无局域网 IP…等有 IP 后自动拉起服务」 |
| `onStartCommand()` | 同样加 `&& LanNet.hasIp()` 才 `startServers()` |
| `restartServers()`（界面改端口） | 无 IP 时只记日志不起端口 |
| 端口巡检（每 15 秒） | 有 IP → 没起/失效就 `startServers()`；**无 IP 且还在监听 → `stopServers()`**（并释放 DLNA MulticastLock）；IP 回来后下一轮巡检会自动重建 |

这样：开机时 WiFi 未连/热点未开 → 不起端口；一旦连上 WiFi 或开热点（有 IP）→ 15 秒内自动拉起；
WiFi 断开 → 自动停掉端口，不再白听。


## 开机自启 sh 脚本（指定文件夹 + 多选）

**需求**：开机时自动跑一批 .sh；能指定脚本所在文件夹，并可以勾选多个。

**实现**（`BootSh.java` + `Prefs` + `CommandDispatcher` + `MainActivity`）：

| 项 | 说明 |
|---|---|
| 配置（Prefs） | `boot_sh_enable`（总开关）、`boot_sh_dir`（相对仓库根的文件夹，如 `scripts` / `Download/scripts`）、`boot_sh_list`（逗号分隔的已选文件名） |
| `BootSh.listFolder(fm, dir)` | 列出该目录下的 .sh（排序），供界面勾选/命令查询 |
| `BootSh.runIfEnabled(ctx)` | 开关开 + 有勾选时，逐个调 `FileManager.runSh()` 执行；目录不存在/文件缺失会跳过并记日志 |
| `HtService.initAll()` | 初始化完在后台线程调 `BootSh.runIfEnabled()`（不卡初始化） |
| 命令 | `~开机脚本~`（查询）/ `ls`（列目录）/ `dir=scripts`（设目录）/ `list=a.sh,b.sh`（设勾选）/ `on=1|0`（总开关） |
| 界面 | 「权限/自启动」菜单 → 「开机自启脚本 (sh)」→ 总开关 / 设文件夹 / 多选脚本（`setMultiChoiceItems`） |

実行方式同 `FileManager.runSh`：先拷到 `/data/local/tmp`（`/sdcard` 是 noexec），`sh <路径>` 显式解释器，不依赖 +x。

## Android 4.4 投 MX Player 后没在前台播放（修复）

**现象**：Android 4.4（API 19）上 DLNA 推流给 MX Player，播放器起来又退到后台。

**根因**（两处）：

1. `NoRootExecutor.wakeScreen()` 用 `pm.isInteractive()` —— **API 20+**，在 API 19 上抛
   `NoSuchMethodError` 被 catch 吞掉 → `interactive` 恒为 false → **屏幕明明是亮的也走完整套亮屏**，
   其中包含启动透明 `WakeActivity`（会上前台），把刚起来的 MX Player 顶到后台。
   修复：API < 20 用 `pm.isScreenOn()` 代替。
2. `DmServer.pushToPlayer()` 里 `wakeScreenIfOff(...)` 是异步线程，紧跟着 `ExternalIme.play(uri)`
   会跟它抢前台；而且 `WakeActivity` 要 1.2 秒后才 `finish()`。
   修复：`wakeScreenIfOff(why, sync=true)` 同步跑，并等 1.5 秒（等透明 Activity 退场）再启动播放器。

## 拔电延时关机（v15 新增）

插电时监测充电状态：检测到拔电后等 5 分钟，弹出「拔电关机提醒」通知（60 秒内可取消），未取消则执行 `reboot -p` 关机。

- 开关：界面底部「拔电关机 ✓/✗」按钮；命令 `~拔电关机~`、`~拔电关机~ on=1|on=0`、`~拔电关机~ cancel`
- 重新插电会自动取消倒计时；取消后继续监测（不会一次性）
- 充电判断：`/sys/class/power_supply/*/status` 任一含 Charging
- 关机需 root
- 新类：ChargeTimer.java、ChargeCancelReceiver.java（Manifest 已注册 CHARGE_CANCEL 广播）

## 机型推荐卸载清单（v16 新增）

`DebloatRecommended.java`：按 Build.MODEL/DEVICE/PRODUCT 匹配机型，命中则其包直接标【选】（不再依赖「有第三方同类接替」判定）。

- 内置：BLA-AL00（Mate 10 Pro / EMUI 9.1）实测可卸 51 项
- 优先级：推荐清单 > 族白名单（但 PROTECT 硬保护仍拦）
- 新增机型：往 DebloatRecommended.MODELS 里加一项即可
- 候选头部会多一行「机型推荐卸载清单（MODEL）：N 项」

## v17：修复 v15/v16 编译失败

`ChargeTimer.java` javadoc 里 `{@code /sys/class/power_supply/*/status}` 中的 `*/` 提前闭合了块注释，导致 javac 报 illegal character。
已改为 `{@code /sys/class/power_supply/<name>/status}`。

## v18：修复卸载阶段的推荐清单豁免与 disable 成功判定

1. `uninstall()` 未刷新 recommendedForDevice（只有 candidates() 赋值）→ 推荐清单里的 6 项被族白名单跳过。
2. `uninstall()` 白名单判定加 recommendExempt：推荐清单豁免族白名单（PROTECT 仍拦）。
3. `pm disable-user` 成功输出为 `Package x new state: disabled-user`，原只认 "success" 导致全报 FAIL。

## v19：修复通知栏显示「未连WiFi」但实际有 WiFi

根因：通知文本的 localIp() 用 WifiManager.getConnectionInfo().getIpAddress()（Android 8.1+ 已弃用，常返回 0），
而端口拉起判定用 LanNet.localIpv4()（网卡枚举）——两者口径不一致 → 服务已起、通知仍显示未连WiFi。
修复：localIp() 改用 LanNet.localIpv4()（同口径）；watchdog 每 15 秒在 IP 变化时刷新通知。
