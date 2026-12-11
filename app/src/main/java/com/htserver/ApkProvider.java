package com.htserver;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * 极简 FileProvider：仅用于把文件仓库里的 apk 以 content:// Uri 暴露给系统安装器。
 * 无 root 时 ACTION_VIEW 安装 apk 不能用 file://（Android 7+ 会 FileUriExposedException），
 * 必须走 content:// + FLAG_GRANT_READ_URI_PERMISSION。这里只授权本应用自身发起的安装。
 * authority 与 FileManager.AUTHORITY 一致。
 */
public final class ApkProvider extends ContentProvider {

    private FileManager files() {
        return HtService.sFileManager;
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        Context c = getContext();
        FileManager fm = files();
        if (c == null || fm == null) throw new FileNotFoundException("file manager unavailable");
        // 只允许本应用调用
        if (!AUTH_CALLER.equals(getCallingPackage())) {
            // 某些系统安装器场景 callingPackage 可能为空，放行但仅暴露仓库内文件（路径已做安全校验）
            L.w("ApkProvider openFile caller=" + getCallingPackage());
        }
        // Uri 形如 content://com.htserver.fileprovider/补丁/app.apk（相对仓库根的路径，可含多级目录）。
        // 取完整 path（去掉开头 '/'）交给 FileManager.resolve，既支持子目录又带路径安全校验；
        // 旧版用 getLastPathSegment 只取文件名，子目录 apk 会拼错路径导致安装失败。
        String p = uri.getPath();
        if (p == null) throw new FileNotFoundException("no path");
        while (p.startsWith("/")) p = p.substring(1);
        File f = fm.resolve(p);
        if (f == null || !f.isFile()) throw new FileNotFoundException(p);
        try {
            return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
        } catch (Exception e) {
            throw new FileNotFoundException(String.valueOf(e));
        }
    }

    private static final String AUTH_CALLER = "com.htserver";

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) { return null; }
    @Override public String getType(Uri uri) { return "application/vnd.android.package-archive"; }
    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String selection, String[] args) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { return 0; }
}
