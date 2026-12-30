package com.modeline.cachecleaner

import android.app.AppOpsManager
import android.app.usage.StorageStatsManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.storage.StorageManager
import java.util.UUID

/** 스캔한 앱 한 개의 캐시 정보 */
data class AppCache(
    val packageName: String,
    val label: String,
    val cacheBytes: Long,
    val isSystem: Boolean
)

/**
 * 설치된 앱별 캐시 용량을 [StorageStatsManager.queryStatsForPackage] 로 읽는다.
 * (읽기 전용 — 어떤 앱의 데이터도 직접 지우지 않는다. 삭제는 접근성 서비스가 설정 화면의
 *  '캐시 삭제' 버튼을 누르는 방식으로만 이루어진다.)
 */
object CacheScanner {

    /** '사용정보 접근' 권한이 허용되었는지 확인한다. */
    fun hasUsageAccess(context: Context): Boolean {
        return try {
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager
                ?: return false
            val mode: Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appOps.unsafeCheckOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.packageName
                )
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.packageName
                )
            }
            if (mode == AppOpsManager.MODE_DEFAULT) {
                context.checkCallingOrSelfPermission(android.Manifest.permission.PACKAGE_USAGE_STATS) ==
                    PackageManager.PERMISSION_GRANTED
            } else {
                mode == AppOpsManager.MODE_ALLOWED
            }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 백그라운드 스레드에서 전체 앱의 캐시 크기를 읽는다.
     * 결과와 진행 상황은 메인 스레드의 핸들러로 전달된다.
     */
    fun scanAsync(
        context: Context,
        onProgress: (done: Int, total: Int) -> Unit,
        onDone: (List<AppCache>) -> Unit
    ) {
        val appContext = context.applicationContext
        val mainHandler = Handler(Looper.getMainLooper())
        val thread = Thread {
            val result = try {
                scanBlocking(appContext) { done, total ->
                    mainHandler.post { onProgress(done, total) }
                }
            } catch (_: Exception) {
                emptyList()
            }
            mainHandler.post { onDone(result) }
        }
        thread.name = "CacheScanner"
        thread.start()
    }

    private fun scanBlocking(context: Context, onProgress: (Int, Int) -> Unit): List<AppCache> {
        val pm = context.packageManager
        val statsManager = context.getSystemService(Context.STORAGE_STATS_SERVICE) as? StorageStatsManager
        val storageManager = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
        val user = Process.myUserHandle()

        val volumeUuid: UUID? = try {
            storageManager?.getUuidForPath(context.filesDir)
        } catch (_: Exception) {
            null
        }

        val apps: List<ApplicationInfo> = try {
            pm.getInstalledApplications(0)
        } catch (_: Exception) {
            emptyList()
        }

        val out = ArrayList<AppCache>(apps.size)
        var done = 0
        for (app in apps) {
            done++
            val pkg = app.packageName ?: continue
            if (pkg == context.packageName) continue

            val isSystem = (app.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0

            var cache = 0L
            if (statsManager != null && volumeUuid != null) {
                try {
                    val stats = statsManager.queryStatsForPackage(volumeUuid, pkg, user)
                    cache = stats.cacheBytes
                } catch (_: PackageManager.NameNotFoundException) {
                    cache = 0L
                } catch (_: Exception) {
                    cache = 0L
                }
            }

            val label = try {
                app.loadLabel(pm).toString()
            } catch (_: Exception) {
                pkg
            }

            out.add(AppCache(pkg, label, cache, isSystem))
            if (done % 15 == 0 || done == apps.size) {
                onProgress(done, apps.size)
            }
        }
        return out
    }
}
