package com.modeline.cachecleaner

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.ArrayDeque

/**
 * 원탭 캐시 삭제 엔진(접근성 서비스).
 *
 * 동작 조건
 *  - [CleanQueue] 에 진행 중인 작업이 있을 때만 동작한다. 평소에는 아무 이벤트도 처리하지 않는다.
 *  - 설정 앱([SETTINGS_PACKAGES]) 화면에서만 동작한다.
 *
 * 앱 하나의 처리 순서
 *  1) '앱 정보' 화면에서 '저장공간' 메뉴를 찾아 누른다. (안 보이면 리스트를 한 번 스크롤)
 *  2) '저장공간' 화면에서 활성화된 '캐시 삭제' 버튼만 누른다.
 *  3) 뒤로가기 두 번으로 메인 화면까지 돌아온 뒤 다음 앱으로 넘어간다.
 *
 * 안전 가드
 *  - '캐시 삭제 / 캐시 지우기 / 캐시 비우기 / Clear cache' 외의 문구는 절대 누르지 않는다.
 *  - '데이터', 'data', '저장공간', 'storage', '모두', '전체', '초기화', 'delete', 'reset' 등이
 *    포함된 문구는 화이트리스트에 걸려도 블랙리스트가 우선 차단한다.
 *  - 문구 길이(24자)를 제한해 긴 안내 문장을 버튼으로 오인하지 않는다.
 */
class CleanerAccessibilityService : AccessibilityService(), CleanQueue.Listener {

    companion object {
        /** 설정 화면(앱 정보·저장공간)이 뜨는 패키지 후보 — 이 패키지들에서만 동작한다. */
        val SETTINGS_PACKAGES: Set<String> = setOf(
            "com.android.settings",
            "com.samsung.android.settings"
        )

        /** 앱당 최대 대기 시간 (약 4.8초) */
        private const val PER_APP_TIMEOUT_MS = 4800L
        /** 화면 내용 변경 이벤트 후 평가를 미루는 시간 */
        private const val EVAL_DEBOUNCE_MS = 140L
        /** 화면이 아직 준비되지 않았을 때 재시도 간격 */
        private const val RETRY_INTERVAL_MS = 320L
        /** 앱 정보 화면이 열린 뒤 첫 평가까지 기다리는 시간 */
        private const val AFTER_LAUNCH_MS = 300L
        /** '저장공간' 클릭 후 저장공간 화면이 뜨기를 기다리는 시간 */
        private const val AFTER_STORAGE_CLICK_MS = 420L
        /** '캐시 삭제' 클릭 후 버튼 비활성화를 확인하기까지의 시간 */
        private const val AFTER_CLEAR_CLICK_MS = 520L
        /** 스크롤 후 재시도 지연 */
        private const val AFTER_SCROLL_MS = 380L
        /** 뒤로가기 사이 간격 */
        private const val BACK_INTERVAL_MS = 380L
        /** 최대 뒤로가기 횟수(저장공간 → 앱 정보 → 메인) */
        private const val MAX_BACK_STEPS = 3
        /** '캐시 삭제' 버튼 최대 클릭 시도 횟수 */
        private const val MAX_CLEAR_CLICKS = 2
        /** 한 번의 화면 탐색에서 방문할 최대 노드 수 */
        private const val MAX_NODES = 2500
        /** 앱을 연 직후에는 '우리 앱으로 복귀' 이벤트를 무시할 시간 */
        private const val RETURN_GUARD_MS = 900L
        /** 버튼 문구로 인정할 최대 길이(알림·안내 문장 오인 방지) */
        private const val MAX_LABEL_LENGTH = 24

        /** 1단계: 앱 정보 화면에서 찾을 '저장공간' 메뉴 문구 (소문자 기준) */
        private val STORAGE_LABELS = listOf(
            "저장공간 및 캐시",
            "저장공간 및 데이터",
            "저장공간",
            "저장 공간",
            "저장용량",
            "storage & cache",
            "storage and cache",
            "storage usage",
            "storage"
        )

        /** 1단계에서 절대 누르면 안 되는 문구 (삭제·초기화·강제 중지 등) */
        private val STORAGE_FORBIDDEN = listOf(
            "삭제", "지우기", "비우기", "초기화", "제거", "강제",
            "clear", "delete", "uninstall", "reset", "erase", "force"
        )

        /** 2단계: 저장공간 화면에서 누를 수 있는 '캐시 삭제' 문구 (공백 제거·소문자 기준) */
        private val CLEAR_CACHE_ALLOWED = listOf(
            "캐시삭제",
            "캐시지우기",
            "캐시비우기",
            "clearcache"
        )

        /**
         * 2단계 블랙리스트 (공백 제거·소문자 기준).
         * 이 중 하나라도 포함된 문구는 화이트리스트에 걸려도 절대 클릭하지 않는다.
         * 예: '데이터 삭제', '저장공간 삭제', '저장공간 지우기', 'Clear storage', 'Clear data', '모두 삭제', '앱 데이터'
         */
        private val CLEAR_CACHE_BLACKLIST = listOf(
            "데이터", "data", "저장공간", "저장용량", "storage",
            "모두", "전체", "초기화", "reset", "factory", "uninstall",
            "remove", "delete", "제거", "기본값", "앱삭제"
        )

        @Volatile
        var instance: CleanerAccessibilityService? = null
            private set

        /** 접근성 서비스가 켜져 있는지 확인한다. */
        fun isEnabled(context: Context): Boolean {
            if (instance != null) return true
            val expected = ComponentName(context, CleanerAccessibilityService::class.java)
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            val splitter = TextUtils.SimpleStringSplitter(':')
            splitter.setString(enabled)
            while (splitter.hasNext()) {
                val component = ComponentName.unflattenFromString(splitter.next())
                if (component == expected) return true
            }
            return false
        }

        /** 저장공간 메뉴(1단계)로 인정할 문구인지 */
        fun isStorageLabel(normalized: String): Boolean {
            if (normalized.isEmpty() || normalized.length > MAX_LABEL_LENGTH) return false
            for (bad in STORAGE_FORBIDDEN) {
                if (normalized.contains(bad)) return false
            }
            return STORAGE_LABELS.any { normalized == it || normalized.contains(it) }
        }

        /** 캐시 삭제 버튼(2단계)로 인정할 문구인지 — 블랙리스트가 화이트리스트보다 우선한다. */
        fun isClearCacheLabel(normalized: String): Boolean {
            if (normalized.isEmpty() || normalized.length > MAX_LABEL_LENGTH) return false
            val compact = normalized.replace(" ", "")
            for (bad in CLEAR_CACHE_BLACKLIST) {
                if (compact.contains(bad)) return false
            }
            return CLEAR_CACHE_ALLOWED.any { compact.contains(it) }
        }

        /** 공백·대소문자를 정리한다. */
        fun normalizeLabel(raw: CharSequence?): String {
            if (raw == null) return ""
            return raw.toString()
                .replace('\u00A0', ' ')
                .trim()
                .replace(Regex("\\s+"), " ")
                .lowercase()
        }
    }

    private enum class Step { NONE, WAIT_DETAIL, WAIT_STORAGE, POST_CLICK }

    private class Match(
        val labelNode: AccessibilityNodeInfo,
        val clickTarget: AccessibilityNodeInfo?,
        val enabled: Boolean
    )

    private val handler = Handler(Looper.getMainLooper())

    private var step: Step = Step.NONE
    private var activeIndex: Int = -1
    private var launchedAt: Long = 0L
    private var didScroll: Boolean = false
    private var clearClickCount: Int = 0
    private var evaluatePending: Boolean = false
    private var finishing: Boolean = false
    private var backStepsLeft: Int = 0
    private var backOutThen: (() -> Unit)? = null

    private val evaluateRunnable = Runnable {
        evaluatePending = false
        evaluate()
    }

    private val backStepRunnable = Runnable {
        doBackStep()
    }

    private val watchdogRunnable = Runnable {
        val s = CleanQueue.snapshot()
        if (s.status == CleanQueue.Status.RUNNING && !s.awaitingLaunch &&
            s.index == activeIndex && !finishing
        ) {
            // 앱당 제한 시간 초과 → 설정 화면에서 안전하게 빠져나와 다음 앱으로 넘어간다
            finishAfterBack(CleanQueue.Outcome.TIMEOUT)
        }
    }

    // ---------------------------------------------------------------------
    // 서비스 생명주기
    // ---------------------------------------------------------------------

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        CleanQueue.addListener(this)
        onQueueChanged(CleanQueue.snapshot())
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val s = CleanQueue.snapshot()
        if (s.status != CleanQueue.Status.RUNNING) return
        val pkg = event.packageName?.toString() ?: return

        if (pkg in SETTINGS_PACKAGES) {
            if (s.awaitingLaunch || s.index != activeIndex) return
            val delay = if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                260L
            } else {
                EVAL_DEBOUNCE_MS
            }
            scheduleEvaluate(delay)
            return
        }

        if (pkg == packageName && event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            // 정리 도중 사용자가 설정 화면에서 직접 뒤로 나와 우리 앱으로 돌아온 경우 → 중단
            if (!s.awaitingLaunch && !finishing && s.index == activeIndex &&
                SystemClock.uptimeMillis() - launchedAt > RETURN_GUARD_MS
            ) {
                CleanQueue.stop()
            }
        }
    }

    override fun onInterrupt() {
        // no-op
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) instance = null
        CleanQueue.removeListener(this)
        resetInternal()
        if (CleanQueue.snapshot().status == CleanQueue.Status.RUNNING) {
            CleanQueue.stop()
        }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        CleanQueue.removeListener(this)
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    // ---------------------------------------------------------------------
    // 큐 상태 변화
    // ---------------------------------------------------------------------

    override fun onQueueChanged(snapshot: CleanQueue.Snapshot) {
        if (snapshot.status != CleanQueue.Status.RUNNING) {
            resetInternal()
            return
        }
        if (snapshot.awaitingLaunch) {
            // MainActivity 가 다음 앱의 '앱 정보' 화면을 여는 차례 → 조용히 기다린다
            cancelPendingEvaluate()
            handler.removeCallbacks(watchdogRunnable)
            step = Step.NONE
            didScroll = false
            clearClickCount = 0
            backOutThen = null
            backStepsLeft = 0
            handler.removeCallbacks(backStepRunnable)
            return
        }
        if (snapshot.index != activeIndex || step == Step.NONE) {
            beginApp(snapshot.index)
        }
    }

    private fun beginApp(index: Int) {
        activeIndex = index
        step = Step.WAIT_DETAIL
        didScroll = false
        clearClickCount = 0
        finishing = false
        launchedAt = SystemClock.uptimeMillis()
        cancelPendingEvaluate()
        handler.removeCallbacks(watchdogRunnable)
        handler.removeCallbacks(backStepRunnable)
        backOutThen = null
        backStepsLeft = 0
        handler.postDelayed(watchdogRunnable, PER_APP_TIMEOUT_MS)
        scheduleEvaluate(AFTER_LAUNCH_MS)
    }

    private fun resetInternal() {
        cancelPendingEvaluate()
        handler.removeCallbacks(watchdogRunnable)
        handler.removeCallbacks(backStepRunnable)
        backOutThen = null
        backStepsLeft = 0
        step = Step.NONE
        activeIndex = -1
        didScroll = false
        clearClickCount = 0
        finishing = false
    }

    // ---------------------------------------------------------------------
    // 화면 평가(상태 기계)
    // ---------------------------------------------------------------------

    private fun scheduleEvaluate(delayMs: Long) {
        if (evaluatePending) return
        evaluatePending = true
        handler.postDelayed(evaluateRunnable, delayMs)
    }

    private fun cancelPendingEvaluate() {
        handler.removeCallbacks(evaluateRunnable)
        evaluatePending = false
    }

    private fun evaluate() {
        val s = CleanQueue.snapshot()
        if (s.status != CleanQueue.Status.RUNNING || s.awaitingLaunch || s.index != activeIndex) return
        if (finishing || step == Step.NONE) return

        val root: AccessibilityNodeInfo? = try {
            rootInActiveWindow
        } catch (_: Exception) {
            null
        }
        if (root == null) {
            scheduleEvaluate(RETRY_INTERVAL_MS)
            return
        }
        val rootPkg = root.packageName?.toString() ?: ""
        if (rootPkg !in SETTINGS_PACKAGES) {
            // 아직 설정 화면이 표시되지 않음 → 잠시 후 재시도 (앱 타임아웃이 상한)
            scheduleEvaluate(RETRY_INTERVAL_MS)
            return
        }

        when (step) {
            Step.WAIT_DETAIL -> handleDetailStep(root)
            Step.WAIT_STORAGE -> handleStorageStep(root)
            Step.POST_CLICK -> handlePostClick(root)
            Step.NONE -> { }
        }
    }

    /** 1단계: 앱 정보 화면에서 '저장공간' 메뉴를 찾아 누른다. */
    private fun handleDetailStep(root: AccessibilityNodeInfo) {
        val match = findStorageRow(root)
        if (match == null) {
            if (!didScroll) {
                didScroll = true
                if (scrollForward(root)) {
                    scheduleEvaluate(AFTER_SCROLL_MS)
                    return
                }
            }
            scheduleEvaluate(RETRY_INTERVAL_MS)
            return
        }
        if (!match.enabled) {
            if (!didScroll && scrollForward(root)) {
                didScroll = true
                scheduleEvaluate(AFTER_SCROLL_MS)
                return
            }
            scheduleEvaluate(RETRY_INTERVAL_MS)
            return
        }
        if (clickMatch(match)) {
            step = Step.WAIT_STORAGE
            scheduleEvaluate(AFTER_STORAGE_CLICK_MS)
        } else {
            scheduleEvaluate(RETRY_INTERVAL_MS)
        }
    }

    /** 2단계: 저장공간 화면에서 '캐시 삭제' 버튼만 누른다. */
    private fun handleStorageStep(root: AccessibilityNodeInfo) {
        val match = findClearCacheMatch(root)
        if (match == null) {
            // 저장공간 화면이 아직 안 떴거나 버튼이 아직 안 보임 → 잠시 후 재시도
            // (제한 시간이 지나면 watchdog 이 설정 화면을 빠져나오게 한다)
            scheduleEvaluate(RETRY_INTERVAL_MS)
            return
        }
        if (!match.enabled) {
            // 캐시가 이미 비어 있어 버튼이 비활성 → 다음 앱으로
            finishAfterBack(CleanQueue.Outcome.ALREADY_EMPTY)
            return
        }
        clearClickCount++
        if (clickMatch(match)) {
            step = Step.POST_CLICK
            scheduleEvaluate(AFTER_CLEAR_CLICK_MS)
        } else {
            if (clearClickCount >= MAX_CLEAR_CLICKS) {
                finishAfterBack(CleanQueue.Outcome.NOT_FOUND)
            } else {
                scheduleEvaluate(RETRY_INTERVAL_MS)
            }
        }
    }

    /** '캐시 삭제' 클릭 직후: 버튼이 비활성화됐는지 확인하고 다음 앱으로 넘어간다. */
    private fun handlePostClick(root: AccessibilityNodeInfo) {
        val match = findClearCacheMatch(root)
        if (match == null || !match.enabled) {
            // 클릭 직후 버튼이 비활성화됨 → 정리 완료
            finishAfterBack(CleanQueue.Outcome.CLEARED)
            return
        }
        // 아직 활성 상태면 한 번 더 시도한다
        if (clearClickCount < MAX_CLEAR_CLICKS) {
            clearClickCount++
            if (clickMatch(match)) {
                scheduleEvaluate(AFTER_CLEAR_CLICK_MS)
                return
            }
        }
        // 두 번 눌렀는데도 활성 상태 → 버튼은 눌렀으므로 정리됨으로 처리하고 넘어간다
        finishAfterBack(CleanQueue.Outcome.CLEARED)
    }

    /** 뒤로가기로 설정 화면을 빠져나온 뒤 현재 앱 처리를 완료한다. */
    private fun finishAfterBack(outcome: CleanQueue.Outcome) {
        if (finishing) return
        val s = CleanQueue.snapshot()
        if (s.status != CleanQueue.Status.RUNNING || s.awaitingLaunch || s.index != activeIndex) return
        finishing = true
        cancelPendingEvaluate()
        handler.removeCallbacks(watchdogRunnable)
        step = Step.NONE
        backOutOfSettings(MAX_BACK_STEPS) {
            finishing = false
            CleanQueue.completeCurrent(outcome)
        }
    }

    private fun backOutOfSettings(maxSteps: Int, then: () -> Unit) {
        backStepsLeft = maxSteps
        backOutThen = then
        doBackStep()
    }

    private fun doBackStep() {
        if (backStepsLeft <= 0) {
            finishBackOut()
            return
        }
        val rootPkg: String? = try {
            rootInActiveWindow?.packageName?.toString()
        } catch (_: Exception) {
            null
        }
        if (rootPkg != null && rootPkg in SETTINGS_PACKAGES) {
            backStepsLeft--
            performGlobalAction(GLOBAL_ACTION_BACK)
            handler.postDelayed(backStepRunnable, BACK_INTERVAL_MS)
        } else {
            // 이미 설정 화면이 아니면(메인 화면 등) 남은 뒤로가기는 하지 않는다
            finishBackOut()
        }
    }

    private fun finishBackOut() {
        backStepsLeft = 0
        val cb = backOutThen
        backOutThen = null
        if (cb != null) cb()
    }

    // ---------------------------------------------------------------------
    // 화면 노드 탐색
    // ---------------------------------------------------------------------

    private fun walkTree(root: AccessibilityNodeInfo, visit: (AccessibilityNodeInfo) -> Boolean) {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < MAX_NODES) {
            val node = queue.removeFirst()
            visited++
            val stop = try {
                visit(node)
            } catch (_: Exception) {
                false
            }
            if (stop) return
            val count = try {
                node.childCount
            } catch (_: Exception) {
                0
            }
            for (i in 0 until count) {
                val child: AccessibilityNodeInfo? = try {
                    node.getChild(i)
                } catch (_: Exception) {
                    null
                }
                if (child != null) queue.add(child)
            }
        }
    }

    private fun labelOf(node: AccessibilityNodeInfo): String? {
        val text = try {
            node.text?.toString()?.trim()
        } catch (_: Exception) {
            null
        }
        if (!text.isNullOrEmpty()) return text
        val desc = try {
            node.contentDescription?.toString()?.trim()
        } catch (_: Exception) {
            null
        }
        if (!desc.isNullOrEmpty()) return desc
        return null
    }

    /** 노드 자신 또는 클릭 가능한 조상(최대 5단계 위)을 찾는다. */
    private fun clickableTarget(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var cur: AccessibilityNodeInfo? = node
        var depth = 0
        while (cur != null && depth <= 5) {
            val clickable = try {
                cur.isClickable
            } catch (_: Exception) {
                false
            }
            if (clickable) return cur
            cur = try {
                cur.parent
            } catch (_: Exception) {
                null
            }
            depth++
        }
        return null
    }

    private fun isEnabledNode(node: AccessibilityNodeInfo): Boolean {
        return try {
            node.isEnabled
        } catch (_: Exception) {
            false
        }
    }

    /** 앱 정보 화면에서 '저장공간' 메뉴를 찾는다. 점수가 가장 높은(활성 + 클릭 가능 + 정확 일치) 항목을 고른다. */
    private fun findStorageRow(root: AccessibilityNodeInfo): Match? {
        var best: Match? = null
        var bestScore = 0
        walkTree(root) { node ->
            val label = labelOf(node)
            if (label != null) {
                val t = normalizeLabel(label)
                if (isStorageLabel(t)) {
                    val target = clickableTarget(node)
                    val enabled = isEnabledNode(node) && (target != null && isEnabledNode(target))
                    val exact = STORAGE_LABELS.any { t == it }
                    val score = when {
                        enabled && target != null && exact -> 6
                        enabled && target != null -> 5
                        target != null && exact -> 4
                        target != null -> 3
                        enabled && exact -> 2
                        enabled -> 1
                        else -> 0
                    }
                    if (score > bestScore) {
                        bestScore = score
                        best = Match(node, target, enabled)
                    }
                }
            }
            false
        }
        return best
    }

    /** 저장공간 화면에서 활성화된 '캐시 삭제' 버튼을 찾는다. */
    private fun findClearCacheMatch(root: AccessibilityNodeInfo): Match? {
        var best: Match? = null
        var bestScore = 0
        walkTree(root) { node ->
            val label = labelOf(node)
            if (label != null) {
                val t = normalizeLabel(label)
                if (isClearCacheLabel(t)) {
                    val target = clickableTarget(node)
                    val enabled = isEnabledNode(node) && (target != null && isEnabledNode(target))
                    val score = when {
                        enabled && target != null -> 4
                        enabled -> 3
                        target != null -> 2
                        else -> 1
                    }
                    if (score > bestScore) {
                        bestScore = score
                        best = Match(node, target, enabled)
                    }
                }
            }
            false
        }
        return best
    }

    private fun clickMatch(match: Match): Boolean {
        val target = match.clickTarget
        if (target != null && isEnabledNode(target)) {
            if (performClickAction(target)) return true
        }
        if (isEnabledNode(match.labelNode)) {
            if (performClickAction(match.labelNode)) return true
        }
        return false
    }

    private fun performClickAction(node: AccessibilityNodeInfo): Boolean {
        return try {
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        } catch (_: Exception) {
            false
        }
    }

    /** 스크롤 가능한 노드 하나를 아래로 한 번 스크롤한다. */
    private fun scrollForward(root: AccessibilityNodeInfo): Boolean {
        var scrolled = false
        walkTree(root) { node ->
            if (scrolled) {
                true
            } else {
                val scrollable = try {
                    node.isScrollable
                } catch (_: Exception) {
                    false
                }
                if (scrollable) {
                    val ok = try {
                        node.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                    } catch (_: Exception) {
                        false
                    }
                    if (ok) scrolled = true
                }
                scrolled
            }
        }
        return scrolled
    }
}
