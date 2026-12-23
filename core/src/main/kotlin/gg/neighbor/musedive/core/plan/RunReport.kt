// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.core.plan

/** What a plan run answers: step numbers and reason codes only, never anything read from the screen. */
data class RunReport(
    val outcome: Outcome,
    val reason: Reason,
    val failedStep: Int? = null,
    val steps: List<StepResult> = emptyList(),
) {
    enum class Outcome(val wire: String) { VERIFIED("verified"), NOT_VERIFIED("not_verified"), BLOCKED("blocked") }

    /** The iPhone's reason codes; `pointerNotConfirmed`, `captureLost` and `searchNotOpened` never occur on Android. */
    enum class Reason(val wire: String) {
        OK("ok"), POLICY("policy"), CANCELLED("cancelled"), DEADLINE("deadline"), INPUT_FAILED("inputFailed"),
        HOME_NOT_REACHED("homeNotReached"), APP_NOT_FOUND("appNotFound"), APP_NOT_OPENED("appNotOpened"),
        LABEL_NOT_FOUND("labelNotFound"), LABEL_AMBIGUOUS("labelAmbiguous"), NOT_SEEN("notSeen"),
        NO_EFFECT("noEffect"), NOTHING_CHECKED("nothingChecked"),
    }

    data class StepResult(val index: Int, val reason: Reason, val ms: Long)

    /** The error Muse gets for a run that was not verified; null for a verified one. [total] is the step count. */
    fun failureText(total: Int, stoppedByOwner: Boolean = false): String? {
        val at = failedStep?.let { " at step ${it + 1} of $total" } ?: ""
        return when {
            outcome == Outcome.VERIFIED -> null
            outcome == Outcome.BLOCKED -> "plan blocked (${reason.wire}). Nothing was done."
            reason == Reason.NOTHING_CHECKED ->
                "plan not verified (nothingChecked): every step ran ($total in all), but the last action was not checked with SEE. " +
                    "Look with phone.screen before running any of them again."
            reason == Reason.POLICY ->
                "plan stopped (policy)$at: the owner paused MuseDive or blocked an app on screen. Do not retry unless asked."
            reason == Reason.CANCELLED && stoppedByOwner ->
                "plan not verified (cancelled: stopped by the owner)$at. Do not run it again unless asked."
            else -> "plan not verified (${reason.wire})$at. The screen may have changed anyway: look with phone.screen before retrying."
        }
    }

    fun traceLine(total: Int): String =
        "plan outcome=${outcome.wire} reason=${reason.wire} step=${failedStep ?: "-"} steps=$total done=${steps.size}"
}
