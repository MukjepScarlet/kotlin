// TARGET_BACKEND: JVM
// LANGUAGE: +WhenGuards

// CHECK_BYTECODE_TEXT
// 2 INVOKEDYNAMIC typeSwitch
// 1 INSTANCEOF
// The extra instanceof comes from the inlined stdlib `any` in the lambda guard, not from the type tests.

private val log = StringBuilder()

private fun guard(name: String, value: Boolean): Boolean {
    log.append(name)
    return value
}

fun test(x: Any): String = when (x) {
    is String if guard("S", x.startsWith("a")) -> "A"
    is CharSequence if guard("C", x.length < 5) -> "B"
    is String -> "STR"
    is Int if guard("I", x > 0) -> "POS"
    is Int -> "INT"
    else -> "E"
}

fun box(): String {
    log.clear()
    if (test("abc") != "A" || log.toString() != "S") return "abc:$log"

    log.clear()
    if (test("zzzz") != "B" || log.toString() != "SC") return "zzzz:$log"

    log.clear()
    if (test("zzzzz") != "STR" || log.toString() != "SC") return "zzzzz:$log"

    log.clear()
    if (test(StringBuilder("zz")) != "B" || log.toString() != "C") return "sb:$log"

    log.clear()
    if (test(StringBuilder("zzzzz")) != "E" || log.toString() != "C") return "sb-long:$log"

    log.clear()
    if (test(1) != "POS" || log.toString() != "I") return "pos:$log"

    log.clear()
    if (test(0) != "INT" || log.toString() != "I") return "zero:$log"

    log.clear()
    if (test(-3) != "INT" || log.toString() != "I") return "neg:$log"

    log.clear()
    if (test(1.5) != "E" || log.toString() != "") return "double:$log"

    // A capturing lambda in the guard is evaluated only after the type matches.
    log.clear()
    val withLambda = when ("ba" as Any) {
        is String if "ba".toList().any { log.append(it); it == 'a' } -> "yes"
        is Int -> "int"
        else -> "no"
    }
    if (withLambda != "yes" || log.toString() != "ba") return "lambda:$withLambda:$log"

    return "OK"
}
