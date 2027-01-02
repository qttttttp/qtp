package com.htserver;

/**
 * 「关机插电自动开机」开关。
 *
 * <p>机理（华为 / 荣耀 EMUI，麒麟 970 实测）：关机后插充电器进入充电模式，
 * 该模式下运行的是 {@code /sbin/charger}。它会读取系统属性
 * {@code ro.config.bootincharge}，为 {@code true} 时置位 is_needed_reboot，
 * 即充到条件后自动重启进系统（不再停留在充电界面）。
 *
 * <p>{@code ro.*} 属性只在开机时从 build.prop 加载，进程内 setprop 不能持久，
 * 所以这里直接改 {@code /system/build.prop}（需 root）并 restorecon 保住上下文。
 * 首次开启前会把原文件备份到 {@code /data/local/tmp/build.prop.ht_orig}，
 * 点「恢复原状」时整份拷回去，不留本功能的任何痕迹。
 */
public final class ChargeBoot {
    /** 系统属性名。 */
    public static final String PROP = "ro.config.bootincharge";
    private static final String BUILD_PROP = "/system/build.prop";
    private static final String BACKUP = "/data/local/tmp/build.prop.ht_orig";

    private ChargeBoot() {}

    /** 主线程界面用的缓存值：界面每秒 refresh 一次，不能每秒都去 exec 一条 shell。 */
    private static volatile Boolean cache = null;
    private static volatile boolean loading = false;
    private static volatile long lastReloadAt = 0L;
    /** v131: 界面 refresh 每秒都会调 reloadAsync —— 距上次读取不足 30 秒且已有缓存时直接跳过，
     *  避免每秒起线程、每秒往 Shell/ADB 连接上塞一条命令（和按键抢同一把锁、同一条连接）。 */
    private static final long RELOAD_MIN_MS = 30000L;

    /** 缓存值（还没读过时为 false）。 */
    public static boolean cachedOn() {
        Boolean c = cache;
        return c != null && c;
    }

    /** 异步重新读取真实状态（后台线程，不阻塞主线程）。 */
    public static void reloadAsync() {
        reloadAsync(false);
    }

    /** v131: force=true 时忽略节流（仅在明确需要立即刷新状态时用）。 */
    public static void reloadAsync(boolean force) {
        long now = System.currentTimeMillis();
        if (!force && cache != null && now - lastReloadAt < RELOAD_MIN_MS) return;
        if (loading) return;
        loading = true;
        lastReloadAt = now;
        new Thread(new Runnable() {
            public void run() {
                try { cache = isOn(); } catch (Throwable ignored) {}
                loading = false;
            }
        }, "ht-chargeboot").start();
    }

    /** 当前是否已开启。以 build.prop 为准（不看运行时属性，因为它在本次开机后可被 setprop 误导）。
     *  v131: 优先直接读 /system/build.prop（0644 世界可读，纯 Java 读取，免 shell/ADB 通道）；读不到再回退 Shell.exec。 */
    public static boolean isOn() {
        try {
            java.io.BufferedReader br = new java.io.BufferedReader(new java.io.InputStreamReader(
                    new java.io.FileInputStream(BUILD_PROP), "UTF-8"));
            try {
                String line;
                while ((line = br.readLine()) != null) {
                    String s = line.trim();
                    if (s.startsWith(PROP + "=")) return "true".equals(s.substring(PROP.length() + 1).trim());
                }
                return false;
            } finally {
                try { br.close(); } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
        try {
            String out = Shell.exec("grep -c '^" + PROP + "=true' " + BUILD_PROP, 3000);
            return out != null && out.trim().startsWith("1");
        } catch (Throwable t) {
            return false;
        }
    }

    /** 备份是否存在（有备份才能完全恢复原状）。 */
    public static boolean hasBackup() {
        String out = Shell.exec("test -f " + BACKUP + " && echo Y || echo N", 3000);
        return out != null && out.contains("Y");
    }

    /** 返回状态描述（命令查询与界面共用）。 */
    public static String status() {
        boolean on = isOn();
        StringBuilder sb = new StringBuilder();
        sb.append("插电自动开机=").append(on ? "开" : "关");
        String cur = Shell.exec("getprop " + PROP, 2000);
        if (cur != null) {
            String v = cur.trim();
            sb.append("（本次开机属性=").append(v.length() == 0 ? "未设" : v).append("）");
        }
        sb.append(" 备份=").append(hasBackup() ? "有" : "无");
        return sb.toString();
    }

    /**
     * 开关插电自动开机。
     * @param on true=开（写入 ro.config.bootincharge=true）；false=关（删掉该行）
     */
    public static String set(boolean on) {
        if (!Shell.hasRoot()) return "ERR: 需要 root（要改 /system/build.prop）";
        String cmd = "mount -o remount,rw / 2>/dev/null; " +
                "if [ ! -f " + BACKUP + " ]; then cp " + BUILD_PROP + " " + BACKUP + "; fi; " +
                "grep -v '^" + PROP + "=' " + BUILD_PROP + " > /data/local/tmp/bp.ht_new; " +
                (on ? ("echo '" + PROP + "=true' >> /data/local/tmp/bp.ht_new; ") : "") +
                "cat /data/local/tmp/bp.ht_new > " + BUILD_PROP + "; " +
                "chmod 600 " + BUILD_PROP + "; restorecon " + BUILD_PROP + " 2>/dev/null; " +
                "rm -f /data/local/tmp/bp.ht_new; " +
                "grep -c '^" + PROP + "=true' " + BUILD_PROP;
        String out = Shell.exec(cmd, 20000);
        L.i("插电自动开机 " + (on ? "开" : "关") + " -> " + out);
        boolean now = isOn();
        cache = now;
        if (now != on) return "ERR: 写入 /system/build.prop 失败（" + out + "）";
        return "OK(插电自动开机=" + (on ? "开" : "关")
                + "，重启后生效；卸载/恢复见「恢复原状」)";
    }

    /**
     * 恢复原状：把本功能写进 /system/build.prop 的那一行剔除，并清掉备份文件。
     *
     * <p>注意不用「拷备份回去」的做法——备份可能是本功能已写入后的快照，
     * 拷回去等于把开关又带回来。按行剔除是幂等的，任何顺序、重复执行都安全。
     */
    public static String restore() {
        if (!Shell.hasRoot()) return "ERR: 需要 root";
        String cmd = "mount -o remount,rw / 2>/dev/null; " +
                "grep -v '^" + PROP + "=' " + BUILD_PROP + " > /data/local/tmp/bp.ht_new; " +
                "cat /data/local/tmp/bp.ht_new > " + BUILD_PROP + "; " +
                "chmod 600 " + BUILD_PROP + "; restorecon " + BUILD_PROP + " 2>/dev/null; " +
                "rm -f /data/local/tmp/bp.ht_new " + BACKUP + "; " +
                "grep -c '^" + PROP + "=true' " + BUILD_PROP;
        String out = Shell.exec(cmd, 20000);
        L.i("插电自动开机 恢复原状 -> " + out);
        cache = isOn();
        if (cache) return "ERR: 恢复后仍检测到该开关（" + out + "）";
        return "OK(已恢复原状：/system/build.prop 中的 " + PROP + " 已移除，插电自动开机=关)";
    }
}
