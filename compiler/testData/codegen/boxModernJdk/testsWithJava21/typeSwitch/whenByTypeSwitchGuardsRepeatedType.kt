// TARGET_BACKEND: JVM
// LANGUAGE: +WhenGuards

// CHECK_BYTECODE_TEXT
// 1 INVOKEDYNAMIC typeSwitch
// 0 INSTANCEOF
// 4 java.lang.String.class
// 1 java.lang.Integer.class

fun test(x: Any): String = when (x) {
    is String if x.startsWith("a") -> "A"
    is String if x.startsWith("b") -> "B"
    is String if x.startsWith("c") -> "C"
    is String -> "S"
    is Int -> "I"
    else -> "E"
}

fun box(): String {
    if (test("a") != "A") return "a"
    if (test("animal") != "A") return "animal"
    if (test("b") != "B") return "b"
    if (test("c") != "C") return "c"
    if (test("d") != "S") return "d"
    if (test("") != "S") return "empty"
    if (test(1) != "I") return "int"
    if (test(1.0) != "E") return "double"
    return "OK"
}
