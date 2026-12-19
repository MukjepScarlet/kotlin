// TARGET_BACKEND: JVM
// LANGUAGE: +WhenGuards

// CHECK_BYTECODE_TEXT
// 2 INVOKEDYNAMIC typeSwitch
// 0 INSTANCEOF

fun test(a: Any, b: Any): String = when (a) {
    is String if a.isNotEmpty() -> when (b) {
        is Int if b > 0 -> "pos"
        is Int -> "int"
        is String if b.isNotEmpty() -> "ss"
        else -> "inner"
    }
    is Int if a == 0 -> "zero"
    else -> "outer"
}

fun box(): String {
    if (test("a", 1) != "pos") return "pos"
    if (test("a", 0) != "int") return "int"
    if (test("a", -1) != "int") return "neg"
    if (test("a", "b") != "ss") return "ss"
    if (test("a", "") != "inner") return "inner-empty"
    if (test("", 1) != "outer") return "empty-a"
    if (test(0, "x") != "zero") return "zero"
    if (test(1, "x") != "outer") return "nonzero"
    if (test(1.0, 1) != "outer") return "double"
    return "OK"
}
