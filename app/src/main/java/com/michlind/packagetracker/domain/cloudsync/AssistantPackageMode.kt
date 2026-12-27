package com.michlind.packagetracker.domain.cloudsync

/**
 * The one choice the owner makes for "Add and update packages". It is only a
 * way of showing and setting the three stored values (add packages, update
 * tracking, ask before adding); what is stored, and what the assistant reads,
 * stays those three.
 */
enum class AssistantPackageMode {
    /** Neither adding nor updating. */
    OFF,
    /** Both; a new package waits for approval, an update applies at once. */
    ASK_FIRST,
    /** Both, at once. */
    AUTOMATIC,
    /**
     * Only one of the two is on: a state the three choices cannot express
     * (set by an older version). It is shown as it is and nothing is changed
     * until the owner picks a choice.
     */
    CUSTOM;

    /** The values this choice stores, or null for [CUSTOM], which cannot be chosen. */
    fun stored(): Stored? = when (this) {
        OFF -> Stored(canAdd = false, canUpdate = false, askBeforeAdding = false)
        ASK_FIRST -> Stored(canAdd = true, canUpdate = true, askBeforeAdding = true)
        AUTOMATIC -> Stored(canAdd = true, canUpdate = true, askBeforeAdding = false)
        CUSTOM -> null
    }

    data class Stored(val canAdd: Boolean, val canUpdate: Boolean, val askBeforeAdding: Boolean)

    companion object {
        fun of(canAdd: Boolean, canUpdate: Boolean, askBeforeAdding: Boolean): AssistantPackageMode = when {
            canAdd && canUpdate -> if (askBeforeAdding) ASK_FIRST else AUTOMATIC
            // With both off nothing is added, so "ask" has nothing to say.
            !canAdd && !canUpdate -> OFF
            else -> CUSTOM
        }

        fun of(abilities: Set<AssistantAbility>, askBeforeAdding: Boolean): AssistantPackageMode = of(
            AssistantAbility.ADD_PACKAGE in abilities, AssistantAbility.UPDATE_TRACKING in abilities, askBeforeAdding
        )
    }
}
