package com.modeline.cachecleaner

import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.LinearProgressIndicator

/**
 * 「원탭 캐시 정리」 메인 화면.
 *
 * 1. 권한 상태 카드 2개(사용정보 접근 / 접근성 서비스) — 누르면 해당 설정으로 이동
 * 2. 총 확보 가능 캐시 + 다시 스캔
 * 3. 진행/결과 카드 (정리 중 진행률·중지, 정리 완료 요약)
 * 4. 필터(시스템 앱 숨기기 / 1MB 이상만 보기) + 전체 선택·해제
 * 5. 앱별 캐시 목록 (큰 순서) — 행을 누르면 앱 정보 화면으로 이동
 * 6. 하단 '원탭 캐시 삭제' 버튼
 */
class MainActivity : AppCompatActivity(), CleanQueue.Listener {

    companion object {
        private const val MIN_FILTER_BYTES = 1024L * 1024L
        private const val LAUNCH_DELAY_MS = 260L
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var prefs: SharedPreferences

    private lateinit var cardUsage: MaterialCardView
    private lateinit var cardAccessibility: MaterialCardView
    private lateinit var tvUsageStatus: TextView
    private lateinit var tvAccessibilityStatus: TextView
    private lateinit var tvTotalCache: TextView
    private lateinit var tvTotalSub: TextView
    private lateinit var btnRescan: MaterialButton
    private lateinit var cardStatus: MaterialCardView
    private lateinit var tvStatusTitle: TextView
    private lateinit var tvStatusDetail: TextView
    private lateinit var progressBar: LinearProgressIndicator
    private lateinit var btnStop: MaterialButton
    private lateinit var btnStatusClose: MaterialButton
    private lateinit var switchHideSystem: MaterialSwitch
    private lateinit var switchMin1Mb: MaterialSwitch
    private lateinit var btnSelectAll: MaterialButton
    private lateinit var recyclerApps: RecyclerView
    private lateinit var tvEmpty: TextView
    private lateinit var btnClean: MaterialButton

    private lateinit var adapter: CacheAdapter

    /** 마지막 스캔 결과(모든 앱) */
    private var allEntries: List<AppCache> = emptyList()

    /** 정리 대상으로 체크된 패키지 */
    private val selected = LinkedHashSet<String>()

    private var scanning = false
    private var scanGeneration = 0
    private var scannedOnce = false
    private var hadUsagePermission = false
    private var resumed = false
    private var launchPending = false

    /** 마지막 정리 결과 (요약 카드 표시용) */
    private var lastResult: CleanQueue.Snapshot? = null

    private val launchRunnable = Runnable {
        launchPending = false
        if (!resumed) return@Runnable
        if (!CleanQueue.canLaunch()) return@Runnable
        launchCurrent()
    }

    // ---------------------------------------------------------------------
    // 생명주기
    // ---------------------------------------------------------------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = Prefs.get(this)

        cardUsage = findViewById(R.id.cardUsage)
        cardAccessibility = findViewById(R.id.cardAccessibility)
        tvUsageStatus = findViewById(R.id.tvUsageStatus)
        tvAccessibilityStatus = findViewById(R.id.tvAccessibilityStatus)
        tvTotalCache = findViewById(R.id.tvTotalCache)
        tvTotalSub = findViewById(R.id.tvTotalSub)
        btnRescan = findViewById(R.id.btnRescan)
        cardStatus = findViewById(R.id.cardStatus)
        tvStatusTitle = findViewById(R.id.tvStatusTitle)
        tvStatusDetail = findViewById(R.id.tvStatusDetail)
        progressBar = findViewById(R.id.progressBar)
        btnStop = findViewById(R.id.btnStop)
        btnStatusClose = findViewById(R.id.btnStatusClose)
        switchHideSystem = findViewById(R.id.switchHideSystem)
        switchMin1Mb = findViewById(R.id.switchMin1Mb)
        btnSelectAll = findViewById(R.id.btnSelectAll)
        recyclerApps = findViewById(R.id.recyclerApps)
        tvEmpty = findViewById(R.id.tvEmpty)
        btnClean = findViewById(R.id.btnClean)

        adapter = CacheAdapter(
            onClick = { item -> openAppDetails(item.packageName) },
            onCheckChanged = { item, checked ->
                if (checked) {
                    selected.add(item.packageName)
                } else {
                    selected.remove(item.packageName)
                }
                refreshListUi()
            }
        )
        recyclerApps.layoutManager = LinearLayoutManager(this)
        recyclerApps.adapter = adapter

        cardUsage.setOnClickListener { openUsageAccessSettings() }
        cardAccessibility.setOnClickListener { openAccessibilitySettings() }
        btnRescan.setOnClickListener { if (!scanning) startScan(fromResult = false) }
        btnSelectAll.setOnClickListener { toggleSelectAll() }
        btnClean.setOnClickListener { onCleanClicked() }
        btnStop.setOnClickListener { CleanQueue.stop() }
        btnStatusClose.setOnClickListener {
            lastResult = null
            cardStatus.visibility = View.GONE
        }

        switchHideSystem.isChecked = Prefs.isHideSystem(prefs)
        switchMin1Mb.isChecked = Prefs.isMinOneMb(prefs)
        switchHideSystem.setOnCheckedChangeListener { _, isChecked ->
            Prefs.setHideSystem(prefs, isChecked)
            resetSelectionToVisible()
            refreshListUi()
        }
        switchMin1Mb.setOnCheckedChangeListener { _, isChecked ->
            Prefs.setMinOneMb(prefs, isChecked)
            resetSelectionToVisible()
            refreshListUi()
        }
    }

    override fun onStart() {
        super.onStart()
        CleanQueue.addListener(this)
    }

    override fun onStop() {
        CleanQueue.removeListener(this)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        updatePermissionUi()

        val snap = CleanQueue.snapshot()
        when (snap.status) {
            CleanQueue.Status.RUNNING -> {
                if (!CleanerAccessibilityService.isEnabled(this)) {
                    // 정리 도중 접근성 서비스가 꺼졌다면 안전하게 중단한다
                    CleanQueue.stop()
                    handleQueueResult()
                } else {
                    renderQueue(snap)
                    scheduleLaunch(LAUNCH_DELAY_MS)
                }
            }
            CleanQueue.Status.FINISHED, CleanQueue.Status.STOPPED -> handleQueueResult()
            CleanQueue.Status.IDLE -> {
                if (lastResult == null) cardStatus.visibility = View.GONE
                val hasUsage = CacheScanner.hasUsageAccess(this)
                if (!scanning && hasUsage && (!scannedOnce || !hadUsagePermission)) {
                    startScan(fromResult = false)
                } else {
                    refreshListUi()
                }
                hadUsagePermission = hasUsage
            }
        }
    }

    override fun onPause() {
        resumed = false
        handler.removeCallbacks(launchRunnable)
        launchPending = false
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    // ---------------------------------------------------------------------
    // 권한 상태 UI
    // ---------------------------------------------------------------------

    private fun updatePermissionUi() {
        val usage = CacheScanner.hasUsageAccess(this)
        bindBadge(tvUsageStatus, usage, R.string.status_allowed, R.string.status_needed)

        val accessibilityOn = CleanerAccessibilityService.isEnabled(this)
        bindBadge(tvAccessibilityStatus, accessibilityOn, R.string.status_on, R.string.status_off)
    }

    private fun bindBadge(view: TextView, ok: Boolean, okTextRes: Int, badTextRes: Int) {
        view.text = getString(if (ok) okTextRes else badTextRes)
        view.setTextColor(ContextCompat.getColor(this, if (ok) R.color.ok else R.color.warn))
        view.setBackgroundResource(if (ok) R.drawable.bg_status_ok else R.drawable.bg_status_warn)
    }

    private fun openUsageAccessSettings() {
        try {
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        } catch (_: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            } catch (_: Exception) {
                toast(R.string.toast_settings_unavailable)
            }
        }
    }

    private fun openAccessibilitySettings() {
        try {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } catch (_: Exception) {
            toast(R.string.toast_settings_unavailable)
        }
    }

    private fun showUsageDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.dialog_usage_title)
            .setMessage(R.string.dialog_usage_message)
            .setPositiveButton(R.string.btn_open_settings) { _, _ -> openUsageAccessSettings() }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    private fun showAccessibilityDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.dialog_accessibility_title)
            .setMessage(R.string.dialog_accessibility_message)
            .setPositiveButton(R.string.btn_open_settings) { _, _ -> openAccessibilitySettings() }
            .setNegativeButton(R.string.btn_cancel, null)
            .show()
    }

    // ---------------------------------------------------------------------
    // 스캔
    // ---------------------------------------------------------------------

    private fun startScan(fromResult: Boolean) {
        if (!CacheScanner.hasUsageAccess(this)) {
            scanning = false
            allEntries = emptyList()
            refreshListUi()
            updatePermissionUi()
            return
        }
        scanGeneration++
        val gen = scanGeneration
        scanning = true
        scannedOnce = true
        btnRescan.isEnabled = false
        refreshListUi()
        tvTotalSub.text = getString(R.string.scanning_start)

        CacheScanner.scanAsync(
            this,
            onProgress = { done, total ->
                if (gen == scanGeneration) {
                    tvTotalSub.text = getString(R.string.scan_progress, done, total)
                }
            },
            onDone = { entries ->
                if (gen == scanGeneration) {
                    scanning = false
                    btnRescan.isEnabled = true
                    allEntries = entries
                    hadUsagePermission = true
                    resetSelectionToVisible()
                    refreshListUi()
                    val res = lastResult
                    if (fromResult && res != null) {
                        showResultDone(res)
                    }
                }
            }
        )
    }

    // ---------------------------------------------------------------------
    // 목록 / 필터 / 선택
    // ---------------------------------------------------------------------

    private fun filteredEntries(): List<AppCache> {
        val hideSystem = switchHideSystem.isChecked
        val min1mb = switchMin1Mb.isChecked
        val out = ArrayList<AppCache>()
        for (e in allEntries) {
            if (hideSystem && e.isSystem) continue
            if (min1mb && e.cacheBytes < MIN_FILTER_BYTES) continue
            out.add(e)
        }
        out.sortWith(compareByDescending<AppCache> { it.cacheBytes }.thenBy { it.label })
        return out
    }

    private fun resetSelectionToVisible() {
        selected.clear()
        for (e in filteredEntries()) {
            if (e.cacheBytes > 0L) selected.add(e.packageName)
        }
    }

    private fun toggleSelectAll() {
        val selectable = filteredEntries().filter { it.cacheBytes > 0L }
        if (selectable.isEmpty()) return
        val allSelected = selectable.all { it.packageName in selected }
        if (allSelected) {
            for (e in selectable) selected.remove(e.packageName)
        } else {
            for (e in selectable) selected.add(e.packageName)
        }
        refreshListUi()
    }

    private fun refreshListUi() {
        val list = filteredEntries()
        adapter.submit(list, selected)

        var selectedCount = 0
        var selectedBytes = 0L
        for (e in list) {
            if (e.cacheBytes > 0L && e.packageName in selected) {
                selectedCount++
                selectedBytes += e.cacheBytes
            }
        }
        tvTotalCache.text = Format.bytes(selectedBytes)
        tvTotalSub.text = getString(R.string.total_sub, selectedCount, list.size)

        val selectable = list.filter { it.cacheBytes > 0L }
        btnSelectAll.isEnabled = selectable.isNotEmpty()
        val allSelected = selectable.isNotEmpty() && selectable.all { it.packageName in selected }
        btnSelectAll.text = getString(if (allSelected) R.string.btn_deselect_all else R.string.btn_select_all)

        updateEmptyView(list.size)
        updateCleanButton()
    }

    private fun updateEmptyView(listSize: Int) {
        if (listSize > 0) {
            tvEmpty.visibility = View.GONE
            return
        }
        tvEmpty.visibility = View.VISIBLE
        val text = when {
            !CacheScanner.hasUsageAccess(this) -> getString(R.string.empty_need_usage)
            scanning -> getString(R.string.empty_scanning)
            !scannedOnce -> getString(R.string.empty_idle)
            allEntries.any { it.cacheBytes > 0L } -> getString(R.string.empty_filtered)
            else -> getString(R.string.empty_no_cache)
        }
        tvEmpty.text = text
    }

    private fun updateCleanButton() {
        val snap = CleanQueue.snapshot()
        if (snap.status == CleanQueue.Status.RUNNING) {
            btnClean.isEnabled = false
            btnClean.text = getString(R.string.btn_clean_running)
            return
        }
        if (scanning) {
            btnClean.isEnabled = false
            btnClean.text = getString(R.string.btn_clean_scanning)
            return
        }
        var count = 0
        var bytes = 0L
        for (e in filteredEntries()) {
            if (e.cacheBytes > 0L && e.packageName in selected) {
                count++
                bytes += e.cacheBytes
            }
        }
        if (count == 0) {
            btnClean.isEnabled = false
            btnClean.text = getString(R.string.btn_clean_empty)
        } else {
            btnClean.isEnabled = true
            btnClean.text = getString(R.string.btn_clean, count, Format.bytes(bytes))
        }
    }

    // ---------------------------------------------------------------------
    // 원탭 캐시 정리
    // ---------------------------------------------------------------------

    private fun onCleanClicked() {
        if (scanning) {
            toast(R.string.toast_scanning)
            return
        }
        val targets = filteredEntries().filter { it.cacheBytes > 0L && it.packageName in selected }
        if (targets.isEmpty()) {
            toast(R.string.toast_nothing_selected)
            return
        }
        if (!CacheScanner.hasUsageAccess(this)) {
            showUsageDialog()
            return
        }
        if (!CleanerAccessibilityService.isEnabled(this)) {
            showAccessibilityDialog()
            return
        }

        lastResult = null
        cardStatus.visibility = View.GONE

        val items = ArrayList<CleanQueue.Item>(targets.size)
        for (t in targets) {
            items.add(CleanQueue.Item(t.packageName, t.label, t.cacheBytes))
        }
        if (!CleanQueue.start(items)) return
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        scheduleLaunch(LAUNCH_DELAY_MS)
    }

    /** 큐 상태가 바뀔 때마다 호출된다. (메인 스레드) */
    override fun onQueueChanged(snapshot: CleanQueue.Snapshot) {
        renderQueue(snapshot)
    }

    private fun renderQueue(s: CleanQueue.Snapshot) {
        when (s.status) {
            CleanQueue.Status.RUNNING -> {
                lastResult = null
                cardStatus.visibility = View.VISIBLE
                tvStatusTitle.text = getString(
                    R.string.running_title,
                    (s.index + 1).coerceAtMost(s.total),
                    s.total
                )
                if (s.awaitingLaunch) {
                    tvStatusDetail.text = getString(R.string.running_detail_wait)
                } else {
                    tvStatusDetail.text = getString(R.string.running_detail, s.currentItem?.label ?: "")
                }
                progressBar.visibility = View.VISIBLE
                progressBar.max = s.total.coerceAtLeast(1)
                progressBar.setProgressCompat(s.index + 1, true)
                btnStop.visibility = View.VISIBLE
                btnStatusClose.visibility = View.GONE
                if (resumed) scheduleLaunch(LAUNCH_DELAY_MS)
                updateCleanButton()
            }
            CleanQueue.Status.FINISHED, CleanQueue.Status.STOPPED -> {
                if (resumed) handleQueueResult()
            }
            CleanQueue.Status.IDLE -> {
                updateCleanButton()
            }
        }
    }

    private fun handleQueueResult() {
        val snap = CleanQueue.consumeResult() ?: return
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        lastResult = snap
        showResultScanning(snap)
        startScan(fromResult = true)
    }

    private fun showResultScanning(snap: CleanQueue.Snapshot) {
        cardStatus.visibility = View.VISIBLE
        tvStatusTitle.text = if (snap.status == CleanQueue.Status.STOPPED) {
            getString(R.string.result_title_stopped_scanning, snap.clearedCount)
        } else {
            getString(R.string.result_title_scanning, snap.clearedCount)
        }
        tvStatusDetail.text = getString(R.string.result_detail_scanning)
        progressBar.visibility = View.GONE
        btnStop.visibility = View.GONE
        btnStatusClose.visibility = View.GONE
    }

    private fun showResultDone(snap: CleanQueue.Snapshot) {
        val after = HashMap<String, Long>()
        for (e in allEntries) {
            after[e.packageName] = e.cacheBytes
        }
        var freed = 0L
        for (item in snap.items) {
            val now = after[item.packageName] ?: 0L
            val diff = item.cacheBytes - now
            if (diff > 0L) freed += diff
        }
        val freedText = Format.bytes(freed)
        tvStatusTitle.text = if (snap.status == CleanQueue.Status.STOPPED) {
            getString(R.string.result_title_stopped, snap.clearedCount, freedText)
        } else {
            getString(R.string.result_title_done, snap.clearedCount, freedText)
        }

        val parts = ArrayList<String>()
        parts.add(getString(R.string.result_detail_part_cleared, snap.clearedCount))
        if (snap.alreadyEmptyCount > 0) {
            parts.add(getString(R.string.result_detail_part_empty, snap.alreadyEmptyCount))
        }
        if (snap.skippedCount > 0) {
            parts.add(getString(R.string.result_detail_part_skipped, snap.skippedCount))
        }
        tvStatusDetail.text = parts.joinToString(" · ") + "\n" + getString(R.string.result_detail_hint)

        progressBar.visibility = View.GONE
        btnStop.visibility = View.GONE
        btnStatusClose.visibility = View.VISIBLE
        cardStatus.visibility = View.VISIBLE
    }

    private fun scheduleLaunch(delayMs: Long) {
        if (!resumed || launchPending) return
        if (!CleanQueue.canLaunch()) return
        launchPending = true
        handler.postDelayed(launchRunnable, delayMs)
    }

    private fun launchCurrent() {
        val item = CleanQueue.currentItem() ?: return
        if (!CleanerAccessibilityService.isEnabled(this)) {
            CleanQueue.stop()
            handleQueueResult()
            return
        }
        if (!CleanQueue.markLaunched()) return
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", item.packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION)
        }
        try {
            startActivity(intent)
        } catch (_: Exception) {
            CleanQueue.completeCurrent(CleanQueue.Outcome.ABORTED)
        }
    }

    // ---------------------------------------------------------------------
    // 기타
    // ---------------------------------------------------------------------

    private fun openAppDetails(packageName: String) {
        try {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", packageName, null)
            }
            startActivity(intent)
        } catch (_: Exception) {
            toast(R.string.toast_settings_unavailable)
        }
    }

    private fun toast(resId: Int) {
        Toast.makeText(this, resId, Toast.LENGTH_SHORT).show()
    }
}
