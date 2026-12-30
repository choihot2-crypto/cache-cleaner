package com.modeline.cachecleaner

import java.util.concurrent.CopyOnWriteArrayList

/**
 * 원탭 캐시 정리 작업 큐(싱글톤).
 *
 * - [MainActivity] 가 큐를 시작하고, 앱 하나가 끝날 때마다 다음 앱의 '앱 정보' 화면을 연다.
 * - [CleanerAccessibilityService] 가 큐를 보고 설정 화면에서 '저장공간' → '캐시 삭제' 를 누른다.
 * - 진행 상황은 [Listener] 로 구독하며, 화면과 서비스가 같은 상태를 공유한다.
 *
 * 모든 호출은 메인 스레드에서 이루어진다.
 */
object CleanQueue {

    enum class Status { IDLE, RUNNING, FINISHED, STOPPED }

    /** 앱 하나에 대한 처리 결과 */
    enum class Outcome {
        /** 캐시 삭제 버튼을 눌러 정리됨 */
        CLEARED,
        /** 캐시 삭제 버튼이 비활성 상태 → 이미 비어 있음 */
        ALREADY_EMPTY,
        /** 저장공간/캐시 삭제 버튼을 찾지 못함 */
        NOT_FOUND,
        /** 앱당 제한 시간(약 4.8초) 안에 끝내지 못함 */
        TIMEOUT,
        /** 화면을 열지 못했거나 중단됨 */
        ABORTED
    }

    data class Item(val packageName: String, val label: String, val cacheBytes: Long)

    data class Result(
        val packageName: String,
        val label: String,
        val beforeBytes: Long,
        val outcome: Outcome
    )

    data class Snapshot(
        val status: Status,
        val items: List<Item>,
        val index: Int,
        val awaitingLaunch: Boolean,
        val results: List<Result>
    ) {
        val total: Int get() = items.size
        val currentItem: Item? get() = items.getOrNull(index)
        val clearedCount: Int get() = results.count { it.outcome == Outcome.CLEARED }
        val alreadyEmptyCount: Int get() = results.count { it.outcome == Outcome.ALREADY_EMPTY }
        val skippedCount: Int get() = results.count {
            it.outcome == Outcome.NOT_FOUND || it.outcome == Outcome.TIMEOUT || it.outcome == Outcome.ABORTED
        }
    }

    fun interface Listener {
        fun onQueueChanged(snapshot: Snapshot)
    }

    private val listeners = CopyOnWriteArrayList<Listener>()

    private var status: Status = Status.IDLE
    private var items: List<Item> = emptyList()
    private var index: Int = -1
    private var awaitingLaunch: Boolean = false
    private var results: List<Result> = emptyList()

    @Synchronized
    fun snapshot(): Snapshot = Snapshot(status, items, index, awaitingLaunch, results)

    /** 새 정리 작업을 시작한다. 이미 진행 중이면 false. */
    @Synchronized
    fun start(newItems: List<Item>): Boolean {
        if (newItems.isEmpty()) return false
        if (status == Status.RUNNING) return false
        items = newItems.toList()
        index = 0
        awaitingLaunch = true
        results = emptyList()
        status = Status.RUNNING
        notifyChanged()
        return true
    }

    /** 다음 앱의 '앱 정보' 화면을 열어도 되는 상태인지 */
    @Synchronized
    fun canLaunch(): Boolean =
        status == Status.RUNNING && awaitingLaunch && index in items.indices

    @Synchronized
    fun currentItem(): Item? =
        if (status == Status.RUNNING && index in items.indices) items[index] else null

    /** [MainActivity] 가 현재 앱의 '앱 정보' 화면을 열기 직전에 호출한다. */
    @Synchronized
    fun markLaunched(): Boolean {
        if (status != Status.RUNNING || !awaitingLaunch) return false
        awaitingLaunch = false
        notifyChanged()
        return true
    }

    /** 현재 앱 처리를 마치고 다음 앱으로 넘어간다. */
    @Synchronized
    fun completeCurrent(outcome: Outcome) {
        if (status != Status.RUNNING) return
        val cur = items.getOrNull(index) ?: return
        results = results + Result(cur.packageName, cur.label, cur.cacheBytes, outcome)
        if (index + 1 < items.size) {
            index += 1
            awaitingLaunch = true
        } else {
            awaitingLaunch = false
            status = Status.FINISHED
        }
        notifyChanged()
    }

    /** 사용자가 중지했거나, 정리 도중 사용자가 앱으로 돌아온 경우 */
    @Synchronized
    fun stop() {
        if (status != Status.RUNNING) return
        awaitingLaunch = false
        status = Status.STOPPED
        notifyChanged()
    }

    /** 끝난 작업의 결과를 UI 가 가져간다. (상태는 IDLE 로 되돌아간다) */
    @Synchronized
    fun consumeResult(): Snapshot? {
        if (status != Status.FINISHED && status != Status.STOPPED) return null
        val snap = Snapshot(status, items, index, false, results)
        status = Status.IDLE
        awaitingLaunch = false
        items = emptyList()
        index = -1
        results = emptyList()
        notifyChanged()
        return snap
    }

    fun addListener(listener: Listener) {
        if (!listeners.contains(listener)) listeners.add(listener)
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    private fun notifyChanged() {
        val snap = Snapshot(status, items, index, awaitingLaunch, results)
        for (listener in listeners) {
            try {
                listener.onQueueChanged(snap)
            } catch (_: Exception) {
                // 리스너 하나의 오류가 큐 전체를 막지 않게 한다
            }
        }
    }
}
