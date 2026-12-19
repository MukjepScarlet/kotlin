// TARGET_BACKEND: JVM
// LANGUAGE: +WhenGuards

// CHECK_BYTECODE_TEXT
// 3 INVOKEDYNAMIC typeSwitch
// 0 INSTANCEOF

fun loopJumps(values: List<Any>): String {
    val sb = StringBuilder()
    for (v in values) {
        when (v) {
            is String if v == "skip" -> continue
            is String if v == "stop" -> break
            is String -> sb.append(v)
            is Int if v < 0 -> break
            is Int -> sb.append(v)
            else -> sb.append("?")
        }
    }
    return sb.toString()
}

fun labeled(values: List<Any>): String {
    val sb = StringBuilder()
    outer@ for (v in values) {
        for (unused in 0..1) {
            when (v) {
                is String if v == "break" -> break@outer
                is String -> sb.append(v)
                else -> sb.append("?")
            }
        }
    }
    return sb.toString()
}

fun early(x: Any): String {
    when (x) {
        is String if x.isEmpty() -> return "empty"
        is String -> return "str:$x"
        is Int if x > 0 -> return "pos"
        else -> return "else"
    }
}

fun box(): String {
    if (loopJumps(listOf("a", "skip", "b", 1, "stop", "c")) != "ab1") return "loop1"
    if (loopJumps(listOf("a", -1, "b")) != "a") return "loop2"
    if (loopJumps(listOf(0, "z")) != "0z") return "loop3"
    if (loopJumps(listOf(1.0, "ok")) != "?ok") return "loop4"
    if (labeled(listOf("a", "b", "break", "c")) != "aabb") return "labeled ${labeled(listOf("a", "b", "break", "c"))}"
    if (early("") != "empty") return "early empty"
    if (early("ab") != "str:ab") return "early str"
    if (early(2) != "pos") return "early pos"
    if (early(0) != "else") return "early zero"
    if (early(1.0) != "else") return "early double"
    return "OK"
}
