package com.htserver;

import android.content.Context;

import java.io.File;

/**
 * 开机自启 sh 脚本。
 *
 * <p>思路：
 * <ul>
 *   <li>用户在 App 里指定一个「脚本文件夹」（相对文件仓库根，如 {@code scripts}），
 *       并提供该文件夹下的 .sh 列表让它勾选（可多选）。</li>
 *   <li>配置存到 Prefs：{@code boot_sh_enable} / {@code boot_sh_dir} / {@code boot_sh_list}
 *       （列表是逗号分隔的文件名，相对 boot_sh_dir）。</li>
 *   <li>服务启动初始化完成后（initAll 末尾）调用 {@link #runIfEnabled}：
 *       逐个按勾选的清单执行；目录不存在/文件缺失会跳过并记日志。</li>
 * </ul>
 *
 * <p>执行方式同 FileManager.runSh：先拷到 /data/local/tmp（/sdcard 是 noexec），
 * 用 {@code sh <路径>} 显式指定解释器，不依赖 +x。
 * 因为有 root 时 su 域能访 /sdcard，无 root 时 sh 域可读 /data/local/tmp，这种写法两边都兼容。
 */
public final class BootSh {
    private BootSh() {}

    /** 把配置的目录里所有 .sh 列出来（供界面/命令选择）。返回相对 boot_sh_dir 的文件名。 */
    public static java.util.List<String> listFolder(FileManager fm, String dir) {
        java.util.List<String> out = new java.util.ArrayList<String>();
        try {
            File d = fm.resolve(dir == null || dir.trim().length() == 0 ? "." : dir.trim());
            if (d == null || !d.isDirectory()) return out;
            File[] fs = d.listFiles();
            if (fs == null) return out;
            for (File f : fs) {
                if (f == null || !f.isFile()) continue;
                String n = f.getName();
                if (n != null && n.toLowerCase(java.util.Locale.US).endsWith(".sh")) out.add(n);
            }
            java.util.Collections.sort(out);
        } catch (Throwable t) {
            L.w("\u5217\u51fa\u5f00\u673a\u811a\u672c\u76ee\u5f55\u5931\u8d25: " + t);
        }
        return out;
    }

    /** 开机运行：仅当开关开、且勾选了脚本时才跑。返回执行摘要。 */
    public static String runIfEnabled(Context ctx) {
        if (!Prefs.bootShEnabled(ctx)) return "\u5f00\u673a\u811a\u672c\u672a\u542f\u7528";
        String dir = Prefs.bootShDir(ctx);
        String list = Prefs.bootShList(ctx);
        if (list == null || list.trim().length() == 0) return "\u5f00\u673a\u811a\u672c\uff1a\u672a\u52fe\u9009\u4efb\u4f55\u811a\u672c";
        StringBuilder sb = new StringBuilder();
        FileManager fm = HtService.sFileManager;
        if (fm == null) {
            L.w("\u5f00\u673a\u811a\u672c\uff1aFileManager \u672a\u5c31\u7eea\uff0c\u8df3\u8fc7");
            return "\u5f00\u673a\u811a\u672c\uff1aFileManager \u672a\u5c31\u7eea";
        }
        String base = (dir == null || dir.trim().length() == 0) ? "" : dir.trim();
        String[] names = list.split(",");
        for (String n0 : names) {
            String n = n0 == null ? "" : n0.trim();
            if (n.length() == 0) continue;
            String rel = base.length() == 0 ? n : (base.endsWith("/") ? base + n : base + "/" + n);
            try {
                String r = fm.runSh(rel);
                sb.append(n).append("=").append(r == null ? "null" : (r.startsWith("OK") ? "OK" : r.split("\\n")[0])).append("; ");
                L.i("\u5f00\u673a\u811a\u672c\u5df2\u6267\u884c " + rel);
            } catch (Throwable t) {
                sb.append(n).append("=ERR(").append(t).append("); ");
                L.w("\u5f00\u673a\u811a\u672c\u6267\u884c\u5931\u8d25 " + rel + ": " + t);
            }
        }
        return sb.toString();
    }
}
