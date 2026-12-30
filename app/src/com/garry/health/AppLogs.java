// SPDX-License-Identifier: GPL-3.0-only
package com.garry.health;

import android.content.Context;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Opt-in diagnostic logging (off by default) and export helpers.
 *
 * Logs can contain sensitive wellness data (heart rate, SpO2, raw optical
 * sensor readings, timestamps). They stay in the app's private files directory
 * unless the user explicitly exports them.
 */
public final class AppLogs {
    public static final String SESSION_LOG = "session.log";
    public static final String RAW_LOG = "raw_session.csv";

    private AppLogs() {
    }

    public static boolean isEnabled(Context context) {
        return ThemeHelper.prefs(context).getBoolean(ThemeHelper.KEY_LOGGING_ENABLED, false);
    }

    public static void setEnabled(Context context, boolean enabled) {
        ThemeHelper.prefs(context).edit().putBoolean(ThemeHelper.KEY_LOGGING_ENABLED, enabled).apply();
    }

    public static File sessionFile(Context context) {
        return new File(context.getFilesDir(), SESSION_LOG);
    }

    public static File rawFile(Context context) {
        return new File(context.getFilesDir(), RAW_LOG);
    }

    public static void clearAll(Context context) {
        File session = sessionFile(context);
        if (session.exists()) session.delete();
        File raw = rawFile(context);
        if (raw.exists()) raw.delete();
    }

    public static String describeSavedFiles(Context context) {
        StringBuilder sb = new StringBuilder();
        appendFileInfo(sb, context, SESSION_LOG);
        appendFileInfo(sb, context, RAW_LOG);
        return sb.length() == 0 ? context.getString(R.string.logs_none) : sb.toString();
    }

    private static void appendFileInfo(StringBuilder sb, Context context, String name) {
        File f = new File(context.getFilesDir(), name);
        if (!f.exists()) return;
        if (sb.length() > 0) sb.append(", ");
        sb.append(name).append(" (").append(humanSize(f.length())).append(')');
    }

    private static String humanSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        return String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0));
    }

    public static String exportFileName() {
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        return "health-export-" + stamp + ".zip";
    }

    /** Writes diagnostics.txt plus any saved log files into a zip stream. */
    public static void exportZip(Context context, String diagnosticsText, OutputStream out)
            throws IOException {
        ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(out));
        try {
            addText(zip, "diagnostics.txt", diagnosticsText);
            addFile(zip, SESSION_LOG, sessionFile(context));
            addFile(zip, RAW_LOG, rawFile(context));
            zip.finish();
        } finally {
            zip.flush();
        }
    }

    private static void addText(ZipOutputStream zip, String name, String text) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write((text != null ? text : "").getBytes("UTF-8"));
        zip.closeEntry();
    }

    private static void addFile(ZipOutputStream zip, String name, File file) throws IOException {
        if (!file.exists() || !file.isFile() || file.length() == 0) return;
        zip.putNextEntry(new ZipEntry(name));
        try (InputStream in = new FileInputStream(file)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                zip.write(buf, 0, n);
            }
        }
        zip.closeEntry();
    }
}
