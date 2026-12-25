package com.oplus.melody.common.widget

import com.coui.appcompat.preference.COUIPreferenceCategory

/**
 * The Melody-branded category the applier prefers (`MelodyCOUIPreferenceCategory`, M4.3b prereq).
 * Same reflection surface as the COUI stand-in; only the class name matters.
 */
@Suppress("unused")
open class MelodyCOUIPreferenceCategory : COUIPreferenceCategory() {
    fun onAttached() = Unit
}
