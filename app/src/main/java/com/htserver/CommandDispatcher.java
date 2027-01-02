package com.htserver;

import android.content.Context;
import android.content.Intent;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.view.KeyEvent;

import android.util.Base64;
import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 命令分发器：把 main.lua 发来的 ~命令~参数 解析并执行。
 * 双引擎：
 *   - root 引擎：su + input/screencap（全功能）
 *   - 无障碍引擎（无 root）：AccessibilityService + 公开 API（高版本）
 * 模式由 Prefs.mode 决定：0=自动（优先 root，回退无障碍）1=强制 root 2=强制无障碍。
 * 任何能力缺失都返回明确 ERR 文本，不假装成功。
 */
public final class CommandDispatcher {
    private final Context ctx;
    private final RootEnv env;
    private final TouchInjector touch;
    private final NoRootExecutor noRoot;
    private final FileManager fileManager;
    private final Debloater debloater;
    private File shotDir;

    /**
     * 取点节奏：点击/输入等命令（8765 端口）与截图（8888 端口）走两条独立连接并发，
     * 服务端常在电视画面还没刷新完时就截图，导致「点了之后截到的还是点击前的旧画面」。
     * 这里记录最近一次「画面变更命令」完成的时刻；截图前若距它太近，就等到画面稳定再截。
     */
    private final Object visualLock = new Object();
    private volatile long lastVisualChangeAt = 0L;
    private volatile boolean visualChanging = false;
    /** 画面变更后等待稳定的时间（毫秒）。电视/盒子渲染较慢，给 450ms。 */
    private static final long SETTLE_MS = 450L;
    /** 截图请求等待画面操作完成的最长时间，防止命令异常卡住截图。 */
    private static final long MAX_WAIT_VISUAL_MS = 2000L;

    /**
     * 发剪贴缓存：Android 10+ 后台服务读系统剪贴板常被拒绝，
     * 故把「发剪贴」写入的文本缓存下来，「收剪贴」读不到系统剪贴板时回退此缓存，
     * 保证「发过的内容一定能收回」。进程重启后缓存丢失属正常（需在发一次）。
     */
    private volatile String lastClipText = null;

    public CommandDispatcher(Context ctx, RootEnv env) {
        this.ctx = ctx;
        this.env = env;
        this.touch = new TouchInjector(env);
        this.noRoot = new NoRootExecutor(ctx);
        this.fileManager = new FileManager(ctx);
        this.debloater = new Debloater(ctx);
        this.shotDir = new File(ctx.getFilesDir(), "screenshots");
        if (!shotDir.exists()) shotDir.mkdirs();
    }

    public File shotDir() {
        return shotDir;
    }

    public Context ctx() {
        return ctx;
    }

    public FileManager fileManager() {
        return fileManager;
    }

    /** v119: 电视端真实显示尺寸（与 input tap / 无障碍手势同一坐标系）。 */
    public int[] rawScreenSize() {
        android.util.DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
        return new int[]{dm.widthPixels, dm.heightPixels};
    }

    /** 是否使用 root 引擎（按模式 + 当前能力）。 */
    private boolean useRoot() {
        int mode = Prefs.mode(ctx);
        // v90: “有 shell 通道” = root（su）或本地 ADB 引擎（127.0.0.1:5555，shell 身份）
        if (mode == 1) return env.root;           // 强制 root（只用 su）
        if (mode == 2) return false;              // 强制无障碍
        return env.root || env.adbLocal;          // 自动：有 root 用 root，否则用本地 ADB
    }

    /** 是否可以使用无障碍引擎。 */
    private boolean useA11y() {
        if (!env.a11y) return false;
        int mode = Prefs.mode(ctx);
        return mode != 1;                         // 强制 root 时不用无障碍
    }

    public String dispatch(String raw) {
        if (raw == null || raw.length() == 0) return "OK";
        int i = raw.indexOf('~', 1);
        if (i < 0) return "ERR: 命令格式错误（缺少第二个 ~）";
        String name = raw.substring(1, i);
        String arg = raw.substring(i + 1);

        // 这些命令会改变电视画面：执行期间标记 visualChanging，完成后更新时间戳。
        // 截图请求据此等待画面稳定，避免截到点击前的旧画面。
        boolean visual = "点击".equals(name) || "滑动".equals(name) || "右击".equals(name)
                || "输入".equals(name) || "设输入".equals(name) || "应用开".equals(name) || "切换输入法".equals(name)
                || "发剪贴".equals(name) || "亮度".equals(name);
        if (visual) synchronized (visualLock) { visualChanging = true; }
        try {
            if ("按键".equals(name)) return doKey(arg);
            if ("点击".equals(name)) return doClick(arg);
            if ("滑动".equals(name)) return doSwipe(arg);
            if ("滑动方向".equals(name)) return doSwipeDir(arg);
            if ("右击".equals(name)) return doRightClick();
            if ("移动网络".equals(name)) {
                String a = arg == null ? "" : arg.trim();
                if ("on=0".equals(a) || "off".equalsIgnoreCase(a) || "禁用".equals(a))
                    return MobileControl.disable(ctx);
                if ("on=1".equals(a) || "on".equalsIgnoreCase(a) || "恢复".equals(a))
                    return MobileControl.restore(ctx);
                return "OK(" + MobileControl.status(ctx) + " 用法: ~移动网络~ on=0|on=1)";
            }
            if ("输入".equals(name)) return doInput(arg);
            if ("设输入".equals(name)) return doSetInput(arg);
            if ("截屏".equals(name)) return doScreenshot(arg);
            if ("屏幕尺寸".equals(name)) {
                int[] s = rawScreenSize();
                return "OK " + s[0] + " " + s[1];
            }
            if ("获取应用".equals(name)) return doListApps(arg);
            if ("应用开".equals(name)) return doOpenApp(arg);
            if ("应用关".equals(name)) return doCloseApp(arg);
            if ("切换输入法".equals(name)) return doSwitchIme(arg);
            if ("发剪贴".equals(name)) return doSetClip(arg);
            if ("收剪贴".equals(name)) return doGetClip();
            if ("亮屏".equals(name)) return noRoot.wakeScreen();
            if ("媒体".equals(name)) return MediaControl.command(ctx, arg);
            if ("DLNA状态".equals(name)) return dlnaStatus();
            if ("DLNA投屏".equals(name)) return dlnaPlay(arg);
            if ("亮度".equals(name)) return doBrightness(arg);
            // 文件仓库：路径用 arg 传入（相对路径），上传走 HTTP /f/upload 二进制通道
            if ("文件列表".equals(name)) return fileManager.listJson();
            if ("文件删除".equals(name)) return fileManager.delete(arg);
            if ("文件安装".equals(name)) return fileManager.installApk(arg);
            if ("文件执行".equals(name)) {
                // arg 可能带前导空格（"~文件执行~ Download/x.sh"），FileManager.resolve 前先 trim
                return fileManager.runSh(arg == null ? "" : arg.trim());
            }
            // 预装批量卸载 + 保活加固（新增）
            if ("预装卸载候选".equals(name)) return debloater.candidates(arg);
            if ("预装卸载".equals(name)) return debloater.uninstall(arg);
            if ("预装恢复".equals(name)) return debloater.restore(arg);
            if ("卸载脚本".equals(name)) return debloater.adbScript(arg);
            if ("保活加固".equals(name)) return debloater.keepAlive(arg);
            if ("保活状态".equals(name)) return debloater.status(arg);
            if ("文件设置".equals(name)) {
                // arg: "auto=1" / "auto=0" / "sh=1" / "sh=0" / 空=查询（可两个键一起，用逗号或空格分隔）
                StringBuilder sb = new StringBuilder();
                if (arg != null && arg.length() > 0) {
                    String[] parts = arg.split("[,;\\s]+");
                    for (String part : parts) {
                        String kv = part.trim();
                        if (kv.length() == 0) continue;
                        if (kv.startsWith("auto=")) {
                            boolean on = "1".equals(kv.substring(5).trim());
                            Prefs.setFileAutoInstall(ctx, on);
                            sb.append("上传后自动安装 apk=").append(on ? "开" : "关").append("  ");
                        } else if (kv.startsWith("sh=")) {
                            boolean on = "1".equals(kv.substring(3).trim());
                            Prefs.setFileAutoRunSh(ctx, on);
                            sb.append("上传后自动执行 sh=").append(on ? "开" : "关").append("  ");
                        }
                    }
                }
                return "OK(" + sb.toString().trim()
                        + (sb.length() > 0 ? " · " : "")
                        + "当前: 上传后自动安装 apk=" + (Prefs.fileAutoInstall(ctx) ? "开" : "关")
                        + " / 上传后自动执行 sh=" + (Prefs.fileAutoRunSh(ctx) ? "开" : "关") + ")";
            }
            if ("DLNA亮屏".equals(name)) {
                // arg: "on=1" / "on=0" / 空=查询
                // 注意：命令解析 arg = raw.substring(i+1)，客户端写成「~DLNA亮屏~ on=0」时
                // arg 会带前导空格（" on=0"），不 trim 就永远判不到前缀、只走查询分支。
                String a2 = arg == null ? "" : arg.trim();
                if (a2.startsWith("on=")) {
                    boolean on = "1".equals(a2.substring(3).trim());
                    Prefs.setDlnaWakeOnPlay(ctx, on);
                    return "OK(DLNA/投屏收到连接或播放时自动亮屏=" + (on ? "开" : "关") + ")";
                }
                return "OK(DLNA/投屏收到连接或播放时自动亮屏="
                        + (Prefs.dlnaWakeOnPlay(ctx) ? "开" : "关") + ")";
            }
            if ("插电开机".equals(name)) {
                // arg: "on=1" / "on=0" / "restore" / 空=查询
                String a3 = arg == null ? "" : arg.trim();
                if (a3.startsWith("on=")) {
                    boolean on = "1".equals(a3.substring(3).trim());
                    return ChargeBoot.set(on);
                }
                if ("restore".equalsIgnoreCase(a3)) return ChargeBoot.restore();
                return "OK(" + ChargeBoot.status() + ")";
            }
            if ("拔电关机".equals(name)) {
                String a3 = arg == null ? "" : arg.trim();
                if (a3.startsWith("on=")) {
                    boolean on = "1".equals(a3.substring(3).trim());
                    ChargeTimer.setEnabled(ctx, on);
                    return "OK(拔电关机=" + (on ? "开" : "关") + " " + ChargeTimer.status() + ")";
                }
                if ("cancel".equalsIgnoreCase(a3)) {
                    ChargeTimer.cancelCountdown();
                    return "OK(已取消关机倒计时)";
                }
                return "OK(拔电关机=" + (ChargeTimer.enabled(ctx) ? "开" : "关")
                        + " 状态:" + ChargeTimer.status()
                        + " 当前充电:" + (ChargeTimer.charging() ? "是" : "否") + ")";
            }
            if ("设置桌面背景".equals(name)) {
                return setWallpaper(arg == null ? "" : arg.trim());
            }
            if ("开机脚本".equals(name)) return bootSh(arg);
            // v42: 自启动应用列表 / 开关 / ht遥控下载链接
            if ("自启动应用".equals(name)) return AutoStart.list(ctx);
            if ("自启动开关".equals(name)) return AutoStart.set(ctx, arg);
            if ("ht遥控链接".equals(name)) {
                String ip = LanNet.localIpv4();
                if (ip == null) return "ERR 当前无局域网 IP";
                return "OK http://" + ip + ":" + Prefs.cmdPort(ctx) + "/htremote.apk";
            }
            return "ERR: 未知命令 " + name;
        } catch (Throwable t) {
            L.e("命令 " + name + " 异常: " + t);
            return "ERR: 命令异常 " + t;
        } finally {
            if (visual) {
                synchronized (visualLock) {
                    lastVisualChangeAt = System.currentTimeMillis();
                    visualChanging = false;
                    visualLock.notifyAll();
                }
            }
        }
    }

    /**
     * 截图前的画面稳定等待：
     *  1) 若有画面变更命令正在执行，最多等 MAX_WAIT_VISUAL_MS 让它完成；
     *  2) 命令完成后，若距变更时刻不足 SETTLE_MS，补足等待让电视画面刷新完。
     * 只有紧邻点击/输入时才会真正等待；普通定时预览（远离任何变更）不会被拖慢。
     */
    private void settleBeforeShot() {
        long waited = 0L;
        synchronized (visualLock) {
            while (visualChanging && waited < MAX_WAIT_VISUAL_MS) {
                try {
                    visualLock.wait(50);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                waited += 50;
            }
        }
        long since = System.currentTimeMillis() - lastVisualChangeAt;
        if (lastVisualChangeAt > 0 && since >= 0 && since < SETTLE_MS) {
            long rest = SETTLE_MS - since;
            try {
                Thread.sleep(rest);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    //------------------------------------------------------------------
    // 按键
    //------------------------------------------------------------------
    /** ~DLNA状态~ 返回投屏接收端状态与地址（供遥控端界面显示）。 */
    private String dlnaStatus() {
        HtService svc = HtService.get();
        DmServer dm = svc == null ? null : svc.dlna();
        if (dm == null || !dm.isAlive()) {
            return Prefs.dlnaEnabled(ctx) ? "DLNA 未运行" : "DLNA 已关闭";
        }
        return "DLNA 运行中 http://" + dm.ip() + ":" + dm.port()
                + "/description.xml 设备名=" + Prefs.dlnaName(ctx);
    }

    /** ~DLNA投屏~url 手工把一条网络地址直接交给播放器（等价于收到一次投屏）。 */
    private String dlnaPlay(String arg) {
        String url = arg == null ? "" : arg.trim();
        if (url.length() == 0) return "ERR: 需给出网络地址";
        boolean ok = ExternalIme.play(ctx, url);
        L.i("DLNA 手工投屏: " + url + " → " + (ok ? "已转交播放器" : "失败"));
        return ok ? "OK(已转交播放器)" : "ERR: 播放器 Intent 未发出";
    }

    /**
     * ~开机脚本~ 命令：
     *   空 = 查询；ls = 列出目录下的 .sh；
     *   dir=xxx 设置目录；list=a.sh,b.sh 设置勾选；on=1/0 开关。
     */
    private String bootSh(String arg) {
        String a = arg == null ? "" : arg.trim();
        FileManager fm = fileManager();
        if ("ls".equalsIgnoreCase(a)) {
            java.util.List<String> names = BootSh.listFolder(fm, Prefs.bootShDir(ctx));
            return "OK(目录=" + Prefs.bootShDir(ctx) + " 脚本=" + names + ")";
        }
        if (a.startsWith("dir=")) {
            String v = a.substring(4).trim();
            Prefs.setBootShDir(ctx, v);
            return "OK(开机脚本目录=" + v + " 内文件=" + BootSh.listFolder(fm, v) + ")";
        }
        if (a.startsWith("list=")) {
            String v = a.substring(5).trim();
            Prefs.setBootShList(ctx, v);
            return "OK(开机脚本勾选=" + v + ")";
        }
        if (a.startsWith("on=")) {
            boolean on = "1".equals(a.substring(3).trim());
            Prefs.setBootShEnabled(ctx, on);
            return "OK(开机脚本开关=" + (on ? "开" : "关") + ")";
        }
        return "OK(开机脚本=开关:" + (Prefs.bootShEnabled(ctx) ? "开" : "关")
                + " 目录:" + Prefs.bootShDir(ctx)
                + " 勾选:" + Prefs.bootShList(ctx) + ")";
    }

    private String doKey(String arg) {
        int kc = KeyMap.resolve(arg);
        if (kc == KeyMap.SHUTDOWN) {
            if (useRoot()) {
                // v91: 先回包再执行关机，否则 reboot 断开连接，客户端报 SocketTimeoutException
                new Thread(new Runnable() { public void run() {
                    try { Thread.sleep(800); } catch (Throwable ignored) {}
                    Shell.exec("reboot -p", 6000);
                } }).start();
                return "OK(即将关机)";
            }
            return noRoot.key(kc, false);         // 无 root：电源菜单
        }
        if (kc < 0) return "ERR: 未知按键 " + arg;

        if (useRoot() && env.canKey()) {
            // v129: 回退 sendevent。Amlogic 盒子（S905）sendevent 直写 /dev/input/event
            // 不产生真实输入事件（getevent 抓不到、电视端无反应），input keyevent 走
            // InputManager.injectInputEvent 才是真正生效的路径。
            String cmd = "input keyevent " + kc;
            if (KeyMap.isLong(arg)) {
                if (env.inputLongpress) cmd = "input keyevent --longpress " + kc;
                else L.w("设备 input 不支持 --longpress，长按已退化为普通按键");
            }
            // v131: 按键超时预算 4s —— 必须明显小于遥控端 5s 的 HTTP 读超时（旧版 v129 给到 9s，
            // 服务端一卡客户端必先报「发送失败」；且失败返回 "[超时]" 会被 ok() 包成 "OK [超时]" 骗过客户端）。
            String out = Shell.exec(cmd, 4000);
            if (out == null) return "ERR: 按键超时（4 秒无响应，已重置通道，请再按一次）";
            String t = out.trim();
            if (t.startsWith("[超时]") || t.startsWith("[执行失败]") || t.startsWith("[ADB失败]"))
                return "ERR: 按键未送达（" + t + "）";
            return ok(t);
        }
        if (useRoot() && !env.canKey()) {
            return "ERR: 已选 root 模式但 input keyevent 不可用，请切换引擎模式为「自动/无障碍」";
        }
        // 数字键走「输入」通道（内置输入法 / 无障碍追加 / 广播），不依赖无障碍服务是否已开启，
        // 因此即使没开无障碍，只要不是强制 root，也让它进入 noRoot.key 尝试发送。
        if (kc >= KeyEvent.KEYCODE_0 && kc <= KeyEvent.KEYCODE_9) {
            return noRoot.key(kc, KeyMap.isLong(arg));
        }
        if (useA11y()) return noRoot.key(kc, KeyMap.isLong(arg));
        return "ERR: 无可用按键引擎（root 与无障碍均不可用），请在设置里开启无障碍或 root";
    }

    //------------------------------------------------------------------
    // 点击 / 滑动 / 长按
    //------------------------------------------------------------------
    private String doClick(String arg) {
        String[] p = arg.trim().split("\\s+");
        if (p.length < 2) return "ERR: 点击参数应为 x y";
        try {
            int x = Integer.parseInt(p[0]);
            int y = Integer.parseInt(p[1]);
            if (useRoot() && env.canTap()) return touch.tap(x, y);
            if (useA11y()) return noRoot.tap(x, y);
            return "ERR: 无可用点击引擎（root 不可用且无障碍未开启）";
        } catch (NumberFormatException e) {
            return "ERR: 点击坐标不是数字";
        }
    }

    private String doSwipe(String arg) {
        String[] p = arg.trim().split("\\s+");
        if (p.length < 4) return "ERR: 滑动参数应为 x1 y1 x2 y2 [ms]";
        try {
            int ms = p.length >= 5 ? Integer.parseInt(p[4]) : 200;
            int x1 = Integer.parseInt(p[0]), y1 = Integer.parseInt(p[1]);
            int x2 = Integer.parseInt(p[2]), y2 = Integer.parseInt(p[3]);
            if (useRoot() && env.canSwipe()) return touch.swipe(x1, y1, x2, y2, ms);
            if (useA11y()) return noRoot.swipe(x1, y1, x2, y2, ms);
            return "ERR: 无可用滑动引擎";
        } catch (NumberFormatException e) {
            return "ERR: 滑动坐标不是数字";
        }
    }

    /**
     * 亮度：转发给播放器自己的左侧上下滑手势。
     * 参数：+ / - （默认 +）；也可写数字表示连滑几次，如 3、-3。
     */
    private String doBrightness(String arg) {
        String a = arg == null ? "" : arg.trim();
        // sys60 / sys+10 / sys-10 / sysget：写全局系统亮度（等价于 OK影视 看到的「手机亮度」）
        if (a.regionMatches(true, 0, "sys", 0, 3)) return SystemBrightness.command(ctx, a.substring(3));
        if (a.equalsIgnoreCase("get")) return SystemBrightness.get(ctx);
        boolean up = !(a.startsWith("-") || a.equalsIgnoreCase("down") || a.equalsIgnoreCase("minus"));
        int times = 1;
        try {
            String num = a.startsWith("+") || a.startsWith("-") ? a.substring(1) : a;
            int n = Integer.parseInt(num);
            if (n >= 1 && n <= 20) times = n;
        } catch (Exception ignored) {
        }
        String last = "";
        for (int k = 0; k < times; k++) {
            last = noRoot.brightness(up ? 1 : -1);
            if (last.startsWith("ERR")) break;
            if (k + 1 < times) {
                try { Thread.sleep(180); } catch (InterruptedException ignored) { }
            }
        }
        return last;
    }

    /**
     * 方向滑动：坐标按**服务端（电视）**的真实分辨率算，客户端不用知道自己屏幕多大。
     * 与旧版客户端按手机屏幕算绝对坐标不同，4K 电视上也能按同样比例滑动。
     */
    private String doSwipeDir(String arg) {
        String a = arg == null ? "" : arg.trim();
        // 格式：方向 [幅度%] [时长ms]，例「上 85 400」；缺省 85% / 400ms
        String[] parts = a.split("\\s+");
        String dir = parts.length > 0 ? parts[0] : "";
        boolean up = dir.equals("上") || dir.equalsIgnoreCase("up");
        boolean down = dir.equals("下") || dir.equalsIgnoreCase("down");
        boolean left = dir.equals("左") || dir.equalsIgnoreCase("left");
        boolean right = dir.equals("右") || dir.equalsIgnoreCase("right");
        if (!up && !down && !left && !right)
            return "ERR: 滑动方向应为 上/下/左/右（收到 " + a + "）";
        int percent = 85, ms = 400;
        try { if (parts.length >= 2) percent = Integer.parseInt(parts[1]); } catch (Exception ignored) { }
        try { if (parts.length >= 3) ms = Integer.parseInt(parts[2]); } catch (Exception ignored) { }
        if (percent < 10) percent = 10;
        if (percent > 100) percent = 100;
        if (ms < 50) ms = 50;
        if (ms > 5000) ms = 5000;
        try {
            android.util.DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
            int w = dm.widthPixels, h = dm.heightPixels;
            int cx = w / 2, cy = h / 2;
            // 幅度按滑动轴计算：上下=屏高、左右=屏宽；两端各留 7% 余量，避免贴边被系统手势吃掉
            int spanV = (int) (h * percent / 100f);
            int spanH = (int) (w * percent / 100f);
            int x1 = cx, y1 = cy, x2 = cx, y2 = cy;
            if (up) { y1 = cy + spanV / 2; y2 = cy - spanV / 2; }
            else if (down) { y1 = cy - spanV / 2; y2 = cy + spanV / 2; }
            else if (left) { x1 = cx + spanH / 2; x2 = cx - spanH / 2; }
            else { x1 = cx - spanH / 2; x2 = cx + spanH / 2; }
            L.i("滑动方向 " + dir + " 跨度 " + (up || down ? spanV : spanH) + "px / " + ms + "ms");
            return doSwipe(x1 + " " + y1 + " " + x2 + " " + y2 + " " + ms);
        } catch (Throwable t) {
            return "ERR: 取屏幕分辨率失败 " + t;
        }
    }

    private String doRightClick() {
        if (useRoot() && env.canTap()) return touch.longPress(-1, -1);
        if (useA11y()) return noRoot.longPress(-1, -1);
        return "ERR: 无可用长按引擎";
    }

    //------------------------------------------------------------------
    // 文字输入
    //------------------------------------------------------------------
    // v96: 取消会话记忆（~准备输入~ / ~结束输入~ 作废）。只区分两种输入：
    //   ~输入~   → 只插入：广播自动带 extra append=true（表示不是整段替换），
    //              不做 ACTION_SET_TEXT 整段覆盖；
    //   ~设输入~ → 整段替换（保持原语义，见 doSetInput）。
    private String doInput(String text) {
        // v44: 本应用自身在前台且有聚焦输入框时直接写入（不需要 root/无障碍/输入法）
        String own = MainActivity.appendOwnInput(text);
        if (own != null) return own;
        // v86: 广播输入通道优先 —— 选了「第三方广播(1)」或「内置+广播(2)」时，
        // 先按「广播 输入法/播放器」里配置的 Intent 发广播，不再被 root 分支吞掉
        // （之前 root 模式下 doInput 直接走 input text，com.ok.text 这类广播从没发出去过）。
        int ch0 = Prefs.inputChannel(ctx);
        if (ch0 == 1 || ch0 == 2) {
            // v96: ~输入~ 的广播带 append=true 扩展（不整段替换，只插入）
            boolean ok0 = ExternalIme.commitAppend(ctx, text);
            if (ch0 == 2) { try { HtIme.inputText(ctx, text); } catch (Throwable ignored) {} }
            if (ok0) {
                String via0 = "第三方广播" + (ch0 == 2 ? "+内置输入法" : "");
                return "OK(输入 " + text + " via " + via0 + ")";
            }
            if (ch0 == 1) return "ERR: 第三方广播发送失败（检查广播协议配置）";
            // ch0==2 且广播失败 → 继续走下面的 root/无障碍兜底
        }
        if (useRoot()) {
            boolean ascii = true;
            for (int i = 0; i < text.length(); i++) {
                if (text.charAt(i) > 127) { ascii = false; break; }
            }
            if (ascii) {
                if (env.inputText) {
                    String escaped = text.replace(" ", "%s").replace("'", "'\\''");
                    return ok(Shell.exec("input text '" + escaped + "'", 5000));
                }
                return "ERR: root 模式但 input text 不可用";
            }
            String packages = Shell.exec("pm list packages", 4000);
            if (packages.toLowerCase().contains("adbkeyboard")) {
                String msg = text.replace("'", "'\\''");
                return ok(Shell.exec("am broadcast -a ADB_INPUT_TEXT --es msg '" + msg + "'", 5000));
            }
            return "ERR: root 模式中文输入需安装 ADBKeyboard，或切换引擎为无障碍";
        }
        if (useA11y()) return noRoot.inputText(text);
        return "ERR: 无可用文字输入引擎";
    }

    /**
     * ~设输入~文本：把焦点输入框的文字**整段替换**（实时同步输入用）。
     *
     * 无 root 时 KEYCODE_DEL(67) 注入会被系统拒绝，所以「删除字符」只能靠
     * 无障碍 ACTION_SET_TEXT 整体重写；客户端每次发全文，天然无乱序问题。
     */
    private String doSetInput(String text) {
        // v96: 设输入 = 整段替换（保持不变）。~输入~ 才是「只插入」。
        String t = text == null ? "" : text;
        String own = MainActivity.setOwnInput(t);
        if (own != null) return own;
        int ch1 = Prefs.inputChannel(ctx);
        if (ch1 == 1 || ch1 == 2) {
            boolean ok1 = ExternalIme.commit(ctx, t);
            if (ch1 == 2) { try { HtIme.inputText(ctx, t); } catch (Throwable ignored) {} }
            if (ok1) {
                String via1 = "第三方广播" + (ch1 == 2 ? "+内置输入法" : "");
                return "OK(设输入 " + t + " via " + via1 + ")";
            }
            if (ch1 == 1) {
                if (HtAccessibility.isReady() && HtAccessibility.setTextExact(t))
                    return "OK(已同步输入框 " + t.length() + " 字)（广播失败，走无障碍）";
                return "ERR: 第三方广播发送失败（检查广播协议配置）";
            }
        }
        if (HtAccessibility.isReady() && HtAccessibility.setTextExact(t)) {
            return "OK(已同步输入框 " + t.length() + " 字)";
        }
        if (ch1 == 0 || ch1 == 2) {
            try { HtIme.inputText(ctx, t); } catch (Throwable ignored) {}
            return "OK(设输入 " + t + " via 内置输入法)（无障碍未生效）";
        }
        if (useRoot() && env.inputText) {
            String escaped = t.replace(" ", "%s").replace("'", "'\\''");
            return ok(Shell.exec("input text '" + escaped + "'", 5000)) + "（仅追加，未替换）";
        }
        return "ERR: 整段替换输入框需要无障碍服务（设置里开启本应用的无障碍）";
    }

    // screencap 可用性记忆：失败一次后 10 分钟内不再尝试
    //
    // 无 root 的 app 进程执行 screencap 会被 SELinux 拒绝（只返回空），但这个"试一次"
    // 的代价不小：安卓 9 上每次都要等 shell 超时，取点视图连点几下就明显卡顿。
    // 能力检测已判定不可用时直接跳过；检测不准时也只在首次失败后停 10 分钟再试。
    //------------------------------------------------------------------
    private static volatile long screencapDeadUntil = 0L;
    private static volatile long lastEnvRefreshAt = 0L;

    /** v118: 截图前若尚未检测到特权 shell，每 30 秒重测一次能力。
     *  open 机时 su 首次授权弹窗未点，开机检测会把 root 永久缓存成 false；
     *  用户授权后再截图时重测即可恢复 root/screencap 通道，不必重启服务。 */
    private void refreshEnvIfNeeded() {
        if (env == null || env.hasShell()) return;
        long now = System.currentTimeMillis();
        if (now - lastEnvRefreshAt < 30000L) return;
        lastEnvRefreshAt = now;
        Shell.resetRootCache();
        env.detect(ctx);
        L.i("截图前重测能力: root=" + env.root + " adbLocal=" + env.adbLocal
                + " screencap=" + env.screencap + " a11yConnected=" + env.a11yConnected);
    }

    private static boolean shouldTryScreencap(RootEnv e) {
        // v118: 有 root / 本地 ADB 时绝不能因启动时一次性能力探测失败而永久跳过 screencap
        // ——那正是「设备有 root 却报 screencap 无权限」的根因。
        if (e != null && !e.screencap && !e.hasShell()) return false;
        return System.currentTimeMillis() >= screencapDeadUntil;
    }

    private static void markScreencapDead(String why) {
        boolean first = System.currentTimeMillis() >= screencapDeadUntil;
        // 10 分钟冷却太长：su 首次授权弹窗/临时负载失败后，root 已可用却还在冷却期。
        screencapDeadUntil = System.currentTimeMillis() + 60 * 1000L;
        if (first) {
            L.i("screencap 标记不可用 60 秒（" + why + "），期间截图直接走无障碍/MediaProjection");
        }
    }

    //------------------------------------------------------------------
    // 截图：root 用 screencap；无 root 用 MediaProjection
    //------------------------------------------------------------------
    private String doScreenshot(String stampRaw) {
        refreshEnvIfNeeded();
        String stamp = stampRaw == null ? "" : stampRaw.replaceAll("[^0-9A-Za-z_-]", "");
        if (stamp.length() == 0) stamp = String.valueOf(System.currentTimeMillis());
        File out = new File(shotDir, stamp + ".png");

        // 【首选】screencap -p 落盘：不依赖 root/投影令牌。无 root 时用普通 sh 执行。
        // 注意：无 root 时 screencap 写文件到 app 私有目录通常可行（目录属主是 app）；
        // 若失败则下面回退 MediaProjection。
        if (shouldTryScreencap(env)) {
            try {
                String cmd = "screencap -p '" + out.getAbsolutePath() + "'";
                int scTimeout = (env != null && (env.screencap || env.hasShell())) ? 8000 : 1500;
                // v132: 走截图锁（CAPTURE_LOCK），不再占短命令锁 CMD_LOCK —— 截图期间按键/点击不排队
                String r = Shell.execCapture(cmd, scTimeout);
                if (out.exists() && out.length() > 64) {
                    L.i("截图完成(screencap 本地进程): " + out.getName());
                    return "OK " + stamp;
                }
                markScreencapDead("落盘无输出/无权限");
                L.w("screencap 落盘失败: " + (r == null || r.trim().isEmpty() ? "无输出/无权限" : r.trim())
                        + "，回退无障碍/MediaProjection");
            } catch (Throwable t) {
                markScreencapDead("落盘异常 " + t);
                L.w("screencap 落盘异常: " + t + "，回退无障碍/MediaProjection");
            }
        }
        // 【次选】无障碍截屏（API 30+）：免 MediaProjection 授权，服务重启后依然有效。
        // 「每次都要重新点截屏授权」的正解就在这里——无障碍是系统级持久授权，
        // 用户在设置里开一次，之后开机/服务重启都持续可用。
        boolean a11yTried = false;
        if (HtAccessibility.canShot()) {
            a11yTried = true;
            byte[] a = HtAccessibility.screenshotPng(4000);
            if (a != null && a.length > 64) {
                try {
                    java.io.FileOutputStream fos = new java.io.FileOutputStream(out);
                    fos.write(a);
                    fos.flush();
                    fos.close();
                    L.i("截图完成(无障碍免授权): " + out.getName() + " " + a.length + " 字节");
                    return "OK " + stamp;
                } catch (Throwable t) {
                    L.w("无障碍截图落盘失败: " + t);
                }
            }
        }
        // 【兜底】MediaProjection
        if (android.os.Build.VERSION.SDK_INT >= 21) {
            if (!CaptureManager.authorized()) {
                // v118: 区分「系统已勾选无障碍但服务未连接」和「本机不支持」，避免误导用户去点截屏授权
                boolean a11yEnabled = HtAccessibility.isEnabled(ctx);
                String a11yWhy = a11yEnabled
                        ? "无障碍已勾选但服务未连接（请重启服务端或重勾无障碍）"
                        : "本机不支持无障碍截屏";
                return "ERR: 截图失败（screencap 无权限"
                        + (a11yTried ? "、无障碍截图未返回画面" : "、" + a11yWhy)
                        + "，且未授权截屏）。"
                        + "有 root / 本地 ADB 的设备请在服务端点「重新检测」后重试；"
                        + "无 root 设备请到【电视上】的服务端 App 点「截屏 ✗点授权」，在系统弹窗选「立即开始」；"
                        + "安卓 11+ 也可在系统设置开启本应用无障碍服务后免授权截图";
            }
            CaptureManager.restore(ctx);
            boolean ok = CaptureManager.captureWithRetry(ctx, out);
            return ok ? ("OK " + stamp)
                      : ("ERR: MediaProjection 截图失败（已重试）· 当前状态：" + CaptureManager.authReason()
                         + "。请在电视端 App 点「截屏 ✗点授权」并在系统弹窗选「立即开始」");
        }
        return "ERR: 系统版本过低且无 root，无法截图";
    }

    /**
     * 内存截图：直接返回 PNG 字节，全程不落盘。供一次请求直传端点使用。
     * root 引擎用 screencap -p 读 stdout；无 root 用 MediaProjection 的 captureBytes。
     * 失败返回 null。
     */
    public byte[] screenshotBytes() {
        return screenshotBytes(0);
    }

    /**
     * 内存截图：jpegQuality>0 时把结果转成 JPEG（高频预览用，体积小编码快）；
     * =0 返回原始 PNG（取点定帧用，无损）。
     */
    //------------------------------------------------------------------
    // 截图单飞（同一时刻只允许一个截图在跑）
    //
    // 客户端取点视图连点、实时预览轮询会同时发多个 /shot。旧实现每个请求各截一张，
    // 8 线程 HTTP 池会被「screencap 等超时 + MediaProjection」占满，控制命令跟着排队，
    // 表现出来就是「服务端点几下就卡死」。现在同时只截一张，后来的预览请求直接拿上一帧，
    // 定帧请求（q=0）才会等当前这张完成。
    //------------------------------------------------------------------
    private static final Object shotGate = new Object();
    private static volatile boolean shooting = false;
    private static volatile byte[] lastShotBytes = null;
    private static volatile long lastShotAt = 0L;

    public byte[] screenshotBytes(int jpegQuality) {
        byte[] cached = lastShotBytes;
        if (jpegQuality > 0 && shooting && cached != null
                && System.currentTimeMillis() - lastShotAt < 4000) {
            return cached;
        }
        synchronized (shotGate) {
            long deadline = System.currentTimeMillis() + 8000;
            while (shooting) {
                // 预览请求不必等：直接把上一帧给它
                if (jpegQuality > 0 && lastShotBytes != null) return lastShotBytes;
                long left = deadline - System.currentTimeMillis();
                if (left <= 0) return lastShotBytes;   // 定帧等超时：有旧帧给旧帧，没有就 null
                try {
                    shotGate.wait(Math.min(left, 200));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return lastShotBytes;
                }
            }
            shooting = true;
        }
        try {
            byte[] img = doScreenshotBytes(jpegQuality);
            if (img != null && img.length > 64) {
                lastShotBytes = img;
                lastShotAt = System.currentTimeMillis();
            }
            return img;
        } finally {
            synchronized (shotGate) {
                shooting = false;
                shotGate.notifyAll();
            }
        }
    }

    private byte[] doScreenshotBytes(int jpegQuality) {
        refreshEnvIfNeeded();
        // 等电视画面稳定再截，避免取点点击后截到旧画面（只在紧邻变更时等待）
        settleBeforeShot();
        byte[] img = null;

        // 【首选】screencap -p：本地 fork 一个进程截取 framebuffer，不依赖 MediaProjection 令牌。
        // 关键认知：screencap 通常【不需要 root】——很多电视/盒子即使 App 无 root，
        // adb shell screencap 也能成功（用户已验证）。旧版把 screencap 绑在 useRoot()&&canScreenshot()
        // 上（两者都要求 root），导致无 root 设备直接跳过它、硬走取不到帧的 MediaProjection。
        // 这里无条件先试：execBytes 内部已处理有/无 root（无 root 用普通 sh）。
        if (shouldTryScreencap(env)) {
            try {
                // 能力检测已判定 screencap 不可用时只给短超时（详见 doScreenshot 注释）
                int scTimeout = (env != null && (env.screencap || env.hasShell())) ? 8000 : 1500;
                byte[] png = Shell.execBytes("screencap -p", scTimeout);
                if (png != null && png.length > 64 && png[0] == (byte) 0x89 && png[1] == 0x50) {
                    img = png;
                    L.i("内存截图完成(screencap 本地进程): " + png.length + " 字节");
                } else {
                    markScreencapDead("内存通道无有效 PNG");
                    L.w("screencap 通道无有效 PNG（" + (png == null ? "空/超时" : png.length + "字节")
                            + "），回退无障碍/MediaProjection");
                }
            } catch (Throwable t) {
                markScreencapDead("内存通道异常 " + t);
                L.w("screencap 通道异常: " + t + "，回退无障碍/MediaProjection");
            }
        }

        // 【次选】无障碍截屏（API 30+）：免 MediaProjection 授权，服务重启后依然有效。
        boolean a11yTried = false;
        if (img == null && HtAccessibility.canShot()) {
            a11yTried = true;
            byte[] a = HtAccessibility.screenshotPng(3000);
            if (a != null && a.length > 64) {
                img = a;
                L.i("内存截图完成(无障碍免授权): " + a.length + " 字节");
            }
        }

        // 【兜底】MediaProjection：仅当 screencap / 无障碍都不可用且已授权时才尝试。
        if (img == null && android.os.Build.VERSION.SDK_INT >= 21) {
            if (!CaptureManager.authorized()) {
                boolean a11yEnabled = HtAccessibility.isEnabled(ctx);
                L.e("内存截图失败：screencap 无权限"
                        + (a11yTried ? "、无障碍截图未返回画面（原因见上一行）"
                                : (a11yEnabled ? "、无障碍已勾选但服务未连接" : "（本机不支持无障碍截屏）"))
                        + "，且未授权 MediaProjection（" + CaptureManager.authReason() + "）");
            } else {
                CaptureManager.restore(ctx);
                img = CaptureManager.captureBytesWithRetry(ctx, jpegQuality);
                if (img != null && img.length > 64) {
                    L.i("内存截图完成(MediaProjection): " + img.length + " 字节");
                } else {
                    L.e("MediaProjection 也取不到帧：请在电视端 App 点「截屏授权」后重试");
                    img = null;
                }
            }
        }
        if (img == null) return null;
        // root 路径拿到的是 PNG：按需转 JPEG
        if (jpegQuality > 0 && img[0] == (byte) 0x89 && img[1] == 0x50) {
            try {
                android.graphics.Bitmap bmp = android.graphics.BitmapFactory.decodeByteArray(img, 0, img.length);
                if (bmp != null) {
                    java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                    bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, jpegQuality, bos);
                    bmp.recycle();
                    if (bos.size() > 64) return bos.toByteArray();
                }
            } catch (Throwable t) {
                L.w("PNG→JPEG 转换失败，回退 PNG: " + t);
            }
        }
        return img;
    }

    //------------------------------------------------------------------
    // 应用列表 / 打开 / 关闭
    //------------------------------------------------------------------
    /**
     * ~获取应用~[参数]
     *   空 / "第三方" / "user"       → 第三方应用（默认）
     *   "系统" / "system"            → 系统应用
     *   "全部" / "all"               → 全部应用
     *   其他文字                     → 按名称/包名模糊搜索（在全部应用里找）
     * 统一走 PackageManager，带应用名称，且无需 root（兼容 Android 4.0+）。
     */
    private String doListApps(String arg) {
        String a = arg == null ? "" : arg.trim();
        String low = a.toLowerCase(java.util.Locale.US);
        if (a.isEmpty() || "第三方".equals(a) || "user".equals(low)
                || "third".equals(low) || "3".equals(a)) {
            return noRoot.listApps(0, "");
        }
        if ("系统".equals(a) || "system".equals(low) || "sys".equals(low)
                || "s".equals(low)) {
            return noRoot.listApps(1, "");
        }
        if ("全部".equals(a) || "all".equals(low) || "a".equals(low)) {
            return noRoot.listApps(2, "");
        }
        // 任意关键字：在全部应用里按名称/包名搜索
        return noRoot.listApps(2, a);
    }

    private String doOpenApp(String spec) {
        if (!useRoot()) return noRoot.openApp(spec);
        String s = spec.trim();
        if (s.length() == 0) return "ERR: 包名不能为空";
        String pkg = s;
        String activity = "";
        int slash = s.indexOf('/');
        if (slash > 0) { pkg = s.substring(0, slash); activity = s.substring(slash + 1); }
        String cmd = (activity.length() > 0)
                ? ("am start -n '" + s + "'")
                : ("monkey -p '" + pkg + "' -c android.intent.category.LAUNCHER 1");
        return ok(Shell.exec(cmd, 6000));
    }

    private String doCloseApp(String spec) {
        if (!useRoot()) return noRoot.closeApp(spec);
        String pkg = spec.trim();
        if (pkg.length() == 0) return "ERR: 包名不能为空";
        return ok(Shell.exec("am force-stop '" + pkg + "'", 6000));
    }

    //------------------------------------------------------------------
    // 输入法
    //------------------------------------------------------------------
    private String doSwitchIme(String arg) {
        if (!useRoot()) return noRoot.switchIme(arg);
        String out = Shell.exec("ime list -s", 5000);
        List<String> imes = new ArrayList<String>();
        for (String line : out.split("\n")) {
            String s = line.trim();
            if (s.contains("/")) imes.add(s);
        }
        if (imes.isEmpty()) return "ERR: 未找到输入法列表";
        int idx;
        try { idx = Integer.parseInt(arg.trim()); }
        catch (NumberFormatException e) { return "ERR: 输入法序号不是数字，共 " + imes.size() + " 个"; }
        if (idx < 1 || idx > imes.size()) return "ERR: 序号超出范围（1-" + imes.size() + "）";
        return ok(Shell.exec("ime set '" + imes.get(idx - 1) + "'", 5000));
    }

    //------------------------------------------------------------------
    // 剪贴板收发（HTTP 命令通道，与 ADB 完全独立）
    //   发剪贴：参数是 UTF-8 文本的 Base64（NO_WRAP）→ 解码后写入系统剪贴板
    //   收剪贴：读系统剪贴板文本 → UTF-8 Base64 后回 "OK <base64>"
    //   用 Base64 承载中文/换行/特殊字符，避免命令串与换行被截断。
    //   注意：Android 10+ 仅前台/默认输入法可"读"剪贴板；后台读失败会给出明确提示。
    //------------------------------------------------------------------
    private String doSetClip(String b64Arg) {
        String arg = b64Arg == null ? "" : b64Arg.trim();
        String text;
        try {
            byte[] bytes = Base64.decode(arg, Base64.NO_WRAP);
            text = new String(bytes, "UTF-8");
        } catch (Throwable t) {
            return "ERR: 剪贴板内容解码失败 " + t;
        }
        if (text.length() == 0) return "ERR: 剪贴板内容为空";
        try {
            ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null) return "ERR: 无法获取剪贴板服务";
            cm.setPrimaryClip(ClipData.newPlainText("ht遥控", text));
            lastClipText = text;   // 缓存：供后台读受限时「收剪贴」回退
            L.i("写剪贴板成功: " + text.length() + " 字符");
            // 写剪贴板后自动上屏到当前输入栏（用户要求：有输入光标时发给输入法上屏）。
            // 优先用无障碍直接对焦点输入框 setText（最可靠，不依赖输入法类型）；
            // 无障碍不可用时回退到现有输入通道（内置输入法 HtIme / Trime 广播 / ADBKeyboard）。
            String up;
            boolean did = false;
            HtAccessibility acc = HtAccessibility.get();
            if (acc != null) {
                try { did = acc.inputText(text); } catch (Throwable ignore) {}
            }
            if (did) {
                up = "已上屏到输入栏(无障碍)";
            } else {
                try {
                    String r = doInput(text);
                    if (r != null && r.startsWith("OK")) up = "已上屏到输入栏(输入法)";
                    else up = "已写剪贴板,但未找到输入焦点(" + (r == null ? "无可用通道" : r) + ")";
                } catch (Throwable t) {
                    up = "已写剪贴板,上屏异常(" + t + ")";
                }
            }
            // 收到剪贴板后：若内容是网络视频链接，用「播放器」分类配置好的广播自动打开（MX Player）。
            // 上屏逻辑照旧执行；这里只是额外触发播放，失败也不影响剪贴板写入结果。
            if (Prefs.clipVideoAutoPlay(ctx) && ExternalIme.isWebVideo(text)) {
                boolean played = ExternalIme.play(ctx, text);
                up += played ? " · 已用播放器广播打开视频链接"
                             : " · 视频链接但播放器广播失败";
                L.i("剪贴板视频链接自动播放: " + (played ? "已发出广播" : "失败") + " " + text);
            }
            L.i("发剪贴: " + up);
            return "OK " + up;
        } catch (Throwable t) {
            return "ERR: 写剪贴板失败 " + t;
        }
    }

    private String doGetClip() {
        String text = null;
        String src = "";

        // 【首选】MainActivity 前台读：Activity 有窗口焦点时用 Activity context 读系统剪贴板，
        // 不受 Android 10+ 后台读剪贴板限制。这才是「App 在前台、剪贴板有内容」场景的正确通道。
        try {
            text = MainActivity.readClipForeground();
            if (text != null && text.length() > 0) src = "前台Activity";
            else text = null;
        } catch (Throwable t) {
            L.w("前台读剪贴板调用异常: " + t);
        }

        // 【次选】悬浮窗前台读：Activity 不在前台（电视正在别的界面）时，临时添加一个
        // 1×1、几乎全透明、不可触摸但可获焦的悬浮窗，让系统判定本应用在前台，
        // 从而绕过 Android 10+「只有前台应用能读剪贴板」的限制。
        // 读完后立即移除窗口、把焦点还给电视当前界面。
        if (text == null) {
            String ov = ClipboardOverlay.read(ctx, 350);
            if (ov != null && ov.length() > 0) {
                text = ov;
                src = "悬浮窗前台";
            }
        }

        // 【三选】Service context 直接读（部分低版本/默认输入法场景可用）
        if (text == null) {
            try {
                ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null && cm.hasPrimaryClip()) {
                    ClipData.Item item = cm.getPrimaryClip().getItemAt(0);
                    if (item != null) {
                        CharSequence cs = item.coerceToText(ctx);
                        if (cs != null && cs.toString().length() > 0) {
                            text = cs.toString();
                            src = "系统剪贴板(service)";
                            L.i("收剪贴：service context 读到 " + text.length() + " 字");
                        }
                    }
                }
            } catch (Throwable t) {
                L.w("service 读剪贴板受限: " + t);
            }
        }

        // 【兜底】发剪贴时缓存的文本
        if (text == null && lastClipText != null && lastClipText.length() > 0) {
            text = lastClipText;
            src = "发剪贴缓存";
        }

        if (text == null || text.length() == 0) {
            // 都没有：给出明确诊断，含具体原因
            L.e("收剪贴失败：前台读/悬浮窗读/系统读/缓存均为空。App在前台=" + (MainActivity.instance != null)
                    + " 焦点=" + (MainActivity.instance != null && MainActivity.instance.hasWindowFocus())
                    + " 悬浮窗权限=" + ClipboardOverlay.canUse(ctx));
            return "ERR: 未读到剪贴板（可在设置里给 ht 开「显示在其他应用上层」用悬浮窗保持前台读取；"
                    + "或把 ht 设为默认输入法）。若刚复制，请切回电视App再点收剪贴";
        }
        byte[] bytes;
        try {
            bytes = text.getBytes("UTF-8");
        } catch (Throwable t) {
            return "ERR: 剪贴板编码失败 " + t;
        }
        String b64 = Base64.encodeToString(bytes, Base64.NO_WRAP);
        L.i("读剪贴板成功(" + src + "): " + text.length() + " 字符");
        return "OK " + b64;
    }

    private static String ok(String out) {
        String t = out == null ? "" : out.trim();
        // v131: Shell 层的失败标记（超时/执行失败/ADB失败）一律按错误返回，
        // 不能再包成 "OK [超时]" 让客户端误以为成功
        if (t.startsWith("[超时]") || t.startsWith("[执行失败]") || t.startsWith("[ADB失败]")) {
            return "ERR: " + t;
        }
        String low = t.toLowerCase(java.util.Locale.US);
        if (low.contains("permission denied") || low.contains("not permitted")
                || low.contains(" error") || low.startsWith("error")) {
            return "ERR: " + t;
        }
        return t.length() == 0 ? "OK" : ("OK " + t);
    }

    /** 设置桌面背景：把文件仓库中的图片复制到应用私有目录（htwallpaper.jpg），通知桌面刷新。 */
    private String setWallpaper(String rel) {
        try {
            if ("默认".equals(rel) || "default".equalsIgnoreCase(rel) || "重置".equals(rel)) {
                java.io.File cur0 = new java.io.File(ctx.getFilesDir(), "htwallpaper.jpg");
                if (cur0.exists()) cur0.delete();
                Prefs.setWallpaper(ctx, "");
                try { ctx.sendBroadcast(new Intent("com.htserver.WALLPAPER_CHANGED")); } catch (Throwable ignored) {}
                return "OK 桌面背景已恢复默认";
            }
            if (rel == null || rel.length() == 0) {
                java.io.File cur = new java.io.File(ctx.getFilesDir(), "htwallpaper.jpg");
                if (cur.exists()) return "OK 当前背景=" + Prefs.wallpaper(ctx);
                return "ERR 未设置背景（用法 ~设置桌面背景~<文件仓库内图片路径>）";
            }
            java.io.File src = fileManager.resolve(rel);
            if (src == null || !src.isFile()) return "ERR 找不到文件: " + rel;
            String low = rel.toLowerCase();
            if (!(low.endsWith(".jpg") || low.endsWith(".jpeg") || low.endsWith(".png") || low.endsWith(".webp")))
                return "ERR 不是图片文件（仅支持 jpg/png/webp）: " + rel;
            java.io.File dst = new java.io.File(ctx.getFilesDir(), "htwallpaper.jpg");
            java.io.FileInputStream in = new java.io.FileInputStream(src);
            java.io.FileOutputStream out = new java.io.FileOutputStream(dst);
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close(); out.flush(); out.close();
            Prefs.setWallpaper(ctx, rel);
            // 广播通知桌面刷新背景（仅本应用接收，无需权限）
            try {
                ctx.sendBroadcast(new Intent("com.htserver.WALLPAPER_CHANGED"));
            } catch (Throwable ignored) {}
            L.i("桌面背景已设置: " + rel);
            return "OK 桌面背景已设置: " + rel;
        } catch (Throwable t) {
            return "ERR 设置背景失败 " + t;
        }
    }
}
