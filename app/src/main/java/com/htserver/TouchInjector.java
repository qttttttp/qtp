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

    private static void sleep(int ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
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



}