package com.mdkdw1.splayer.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 실시간 스트리밍 WSOLA(Waveform Similarity Overlap-Add) 타임 스트레처.
 *
 * 외부 브라우저/앱(크롬, 유튜브, OTT 등)이 1.25x ~ 4.0x 로 영상을 빠르게 재생할 때
 * AudioPlaybackCapture 로 들어오는 모노 PCM(FloatArray)을 전체 녹음을 기다리지 않고
 * 수십 ms 청크 단위로 즉시 늘려, **피치(음높이)는 유지한 채 말 속도만 1.0x 로** 되돌린다.
 *
 * 동작
 * - `speed <= 1.02f` : 바이패스. 입력 배열을 그대로 반환(버퍼링/복사 없음).
 * - `speed > 1.02f`  : 출력 길이 = 입력 길이 x speed (1.0x 타임라인).
 *   예) 2.0x 에서 입력 100ms → 출력 약 200ms, 4.0x 에서는 약 400ms.
 *
 * 구현 개요
 * - 30ms Hann 윈도우, 50% 겹침(synthesis hop = window/2) → COLA 조건으로 진폭 보존.
 * - analysis hop = synthesis hop / speed (배속이 클수록 입력을 덜 소비 → 출력이 길어짐).
 * - 매 프레임 직전 프레임의 자연 연속 구간(natural continuation)과 가장 닮은 위치를
 *   +/-10ms 범위에서 정규화 상호상관으로 찾아(WSOLA) 위상이 끊기지 않게 이어 붙인다.
 * - 고배속(2.5x ~ 4.0x): analysis hop 이 synthesis hop 의 1/4 까지 줄어도
 *   분석/합성 hop 이 최소 1 샘플 이상이 되도록 보장하고, 후보 탐색 범위를
 *   hop 이하로 제한해 고배속에서도 위상 추적이 안정적으로 유지된다.
 *   (v0.8.2 이전에는 MAX_SPEED=2.0f 로 조용히 클램프되어 3x/4x 선택 시 2x 만 적용되었다.)
 * - 입력 버퍼는 프레임 처리 후 즉시 소비한 만큼 잘라내어 메모리가 무한히 커지지 않는다.
 * - 상태를 외부 스레드와 공유하지 않도록 모든 공개 메서드를 동기화한다.
 *
 * Android 의존성이 없는 순수 Kotlin → JVM 단위 테스트 가능.
 */
class TimeStretcher {

    companion object {
        /** 이 속도 이하는 변환하지 않고 바이패스한다. */
        const val BYPASS_THRESHOLD = 1.02f
        const val MIN_SPEED = 1.0f
        const val MAX_SPEED = 4.0f

        /** WSOLA 윈도우 길이(ms). 50% 겹침. */
        private const val WINDOW_MS = 30
        /** 상관관계 탐색 반경(ms). 지연·연산량과 음질의 균형. */
        private const val SEARCH_MS = 10
        /** 상관관계 계산 시 샘플 스트라이드(연산량 절감). */
        private const val CORR_STRIDE = 2

        private val EMPTY = FloatArray(0)
    }

    @Volatile
    private var speed: Float = 1.0f

    // 설정 (sampleRate 별 1회 계산)
    private var configuredRate: Int = 0
    private var windowSize: Int = 0
    private var hop: Int = 0
    private var searchRadius: Int = 0
    private var window: FloatArray = EMPTY
    private var scratch: FloatArray = EMPTY

    // 입력 버퍼: inBuf[0] 이 절대 인덱스 inBasePos 에 해당한다.
    private var inBuf: FloatArray = EMPTY
    private var inLen: Int = 0
    private var inBasePos: Long = 0L

    // WSOLA 진행 상태
    private var frameIndex: Int = 0
    private var idealPos: Double = 0.0
    private var prevFrameStart: Long = 0L
    private var overlapTail: FloatArray = EMPTY

    // 출력 누적 버퍼
    private var outBuf: FloatArray = EMPTY
    private var outLen: Int = 0

    val currentSpeed: Float get() = speed
    val isBypass: Boolean get() = speed <= BYPASS_THRESHOLD

    private val availEnd: Long get() = inBasePos + inLen

    /**
     * 속도 설정. 같으면 무시하고, 바뀌면 진행 중 버퍼를 비우고 새 속도로 다시 시작한다.
     */
    @Synchronized
    fun setSpeed(newSpeed: Float) {
        val v = newSpeed.coerceIn(MIN_SPEED, MAX_SPEED)
        if (abs(v - speed) < 0.0001f) return
        speed = v
        clearStreamingState()
    }

    /** 진행 중인 스트림 상태를 초기화한다(설정은 유지). */
    @Synchronized
    fun reset() {
        clearStreamingState()
    }

    /**
     * 입력 청크를 넣고, 지금까지 만들어진 출력 청크를 돌려준다.
     * 아직 다음 프레임을 만들 만큼 입력이 모이지 않았으면 빈 배열을 반환한다(입력은 내부에 보관).
     */
    @Synchronized
    fun process(input: FloatArray, sampleRate: Int): FloatArray {
        if (input.isEmpty()) return input
        if (isBypass) return input

        configure(sampleRate)
        appendInput(input)
        outLen = 0
        processFrames()
        compactInput()

        if (outLen == 0) return EMPTY
        return outBuf.copyOf(outLen)
    }

    /**
     * 스트림 종료 시 남은 꼬리(마지막 윈도우의 페이드아웃 구간)를 내보내고 상태를 초기화한다.
     * 실시간 스트림에서는 보통 호출하지 않지만, 테스트/재생 종료 정산에 사용한다.
     */
    @Synchronized
    fun flush(): FloatArray {
        if (isBypass || configuredRate == 0) return EMPTY
        // 이미 process() 마다 처리 가능한 프레임은 모두 소진했으므로 남은 것은 페이드아웃 꼬리뿐이다.
        val tail = if (frameIndex > 0 && hop > 0) overlapTail.copyOf() else EMPTY
        clearStreamingState()
        return tail
    }

    private fun clearStreamingState() {
        inBuf = EMPTY
        inLen = 0
        inBasePos = 0L
        frameIndex = 0
        idealPos = 0.0
        prevFrameStart = 0L
        overlapTail = if (hop > 0) FloatArray(hop) else EMPTY
        outBuf = EMPTY
        outLen = 0
    }

    private fun configure(sampleRate: Int) {
        val rate = sampleRate.coerceAtLeast(8000)
        if (rate == configuredRate && windowSize > 0) return
        configuredRate = rate
        val w = ((rate.toLong() * WINDOW_MS) / 1000L).toInt().let { if (it % 2 != 0) it + 1 else it }
        windowSize = w.coerceAtLeast(64)
        hop = windowSize / 2
        searchRadius = ((rate.toLong() * SEARCH_MS) / 1000L).toInt()
            .coerceAtLeast(8)
            .coerceAtMost(hop)
        window = FloatArray(windowSize) { i ->
            // 주기 Hann: w[n] + w[n + hop] == 1 (50% 겹침 COLA)
            (0.5 * (1.0 - cos(2.0 * PI * i / windowSize))).toFloat()
        }
        scratch = FloatArray(windowSize)
        clearStreamingState()
    }

    private fun appendInput(input: FloatArray) {
        val needed = inLen + input.size
        if (inBuf.size < needed) {
            var cap = if (inBuf.isEmpty()) 1024 else inBuf.size
            while (cap < needed) cap *= 2
            inBuf = inBuf.copyOf(cap)
        }
        System.arraycopy(input, 0, inBuf, inLen, input.size)
        inLen += input.size
    }

    private fun processFrames() {
        // 고배속에서 analysis hop 이 1 샘플 미만으로 떨어지지 않게 보장(무한 루프/제자리 프레임 방지).
        val ha = (hop.toDouble() / speed.toDouble()).coerceAtLeast(1.0)
        while (true) {
            val chosen: Long
            if (frameIndex == 0) {
                if (availEnd < windowSize) break
                chosen = 0L
            } else {
                val center = idealPos.roundToInt().toLong()
                val naturalStart = prevFrameStart + hop
                val lo = maxOf(inBasePos, center - searchRadius)
                val hi = maxOf(lo, center + searchRadius)
                val needEnd = maxOf(hi + windowSize, naturalStart + hop)
                if (availEnd < needEnd) break
                chosen = findBestFrame(lo, hi, naturalStart)
            }
            emitFrame(chosen)
            prevFrameStart = chosen
            frameIndex++
            idealPos += ha
        }
    }

    /**
     * [lo, hi] 범위의 후보 시작점 중 naturalStart 구간(prev + hop)과 가장 비슷한
     * 파형을 정규화 상호상관으로 고른다.
     */
    private fun findBestFrame(lo: Long, hi: Long, naturalStart: Long): Long {
        val matchLen = hop
        val refBase = (naturalStart - inBasePos).toInt()

        var refEnergy = 0.0
        var i = 0
        while (i < matchLen) {
            val v = inBuf[refBase + i].toDouble()
            refEnergy += v * v
            i += CORR_STRIDE
        }

        // 기준 구간이 사실상 무음이면 상관관계가 무의미하므로 탐색 범위 가운데를 쓴다.
        if (refEnergy < 1e-9) {
            return ((lo + hi) / 2L).coerceIn(lo, hi)
        }

        var bestStart = lo
        var bestScore = -Double.MAX_VALUE
        var cand = lo
        while (cand <= hi) {
            val cBase = (cand - inBasePos).toInt()
            var dot = 0.0
            var energy = 0.0
            var j = 0
            while (j < matchLen) {
                val a = inBuf[cBase + j].toDouble()
                val b = inBuf[refBase + j].toDouble()
                dot += a * b
                energy += a * a
                j += CORR_STRIDE
            }
            val score = if (energy < 1e-12) 0.0 else dot / sqrt(energy * refEnergy)
            if (score > bestScore) {
                bestScore = score
                bestStart = cand
            }
            cand++
        }
        return bestStart
    }

    private fun emitFrame(startAbs: Long) {
        val base = (startAbs - inBasePos).toInt()
        var i = 0
        while (i < windowSize) {
            scratch[i] = inBuf[base + i] * window[i]
            i++
        }

        ensureOutCapacity(outLen + hop)
        i = 0
        while (i < hop) {
            outBuf[outLen + i] = scratch[i] + overlapTail[i]
            i++
        }
        outLen += hop
        i = 0
        while (i < hop) {
            overlapTail[i] = scratch[hop + i]
            i++
        }
    }

    private fun ensureOutCapacity(needed: Int) {
        if (outBuf.size >= needed) return
        var cap = if (outBuf.isEmpty()) 1024 else outBuf.size
        while (cap < needed) cap *= 2
        outBuf = outBuf.copyOf(cap)
    }

    /**
     * 다음 프레임부터 다시 읽을 수 없는 과거 입력을 잘라낸다.
     * (다음 후보 시작 하한과 natural continuation 중 더 앞선 지점을 보존)
     */
    private fun compactInput() {
        val nextCenter = idealPos.roundToInt().toLong()
        val nextNatural = prevFrameStart + hop
        // 다음 프레임의 후보 하한(nextCenter - searchRadius)과 자연 연속 구간을 모두 보존한다.
        val keepFrom = maxOf(inBasePos, minOf(nextCenter - searchRadius, nextNatural))
        val drop = (keepFrom - inBasePos).toInt()
        if (drop > 0 && drop <= inLen) {
            val remain = inLen - drop
            if (remain > 0) System.arraycopy(inBuf, drop, inBuf, 0, remain)
            inLen = remain
            inBasePos += drop
        }
        // 오래 쌓인 큰 배열은 축소해 메모리를 묶어 둔다.
        if (inBuf.size > 65536 && inLen * 4 < inBuf.size) {
            inBuf = inBuf.copyOf(maxOf(8192, inLen * 2))
        }
    }
}
