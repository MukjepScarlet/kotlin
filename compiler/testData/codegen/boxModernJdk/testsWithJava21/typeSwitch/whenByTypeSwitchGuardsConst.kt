// TARGET_BACKEND: JVM
// LANGUAGE: +WhenGuards

// KT-78677: a constant guard must not disable typeSwitch.
// `if true` is not a guard; `if false` never matches and is dropped when the pattern is a pure type check.

// CHECK_BYTECODE_TEXT
// 5 INVOKEDYNAMIC typeSwitch
// 0 INSTANCEOF

fun constTrue(b: Any): String = when (b) {
    is String if true -> "OK"
    is Int -> "I"
    else -> "E"
}

fun constFalse(b: Any): String = when (b) {
    is String if false -> "NO"
    is Int -> "I"
    is Double -> "D"
    else -> "E"
}

fun constTrueNull(x: Any?): String = when (x) {
    null if true -> "N"
    is String -> "S"
    is Int -> "I"
    else -> "E"
}

fun constFalseThenRealGuard(x: Any): String = when (x) {
    is String if false -> "NO"
    is String if x.length > 1 -> "long"
    is String -> "str"
    else -> "E"
}

fun constTrueNullable(x: Any?): String = when (x) {
    is String? if true -> "S"
    is Int -> "I"
    else -> "E"
}

fun box(): String {
    if (constTrue("a") != "OK") return "true str"
    if (constTrue(1) != "I") return "true int"
    if (constTrue(1.0) != "E") return "true else"

    if (constFalse("a") != "E") return "false str"
    if (constFalse(1) != "I") return "false int"
    if (constFalse(1.0) != "D") return "false double"

    if (constTrueNull(null) != "N") return "null"
    if (constTrueNull("a") != "S") return "null str"
    if (constTrueNull(1) != "I") return "null int"
    if (constTrueNull(1.0) != "E") return "null else"

    if (constFalseThenRealGuard("ab") != "long") return "drop long"
    if (constFalseThenRealGuard("a") != "str") return "drop str"
    if (constFalseThenRealGuard(1) != "E") return "drop else"

    if (constTrueNullable(null) != "S") return "nullable null"
    if (constTrueNullable("a") != "S") return "nullable str"
    if (constTrueNullable(1) != "I") return "nullable int"
    if (constTrueNullable(1.0) != "E") return "nullable else"
    return "OK"
}
