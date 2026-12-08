package com.jellyarr.app.services

import com.jellyarr.app.model.ManagedService

/**
 * Contract governing service discovery, registration and status querying.
 */
interface ServiceRegistryContract {
    fun getService(id: String?): ManagedService?
    val allServices: List<ManagedService>
    val runningServicesCount: Int
}
