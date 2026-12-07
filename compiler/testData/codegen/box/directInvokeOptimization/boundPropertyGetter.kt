// CHECK_BYTECODE_TEXT
// 0 get\(

// KT-84115: a directly invoked property getter is inlined.

class C(val x: String)

fun box(): String = C("OK")::x.get()
