// Copied from jqssun/android-airplay-server (GPL-3.0), viewmodel/MainViewModel.kt.
package io.github.jqssun.airplay.viewmodel

data class AudioDebug(
    val backlogMs: Int,
    val tunedCushionMs: Int,
    val trims: Int,
    val drops: Int,
    val silences: Int,
    val underruns: Int,
    val xrun: Int,
    val decodeMeanUs: Int,
    val decodeMaxUs: Int,
    val decodeHeld: Int,
    val decodeErrors: Int,
)
