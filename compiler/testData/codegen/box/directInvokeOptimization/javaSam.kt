// CHECK_BYTECODE_TEXT
// 0 run\(

fun box(): String {
    var result = "Fail"
    Runnable { result = "OK" }.run()
    return result
}
