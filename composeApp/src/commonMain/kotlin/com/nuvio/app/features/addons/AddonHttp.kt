package com.nuvio.app.features.addons

import com.nuvio.app.core.network.GatedService
import com.nuvio.app.core.network.GateOutcome
import com.nuvio.app.core.network.ServiceGates

private const val TextCall = "text"
private const val RawCall = "raw"

/** What the gate reads from a text call: the status of the failure, when the platform threw one for a status. */
private fun textOutcome(result: Result<String>): GateOutcome? =
    (result.exceptionOrNull() as? AddonHttpStatusException)?.let { GateOutcome(it.status, it.retryAfter) }

private fun rawOutcome(result: Result<RawHttpResponse>): GateOutcome? = result.getOrNull()?.let { response ->
    GateOutcome(response.status, response.headers.entries.firstOrNull { it.key.equals("retry-after", ignoreCase = true) }?.value)
}

private val JsonAccept = mapOf("Accept" to "application/json")
private val JsonBody = mapOf("Accept" to "application/json", "Content-Type" to "application/json")

suspend fun httpGetText(url: String): String {
    val service = GatedService.forUrl(url) ?: return platformHttpGetText(url)
    return ServiceGates.execute(service, "GET", url, JsonAccept, TextCall, ::textOutcome) { platformHttpGetText(url) }
}

suspend fun httpPostJson(url: String, body: String): String {
    val service = GatedService.forUrl(url) ?: return platformHttpPostJson(url, body)
    return ServiceGates.execute(service, "POST", url, JsonBody, TextCall, ::textOutcome) { platformHttpPostJson(url, body) }
}

suspend fun httpGetTextWithHeaders(url: String, headers: Map<String, String>): String {
    val service = GatedService.forUrl(url) ?: return platformHttpGetTextWithHeaders(url, headers)
    return ServiceGates.execute(service, "GET", url, JsonAccept + headers, TextCall, ::textOutcome) { platformHttpGetTextWithHeaders(url, headers) }
}

suspend fun httpPostJsonWithHeaders(url: String, body: String, headers: Map<String, String>): String {
    val service = GatedService.forUrl(url) ?: return platformHttpPostJsonWithHeaders(url, body, headers)
    return ServiceGates.execute(service, "POST", url, JsonBody + headers, TextCall, ::textOutcome) { platformHttpPostJsonWithHeaders(url, body, headers) }
}

suspend fun httpRequestRaw(
    method: String,
    url: String,
    headers: Map<String, String>,
    body: String,
    followRedirects: Boolean = true,
    maxResponseBodyBytes: Int = DefaultRawHttpResponseMaxBytes,
    /** When present, sends these bytes verbatim instead of UTF-8 encoding [body]. */
    bodyBytes: ByteArray? = null,
): RawHttpResponse {
    val service = GatedService.forUrl(url)
        ?: return platformHttpRequestRaw(method, url, headers, body, followRedirects, maxResponseBodyBytes, bodyBytes)
    return ServiceGates.execute(service, method, url, headers, "$RawCall$followRedirects$maxResponseBodyBytes", ::rawOutcome) {
        platformHttpRequestRaw(method, url, headers, body, followRedirects, maxResponseBodyBytes, bodyBytes)
    }
}
