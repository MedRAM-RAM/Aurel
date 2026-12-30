package com.medram.aurelserver.model

import com.medram.aurelserver.services.Ports
import java.io.Serializable

/**
 * Metadata definition specifying runtime requirements, ports, directories,
 * and lifecycle contracts for a managed media service.
 */
class ServiceManifest(
    val id: String,
    val displayName: String,
    val category: String,
    val version: String,
    val description: String,
    private val usualPort: Int,
    val healthCheckPath: String,
    val webUiPath: String,
    val installDir: String,
    val executableOrDllPath: String,
    val configDir: String,
    val dataDir: String,
    val logDir: String,
    val runtimeDependency: String,
    val isCore: Boolean,
    val storageRequiredMb: Long,
    val minAndroidSdk: Int
) : Serializable {

    /** The port it answers on now: the usual one, unless that was taken or the user chose another. */
    val defaultPort: Int get() = Ports.of(if (displayName == "qBittorrent") Ports.QBITTORRENT else id, usualPort)

    val webPath: String get() = webUiPath

    val localUrl: String get() = "http://127.0.0.1:$defaultPort$webUiPath"

    val healthUrl: String get() = "http://127.0.0.1:$defaultPort$healthCheckPath"
}
