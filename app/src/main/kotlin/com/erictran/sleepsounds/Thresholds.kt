package com.erictran.sleepsounds

/** FAINT_SNORE is too weak to count on its own but is taken as snoring next to clear snores. */
enum class Kind {
    NONE, TALK, LAUGH, COUGH, SNORE, FAINT_SNORE;

    val isSnore get() = this == SNORE || this == FAINT_SNORE
}

/** Turns the classifier's scores for one window into a decision. */
object Thresholds {
    // Tuned on one real night (2 October 2026). Talking is deliberately easy to trigger: a clip
    // too many can be marked as not real, a missed one is gone.
    private const val TALK = 0.5f
    private const val LAUGH = 0.1f
    private const val SNORE = 0.3f
    private const val FAINT_SNORE = 0.1f

    // Chosen from sample recordings only; at bedroom distance quiet coughs often score as speech.
    private const val COUGH = 0.5f

    fun kindOf(talk: Float, laugh: Float, snore: Float, cough: Float): Kind = when {
        snore >= SNORE -> Kind.SNORE
        cough >= COUGH -> Kind.COUGH
        laugh >= LAUGH -> Kind.LAUGH
        talk >= TALK -> Kind.TALK
        snore >= FAINT_SNORE -> Kind.FAINT_SNORE
        else -> Kind.NONE
    }
}
