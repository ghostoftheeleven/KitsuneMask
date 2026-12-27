package com.topjohnwu.magisk.core.model

// Keep the values shared by Magisk's boolean setting and Kitsune's three-way selector.
enum class SuAuthMode(val value: Int) {
    DISABLED(0),
    SYSTEM(1),
    BIOMETRIC(2),
    UNAVAILABLE(-1);

    companion object {
        fun fromStored(value: Int): SuAuthMode =
            entries.firstOrNull { it.value == value } ?: UNAVAILABLE
    }
}
