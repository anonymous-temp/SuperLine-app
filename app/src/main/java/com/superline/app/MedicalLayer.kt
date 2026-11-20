package com.superline.app

import android.content.Context
import com.wangzan101.mika.MikaApp
import kotlinx.coroutines.flow.StateFlow

/** The device preference and server permission must both allow the layer. */
object MedicalLayer {
    fun isEnabled(context: Context): Boolean = observe(context).value

    fun observe(context: Context): StateFlow<Boolean> =
        (context.applicationContext as MikaApp).managedInstallation.medicalEnabled
}

/** Keep the original transcript per mode and cancel work belonging to the retired runtime. */
internal class PersonalRuntimeSlot<T : AutoCloseable>(
    private val enabled: () -> Boolean,
    private val create: (Boolean) -> T,
) {
    private var active: Pair<Boolean, T>? = null

    @Synchronized fun current(): T {
        val medical = enabled()
        active?.takeIf { it.first == medical }?.let { return it.second }
        active?.second?.close()
        return create(medical).also { active = medical to it }
    }

    @Synchronized fun retireInactive() {
        if (active?.first != enabled()) {
            active?.second?.close()
            active = null
        }
    }
}
