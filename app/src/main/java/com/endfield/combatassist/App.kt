package com.endfield.combatassist

import android.app.Application
import com.endfield.combatassist.data.ConfigRepository
import com.endfield.combatassist.data.ModelCatalogRepository
import com.endfield.combatassist.observability.AppLogger
import com.topjohnwu.superuser.Shell

/**
 * Lightweight manual dependency container avoiding heavy DI framework overhead.
 */
class AppContainer(app: Application) {
    val configRepository: ConfigRepository = ConfigRepository(app)
    val modelCatalogRepository: ModelCatalogRepository = ModelCatalogRepository(app, configRepository)
}

class App : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        AppLogger.init(this)
        Shell.enableVerboseLogging = BuildConfig.DEBUG
        Shell.setDefaultBuilder(
            Shell.Builder.create()
                .setTimeout(10),
        )
        container = AppContainer(this)
    }
}
