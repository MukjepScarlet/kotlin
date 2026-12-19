// TARGET_BACKEND: JVM
// LANGUAGE: +WhenGuards
// WITH_COROUTINES
import helpers.*
import kotlin.coroutines.*
import kotlin.coroutines.intrinsics.*

// CHECK_BYTECODE_TEXT
// 1 INVOKEDYNAMIC typeSwitch

private var log = ""

private suspend fun suspendHere() = suspendCoroutineUninterceptedOrReturn<Unit> { continuation ->
    continuation.resume(Unit)
    COROUTINE_SUSPENDED
}

private suspend fun passes(name: String, value: Boolean): Boolean {
    log += name
    suspendHere()
    return value
}

private suspend fun classify(x: Any): String = when (x) {
    is String if passes("S", x.length == 1) -> "one"
    is CharSequence if passes("C", x.length < 10) -> "cs"
    is String -> "str"
    else -> "other"
}

private fun builder(c: suspend () -> Unit) {
    c.startCoroutine(EmptyContinuation)
}

private fun check(x: Any, expected: String, expectedLog: String): String? {
    log = ""
    var result = ""
    builder { result = classify(x) }
    if (result != expected || log != expectedLog) return "$x -> $result log=$log"
    return null
}

fun box(): String {
    check("a", "one", "S")?.let { return it }
    check("zz", "cs", "SC")?.let { return it }
    check("0123456789", "str", "SC")?.let { return it }
    check(StringBuilder("ab"), "cs", "C")?.let { return it }
    check(StringBuilder("0123456789"), "other", "C")?.let { return it }
    check(1, "other", "")?.let { return it }
    return "OK"
}
