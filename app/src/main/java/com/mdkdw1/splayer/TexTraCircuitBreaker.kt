package com.mdkdw1.splayer

/**
 * v0.9.8: TexTra(NICT) 서버 장애(HTTP 5xx / 네트워크 예외)가 연속되면 일정 시간(기본 5분)
 * 호출을 건너뛰는 서킷 브레이커.
 *
 * 실기기 로그에서 토큰 발급이 매 발화마다 HTTP 503 을 돌려주는 동안
 * TexTraTranslator 가 매번 토큰 요청을 시도한 뒤에야 Google 폴백으로 넘어가
 * 번역이 690~1255ms 씩 늦어지고 있었다. 쿨다운 동안에는 TexTra 를 아예 건너뛰고
 * 곧바로 Google 번역으로 직행해 체감 지연을 줄인다.
 *
 * 순수 Kotlin(시계 주입 가능) — JVM 단위 테스트로 검증한다.
 */
class TexTraCircuitBreaker(
    private val failureThreshold: Int = DEFAULT_FAILURE_THRESHOLD,
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private var consecutiveFailures = 0
    private var openUntilMs = 0L
    private var trips = 0

    /** 지금 쿨다운(서킷 OPEN) 중인지. true 면 TexTra 호출을 건너뛰고 Google 로 직행한다. */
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

    companion object {
        /** 연속 실패가 이만큼 쌓이면 쿨다운을 시작한다(일시적 1회 장애는 허용). */
        const val DEFAULT_FAILURE_THRESHOLD = 2

        /** 쿨다운 시간: 5분. */
        const val DEFAULT_COOLDOWN_MS = 5 * 60 * 1000L

        // v0.9.8: 실시간 자막용 짧은 타임아웃(기존 connect 15s / read 30s 는 한 건이 막히면 너무 김)
        const val CONNECT_TIMEOUT_SEC = 3L
        const val READ_TIMEOUT_SEC = 4L
        const val WRITE_TIMEOUT_SEC = 3L
        const val CALL_TIMEOUT_SEC = 5L

        /** 서버 장애(5xx)로 간주할 HTTP 상태 코드인지. */
        fun isServerFailureHttp(code: Int): Boolean = code in 500..599
    }
}
