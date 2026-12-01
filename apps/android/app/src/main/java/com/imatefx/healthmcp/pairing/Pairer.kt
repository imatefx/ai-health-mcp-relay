package com.imatefx.healthmcp.pairing

/**
 * Pairs this phone with a hosted relay: redeems the code with the stable installation id, then persists the
 * returned relay URL and device token (which also turns Keep connected on) and starts the relay service.
 */
class Pairer(
    private val client: PairingClient,
    private val installationId: suspend () -> String,
    private val model: () -> String,
    private val appVersion: String,
    private val allowLocalHttp: Boolean,
    private val savePaired: suspend (relayUrl: String, deviceToken: String) -> Unit,
    private val startRelay: () -> Unit,
) {
    suspend fun pair(request: PairingRequest): RedeemResult {
        val result = client.redeem(request, installationId(), model(), appVersion, allowLocalHttp)
        if (result is RedeemResult.Success) {
            savePaired(result.relayUrl, result.deviceToken)
            startRelay()
        }
        return result
    }

    companion object {
        /** User-facing text for a failed redeem. */
        fun describe(result: RedeemResult): String = when (result) {
            is RedeemResult.Success -> "Paired with ${result.relayUrl}."
            RedeemResult.InvalidCode -> "That code is invalid, expired or already used. Create a new code and try again."
            RedeemResult.RateLimited -> "Too many attempts. Wait a minute and try again."
            is RedeemResult.NetworkError -> result.message
            is RedeemResult.ServerError -> result.message
        }
    }
}
