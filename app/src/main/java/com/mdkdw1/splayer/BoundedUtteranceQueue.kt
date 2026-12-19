package com.mdkdw1.splayer

/**
 * 오래된 것부터 버리는(drop-oldest) 유한 발화 큐.
 *
 * 고배속(3x~4x)에서는 1.0x 로 되돌린 오디오가 초당 3~4배 쏟아져 STT 요청이 밀릴 수 있다.
 * 큐가 가득 차면 가장 오래된 발화를 버리고 새 발화를 넣으며, 소비 시점에 최대 대기 시간
 * ([LiveSttPolicy.MAX_QUEUE_AGE_MS])을 넘긴 발화는 건너뛰어 자막이 영상보다 수십 초 뒤처지지
 * 않게 한다. 단, 신선한 발화가 하나도 없으면 가장 최신 발화 하나는 처리한다.
 *
 * 순수 Kotlin (JVM 단위 테스트 가능).
 */
class BoundedUtteranceQueue<T>(
    val capacity: Int,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private data class Entry<T>(val item: T, val enqueuedAtMs: Long)

    private val items = ArrayDeque<Entry<T>>()

    /** 큐 포화로 버려진 항목 수. */
    var droppedCount: Long = 0L
        private set

    /** 소비 시점에 너무 오래되어 건너뛴 항목 수. */
    var staleDroppedCount: Long = 0L
        private set

    val size: Int
        @Synchronized get() = items.size

    /**
     * 새 발화 추가. 가득 차면 가장 오래된 항목을 버린다.
     * @return 이번 호출로 버려진 항목 수 (0 또는 1 이상)
     */
    @Synchronized
    fun offer(item: T): Int {
        var dropped = 0
        while (items.size >= capacity) {
            items.removeFirst()
            droppedCount++
            dropped++
        }
        items.addLast(Entry(item, clock()))
        return dropped
    }

    /** 가장 오래된 항목을 꺼낸다 (신선도 검사 없음). 비면 null. */
    @Synchronized
    fun poll(): T? = items.removeFirstOrNull()?.item

    /**
     * 소비할 다음 항목을 꺼낸다.
     * - [maxAgeMs] 를 넘긴 오래된 항목은 건너뛴다(staleDroppedCount 증가).
     * - 신선한 항목이 하나도 없으면 가장 최신 항목 하나를 반환한다(지연이 커도 마지막 내용은 표시).
     */
    @Synchronized
    fun takeNext(maxAgeMs: Long = LiveSttPolicy.MAX_QUEUE_AGE_MS): T? {
        if (items.isEmpty()) return null
        val now = clock()
        val hasFresh = items.any { !LiveSttPolicy.shouldDropStale(it.enqueuedAtMs, now, maxAgeMs) }
        if (!hasFresh) {
            val newest = items.last()
            staleDroppedCount += (items.size - 1).toLong()
            items.clear()
            return newest.item
        }
        while (items.isNotEmpty()) {
            val e = items.removeFirst()
            if (LiveSttPolicy.shouldDropStale(e.enqueuedAtMs, now, maxAgeMs)) {
                staleDroppedCount++
                continue
            }
            return e.item
        }
        return null
    }

    @Synchronized
    fun clear() {
        items.clear()
    }
}
