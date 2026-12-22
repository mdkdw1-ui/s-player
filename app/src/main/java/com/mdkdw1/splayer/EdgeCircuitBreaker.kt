package com.mdkdw1.splayer

/**
 * v0.9.9: Microsoft Edge 번역 서킷 브레이커 — TexTraCircuitBreaker 와 같은 패턴.
 *
 * 429/5xx/타임아웃/네트워크 오류가 연속(기본 2회)되면 180~300초(기본 240초) 쿨다운 동안
 * Edge 호출을 아예 건너뛰고 곧바로 GoogleTranslator 로 직행한다.
 * 순수 Kotlin(시계 주입 가능) — JVM 단위 테스트로 검증한다.
 */
class EdgeCircuitBreaker(
    private val failureThreshold: Int = EdgeTranslationPolicy.FAILURE_THRESHOLD,
    private val cooldownMs: Long = EdgeTranslationPolicy.DEFAULT_COOLDOWN_MS,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private var consecutiveFailures = 0
    private var openUntilMs = 0L
    private var trips = 0

    /** 지금 쿨다운(서킷 OPEN) 중인지. true 면 Edge 호출을 건너뛰고 Google 로 직행한다. */
    @Synchronized
    fun isOpen(): Boolean = clock() < openUntilMs

    /**
     * 실패 하나를 기록한다.
     * @return 이번 실패로 쿨다운이 시작됐으면 true (호출부에서 1회 로그를 남기는 용도).
     */
    @Synchronized
    fun onFailure(): Boolean {
        val now = clock()
        if (now < openUntilMs) return false
        consecutiveFailures++
        if (consecutiveFailures >= failureThreshold.coerceAtLeast(1)) {
            consecutiveFailures = 0
            openUntilMs = now + cooldownMs.coerceAtLeast(0L)
            trips++
            return true
        }
        return false
    }

    /** 번역이 끝까지 성공하면 연속 실패 횟수를 초기화한다. */
    @Synchronized
    fun onSuccess() {
        consecutiveFailures = 0
        openUntilMs = 0L
    }

    /** 남은 쿨다운 시간(ms). OPEN 이 아니면 0. */
    @Synchronized
    fun remainingCooldownMs(): Long = (openUntilMs - clock()).coerceAtLeast(0L)

    @Synchronized
    fun consecutiveFailures(): Int = consecutiveFailures

    /** 지금까지 쿨다운이 시작된 횟수. */
    @Synchronized
    fun tripCount(): Int = trips

    @Synchronized
    fun reset() {
        consecutiveFailures = 0
        openUntilMs = 0L
        trips = 0
    }
}
