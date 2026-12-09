package com.termux.app

import android.app.Application
import android.content.Context
import com.termux.BuildConfig
import com.termux.shared.errors.Error
import com.termux.shared.logger.Logger
import com.termux.shared.termux.TermuxBootstrap
import com.termux.shared.termux.TermuxConstants
import com.termux.shared.termux.crash.TermuxCrashUtils
import com.termux.shared.termux.file.TermuxFileUtils
import com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences
import com.termux.shared.termux.settings.properties.TermuxAppSharedProperties
import com.termux.shared.termux.shell.TermuxShellManager
import com.termux.shared.termux.shell.am.TermuxAmSocketServer
import com.termux.shared.termux.shell.command.environment.TermuxShellEnvironment
import com.termux.shared.termux.theme.TermuxThemeUtils

open class TermuxApplication : Application() {

    override fun onCreate() {
        super.onCreate()

        val context: Context = applicationContext

        // Crash handler and log config
        TermuxCrashUtils.setDefaultCrashHandler(this)
        setLogConfig(context)

        Logger.logDebug("Starting Application")

        TermuxBootstrap.setTermuxPackageManagerAndVariant(BuildConfig.TERMUX_PACKAGE_VARIANT)

        // App-wide properties from termux.properties, and the shell manager
        val properties = TermuxAppSharedProperties.init(context)
        TermuxShellManager.init(context)

        TermuxThemeUtils.setAppNightMode(properties.nightMode)

        // Create the termux files directory. If it cannot be reached (secondary user, external SD install),
        // the code that depends on it is skipped.
        var error: Error? = TermuxFileUtils.isTermuxFilesDirectoryAccessible(this, true, true)
        val filesAccessible = error == null
        if (filesAccessible) {
            Logger.logInfo(LOG_TAG, "Termux files directory is accessible")

            error = TermuxFileUtils.isAppsTermuxAppDirectoryAccessible(true, true)
            if (error != null) {
                Logger.logErrorExtended(LOG_TAG, "Create apps/termux-app directory failed\n$error")
                return
            }

            TermuxAmSocketServer.setupTermuxAmSocketServer(context)
        } else {
            Logger.logErrorExtended(LOG_TAG, "Termux files directory is not accessible\n$error")
        }

        // Shell environment constants and caches, after the termux-am-socket server is up
        TermuxShellEnvironment.init(this)
        if (filesAccessible) TermuxShellEnvironment.writeEnvironmentToFile(this)
    }

    companion object {
        private const val LOG_TAG = "TermuxApplication"

        @JvmStatic
        fun setLogConfig(context: Context) {
            Logger.setDefaultLogTag(TermuxConstants.TERMUX_APP_NAME)

            // The saved log level becomes Logger.CURRENT_LOG_LEVEL
            val preferences = TermuxAppSharedPreferences.build(context) ?: return
            preferences.setLogLevel(null, preferences.logLevel)
        }
    }
}
