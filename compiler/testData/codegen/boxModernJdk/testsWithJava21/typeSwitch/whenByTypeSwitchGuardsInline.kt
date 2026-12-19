// TARGET_BACKEND: JVM
// LANGUAGE: +WhenGuards

// CHECK_BYTECODE_TEXT
// 2 INVOKEDYNAMIC typeSwitch
// 0 INSTANCEOF

inline fun classify(x: Any): String = when (x) {
    is String if x.length > 2 -> "long"
    is String -> "str"
    is Int if x < 0 -> "neg"
    is Int -> "int"
    else -> "other"
}

// Non-inline so the guarded when is inlined once, into this function, rather than at every call.
private fun check(x: Any, expected: String): String? {
    val actual = classify(x)
    return if (actual == expected) null else "$x -> $actual"
}

fun box(): String {
    check("abcd", "long")?.let { return it }
    check("ab", "str")?.let { return it }
    check("", "str")?.let { return it }
    check(-1, "neg")?.let { return it }
    check(2, "int")?.let { return it }
    check(0, "int")?.let { return it }
    check(1.0, "other")?.let { return it }
    return "OK"
}
