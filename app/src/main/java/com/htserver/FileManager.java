package com.htserver;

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
    /** 列表文件数上限，防止遍历整个 sdcard 时结果过大 / 界面卡死。 */
    private static final int MAX_LIST = 6000;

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

    /** 列出仓库内所有文件（扁平）。JSON: {"ok":true,"root":"..","mode":"..","files":[{"p":"..","s":123},..]} */
    public String listJson() {
        File rp0 = root();
        StringBuilder sb = new StringBuilder();
        sb.append("{\"ok\":true,\"root\":").append(jstr(rp0.getAbsolutePath()))
          .append(",\"mode\":").append(jstr(rootMode())).append(",\"files\":[");
        java.util.List<String> items = new java.util.ArrayList<String>();
        walk(rp0, rp0, items);
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(items.get(i));
        }
        sb.append("]}");
        return sb.toString();
    }

    private void walk(File base, File dir, java.util.List<String> out) {
        if (out.size() >= MAX_LIST) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        java.util.Arrays.sort(children, new java.util.Comparator<File>() {
            public int compare(File a, File b) { return a.getName().compareTo(b.getName()); }
        });
        for (File f : children) {
            if (out.size() >= MAX_LIST) break;
            if (f.isDirectory()) {
                walk(base, f, out);
            } else if (f.isFile()) {
                String rel = relative(base, f);
                out.add("{\"p\":" + jstr(rel) + ",\"s\":" + f.length() + "}");
            }
        }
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

    /**
     * 安装 apk：有 root 用 pm install -r（静默）；否则用 FileProvider content Uri 弹系统安装界面。
     * rel 必须先 write 到仓库。返回人可读结果。
     */
    public String installApk(String rel) {
        File f = resolve(rel);
        if (f == null || !f.isFile()) return "ERR: apk 文件不存在";
        String path = f.getAbsolutePath();
        // root：静默安装
        String out = Shell.exec("pm install -r '" + path.replace("'", "'\\''") + "'", 60000);
        String low = out == null ? "" : out.toLowerCase(java.util.Locale.US);
        if (!low.contains("permission denied") && !low.contains("not permitted")
                && !low.contains("failure") && !low.startsWith("[")) {
            L.i("apk 静默安装成功 " + rel + ": " + out.trim());
            return "OK(apk 已安装：" + rel + (out.trim().isEmpty() ? "" : " · " + out.trim()) + ")";
        }
        L.w("root 安装不可用，回退系统安装界面: " + out);
        // 无 root：系统安装界面（需 REQUEST_INSTALL_PACKAGES + FileProvider）
        // 用 Builder 逐段编码路径，保留 '/' 分隔符，ApkProvider 再按完整相对路径 resolve（支持子目录）
        try {
            String relPath = relative(root(), f);
            Uri uri = new Uri.Builder()
                    .scheme("content")
                    .authority(AUTHORITY)
                    .encodedPath("/" + Uri.encode(relPath, "/"))
                    .build();
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            i.setDataAndType(uri, "application/vnd.android.package-archive");
            ctx.startActivity(i);
            return "OK(已弹出系统安装界面，请在电视上点安装：" + rel + ")";
        } catch (Throwable t) {
            L.e("弹安装界面失败: " + t);
            return "ERR: 安装失败（无 root 且无法弹安装界面）" + t;
        }
    }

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
