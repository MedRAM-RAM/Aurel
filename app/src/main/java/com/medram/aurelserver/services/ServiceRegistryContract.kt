package com.medram.aurelserver.services

import com.medram.aurelserver.model.ManagedService

/**
 * Contract governing service discovery, registration and status querying.
 */
interface ServiceRegistryContract {
    fun getService(id: String?): ManagedService?
    val allServices: List<ManagedService>
    val runningServicesCount: Int
}
