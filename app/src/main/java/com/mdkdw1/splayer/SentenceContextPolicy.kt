package com.mdkdw1.splayer

/**
 * v0.9.6: "이어진 문장 합쳐서 번역 보정(Sentence Context)" 정책과 상태.
 *
 * 실시간 STT 는 1~2초 청킹 때문에 한 문장이 두 발화로 끊겨 어순이 어색하게 번역되는 경우가 있다.
 * - 첫 발화는 지연 없이 그대로 번역·표시한다(v0.9.4 반응성 유지).
 * - 직전 확정 발화가 문장 종결 부호로 끝나지 않은 미완결 문장이고,
 *   다음 발화가 시간 창(기본 4.5초) 안에 도착하며, 합산 길이(기본 320자) 이하이고,
 *   언어가 바뀌지 않았고, 바로 다음 sequence 이면 경계의 겹친 단어([OverlapTextDedup])를 정리한 뒤
 *   두 발화를 합친 전체 문장으로 다시 번역해 문맥이 이어지게 보정한다.
 *
 * 모든 함수는 순수 Kotlin(JVM 단위 테스트 가능)이며, [SentenceContextTracker] 가
 * generation/sequence/시간 창 상태를 스레드 안전하게 관리한다.
 */
object SentenceContextPolicy {

    /** 직전 발화 도착 후 다음 발화가 이 안에 들어오면 같은 문장으로 이어 붙인다. */
    const val DEFAULT_WINDOW_MS = 4_500L

    /** 합쳐진 문장의 최대 길이(문자 수). 넘으면 합치지 않고 각각 번역한다. */
    const val DEFAULT_MAX_COMBINED_CHARS = 320

    /** 문장 종결 부호. 이 중 하나로 끝나면 완결 문장으로 보고 다음 발화와 합치지 않는다. */
    private val SENTENCE_TERMINATORS = setOf(
        '.', '!', '?', '。', '！', '？', '…', '‥', '‼', '⁇', '⁈', '⁉'
    )

    /** 종결 부호 뒤에 붙는 닫는 따옴표/괄호. 종결 판별 전에 떼어 낸다. */
    private const val TRAILING_CLOSERS = "\"'”’»)]}）］｝」』】》〉〕］"

    /** 언어 코드 정규화(2글자 ISO, 신뢰 불가 값은 "auto"). */
    fun normalizeLanguage(language: String): String {
        val t = language.trim().lowercase()
        if (t.isEmpty() || t == "auto") return "auto"
        return SubtitleTextUtils.normalizeLang(language)
    }

    /** 공백 없이 자연스럽게 이어 붙이는 CJK 언어(일본어·중국어)인지. 한국어는 공백 언어라 제외. */
    fun isCjkLanguage(language: String): Boolean {
        val norm = normalizeLanguage(language)
        return norm == "ja" || norm == "zh" || norm == "yu"
    }

    /**
     * 문장이 종결 부호로 끝나는지 판별한다.
     * - ". ! ? 。 ！ ？ …" 등(닫는 따옴표·괄호가 뒤에 붙어도 인식: `."`, `？”`, `.)` 등)
     * - 끝에 공백만 있어도 trim 후 판별한다.
     */
    fun isSentenceComplete(text: String): Boolean {
        var s = text.trimEnd()
        while (s.isNotEmpty() && TRAILING_CLOSERS.indexOf(s.last()) >= 0) {
            s = s.dropLast(1).trimEnd()
        }
        if (s.isEmpty()) return false
        return SENTENCE_TERMINATORS.contains(s.last())
    }

    /**
     * 직전 발화와 다음 발화의 언어가 같아 보이는지.
     * "auto"/빈 값/알 수 없음은 와일드카드로 허용하고, 둘 다 알려진 코드이면 같아야 한다.
     */
    fun languagesCompatible(previous: String, next: String): Boolean {
        val a = normalizeLanguage(previous)
        val b = normalizeLanguage(next)
        if (a == "auto" || b == "auto") return true
        return a == b
    }

    /**
     * 언어 특성에 맞게 두 문장 조각을 자연스럽게 결합한다.
     * - 일본어·중국어(공백 없는 CJK): 공백 없이 붙인다.
     * - 영어·한국어 등 공백 언어: 한 칸 공백으로 잇는다.
     * - 언어를 모르면 경계 문자(가나/한자 여부)로 판단한다.
     */
    fun joinText(previous: String, next: String, language: String): String {
        val a = previous.trimEnd()
        val b = next.trimStart()
        if (a.isEmpty()) return b
        if (b.isEmpty()) return a
        val noSpace = when (normalizeLanguage(language)) {
            "ja", "zh", "yu" -> true
            "auto" -> isCjkBoundary(a.last(), b.first())
            else -> false
        }
        return if (noSpace) a + b else "$a $b"
    }

    data class MergePlan(
        /** 다음 발화에서 직전 발화와 겹친 접두사를 제거한 나머지. */
        val cleanNext: String,
        /** 합쳐진 전체 문장(원문). */
        val combinedText: String
    )

    /**
     * 경계 중복([OverlapTextDedup])을 정리한 뒤 두 발화를 하나로 합친다.
     * 합칠 내용이 없으면(빈 문자열이거나 다음 발화 전체가 중복) null.
     */
    fun planMerge(previousText: String, nextText: String, language: String): MergePlan? {
        val prev = previousText.trim()
        val next = nextText.trim()
        if (prev.isEmpty() || next.isEmpty()) return null
        val cleanNext = OverlapTextDedup.removeOverlap(prev, next).trim()
        if (cleanNext.isEmpty()) return null
        val combined = joinText(prev, cleanNext, language)
        if (combined.isEmpty()) return null
        return MergePlan(cleanNext, combined)
    }

    private fun isCjkBoundary(a: Char, b: Char): Boolean = isNoSpaceChar(a) || isNoSpaceChar(b)

    /** 가나·한자·CJK 문장부호는 공백 없이 붙는다. 한글(공백 언어)은 제외한다. */
    private fun isNoSpaceChar(c: Char): Boolean {
        val code = c.code
        return code in 0x3000..0x303F ||   // CJK 문장부호
            code in 0x3040..0x30FF ||      // 히라가나·가타카나
            code in 0x31F0..0x31FF ||      // 가타카나 확장
            code in 0x3400..0x4DBF ||      // CJK 확장 A
            code in 0x4E00..0x9FFF ||      // CJK 통합 한자
            code in 0xF900..0xFAFF         // CJK 호환 한자
    }
}

/**
 * v0.9.6 문맥 이어 번역 상태 저장소.
 *
 * 번역 루프에서 직전에 완료된 발화(미완결 문장)를 기억하고, 다음 발화가 조건을 만족하면
 * 합쳐진 문장을 돌려준다. `generation`(재활성화·시크·close)과 `sequence`(연속성·유실 방지)를
 * 함께 확인해 다른 세대나 건너뛴 발화와 잘못 합쳐지지 않게 한다.
 * 내부 상태는 lock 으로 보호되며 순수 Kotlin 이다.
 */
class SentenceContextTracker(
    private val windowMs: Long = SentenceContextPolicy.DEFAULT_WINDOW_MS,
    private val maxCombinedChars: Int = SentenceContextPolicy.DEFAULT_MAX_COMBINED_CHARS
) {

    data class Pending(
        /** 지금까지 이어진 문장 원문(아직 미완결). */
        val text: String,
        val language: String,
        /** 이 문장의 마지막 발화 sequence. */
        val seq: Long,
        val generation: Int,
        /** 마지막 발화가 도착(인식 완료)한 시각(ms). */
        val arrivedAtMs: Long,
        /** 이어진 문장의 시작 타임라인(ms) — 대본/세그먼트 병합용. */
        val startMs: Long,
        /** 마지막 발화의 끝 타임라인(ms). */
        val endMs: Long
    )

    data class Merge(
        val combinedText: String,
        val cleanNext: String,
        val startMs: Long,
        val endMs: Long,
        /** 합쳐진 직전 문장의 sequence. */
        val previousSeq: Long
    )

    private val lock = Any()
    private var pending: Pending? = null

    fun snapshot(): Pending? = synchronized(lock) { pending }

    fun clear() {
        synchronized(lock) { pending = null }
    }

    /**
     * 다음 발화를 직전 문장에 이어 붙일 수 있는지 판단하고, 가능하면 합쳐진 문장을 돌려준다.
     * 상태는 바꾸지 않는다 — 번역이 끝난 뒤 [rememberCompleted] 로 갱신한다.
     */
    @Suppress("UNUSED_PARAMETER")
    fun tryMerge(
        nextText: String,
        nextLanguage: String,
        nextSeq: Long,
        nextGeneration: Int,
        nextArrivedAtMs: Long,
        nextStartMs: Long,
        nextEndMs: Long
    ): Merge? {
        val p = synchronized(lock) { pending } ?: return null
        if (p.generation != nextGeneration) return null
        if (nextSeq != p.seq + 1L) return null
        val delta = nextArrivedAtMs - p.arrivedAtMs
        if (delta < 0L || delta > windowMs) return null
        if (SentenceContextPolicy.isSentenceComplete(p.text)) return null
        if (!SentenceContextPolicy.languagesCompatible(p.language, nextLanguage)) return null
        val plan = SentenceContextPolicy.planMerge(p.text, nextText, nextLanguage) ?: return null
        if (plan.combinedText.length > maxCombinedChars) return null
        return Merge(
            combinedText = plan.combinedText,
            cleanNext = plan.cleanNext,
            startMs = p.startMs,
            endMs = maxOf(p.endMs, nextEndMs),
            previousSeq = p.seq
        )
    }

    /**
     * 번역까지 끝난 문장을 기억한다. 완결 문장이면 기억하지 않고 비운다.
     * `text` 는 합쳐진 문장이면 합쳐진 전체 원문을 넘긴다.
     */
    fun rememberCompleted(
        text: String,
        language: String,
        seq: Long,
        generation: Int,
        arrivedAtMs: Long,
        startMs: Long,
        endMs: Long
    ) {
        val trimmed = text.trim()
        synchronized(lock) {
            // v0.9.7: 늦게 끝난 더 오래된 발화가 최신 문맥을 덮어쓰지 않게 한다.
            val current = pending
            if (current != null && current.generation == generation && seq < current.seq) return
            pending = if (trimmed.isEmpty() || SentenceContextPolicy.isSentenceComplete(trimmed)) {
                null
            } else {
                Pending(trimmed, language, seq, generation, arrivedAtMs, startMs, endMs)
            }
        }
    }
}
