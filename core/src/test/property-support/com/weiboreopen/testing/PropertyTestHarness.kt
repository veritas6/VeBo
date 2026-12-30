package com.weiboreopen.testing

import java.util.concurrent.CancellationException
import kotlin.random.Random

private const val DEFAULT_TRIALS = 250
private const val MAX_SHRINK_ATTEMPTS = 256
private const val SHRINK_STEP_DIVISOR = 2

/**
 * Deterministic, offline, zero-dependency property-based test runner with seed replay
 * (set env `VEBO_PBT_CASE_SEED`) and budget-bounded counterexample shrinking.
 */
internal fun <T> forAll(
    name: String,
    seed: Long,
    trials: Int = DEFAULT_TRIALS,
    generate: (Random) -> T,
    shrink: (T) -> Sequence<T> = { emptySequence() },
    property: (T) -> Unit,
) {
    require(trials > 0) { "trials must be positive" }
    val replaySeed = System.getenv("VEBO_PBT_CASE_SEED")?.toLongOrNull()
    val root = Random(seed)
    val count = if (replaySeed == null) trials else 1
    repeat(count) { trial ->
        val caseSeed = replaySeed ?: root.nextLong()
        val sample = generate(Random(caseSeed))
        runTrial(TrialContext(name, seed, trial, caseSeed), sample, shrink, property)
    }
}

private data class TrialContext(
    val name: String,
    val seed: Long,
    val trial: Int,
    val caseSeed: Long,
)

private fun <T> runTrial(
    ctx: TrialContext,
    sample: T,
    shrink: (T) -> Sequence<T>,
    property: (T) -> Unit,
) {
    try {
        property(sample)
    } catch (failure: Throwable) {
        if (isFatal(failure)) throw failure
        val minimal = minimize(sample, failure.signature(), shrink, property)
        throw AssertionError(
            buildString {
                appendLine("Property failed: ${ctx.name}")
                appendLine("Master seed: ${ctx.seed} | Trial: ${ctx.trial} | Case seed: ${ctx.caseSeed}")
                appendLine("Replay: VEBO_PBT_CASE_SEED=${ctx.caseSeed}")
                appendLine("Original input: $sample")
                append("Shrunk input: $minimal")
            },
            failure,
        )
    }
}

private fun isFatal(error: Throwable): Boolean =
    error is CancellationException || error is InterruptedException || error is VirtualMachineError

private data class FailureSignature(
    val type: Class<out Throwable>,
    val frames: List<StackTraceElement>,
)

// Keep the assertion's callers too, since different property sites can share an assertion helper.
private fun Throwable.signature(): FailureSignature =
    FailureSignature(
        javaClass,
        stackTrace.takeWhile { it.className != "com.weiboreopen.testing.PropertyTestHarnessKt" },
    )

private fun <T> minimize(
    initial: T,
    signature: FailureSignature,
    shrink: (T) -> Sequence<T>,
    property: (T) -> Unit,
): T {
    var current = initial
    var attempts = 0
    var improved = true
    while (improved && attempts < MAX_SHRINK_ATTEMPTS) {
        improved = false
        val iter = shrink(current).iterator()
        while (iter.hasNext() && !improved && attempts < MAX_SHRINK_ATTEMPTS) {
            val candidate = iter.next()
            attempts++
            if (candidate != current && failsWith(candidate, signature, property)) {
                current = candidate
                improved = true
            }
        }
    }
    return current
}

private fun <T> failsWith(
    candidate: T,
    signature: FailureSignature,
    property: (T) -> Unit,
): Boolean =
    try {
        property(candidate)
        false
    } catch (error: Throwable) {
        if (isFatal(error)) throw error
        signature.frames.isNotEmpty() && error.signature() == signature
    }

internal object Shrinkers {
    fun shrinkString(value: String): Sequence<String> =
        sequence {
            if (value.isEmpty()) return@sequence
            yield("")
            if (value.length > 1) {
                val half = value.length / SHRINK_STEP_DIVISOR
                yield(value.substring(0, half))
                yield(value.substring(half))
                for (i in value.indices) {
                    yield(value.removeRange(i, i + 1))
                }
            }
        }

    fun <T> shrinkList(
        value: List<T>,
        shrinkItem: (T) -> Sequence<T> = { emptySequence() },
    ): Sequence<List<T>> =
        sequence {
            if (value.isEmpty()) return@sequence
            yield(emptyList())
            if (value.size > 1) {
                val half = value.size / SHRINK_STEP_DIVISOR
                yield(value.subList(0, half))
                yield(value.subList(half, value.size))
                for (i in value.indices) {
                    yield(value.filterIndexed { index, _ -> index != i })
                }
            }
            for (i in value.indices) {
                for (smaller in shrinkItem(value[i])) {
                    val copy = value.toMutableList()
                    copy[i] = smaller
                    yield(copy)
                }
            }
        }

    fun shrinkInt(value: Int): Sequence<Int> =
        sequence {
            if (value == 0) return@sequence
            yield(0)
            if (value < 0) yield(-value)
            var next = value / SHRINK_STEP_DIVISOR
            while (next != 0 && next != value) {
                yield(next)
                next /= SHRINK_STEP_DIVISOR
            }
        }
}
