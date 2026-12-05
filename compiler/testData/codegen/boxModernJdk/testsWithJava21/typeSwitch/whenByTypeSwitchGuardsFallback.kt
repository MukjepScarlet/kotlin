// TARGET_BACKEND: JVM
// LANGUAGE: +WhenGuards

// CHECK_BYTECODE_TEXT
// 0 INVOKEDYNAMIC typeSwitch

// Guards on null, `is T?`, and `else` cannot use the typeSwitch restart loop: a miss and a null subject
// produce a result that does not advance. Equality branches stay inline, as they do without guards.
// Semantics of the inline lowering must be preserved, including guard side effects.

private val log = StringBuilder()

private fun effect(name: String, value: Boolean): Boolean {
    log.append(name)
    return value
}

fun nullGuard(x: Any?): String = when (x) {
    null if effect("N", true) -> "NULL"
    is String if effect("S", x.isNotEmpty()) -> "S"
    is Int -> "I"
    else -> "E"
}

fun nullableTypeGuard(x: Any?): String = when (x) {
    is String? if effect("G", x == null || x.length > 1) -> "Y"
    is Int -> "I"
    else -> "E"
}

fun elseGuard(x: Any): String = when (x) {
    is String if x.isNotEmpty() -> "S"
    is Int -> "I"
    else if effect("E", true) -> "ELSE"
    else -> "OTHER"
}

fun nullGuardFails(x: Any?): String = when (x) {
    null if effect("N", false) -> "NULL"
    is String -> "S"
    is Int -> "I"
    else -> "E"
}

fun nullableTypeGuardFailsOnNull(x: Any?): String = when (x) {
    is String? if effect("G", x != null && x.length > 1) -> "Y"
    is Int -> "I"
    else -> "E"
}

fun elseGuardFails(x: Any): String = when (x) {
    is String if x.isNotEmpty() -> "S"
    else if effect("E", false) -> "ELSE"
    else -> "OTHER"
}

fun equalityBranch(x: Any): String = when (x) {
    is String if x.isNotEmpty() -> "S"
    1 -> "ONE"
    is Int -> "I"
    else -> "E"
}

fun box(): String {
    log.clear()
    if (nullGuard(null) != "NULL" || log.toString() != "N") return "null:$log"
    log.clear()
    if (nullGuard("a") != "S" || log.toString() != "S") return "null-str:$log"
    log.clear()
    if (nullGuard("") != "E" || log.toString() != "S") return "null-empty:$log"
    log.clear()
    if (nullGuard(1) != "I" || log.toString() != "") return "null-int:$log"

    log.clear()
    if (nullableTypeGuard(null) != "Y" || log.toString() != "G") return "T? null:$log"
    log.clear()
    if (nullableTypeGuard("a") != "E" || log.toString() != "G") return "T? a:$log"
    log.clear()
    if (nullableTypeGuard("ab") != "Y" || log.toString() != "G") return "T? ab:$log"
    log.clear()
    if (nullableTypeGuard(1) != "I" || log.toString() != "") return "T? int:$log"

    log.clear()
    if (elseGuard("") != "ELSE" || log.toString() != "E") return "else empty:$log"
    log.clear()
    if (elseGuard("a") != "S" || log.toString() != "") return "else str:$log"
    log.clear()
    if (elseGuard(1) != "I" || log.toString() != "") return "else int:$log"
    log.clear()
    if (elseGuard(1.0) != "ELSE" || log.toString() != "E") return "else double:$log"

    log.clear()
    if (nullGuardFails(null) != "E" || log.toString() != "N") return "null-fail:$log"
    log.clear()
    if (nullGuardFails("a") != "S" || log.toString() != "") return "null-fail-str:$log"

    log.clear()
    if (nullableTypeGuardFailsOnNull(null) != "E" || log.toString() != "G") return "T?-fail-null:$log"
    log.clear()
    if (nullableTypeGuardFailsOnNull("ab") != "Y" || log.toString() != "G") return "T?-fail-ab:$log"
    log.clear()
    if (nullableTypeGuardFailsOnNull("a") != "E" || log.toString() != "G") return "T?-fail-a:$log"
    log.clear()
    if (nullableTypeGuardFailsOnNull(1) != "I" || log.toString() != "") return "T?-fail-int:$log"

    log.clear()
    if (elseGuardFails("") != "OTHER" || log.toString() != "E") return "else-fail-empty:$log"
    log.clear()
    if (elseGuardFails("a") != "S" || log.toString() != "") return "else-fail-str:$log"
    log.clear()
    if (elseGuardFails(1) != "OTHER" || log.toString() != "E") return "else-fail-int:$log"

    if (equalityBranch("a") != "S") return "eq str"
    if (equalityBranch("") != "E") return "eq empty"
    if (equalityBranch(1) != "ONE") return "eq one"
    if (equalityBranch(2) != "I") return "eq int"
    if (equalityBranch(1.0) != "E") return "eq else"
    return "OK"
}
