// CHECK_BYTECODE_TEXT
// 0 get\(

val ok: String
    get() = "OK"

fun box(): String = ::ok.get()
