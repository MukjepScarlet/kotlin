class Z{

    fun a(s: Int) {}

    fun b() {
        val cr = (Z::a)
        cr(Z(), 1)
    }
}

// `invoke` of the callable reference class has the erased signature, there's no bridge calling a specialized `invoke` (KT-25157)
// 0 invoke \(LZ;I\)V
// 1 public final invoke\(Ljava/lang/Object;Ljava/lang/Object;\)Ljava/lang/Object;
