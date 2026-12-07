// CHECK_BYTECODE_TEXT
// 0 get\(

// KT-84115: an unbound property reference invoked directly is inlined.

class C(val x: String)

fun box(): String = C::x.get(C("OK"))
