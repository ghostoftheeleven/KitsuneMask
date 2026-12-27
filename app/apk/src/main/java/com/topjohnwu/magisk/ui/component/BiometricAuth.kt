package com.topjohnwu.magisk.ui.component

import com.topjohnwu.magisk.core.model.SuAuthMode

/** One action per prompt. All calls and prompt callbacks run on the UI thread. */
class BiometricAuth internal constructor(
    private val currentMode: () -> SuAuthMode,
    private val prompt: (SuAuthMode, (Boolean) -> Unit) -> Unit,
) : ((() -> Unit) -> Unit) {
    private var pending: Any? = null

    override fun invoke(action: () -> Unit) = request(null, action)

    fun changeMode(target: SuAuthMode, action: () -> Unit) = request(target, action)

    fun cancel() {
        pending = null
    }

    private fun request(target: SuAuthMode?, action: () -> Unit) {
        if (pending != null) return
        val initial = currentMode()
        if (initial == target || target == SuAuthMode.UNAVAILABLE) return
        // Changing the mode must satisfy the old policy and prove the new one works.
        val checks = listOfNotNull(initial, target).filter { it != SuAuthMode.DISABLED }

        fun next(index: Int) {
            if (index == checks.size) {
                action()
                return
            }
            val ticket = Any()
            pending = ticket
            prompt(checks[index]) { success ->
                if (pending === ticket) {
                    pending = null
                    if (success && initial != SuAuthMode.UNAVAILABLE && currentMode() == initial) {
                        next(index + 1)
                    }
                }
            }
        }
        next(0)
    }
}
