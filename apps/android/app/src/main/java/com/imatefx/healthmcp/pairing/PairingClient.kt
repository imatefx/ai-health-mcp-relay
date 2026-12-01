package com.imatefx.healthmcp.pairing

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Outcome of redeeming a pairing code. Messages are user-facing and never contain the token. */
sealed interface RedeemResult {
    data class Success(val deviceId: String, val deviceToken: String, val relayUrl: String) : RedeemResult {
        override fun toString(): String = "Success(deviceId=$deviceId, relayUrl=$relayUrl)"
    }

    /** Unknown, expired or already used code (400 `invalid_code`). */
    data object InvalidCode : RedeemResult

    /** 429: too many attempts from this network. */
    data object RateLimited : RedeemResult

    /** The relay could not be reached (DNS, TLS, timeout, connection refused). */
    data class NetworkError(val message: String) : RedeemResult

    /** Any other HTTP status, or a success response that isn't the documented JSON. */
    data class ServerError(val status: Int, val message: String) : RedeemResult
}

/**
 * Redeems a one-time pairing code: `POST {relay}/api/pair/redeem` (docs/relay-protocol.md, "Pairing (optional)").
 */
class PairingClient(
    private val http: OkHttpClient = defaultHttp(),
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    @Serializable
    internal data class DeviceInfo(val installationId: String, val model: String, val appVersion: String)

    @Serializable
    internal data class RedeemRequest(val code: String, val device: DeviceInfo)

    @Serializable
    internal data class RedeemResponse(
        val deviceId: String,
        val deviceToken: String,
        val relayUrl: String? = null,
    )

    @Serializable
    internal data class ErrorResponse(@SerialName("error") val error: String? = null)

    suspend fun redeem(
        request: PairingRequest,
        installationId: String,
        model: String,
        appVersion: String,
        allowLocalHttp: Boolean,
    ): RedeemResult = withContext(io) {
        val body = json.encodeToString(
            RedeemRequest.serializer(),
            RedeemRequest(request.code, DeviceInfo(installationId, model, appVersion)),
        )
        val call = Request.Builder()
            .url("${request.relayUrl}/api/pair/redeem")
            .header("Accept", "application/json")
            .post(body.toRequestBody(JSON))
            .build()
        try {
            http.newCall(call).execute().use { response ->
                val text = response.body.string()
                when {
                    response.code == 429 -> RedeemResult.RateLimited
                    response.code == 400 && errorCode(text) == "invalid_code" -> RedeemResult.InvalidCode
                    response.isSuccessful -> parseSuccess(text, request, allowLocalHttp)
                    else -> RedeemResult.ServerError(response.code, "The relay answered HTTP ${response.code}.")
                }
            }
        } catch (e: IOException) {
            RedeemResult.NetworkError("Could not reach ${request.host}: ${e.message ?: e::class.java.simpleName}")
        }
    }

    private fun parseSuccess(text: String, request: PairingRequest, allowLocalHttp: Boolean): RedeemResult {
        val parsed = try {
            json.decodeFromString(RedeemResponse.serializer(), text)
        } catch (e: SerializationException) {
            return RedeemResult.ServerError(200, "The relay sent an unexpected response.")
        } catch (e: IllegalArgumentException) {
            return RedeemResult.ServerError(200, "The relay sent an unexpected response.")
        }
        if (parsed.deviceToken.isBlank() || parsed.deviceId.isBlank()) {
            return RedeemResult.ServerError(200, "The relay sent an unexpected response.")
        }
        return RedeemResult.Success(parsed.deviceId, parsed.deviceToken, chooseRelayUrl(parsed.relayUrl, request, allowLocalHttp))
    }

    /**
     * The relay reports its public URL. Use it only if it is valid and on the host the user confirmed, so a
     * response can't re-point the phone somewhere the user never saw; otherwise keep the confirmed URL.
     */
    private fun chooseRelayUrl(reported: String?, request: PairingRequest, allowLocalHttp: Boolean): String {
        if (reported.isNullOrBlank()) return request.relayUrl
        val (url, host) = try {
            PairingLink.validateRelayUrl(reported, allowLocalHttp)
        } catch (e: PairingValidationException) {
            return request.relayUrl
        }
        val sameScheme = url.substringBefore("://") == request.relayUrl.substringBefore("://")
        return if (host == request.host && sameScheme) url else request.relayUrl
    }

    private fun errorCode(text: String): String? = try {
        json.decodeFromString(ErrorResponse.serializer(), text).error
    } catch (e: SerializationException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }

    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
        val json = Json { ignoreUnknownKeys = true }

        fun defaultHttp(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .followRedirects(false)
            .build()
    }
}
