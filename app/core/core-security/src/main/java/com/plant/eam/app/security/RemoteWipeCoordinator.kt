package com.plant.eam.app.security

interface RemoteWipePort {
    fun clearEncryptedDatabase()

    fun clearFileQueue()

    fun clearDeviceCertificate()

    fun clearTokens()

    fun confirmWiped()
}

class RemoteWipeCoordinator(
    private val port: RemoteWipePort,
) {
    fun execute() {
        var failure: Exception? = null
        listOf(port::clearEncryptedDatabase, port::clearFileQueue, port::clearTokens).forEach { clear ->
            try {
                clear()
            } catch (exception: Exception) {
                val first = failure
                if (first == null) failure = exception else first.addSuppressed(exception)
            }
        }
        failure?.let { throw it }
        port.confirmWiped()
        port.clearDeviceCertificate()
    }
}
