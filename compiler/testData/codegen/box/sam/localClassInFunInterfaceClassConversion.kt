// SAM_CONVERSIONS: CLASS
// KT-87650: the same mismatch reproduces for a non-suspend fun interface when SAM
// conversions are generated as classes (-Xsam-conversions=class) instead of indy.

fun interface FooBlock<A, B, C, D, E> {
    fun foo(): String
}

fun <X, Y, Z> example(value: X): String {
    val block = FooBlock<Unit, Unit, Unit, Unit, Unit> {
        class Local(val payload: X)
        val local = Local(value)
        local.payload as String
    }
    return block.foo()
}

fun box(): String = example<String, Int, Boolean>("OK")
