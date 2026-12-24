package dev.codesurgen.ruta

// Popup test script (ClusterLab): timing, labels that fit the display fields, frames of the navigation steps.

fun main() {
    val steps = ClusterLab.STEPS
    check(ClusterLab.durationMs == steps.sumOf { it.seconds } * 1000L && ClusterLab.durationMs in 60_000..200_000) { "duration ${ClusterLab.durationMs}" }
    check(ClusterLab.indexAt(-1) == null && ClusterLab.indexAt(0) == 0 && ClusterLab.indexAt(ClusterLab.durationMs) == null)
    check(ClusterLab.indexAt(steps[0].seconds * 1000L - 1) == 0 && ClusterLab.indexAt(steps[0].seconds * 1000L) == 1)
    check(ClusterLab.indexAt(ClusterLab.durationMs - 1) == steps.lastIndex)
    check(ClusterLab.intoStep(steps[0].seconds * 1000L + 250) == 250L)
    for ((index, step) in steps.withIndex()) {
        check(step.seconds in 2..12) { "step $index lasts ${step.seconds} s" }
        step.caller?.let { check(it.length <= 14 && IcbtText.sanitize(it, "_") == it) { "caller '$it' does not fit" } }
        step.song?.let { check(it.title.length <= 14 && it.artist.length <= 14) { "song text of step $index does not fit" } }
        // Caller text only in states where the cluster takes it, plus the one "ended" banner experiment.
        check(step.caller == null || step.call.showsCaller || step.call == TcuCallState.ENDED) { "step $index sends a caller in ${step.call}" }
        step.caller2?.let { second -> check(step.caller!!.length <= 7 && second.length <= 7) { "two-part caller of step $index" } }
        check(ClusterLab.describe(index).startsWith("Popup test ${index + 1}/${steps.size}: "))
    }
    check(TcuCallState.values().all { state -> steps.any { it.call == state } }) { "every call state is shown" }
    check(VoiceAssistState.values().all { state -> steps.any { it.voice == state } }) { "every voice state is shown" }

    check(ClusterLab.navFrame(steps[0], 10, 30) == null)
    val exit = ClusterLab.navFrame(steps.first { it.navExit == 2 }, 10, 30)!!.encode()
    check(exit[4] == NavTurn.ROUNDABOUT_LEFT.toByte() && exit[11] == 2.toByte() && exit[12] == 0.toByte()) { "exit frame ${exit.hex()}" }
    val limit = ClusterLab.navFrame(steps.first { it.navLimit == 40 }, 10, 30)!!.encode()
    check(limit[4] == NavTurn.STRAIGHT.toByte() && limit[11] == 0.toByte() && limit[12] == 40.toByte()) { "limit frame ${limit.hex()}" }
    // Normal frames keep both bytes at 0.
    check(NavFrame(true, NavTurn.LEFT, 100, NavTurn.STRAIGHT, 10, 30, 1000, 5, "X").encode().let { it[11] == 0.toByte() && it[12] == 0.toByte() })
    println("ClusterLabTest: all checks passed")
}
