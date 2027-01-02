package com.htserver;

/**
 * 触摸注入：优先 input tap/swipe（安卓 4.1+ 命令），
 * 若设备只有旧版 input（4.0 常见），降级用 sendevent 写 /dev/input/eventX。
 */
public final class TouchInjector {
    private final RootEnv env;
    private int lastX = -1;
    private int lastY = -1;

    public TouchInjector(RootEnv env) {
        this.env = env;
    }

    public int lastX() { return lastX; }
    public int lastY() { return lastY; }

    public String tap(int x, int y) {
        lastX = x;
        lastY = y;
        if ((env.root || env.adbLocal) && env.inputTap) {
            String out = Shell.exec("input tap " + x + " " + y, 4000);
            return ok(out);
        }
        if ((env.root || env.adbLocal) && env.sendevent && env.touchDevice != null) {
            return sendTap(x, y, 60);
        }
        return "ERR: 无 root 或设备不支持点击（input tap / sendevent 均不可用）";
    }

    public String swipe(int x1, int y1, int x2, int y2, int durationMs) {
        if (durationMs <= 0) durationMs = 200;
        if ((env.root || env.adbLocal) && env.inputSwipe) {
            String out = Shell.exec("input swipe " + x1 + " " + y1 + " " + x2 + " " + y2
                    + " " + durationMs, 5000);
            return ok(out);
        }
        if ((env.root || env.adbLocal) && env.sendevent && env.touchDevice != null) {
            return sendSwipe(x1, y1, x2, y2, durationMs);
        }
        return "ERR: 无 root 或设备不支持滑动（input swipe / sendevent 均不可用）";
    }

    /** 右键/长按：在指定坐标（默认上次点击处）长按 800ms。 */
    public String longPress(int x, int y) {
        if (x < 0 || y < 0) {
            x = lastX;
            y = lastY;
        }
        if (x < 0 || y < 0) return "ERR: 未记录坐标，无法长按";
        lastX = x;
        lastY = y;

        if (env.root && env.inputSwipe) {
            // input swipe 起点=终点 + 较长 duration 等价于长按
            String out = Shell.exec("input swipe " + x + " " + y + " " + x + " " + y
                    + " 800", 5000);
            return ok(out);
        }
        if ((env.root || env.adbLocal) && env.sendevent && env.touchDevice != null) {
            return sendTap(x, y, 800);
        }
        return "ERR: 无 root 或设备不支持长按";
    }

    private static String ok(String out) {
        String t = out == null ? "" : out.trim();
        return t.length() == 0 ? "OK" : ("OK " + t);
    }

    private String sendTap(int x, int y, int holdMs) {
        String dev = env.touchDevice;
        String down = "sendevent " + dev + " 3 0 " + x + "; sendevent " + dev + " 3 1 " + y
                + "; sendevent " + dev + " 1 272 1; sendevent " + dev + " 0 0 0";
        String up = "sendevent " + dev + " 1 272 0; sendevent " + dev + " 0 0 0";
        Shell.exec(down, 3000);
        sleep(holdMs);
        Shell.exec(up, 3000);
        return "OK(sendevent)";
    }

    private String sendSwipe(int x1, int y1, int x2, int y2, int durationMs) {
        String dev = env.touchDevice;
        Shell.exec("sendevent " + dev + " 3 0 " + x1 + "; sendevent " + dev + " 3 1 " + y1
                + "; sendevent " + dev + " 1 272 1; sendevent " + dev + " 0 0 0", 3000);
        int steps = 8;
        int delay = Math.max(10, durationMs / steps);
        for (int i = 1; i <= steps; i++) {
            int x = x1 + (x2 - x1) * i / steps;
            int y = y1 + (y2 - y1) * i / steps;
            Shell.exec("sendevent " + dev + " 3 0 " + x + "; sendevent " + dev + " 3 1 " + y
                    + "; sendevent " + dev + " 0 0 0", 2000);
            sleep(delay);
        }
        Shell.exec("sendevent " + dev + " 1 272 0; sendevent " + dev + " 0 0 0", 3000);
        return "OK(sendevent)";
    }


    /**
     * v128: 按键注入，优先 sendevent 直写 /dev/input/eventX（绕开 input 现起 Dalvik 的延迟）。
     * Android keycode → Linux keycode 映射，未命中表则回退 input keyevent。
     */
    public String sendKey(int androidKeyCode, boolean longpress) {
        if ((env.root || env.adbLocal) && env.sendevent && env.keyDevice != null) {
            int linux = linuxKey(androidKeyCode);
            if (linux > 0) {
                String dev = env.keyDevice;
                // 按键事件序列：EV_KEY(0001) code value=1 → value=0
                String down = "sendevent " + dev + " 1 " + linux + " 1; sendevent " + dev + " 0 0 0";
                String up = "sendevent " + dev + " 1 " + linux + " 0; sendevent " + dev + " 0 0 0";
                Shell.exec(down, 3000);
                if (longpress) sleep(600);
                Shell.exec(up, 3000);
                return "OK(sendevent key=" + linux + ")";
            }
        }
        // 回退：input keyevent（可能较慢）
        String cmd = "input keyevent " + androidKeyCode;
        if (longpress && env.inputLongpress) cmd = "input keyevent --longpress " + androidKeyCode;
        return ok(Shell.exec(cmd, 9000));
    }

    /** Android Framework KeyEvent keycode → Linux input KEY_* 值（常用导航/媒体键）。 */
    private static void sleep(int ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    private static int linuxKey(int kc) {
        switch (kc) {
            case 19: return 103; // DPAD_UP   KEY_UP
            case 20: return 108; // DPAD_DOWN KEY_DOWN
            case 21: return 105; // DPAD_LEFT KEY_LEFT
            case 22: return 106; // DPAD_RIGHT KEY_RIGHT
            case 23: return 28;  // DPAD_CENTER KEY_ENTER
            case 4:  return 115; // KEYCODE_VOLUME_UP KEY_VOLUMEUP
            case 5:  return 114; // KEYCODE_VOLUME_DOWN KEY_VOLUMEDOWN
            case 26: return 113; // KEYCODE_POWER KEY_POWER
            case 62: return 128; // KEYCODE_MENU KEY_MENU
            case 66: return 28;  // KEYCODE_ENTER KEY_ENTER
            case 67: return 158; // KEYCODE_BACK KEY_BACK
            case 82: return 128; // KEYCODE_MENU(键) KEY_MENU
            case 126: return 116;// KEYCODE_MEDIA_PLAY_PAUSE KEY_PLAYPAUSE
            case 127: return 129;// KEYCODE_MEDIA_STOP KEY_STOP
            case 125: return 115;// KEYCODE_MEDIA_NEXT KEY_NEXTSONG
            case 124: return 114;// KEYCODE_MEDIA_PREVIOUS KEY_PREVIOUSSONG
            default:
            // 数字键 0-9
            if (kc >= 7 && kc <= 16) return 7 + (kc - 7); // KEY_0..KEY_9 = 7..16
            return -1;
        }
    }

}
