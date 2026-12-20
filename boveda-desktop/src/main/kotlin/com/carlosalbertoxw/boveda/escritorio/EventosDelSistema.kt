package com.carlosalbertoxw.boveda.escritorio

import java.awt.Desktop
import java.awt.desktop.ScreenSleepEvent
import java.awt.desktop.ScreenSleepListener
import java.awt.desktop.SystemSleepEvent
import java.awt.desktop.SystemSleepListener
import java.awt.desktop.UserSessionEvent
import java.awt.desktop.UserSessionListener

/**
 * Los avisos del sistema operativo que importan a la boveda: que el equipo se
 * va a suspender, que se apaga la pantalla o que se bloquea la sesion.
 *
 * Es el equivalente de que Android mande la app a segundo plano al apagar la
 * pantalla. En escritorio no hay una API comun a los tres sistemas: AWT expone
 * estos eventos solo donde el sistema los da (en macOS, los tres). Donde no,
 * queda el cierre por inactividad, que mide tambien con el reloj de pared y
 * por eso cuenta el tiempo que el equipo estuvo suspendido.
 */
object EventosDelSistema {

    /** Llama a [accion] al suspender, al apagar la pantalla o al bloquear la sesion. */
    fun alSuspenderOBloquear(accion: () -> Unit) {
        val escritorio = runCatching {
            if (Desktop.isDesktopSupported()) Desktop.getDesktop() else null
        }.getOrNull() ?: return

        if (escritorio.isSupported(Desktop.Action.APP_EVENT_SYSTEM_SLEEP)) {
            escritorio.addAppEventListener(object : SystemSleepListener {
                override fun systemAboutToSleep(e: SystemSleepEvent) = accion()
                override fun systemAwoke(e: SystemSleepEvent) = Unit
            })
        }
        if (escritorio.isSupported(Desktop.Action.APP_EVENT_SCREEN_SLEEP)) {
            escritorio.addAppEventListener(object : ScreenSleepListener {
                override fun screenAboutToSleep(e: ScreenSleepEvent) = accion()
                override fun screenAwoke(e: ScreenSleepEvent) = Unit
            })
        }
        if (escritorio.isSupported(Desktop.Action.APP_EVENT_USER_SESSION)) {
            escritorio.addAppEventListener(object : UserSessionListener {
                override fun userSessionDeactivated(e: UserSessionEvent) = accion()
                override fun userSessionActivated(e: UserSessionEvent) = Unit
            })
        }
    }
}
