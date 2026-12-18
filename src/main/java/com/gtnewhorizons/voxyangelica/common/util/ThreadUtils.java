package com.gtnewhorizons.voxyangelica.common.util;

import org.lwjgl.Sys;

public class ThreadUtils {
    public static final int WIN32_THREAD_PRIORITY_TIME_CRITICAL = 15;
    public static final int WIN32_THREAD_PRIORITY_LOWEST = -2;
    public static final int WIN32_THREAD_MODE_BACKGROUND_BEGIN = 0x00010000;
    public static final int WIN32_THREAD_MODE_BACKGROUND_END = 0x00020000;
    private static final String OS_NAME = System.getProperty("os.name", "").toLowerCase();
    public static final boolean isWindows = OS_NAME.contains("win");
    public static final boolean isLinux = OS_NAME.contains("linux");

    public static boolean SetThreadSelectedCpuSetMasksWin32(long mask) {
        return false;
    }

    public static boolean SetThreadSelectedCpuSetMasksWin32(long[] masks, short[] groups) {
        return false;
    }

    public static boolean SetSelfThreadPriorityWin32(int priority) {
        return false;
    }

    public static boolean schedSetaffinityLinux(long[] masks) {
        return false;
    }
}