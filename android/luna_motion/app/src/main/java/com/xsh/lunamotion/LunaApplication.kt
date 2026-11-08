// Kotlin guideline compliant (android-kotlin-standard)
package com.xsh.lunamotion
import android.app.Application
import com.xsh.lunamotion.core.di.AppContainer
import com.xsh.lunamotion.core.log.CrashGuard
import com.xsh.lunamotion.core.log.L
import com.xsh.lunamotion.core.log.isDebuggable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Application subclass that owns the DI container for the process lifetime. */
class LunaApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        L.attach(this, appScope, debug = isDebuggable())
        CrashGuard(this).install()
        container = AppContainer(this, appScope)
    }
}
