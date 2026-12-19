package com.rauf.gloryv2

// Placeholder engine key. CI overwrites this file with the real masked seed
// from the RGX_SEED_B64 repository secret before building the APK.
internal object BuildSeed {
    val masked: ByteArray = ByteArray(32) { 0x5C.toByte() }
}
