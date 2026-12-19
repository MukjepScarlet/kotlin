// TARGET_BACKEND: JVM
// LANGUAGE: +WhenGuards

// CHECK_BYTECODE_TEXT
// 1 INVOKEDYNAMIC typeSwitch
// 0 INSTANCEOF
// 2 java.lang.String.class
// 1 java.lang.CharSequence.class

// Same types are separate labels. `is CharSequence` must be tried after a failed String guard and before the
// later unguarded String branch. Merging the two String cases would skip the CharSequence guard.
fun test(x: Any): String = when (x) {
    is String if x.startsWith("a") -> "A"
    is CharSequence if x.length < 5 -> "B"
    is String -> "C"
    else -> "D"
}

fun box(): String {
    if (test("abc") != "A") return "abc"
    if (test("a") != "A") return "a"
    if (test("zzzz") != "B") return "zzzz"
    if (test("zz") != "B") return "zz"
    if (test("zzzzz") != "C") return "zzzzz"
    if (test(StringBuilder("zz")) != "B") return "sb-short"
    if (test(StringBuilder("zzzzz")) != "D") return "sb-long"
    if (test(1) != "D") return "int"
    if (test(StringBuilder()) != "B") return "sb-empty"
    return "OK"
}
