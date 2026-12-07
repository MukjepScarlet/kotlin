// CHECK_BYTECODE_TEXT
// 0 INVOKEINTERFACE
// 0 INVOKEDYNAMIC

fun interface Mapper {
    fun map(value: String): String
}

fun box(): String = Mapper { it + "K" }.map("O")
