package com.modeline.cachecleaner

import android.content.Context
import android.content.SharedPreferences

/** 필터 토글 상태만 저장한다. (광고/트래커 없음, 로컬 전용) */
object Prefs {

    private const val NAME = "cache_cleaner_prefs"
    private const val KEY_HIDE_SYSTEM = "hide_system"
    private const val KEY_MIN_1MB = "min_1mb"

    fun get(context: Context): SharedPreferences =
        context.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    /** 시스템 앱 숨기기 (기본 ON) */
    fun isHideSystem(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(KEY_HIDE_SYSTEM, true)

    fun setHideSystem(prefs: SharedPreferences, value: Boolean) {
        prefs.edit().putBoolean(KEY_HIDE_SYSTEM, value).apply()
    }

    /** 1MB 이상만 보기 (기본 ON) */
    fun isMinOneMb(prefs: SharedPreferences): Boolean =
        prefs.getBoolean(KEY_MIN_1MB, true)

    fun setMinOneMb(prefs: SharedPreferences, value: Boolean) {
        prefs.edit().putBoolean(KEY_MIN_1MB, value).apply()
    }
}
