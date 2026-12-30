package com.modeline.cachecleaner

import java.util.Locale

/** 용량을 사람이 읽기 좋은 문자열로 바꾼다. (예: 1.24 GB, 23.5 MB, 812 KB) */
object Format {

    private const val KB = 1024.0
    private const val MB = KB * 1024.0
    private const val GB = MB * 1024.0

    fun bytes(value: Long): String {
        if (value <= 0L) return "0 B"
        val v = value.toDouble()
        return when {
            v >= GB -> String.format(Locale.US, "%.2f GB", v / GB)
            v >= MB -> String.format(Locale.US, "%.1f MB", v / MB)
            v >= KB -> String.format(Locale.US, "%.0f KB", v / KB)
            else -> "$value B"
        }
    }
}
