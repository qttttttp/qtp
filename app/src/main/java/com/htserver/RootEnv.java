package com.htserver;

import android.content.Context;

import java.io.BufferedReader;
import java.io.FileReader;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 环境能力检测。针对「root 不确定」的设备，启动时探测一次，
 * 界面显示哪些功能可用；命令分发时按能力降级，不假装成功。
 */
public final class RootEnv {
    public boolean root = false;
    public boolean inputKeyevent = false;
    public boolean inputTap = false;
    public boolean inputSwipe = false;
    public boolean inputText = false;
    public boolean inputLongpress = false;
    public boolean screencap = false;
    public boolean sendevent = false;
    public String touchDevice = null;
    public String keyDevice = null;
    public boolean adbLocal = false;      // v90: 本地 ADB 引擎（127.0.0.1:5555）是否可用
    public boolean a11y = false;          // 无障碍服务是否已开启（系统勾选）
    public boolean a11yConnected = false; // 无障碍服务是否已连接（进程在跑）
    public boolean projection = false;    // MediaProjection 是否已授权

    public void detect(Context ctx) {
        root = Shell.hasRoot();
        // v90: 本地 ADB 引擎探测（无 root 时代替 root 做 input/screencap/am 等）
        adbLocal = AdbLocal.available();
        L.i("本地 ADB 引擎(127.0.0.1:5555): " + (adbLocal ? "可用（无 root 时用它做按键/截屏）" : "不可用"));

        String input = Shell.exec("input", 3000).toLowerCase(Locale.US);
        inputKeyevent = input.contains("keyevent");
        inputTap = input.contains("tap");
        inputSwipe = input.contains("swipe");
        inputText = input.contains("text");
        inputLongpress = input.contains("longpress");

        String sc = Shell.exec("screencap", 3000).toLowerCase(Locale.US);
        // v118: 有 root / 本地 ADB 时，screencap -p 走 su 或 adb shell，不依赖
        // 启动时无参 screencap 的文本探测（su 首次授权弹窗、探测超时都会让它误判 false）。
        // 旧版把 screencap 绑死在这一次探测上，导致「明明有 root 却永不尝试 screencap」。
        screencap = (root || adbLocal)
                || sc.contains("screencap") || sc.contains("-p") || sc.contains("usage");

        String se = Shell.exec("sendevent", 3000).toLowerCase(Locale.US);
        sendevent = se.contains("sendevent") || se.contains("usage");
        touchDevice = findTouchDevice();
        keyDevice = findKeyDevice();
        a11yConnected = HtAccessibility.isReady();
        // 优先读系统设置里的真实勾选状态；读不到再用服务连接状态兜底
        a11y = ctx != null ? HtAccessibility.isEnabled(ctx) : a11yConnected;
        projection = CaptureManager.authorized();

        L.i("能力: api=" + android.os.Build.VERSION.SDK_INT
                + " root=" + root + " adbLocal=" + adbLocal
                + " a11y(系统勾选)=" + a11y + " a11y(已连接)=" + a11yConnected
                // a11y截图需 API 30+；此处只看系统是否支持（服务可能在本次启动后才连上，
                // 实际截图时会实时判断 HtAccessibility.canShot()）
                + " a11y截图(系统支持)=" + (android.os.Build.VERSION.SDK_INT >= 30)
                + " projection=" + projection
                + " keyevent=" + inputKeyevent + " tap=" + inputTap
                + " swipe=" + inputSwipe + " text=" + inputText
                + " longpress=" + inputLongpress + " screencap=" + screencap
                + " sendevent=" + sendevent + " dev=" + touchDevice
                + " keydev=" + keyDevice);
    }

    /** v90: 是否有特权 shell 通道 —— root（su）或本地 ADB 引擎（127.0.0.1:5555，shell 身份）。 */
    public boolean hasShell() {
        return root || adbLocal;
    }

    /** 是否具备模拟按键能力（root 或本地 ADB + input keyevent）。 */
    public boolean canKey() {
        return hasShell() && (inputKeyevent || (sendevent && keyDevice != null));
    }

    public boolean canTap() {
        return hasShell() && (inputTap || (sendevent && touchDevice != null));
    }

    public boolean canSwipe() {
        return hasShell() && (inputSwipe || (sendevent && touchDevice != null));
    }

    public boolean canScreenshot() {
        return hasShell() && screencap;
    }

    /**
     * 从 /proc/bus/input/devices 找触摸屏事件节点。
     * 名字含 touch / ts / ft / ads / mouse 的设备优先，取 eventX 节点。
     */
    private static String findTouchDevice() {
        BufferedReader br = null;
        try {
            br = new BufferedReader(new FileReader("/proc/bus/input/devices"));
            String line, name = "", fallback = "";
            Pattern ev = Pattern.compile("event(\\d+)");
            while ((line = br.readLine()) != null) {
                if (line.startsWith("N:")) {
                    name = line.substring(line.indexOf('"') + 1);
                    int end = name.lastIndexOf('"');
                    if (end > 0) name = name.substring(0, end);
                } else if (line.startsWith("H:")) {
                    Matcher m = ev.matcher(line);
                    if (!m.find()) continue;
                    String dev = "/dev/input/event" + m.group(1);
                    String n = name.toLowerCase(Locale.US);
                    if (n.contains("touch") || n.contains("ts") || n.contains("ft")
                            || n.contains("ads") || n.contains("mt")) {
                        return dev; // 明确是触摸屏，直接返回
                    }
                    if (n.contains("mouse")) fallback = dev;
                }
            }
            return fallback.isEmpty() ? null : fallback;
        } catch (Throwable t) {
            return null;
        } finally {
            if (br != null) {
                try {
                    br.close();
                } catch (Exception ignored) {}
            }
        }
    }

    /**
     * v128: 从 /proc/bus/input/devices 找键盘/遥控器事件节点。
     * 名字含 keypad/keys/keyboard/remote/gpio 的设备，取其 eventX 节点。
     */
    private static String findKeyDevice() {
        BufferedReader br = null;
        try {
            br = new BufferedReader(new FileReader("/proc/bus/input/devices"));
            String line, name = "", fallback = "";
            Pattern ev = Pattern.compile("event(\\d+)");
            while ((line = br.readLine()) != null) {
                if (line.startsWith("N:")) {
                    name = line.substring(line.indexOf('"') + 1);
                    int end = name.lastIndexOf('"');
                    if (end > 0) name = name.substring(0, end);
                } else if (line.startsWith("H:")) {
                    Matcher m = ev.matcher(line);
                    if (!m.find()) continue;
                    String dev = "/dev/input/event" + m.group(1);
                    String n = name.toLowerCase(Locale.US);
                    if (n.contains("keypad") || n.contains("keyboard") || n.contains("keys") || n.contains("remote") || n.contains("gpio_key")) {
                        return dev;
                    }
                    if (n.contains("key")) fallback = dev;
                }
            }
            return fallback.isEmpty() ? null : fallback;
        } catch (Throwable t) {
            return null;
        } finally {
            if (br != null) {
                try { br.close(); } catch (Exception ignored) {}
            }
        }
    }
}
