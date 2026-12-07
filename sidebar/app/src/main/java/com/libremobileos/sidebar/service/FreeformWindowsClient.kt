package com.libremobileos.sidebar.service

import android.os.ServiceManager
import com.libremobileos.freeform.ILMOFreeformUIService
import com.libremobileos.sidebar.utils.Logger

/**
 * Small client for the system freeform service. The sidebar runs as the system uid, which is
 * exactly what the service requires.
 */
object FreeformWindowsClient {
    private const val TAG = "FreeformWindowsClient"
    private const val SERVICE_NAME = "lmo_freeform"
    private val logger = Logger(TAG)

    private fun service(): ILMOFreeformUIService? = runCatching {
        ILMOFreeformUIService.Stub.asInterface(ServiceManager.getService(SERVICE_NAME))
    }.onFailure {
        logger.e("failed to get $SERVICE_NAME", it)
    }.getOrNull()

    fun getOpenWindowIds(): List<String> = runCatching {
        service()?.getFreeformIds() ?: emptyList()
    }.onFailure {
        logger.e("getFreeformIds failed", it)
    }.getOrDefault(emptyList())

    fun bringToFront(freeformId: String) {
        runCatching { service()?.bringFreeformToFront(freeformId) }
            .onFailure { logger.e("bringFreeformToFront failed for $freeformId", it) }
    }

    fun close(freeformId: String) {
        runCatching { service()?.removeFreeform(freeformId) }
            .onFailure { logger.e("removeFreeform failed for $freeformId", it) }
    }

    fun minimize(freeformId: String) {
        runCatching { service()?.minimizeFreeform(freeformId) }
            .onFailure { logger.e("minimizeFreeform failed for $freeformId", it) }
    }

    fun isMinimized(freeformId: String): Boolean = runCatching {
        service()?.isFreeformMinimized(freeformId) ?: false
    }.onFailure {
        logger.e("isFreeformMinimized failed for $freeformId", it)
    }.getOrDefault(false)
}
