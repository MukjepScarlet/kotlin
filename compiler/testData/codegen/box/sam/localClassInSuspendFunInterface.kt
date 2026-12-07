// KT-87650: a local class inside a suspend fun-interface lambda must not inherit
// the SAM interface's type parameters. The interface has more type parameters than
// the enclosing function, which used to fail codegen with
// "Number of arguments should not be less than number of parameters".

import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

fun interface FooBlock<A, B, C, D, E> {
    suspend fun foo(): String
}

fun <X, Y, Z> example(value: X): FooBlock<Unit, Unit, Unit, Unit, Unit> = FooBlock {
    class Local(val payload: X)
    val local = Local(value)
    local.payload as String
}

fun box(): String {
    var result = "Fail"
    suspend {
        example<String, Int, Boolean>("OK").foo()
    }.startCoroutine(Continuation(EmptyCoroutineContext) {
        result = it.getOrThrow()
    })
    return result
}
