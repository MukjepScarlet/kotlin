// SAM_CONVERSIONS: CLASS
// CHECK_BYTECODE_TEXT
// KT-63510: one SAM conversion of a lambda is a single anonymous class.
// A second `sam$` wrapper means the lambda was lowered twice.
// 0 sam\$

fun interface Foo {
    fun foo(): String
}

fun box(): String {
    val foo = Foo { "OK" }
    return foo.foo()
}
