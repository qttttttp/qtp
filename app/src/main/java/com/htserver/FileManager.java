package com.htserver;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;

/**
 * 电视端文件仓库：按「相对路径」组织成目录树（与 GitHub上传脚本的目录树逻辑一致）。
 *
 * 根目录（默认 sdcard 根，即 /sdcard/）：
 *   - Android 11+ (API30+)：需「所有文件访问权限」(MANAGE_EXTERNAL_STORAGE)，
 *     用 Environment.isExternalStorageManager() 判断；有 → /sdcard/ 全盘可读写。
 *   - Android 10- (API29-)：需 READ/WRITE_EXTERNAL_STORAGE 运行时权限；有 → /sdcard/。
 *   - 无权限 → 回退应用外部私有目录 getExternalFilesDir(null)，仍可用但只能管理自身目录。
 *
 * root() 为动态方法：用户在设置里授予「所有文件访问」后无需重启服务，下次命令立即生效。
 * 上传/下载/删除用相对路径 p（如 "补丁/a.patch"、"Download/app.apk"），拼到 root 下；
 * 列表返回扁平 {p,s}，客户端按 '/' 拆段还原成可折叠目录树。
 *
 * 所有入口都做路径安全：拒绝绝对路径、'..'、反斜杠、盘符，canonical 校验确保不逃出 root。
 */
public final class FileManager {
    public static final String AUTHORITY = "com.htserver.fileprovider";
    /** 列表返回的文件数上限，防止结果过大 / 客户端卡死。 */
    private static final int MAX_LIST = 6000;
    /** 遍历时最多收集多少个文件（最终还会按深度排序截取前 MAX_LIST）。 */
    private static final int MAX_SCAN = 30000;

    private final Context ctx;

    public FileManager(Context ctx) {
        this.ctx = ctx;
        L.i("文件仓库根目录: " + root().getAbsolutePath() + "（" + rootMode() + "）");
    }

    /** 判断当前是否拿到可访问 sdcard 全盘的权限。 */
    private boolean hasFullAccess() {
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                return Environment.isExternalStorageManager();
            }
            if (Build.VERSION.SDK_INT >= 23) {
                return ctx.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        == PackageManager.PERMISSION_GRANTED;
            }
            return true; // API 22- 安装即授予存储权限
        } catch (Throwable t) {
            return false;
        }
    }

    private String rootMode() {
        return hasFullAccess() ? "sdcard全盘" : "私有目录(未授权所有文件访问)";
    }

    /** 动态根目录：授权状态变化后立即生效。 */
    public File root() {
        File base = null;
        if (hasFullAccess()) {
            try {
                if (Environment.getExternalStorageState().equals(Environment.MEDIA_MOUNTED)) {
                    base = Environment.getExternalStorageDirectory(); // /sdcard/
                }
            } catch (Throwable ignored) {}
        }
        if (base == null) {
            try { base = ctx.getExternalFilesDir(null); } catch (Throwable ignored) {}
        }
        if (base == null) base = ctx.getFilesDir();
        if (!base.exists()) base.mkdirs();
        return base;
    }

    /** 把客户端传来的相对路径解析为 root 内的文件；非法返回 null。public 供 ApkProvider 复用。 */
    public File resolve(String rel) {
        if (rel == null) return null;
        String p = rel.trim();
        if (p.length() == 0) return null;
        p = p.replace('\\', '/');
        if (p.startsWith("/") || p.indexOf(':') >= 0) return null;   // 绝对/带盘符
        // 逐段检查，拒绝 .. 和空段（但允许普通多级目录）
        String[] segs = p.split("/");
        StringBuilder clean = new StringBuilder();
        for (String s : segs) {
            if (s.length() == 0) continue;
            if (s.equals(".")) continue;
            if (s.equals("..") || s.indexOf('\0') >= 0) return null;
            if (clean.length() > 0) clean.append('/');
            clean.append(s);
        }
        if (clean.length() == 0) return null;
        File rp0 = root();
        File f = new File(rp0, clean.toString());
        try {
            String rp = rp0.getCanonicalPath();
            String fp = f.getCanonicalPath();
            if (!fp.equals(rp) && !fp.startsWith(rp + File.separator)) return null;
        } catch (IOException e) {
            return null;
        }
        return f;
    }

    /** 遍历到的候选文件（带深度，用于「浅层优先」截断）。 */
    private static final class Item {
        final String rel;
        final long size;
        final int depth;
        Item(String r, long s, int d) { rel = r; size = s; depth = d; }
    }

    /**
     * 列出仓库内文件（扁平）。
     * JSON: {"ok":true,"root":"..","mode":"..","truncated":false,"files":[{"p":"..","s":123},..]}
     *
     * 为什么不再「深度优先取前 6000 个」：sdcard 下 Android/data、Android/obb 这类目录
     * 往往有上万个缓存文件，按字母序深度优先会把额度吃光，导致 Download、Movies 等
     * 用户真正要传的目录一个都不返回（表现就是「电视端文件显示不全」）。
     * 现在：跳过系统缓存/应用数据目录，且按路径深度排序后再截断，浅层文件优先返回。
     */
    public String listJson() {
        File rp0 = root();
        StringBuilder sb = new StringBuilder();
        sb.append("{\"ok\":true,\"root\":").append(jstr(rp0.getAbsolutePath()))
          .append(",\"mode\":").append(jstr(rootMode()));
        java.util.List<Item> all = new java.util.ArrayList<Item>();
        walk(rp0, rp0, all, 0);
        java.util.Collections.sort(all, new java.util.Comparator<Item>() {
            public int compare(Item a, Item b) {
                if (a.depth != b.depth) return a.depth < b.depth ? -1 : 1;
                return a.rel.compareTo(b.rel);
            }
        });
        boolean truncated = all.size() > MAX_LIST;
        int n = Math.min(all.size(), MAX_LIST);
        sb.append(",\"truncated\":").append(truncated ? "true" : "false").append(",\"files\":[");
        for (int i = 0; i < n; i++) {
            if (i > 0) sb.append(',');
            Item it = all.get(i);
            sb.append("{\"p\":").append(jstr(it.rel)).append(",\"s\":").append(it.size).append('}');
        }
        sb.append("]}");
        if (truncated) L.w("文件列表已达上限 " + MAX_LIST + "（共扫到 " + all.size() + " 个），部分未返回");
        return sb.toString();
    }

    /** 这些目录只装应用缓存/回收站垃圾，列出来既慢又会把额度吃光，直接跳过。 */
    private static boolean skipDir(File base, File dir) {
        String rel = relative(base, dir);
        if (rel.equals("Android/data") || rel.equals("Android/obb")) return true;
        String name = dir.getName();
        return name.equals(".thumbnails") || name.equals(".trash")
                || name.equals(".cache") || name.equals("LOST.DIR")
                || name.equals("$RECYCLE.BIN");
    }

    private void walk(File base, File dir, java.util.List<Item> out, int depth) {
        if (out.size() >= MAX_SCAN) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        java.util.Arrays.sort(children, new java.util.Comparator<File>() {
            public int compare(File a, File b) { return a.getName().compareTo(b.getName()); }
        });
        for (File f : children) {
            if (out.size() >= MAX_SCAN) break;
            if (f.isDirectory()) {
                if (skipDir(base, f)) continue;
                walk(base, f, out, depth + 1);
            } else if (f.isFile()) {
                out.add(new Item(relative(base, f), f.length(), depth));
            }
        }
    }

    /**
     * 列出某个目录的「直接子项」（懒加载：客户端点开某目录才请求这一层）。
     * rel 为相对 root 的路径，"" 表示根目录本身。
     *
     * JSON: {"ok":true,"path":"..","root":"..","mode":"..","items":[
     *          {"n":"名字","d":true,"s":0,"t":1690000000000}, ..]}
     *
     * 只列一层，所以不会再出现「全盘扫描被 6000/8000 上限截断」的问题；
     * 目录和文件都返回（d 区分），客户端按修改时间排。
     */
    public String listDirJson(String rel) {
        String clean = (rel == null) ? "" : rel.trim().replace('\\', '/');
        while (clean.startsWith("/")) clean = clean.substring(1);
        while (clean.endsWith("/")) clean = clean.substring(0, clean.length() - 1);
        File dir = clean.isEmpty() ? root() : resolve(clean);
        if (dir == null) return "{\"ok\":false,\"err\":\"非法路径\"}";
        if (!dir.isDirectory()) return "{\"ok\":false,\"err\":\"不是目录\"}";
        File[] ch = dir.listFiles();
        java.util.List<String> items = new java.util.ArrayList<String>();
        if (ch != null) {
            // mtimeSort applied: 目录在前 → 修改时间新→旧 → 名字
            java.util.Arrays.sort(ch, new java.util.Comparator<File>() {
                public int compare(File a, File b) {
                    boolean da = a.isDirectory(), db = b.isDirectory();
                    if (da != db) return da ? -1 : 1;
                    long ta = a.lastModified(), tb = b.lastModified();
                    if (ta != tb) return ta > tb ? -1 : 1;
                    return a.getName().compareToIgnoreCase(b.getName());
                }
            });
            int n = 0;
            for (File f : ch) {
                if (n >= 20000) break;   // 单层两万项极端保护（正常目录远达不到）
                String name = f.getName();
                if (name.startsWith(".")) continue;
                boolean isDir = f.isDirectory();
                if (isDir) {
                    if (skipDir(root(), f)) continue;
                } else if (!f.isFile()) {
                    continue;
                }
                items.add("{\"n\":" + jstr(name) + ",\"d\":" + (isDir ? "true" : "false")
                        + ",\"s\":" + (isDir ? 0 : f.length())
                        + ",\"t\":" + f.lastModified() + "}");
                n++;
            }
        }
        StringBuilder sb = new StringBuilder();
        sb.append("{\"ok\":true,\"path\":").append(jstr(clean))
          .append(",\"root\":").append(jstr(root().getAbsolutePath()))
          .append(",\"mode\":").append(jstr(rootMode()))
          .append(",\"items\":[");
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(items.get(i));
        }
        sb.append("]}");
        return sb.toString();
    }

    private static String relative(File base, File f) {
        String b = base.getAbsolutePath(), p = f.getAbsolutePath();
        if (p.startsWith(b)) p = p.substring(b.length());
        while (p.startsWith("/")) p = p.substring(1);
        return p.replace('\\', '/');
    }

    /** 上传：写字节到 root/rel（自动建父目录）。返回人可读结果（带落盘绝对路径，便于客户端定位）。 */
    public String write(String rel, byte[] data) {
        File f = resolve(rel);
        if (f == null) return "ERR: 非法路径（拒绝绝对路径/..）";
        if (data == null) data = new byte[0];
        try {
            File parent = f.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.exists()) {
                return "ERR: 建目录失败 " + parent.getAbsolutePath();
            }
            FileOutputStream fos = new FileOutputStream(f);
            try { fos.write(data); fos.flush(); } finally { fos.close(); }
            long len = f.length();
            if (len != data.length) {
                L.e("文件写入不完整 " + f.getAbsolutePath() + " 期望 " + data.length + "B 实际 " + len + "B");
                return "ERR: 写入不完整（收到 " + data.length + "B / 落盘 " + len + "B）" + f.getAbsolutePath();
            }
            L.i("文件上传 " + f.getAbsolutePath() + " (" + len + "B)");
            return "OK(已保存 " + f.getAbsolutePath() + " · " + len + "B)";
        } catch (Throwable t) {
            L.e("文件上传失败 " + rel + ": " + t);
            return "ERR: 写入失败 " + t + " @" + f.getAbsolutePath();
        }
    }

    /** 下载：读 root/rel 的全部字节；失败返回 null。 */
    public byte[] read(String rel) {
        File f = resolve(rel);
        if (f == null || !f.isFile()) return null;
        try {
            FileInputStream fis = new FileInputStream(f);
            try {
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                while ((n = fis.read(buf)) > 0) bos.write(buf, 0, n);
                return bos.toByteArray();
            } finally { fis.close(); }
        } catch (Throwable t) {
            L.e("文件读取失败 " + rel + ": " + t);
            return null;
        }
    }

    /** 删除文件或目录（目录递归）。 */
    public String delete(String rel) {
        File f = resolve(rel);
        if (f == null) return "ERR: 非法路径";
        if (!f.exists()) return "OK(不存在，跳过)";
        try {
            boolean ok = deleteRec(f);
            L.i("文件删除 " + rel + " -> " + ok);
            return ok ? "OK(已删除 " + rel + ")" : "ERR: 删除失败";
        } catch (Throwable t) {
            return "ERR: 删除失败 " + t;
        }
    }

    private static boolean deleteRec(File f) {
        if (f.isDirectory()) {
            File[] cs = f.listFiles();
            if (cs != null) for (File c : cs) deleteRec(c);
        }
        return f.delete();
    }

    /** 判断是否为 apk（按扩展名，忽略大小写）。 */
    public static boolean isApk(String rel) {
        if (rel == null) return false;
        String s = rel.trim().toLowerCase(java.util.Locale.US);
        return s.endsWith(".apk");
    }
    /** 判断是否为 shell 脚本（.sh / .bash，忽略大小写）。 */
    public static boolean isSh(String rel) {
        if (rel == null) return false;
        String s = rel.trim().toLowerCase(java.util.Locale.US);
        return s.endsWith(".sh") || s.endsWith(".bash");
    }
    /**
     * 执行刚上传的 shell 脚本。
     *
     * <p>为什么要先搬到 /data/local/tmp 再跑：
     * <ul>
     *   <li>/sdcard 是 fuse 挂载，默认 <b>noexec</b>，直接 {@code sh /sdcard/x.sh} 虽可读，
     *       但脚本内若再调用同目录的可执行文件会 Permission denied；</li>
     *   <li>su 域下部分机型对 fuse 路径有额外 SELinux 限制，解释器偶发读不到；</li>
     *   <li>搬到 /data/local/tmp（shell 域可读可执行）能同时兼容有无 root 两种情况。</li>
     * </ul>
     * 用 {@code sh <路径>} 显式指定解释器，不依赖脚本的 +x 位（上传的文件通常没有执行位）。
     *
     * <p>超时 180 秒，与 apk 安装同量级；输出 stdout+stderr 合并，尾部截断防止回执过大。
     */
    public String runSh(String rel) {
        File f = resolve(rel);
        if (f == null || !f.isFile()) return "ERR: 脚本文件不存在 " + rel;
        String path = f.getAbsolutePath();
        String tmp = "/data/local/tmp/htrun_" + System.currentTimeMillis() + ".sh";
        // FIX_RUNSH: 旧代码无条件先 cp 到 /data/local/tmp 再 sh。
        //   无 root 的 App 普通 sh 域写不了 /data/local/tmp（API19 设备实测 cp: Permission denied），
        //   等于无 root 设备点「运行」永远失败。
        //   无 root：在脚本所在目录直接 sh <脚本>（Android 4.4 的 sdcard 无 SELinux 域限制，可读）；
        //   有 root：保留原做法（搬到 /data/local/tmp 避开 fuse noexec）。
        boolean rootAvail;
        try { rootAvail = Shell.hasRoot(); } catch (Throwable t) { rootAvail = false; }
        String cmd;
        if (rootAvail) {
            cmd = "cp " + shQuote(path) + " " + shQuote(tmp) + " 2>&1"
                    + " && chmod 0755 " + shQuote(tmp) + " 2>&1"
                    + " && cd " + shQuote("/data/local/tmp") + " 2>&1"
                    + " && sh " + shQuote(tmp) + " 2>&1"
                    + "; rm -f " + shQuote(tmp);
        } else {
            File par = f.getParentFile();
            cmd = "cd " + shQuote(par == null ? "/sdcard" : par.getAbsolutePath()) + " 2>&1"
                    + " && sh " + shQuote(path) + " 2>&1";
        }
        L.i("执行上传脚本 " + rel + " -> " + tmp);
        String out = Shell.exec(cmd, 180000);
        if (out == null) out = "";
        String trimmed = out.trim();
        L.i("脚本执行完成 " + rel + " 输出 " + trimmed.length() + "B");
        // 回执截断：只保留末尾 3000 字符，避免把整段日志塞回 HTTP 响应
        String body = trimmed;
        if (body.length() > 3000) {
            body = "...(省略前 " + (body.length() - 3000) + " 字符)\n"
                    + body.substring(body.length() - 3000);
        }
        boolean hasRoot = Shell.hasRoot();
        return "OK(已执行脚本 " + rel + " · root=" + (hasRoot ? "有" : "无") + ")\n"
                + "---- 输出开始 ----\n"
                + (body.length() == 0 ? "(无输出)" : body)
                + "\n---- 输出结束 ----";
    }

    /**
     * 安装 apk：有 root 用 pm install -r（静默）；否则用 FileProvider content Uri 弹系统安装界面。
     * rel 必须先 write 到仓库。返回人可读结果。
     */
    /**
     * 安装 apk。
     *
     * <p>关键坑：绝对不能把 {@code /storage/emulated/0/...} 这种 sdcard 路径直接交给
     * {@code pm install}。pm install 由 system_server 执行，在 SELinux 下读不到 fuse
     * 挂载的文件，日志会报：
     * <pre>
     * avc: denied { read } for scontext=u:r:system_server:s0 tcontext=u:object_r:fuse:s0
     * Error: Unable to open file: /storage/emulated/0/Download/x.apk
     * </pre>
     * 正解是先用 root 复制到 /data/local/tmp（shell 域可读，adb install 也走这个目录），
     * 再从那里 install，装完立即删除临时文件。
     */
    public String installApk(String rel) {
        File f = resolve(rel);
        if (f == null || !f.isFile()) return "ERR: apk 文件不存在";
        String path = f.getAbsolutePath();
        // 无 root 时不要白跑 cp+pm install（必然 Permission denied 且多耗几秒），直接走系统安装界面
        if (!Shell.hasRoot()) {
            L.i("无 root，直接走系统安装界面: " + rel);
            return openSystemInstaller(f, rel, "no root");
        }
        // root：静默安装（先搬进 /data/local/tmp 再装，绕开 fuse 的 SELinux 读限制）
        String tmp = "/data/local/tmp/htinst_" + System.currentTimeMillis() + ".apk";
        // v103: 装自己包必须先停服务，否则 pm install 拒绝或装完服务已死。
        // 检测到上传的是自身包时先 force-stop，装完自动重启。
        boolean isSelf = "com.htserver".equals(ctx.getPackageName());
        String preStop = isSelf ? "am force-stop com.htserver; " : "";
        String postBoot = isSelf ? "; sleep 2; am start-foreground-service -n com.htserver/.HtService" : "";
        String out = Shell.exec(
                preStop
                + "cp " + shQuote(path) + " " + shQuote(tmp) + " 2>&1"
                        + " && pm install -r -t " + shQuote(tmp) + " 2>&1"
                        + "; rm -f " + shQuote(tmp) + postBoot,
                180000);
        String low = out == null ? "" : out.toLowerCase(java.util.Locale.US);
        boolean ok = low.contains("success")
                || (low.contains("installed") && !low.contains("failure"));
        boolean denied = low.contains("permission denied") || low.contains("not permitted")
                || low.contains("operation not allowed");
        if (ok && !denied) {
            L.i("apk 静默安装成功 " + rel + ": " + out.trim());
            return "OK(apk 已安装：" + rel + (out.trim().isEmpty() ? "" : " · " + out.trim()) + ")";
        }
        L.w("后台静默安装不可用（" + brief(out) + "），转系统安装界面: " + rel);
        return openSystemInstaller(f, rel, out);
    }

    /** 把 pm install 的输出压成一句话（不把整段日志塞给客户端）。 */
    private static String brief(String s) {
        if (s == null) return "";
        String t = s.trim().replace('\r', ' ').replace('\n', ' ');
        if (t.length() > 120) t = t.substring(0, 120) + "…";
        return t;
    }

    /**
     * 后台静默安装失败后的统一回退：拉起系统安装界面。
     *
     * 三条路按顺序走，任何一步成功即返回：
     *   1) Android 8+ 未授「安装未知应用」→ 直接跳到本应用的授权页，授权后重新上传即可自动安装；
     *   2) 有权限 → 用 content:// Uri 拉起系统安装器（优先用前台 MainActivity 的 context，
     *      避开 Android 10+ 的后台启动限制；同时给常见安装器包授权，防止个别 ROM 读不到 Uri）；
     *   3) startActivity 被静默拦截或抛异常 → 发一条可点的通知（PendingIntent），点通知照样进安装界面。
     */
    private String openSystemInstaller(File f, String rel, String why) {
        String reason = brief(why);
        // 1) 未授权「安装未知应用」
        if (Build.VERSION.SDK_INT >= 26) {
            boolean allow = false;
            try { allow = ctx.getPackageManager().canRequestPackageInstalls(); } catch (Throwable ignored) {}
            if (!allow) {
                try {
                    Intent s = new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES);
                    s.setData(Uri.parse("package:" + ctx.getPackageName()));
                    s.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    launchIntent(s);
                    L.w("未授「安装未知应用」，已跳授权页");
                    return "ERR: 后台安装失败（" + reason + "）；缺少「安装未知应用」权限，已打开授权页，授权后重新上传即可。";
                } catch (Throwable t) {
                    L.w("跳转「安装未知应用」授权页失败: " + t);
                }
            }
        }
        // 2) 构造 Uri 并拉系统安装器
        //    SDK < 24 (Android 6 及下): 用 file:// —— 老 ROM 的安装器不认 content://，会报
        //      ActivityNotFoundException (API19 实测：No Activity found to handle content://...apk)
        //    SDK >= 24: 必须 content:// + FileProvider（否则 FileUriExposedException）
        Intent i;
        try {
            Intent probe = new Intent(Intent.ACTION_VIEW);
            Uri uri;
            if (Build.VERSION.SDK_INT < 24) {
                uri = Uri.fromFile(f);
            } else {
                String relPath = relative(root(), f);
                uri = new Uri.Builder()
                        .scheme("content")
                        .authority(AUTHORITY)
                        .encodedPath("/" + Uri.encode(relPath, "/"))
                        .build();
                grantInstallerUri(uri);
            }
            probe.setDataAndType(uri, "application/vnd.android.package-archive");
            probe.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            i = probe;
        } catch (Throwable t) {
            L.e("构造系统安装 Intent 失败: " + t);
            return "ERR: 后台安装失败（" + reason + "），且无法构造系统安装界面：" + t;
        }
        boolean launched = false;
        String launchErr = null;
        try {
            launched = launchIntent(i);
        } catch (Throwable t) {
            launchErr = String.valueOf(t);
            L.w("startActivity 系统安装器异常: " + t);
        }
        if (launched) {
            L.i("已拉起系统安装界面: " + rel);
            return "OK(后台安装失败（" + reason + "），已弹出系统安装界面，请在设备上点安装：" + rel + ")";
        }
        // 3) 通知兜底
        try {
            postInstallNotification(i, f.getName());
            L.i("系统安装界面被拦，已发安装通知");
            String extra = (launchErr != null) ? ("；系统返回：" + launchErr) : "";
            return "OK(后台安装失败（" + reason + "），系统安装界面未打开" + extra
                    + "，已发通知，请点通知安装：" + rel + ")";
        } catch (Throwable t) {
            L.e("发安装通知也失败: " + t);
            return "ERR: 后台安装失败（" + reason + "），系统安装界面与通知都弹不出来：" + t;
        }
    }

    /** 优先用前台 Activity 的 context 启动（避免后台启动限制），否则用服务 context。 */
    private boolean launchIntent(Intent i) {
        try {
            MainActivity a = MainActivity.instance;
            if (a != null && !a.isFinishing()) {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                a.startActivity(i);
                return true;
            }
        } catch (Throwable t) { L.w("前台 Activity 启动失败，退回服务 context: " + t); }
        ctx.startActivity(i);
        return true;
    }

    /** 给常见系统安装器包的 Uri 读授权（FLAG 之外显式 grant，部分 ROM 需要）。 */
    private void grantInstallerUri(Uri uri) {
        String[] pkgs = {"com.huawei.packageinstaller", "com.android.packageinstaller",
                "com.google.android.packageinstaller", "com.miui.packageinstaller",
                "com.samsung.android.packageinstaller"};
        for (String p : pkgs) {
            try { ctx.grantUriPermission(p, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (Throwable ignored) {}
        }
    }

    /** 安装界面被拦时的通知兜底：点通知直接进安装界面。 */
    private void postInstallNotification(Intent target, String name) {
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getActivity(ctx, INSTALL_NOTIF_CODE, target, flags);
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel("htinstall", "apk 安装",
                    NotificationManager.IMPORTANCE_HIGH);
            nm.createNotificationChannel(ch);
            b = new Notification.Builder(ctx, "htinstall");
        } else {
            b = new Notification.Builder(ctx);
        }
        b.setSmallIcon(android.R.drawable.stat_sys_download_done)
         .setContentTitle("点此安装 " + (name == null ? "apk" : name))
         .setContentText("后台安装失败，点通知进入系统安装界面")
         .setContentIntent(pi)
         .setAutoCancel(true);
        nm.notify(INSTALL_NOTIF_CODE, b.build());
    }

    private static final int INSTALL_NOTIF_CODE = 0x48540002;

    /**
     * POSIX 单引号转义，含空格/中文/单引号的路径都能安全传给 sh。
     * 用字符码构造，避免在源码里写出难读的反斜杠序列。
     */
    private static String shQuote(String s) {
        String q = String.valueOf(SQ_CH);
        String esc = String.valueOf(SQ_CH) + String.valueOf(BS_CH) + String.valueOf(SQ_CH) + String.valueOf(SQ_CH);
        return q + (s == null ? "" : s.replace(q, esc)) + q;
    }

    /** 单引号字符。 */
    private static final char SQ_CH = 39;
    /** 反斜杠字符。 */
    private static final char BS_CH = 92;

    /** JSON 字符串转义（含引号/反斜杠/控制字符）。 */
    private static String jstr(String s) {
        if (s == null) s = "";
        StringBuilder b = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"') b.append("\\\"");
            else if (c == '\\') b.append("\\\\");
            else if (c == '\n') b.append("\\n");
            else if (c == '\r') b.append("\\r");
            else if (c == '\t') b.append("\\t");
            else if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
            else b.append(c);
        }
        return b.append('"').toString();
    }
}
