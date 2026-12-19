package com.panl.hook.pixel.plugin.tuner.ui

import androidx.compose.runtime.Composable

/**
 * Feature-entry model for the settings-style catalogue.
 *
 * A top-level Action can open a category screen containing its own entries;
 * adding another plugin feature means adding a FeatureEntry to the matching
 * screen. Shared list rendering keeps every screen consistent.
 */
sealed interface FeatureEntry {
    val id: String
    val title: String
    val description: String
    val iconRes: Int
    val tone: FeatureTone

    data class Toggle(
        override val id: String,
        override val title: String,
        override val description: String,
        override val iconRes: Int,
        override val tone: FeatureTone = FeatureTone.Primary,
        val checked: Boolean,
        val busy: Boolean,
        val enabled: Boolean,
        val onCheckedChange: (Boolean) -> Unit,
        val preview: (@Composable () -> Unit)? = null,
    ) : FeatureEntry

    data class Action(
        override val id: String,
        override val title: String,
        override val description: String,
        override val iconRes: Int,
        override val tone: FeatureTone = FeatureTone.Primary,
        val enabled: Boolean,
        val onClick: () -> Unit,
    ) : FeatureEntry
}

enum class FeatureTone {
    Primary,
    Secondary,
    Tertiary,
}
