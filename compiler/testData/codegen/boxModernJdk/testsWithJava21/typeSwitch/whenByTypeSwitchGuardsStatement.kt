// TARGET_BACKEND: JVM
// LANGUAGE: +WhenGuards

// CHECK_BYTECODE_TEXT
// 4 INVOKEDYNAMIC typeSwitch
// 0 INSTANCEOF

fun expression(x: Any): String = when (x) {
    is String if x.length > 2 -> "long"
    is String -> "str"
    is Int if x > 0 -> "pos"
    is Int -> "int"
    else -> "else"
}

fun statement(x: Any): String {
    val sb = StringBuilder()
    when (x) {
        is String if x.length > 2 -> sb.append("long")
        is String -> sb.append("str")
        is Int if x > 0 -> sb.append("pos")
        is Int -> sb.append("int")
        else -> sb.append("else")
    }
    return sb.toString()
}

fun noElse(x: Any): String {
    val sb = StringBuilder()
    when (x) {
        is String if x.isNotEmpty() -> sb.append("S")
        is Int if x > 0 -> sb.append("P")
        is Int -> sb.append("I")
    }
    return sb.toString()
}

fun id(s: String) = s

fun asArgument(x: Any): String = id(
    when (x) {
        is String if x.length > 1 -> "long"
        is String -> "short"
        else -> "other"
    }
)

fun box(): String {
    for (f in listOf(::expression, ::statement)) {
        if (f("abcd") != "long") return "long ${f("abcd")}"
        if (f("ab") != "str") return "str"
        if (f("") != "str") return "empty"
        if (f(2) != "pos") return "pos"
        if (f(0) != "int") return "int"
        if (f(-1) != "int") return "neg"
        if (f(1.0) != "else") return "else"
    }
    if (noElse("a") != "S") return "noElse S"
    if (noElse("") != "") return "noElse empty"
    if (noElse(1) != "P") return "noElse P"
    if (noElse(0) != "I") return "noElse I"
    if (noElse(1.0) != "") return "noElse else"
    if (asArgument("abcd") != "long") return "arg long"
    if (asArgument("a") != "short") return "arg short"
    if (asArgument(1) != "other") return "arg other"
    return "OK"
}
