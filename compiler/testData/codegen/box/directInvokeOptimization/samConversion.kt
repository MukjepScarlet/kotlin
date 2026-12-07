// CHECK_BYTECODE_TEXT
// 0 INVOKEINTERFACE
// 0 INVOKEDYNAMIC

// KT-84115: a directly invoked SAM is inlined, so the call is neither an
// interface call nor an invokedynamic. FunInterface1.invoke remains as a
// declaration only.

fun interface FunInterface1 {
    operator fun invoke(): String
}

fun interface FunInterface2 {
    fun sam(): String
}

fun box(): String {
    return FunInterface1 { "O" }() + FunInterface2 { "K" }.sam()
}