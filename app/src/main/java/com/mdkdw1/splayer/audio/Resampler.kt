package com.mdkdw1.splayer.audio

/**
 * 상태를 유지하는 스트리밍 선형 보간 리샘플러.
 * 이전 구현은 청크마다 위상(소수점 위치)을 버려서 긴 오디오에서 샘플 수가 점점 어긋났다
 * (자막 타임스탬프 드리프트). 다음 출력의 소수 위치와 마지막 샘플을 청크 간에 이어 가도록 수정했다.
 */
class Resampler(private val sourceRate: Int, private val targetRate: Int) {

    private val step: Double = if (targetRate > 0) sourceRate.toDouble() / targetRate.toDouble() else 1.0
    private val EPS: Double = 1e-9
    private var prevSample: Float = 0f
    private var nextOutPos: Double = 0.0   // 현재 청크 좌표계에서 다음 출력 샘플의 위치 (0 = 청크 첫 샘플)
    private var lastChunkSize: Int = 0

    fun process(input: FloatArray): FloatArray {
        if (sourceRate == targetRate) return input
        val n = input.size
        if (n == 0) return FloatArray(0)
        val out = FloatArray(estimateOutputSize(n))
        val outCount = processInto(input, n, out)
        return if (outCount == out.size) out else out.copyOf(outCount)
    }

    /**
     * [input] 의 앞 [length] 개 샘플을 리샘플해 [out] 에 기록하고 기록한 샘플 수를 반환한다.
     * 실시간 PCM 경로에서 버퍼마다 새 배열을 할당하지 않기 위한 allocation-free 경로다.
     * [out].size 는 [estimateOutputSize] 이상이어야 한다.
     */
    fun processInto(input: FloatArray, length: Int, out: FloatArray): Int {
        val n = length.coerceAtMost(input.size)
        if (n <= 0) return 0
        if (sourceRate == targetRate) {
            val copy = n.coerceAtMost(out.size)
            System.arraycopy(input, 0, out, 0, copy)
            prevSample = input[n - 1]
            lastChunkSize = n
            return copy
        }
        var outCount = 0
        var pos = nextOutPos

        while (pos < n - EPS) {
            val i0 = kotlin.math.floor(pos).toInt()
            val frac = (pos - i0).toFloat()
            val s0 = when {
                i0 < 0 -> prevSample       // 청크 시작 바로 앞 샘플
                i0 < n -> input[i0]
                else -> break
            }
            val v: Float = if (frac <= 1e-6f) {
                s0
            } else {
                // 오른쪽 샘플이 이번 청크에 없으면 다음 청크로 계산을 미룬다.
                val i1 = i0 + 1
                if (i1 >= n) break
                val s1 = if (i1 < 0) prevSample else input[i1]
                s0 * (1f - frac) + s1 * frac
            }
            if (outCount >= out.size) {
                // 예상치를 넘으면 안전하게 중단하지만, 정상적으로는 발생하지 않는다.
                break
            }
            out[outCount++] = v
            pos += step
        }

        prevSample = input[n - 1]
        lastChunkSize = n
        nextOutPos = pos - n
        return outCount
    }

    /** [processInto] 출력 버퍼에 필요한 최소 크기(샘플 수). */
    fun estimateOutputSize(inputLength: Int): Int {
        if (sourceRate == targetRate) return inputLength.coerceAtLeast(0)
        return ((inputLength / step).toInt() + 2).coerceAtLeast(1)
    }

    /**
     * 스트림 종료 시 마지막 청크 끝에 걸려 있던 출력 샘플을 마지막 샘플 값으로 채워 내보낸다.
     * (리샘플러는 보간에 오른쪽 샘플이 필요해 청크 경계에서 출력을 한 샘플 미룬다.)
     */
    fun flush(): FloatArray {
        if (sourceRate == targetRate) return FloatArray(0)
        val n = lastChunkSize
        if (n <= 0) return FloatArray(0)
        // nextOutPos 는 다음 청크 좌표계(다음 청크 첫 샘플=0)이므로 마지막 청크 기준 위치로 되돌린다.
        var pos = n + nextOutPos
        if (pos < n - 1 - EPS || pos >= n - EPS) return FloatArray(0)
        val out = ArrayList<Float>(2)
        while (pos >= n - 1 - EPS && pos < n - EPS) {
            out.add(prevSample)
            pos += step
        }
        nextOutPos = pos - n
        return out.toFloatArray()
    }

    fun reset() {
        prevSample = 0f
        nextOutPos = 0.0
        lastChunkSize = 0
    }
}
