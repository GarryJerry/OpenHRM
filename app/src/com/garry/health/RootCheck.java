// SPDX-License-Identifier: GPL-3.0-only
package com.garry.health;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.Process;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;

/**
 * Detects whether the app can control the HRM LED sysfs nodes, either because
 * it is installed as a privileged system app or because root (su) is available.
 */
public final class RootCheck {
    private static final long SU_TIMEOUT_MS = 4000L;

    private static final String[] SU_CANDIDATES = {
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/su/bin/su",
            "/vendor/bin/su",
            "/system/sbin/su"
    };

    private RootCheck() {
    }

    /**
     * True when the app runs as the privileged system variant (platform signed
     * with android.uid.system), which can write the LED sysfs nodes directly.
     */
    public static boolean isPrivilegedSystemApp(Context context) {
        if (Process.myUid() == Process.SYSTEM_UID) return true;
        try {
            ApplicationInfo info = context.getApplicationInfo();
            String dir = info != null ? info.sourceDir : null;
            return dir != null && (dir.startsWith("/system/")
                    || dir.startsWith("/system_root/")
                    || dir.startsWith("/vendor/")
                    || dir.startsWith("/product/"));
        } catch (Exception e) {
            return false;
        }
    }

    /** True when at least one resolved LED sysfs node is directly writable. */
    public static boolean hasWritableLedNode(SensorConfig config) {
        if (config == null) return false;
        return isWritable(config.redLedPath) || isWritable(config.irLedPath);
    }

    private static boolean isWritable(String path) {
        if (path == null) return false;
        try {
            File f = new File(path);
            return f.exists() && f.canWrite();
        } catch (Exception e) {
            return false;
        }
    }

    /** True when a su binary exists and grants root (uid 0) within a timeout. */
    public static boolean isRootAvailable() {
        String su = findSuBinary();
        if (su == null) return false;
        java.lang.Process process = null;
        try {
            process = new ProcessBuilder(su, "-c", "id")
                    .redirectErrorStream(true).start();
            long deadline = System.currentTimeMillis() + SU_TIMEOUT_MS;
            boolean exited = false;
            while (System.currentTimeMillis() < deadline) {
                try {
                    process.exitValue();
                    exited = true;
                    break;
                } catch (IllegalThreadStateException stillRunning) {
                    try {
                        Thread.sleep(50L);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return false;
                    }
                }
            }
            if (!exited) {
                process.destroy();
                return false;
            }
            StringBuilder out = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(process.getInputStream()))) {
                String line;
                while ((line = br.readLine()) != null) {
                    out.append(line).append('\n');
                }
            }
            return process.exitValue() == 0 && out.toString().contains("uid=0");
        } catch (Exception e) {
            return false;
        } finally {
            if (process != null) process.destroy();
        }
    }

    private static String findSuBinary() {
        for (String path : SU_CANDIDATES) {
            try {
                File f = new File(path);
                if (f.exists() && f.canExecute()) return path;
            } catch (Exception ignored) {
            }
        }
        return null;
    }
}
