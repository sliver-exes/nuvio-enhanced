package com.nuvio.app.core.sync

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

internal const val PROVIDER_API_KEY_FIELD = "api_key"
internal const val PROVIDER_CLIENT_ID_FIELD = "client_id"

internal object ProviderCredentialIds {
    const val TMDB = "tmdb"
    const val MDBLIST = "mdblist"
    const val ANIMESKIP = "animeskip"
    const val INTRODB = "introdb"

    fun debrid(providerId: String): String = "debrid:$providerId"
}

internal data class ProviderCredentialValue(
    val provider: String,
    val field: String,
    val value: String,
) {
    fun credentialJson(): JsonObject = buildJsonObject {
        put(field, value.trim())
    }
}

internal data class ProviderCredentialSnapshot(
    val profileId: Int,
    val values: List<ProviderCredentialValue>,
) {
    init {
        require(values.map(ProviderCredentialValue::provider).distinct().size == values.size)
    }

    fun mergeRemote(rows: List<SupabaseProviderCredential>): ProviderCredentialSnapshot {
        val remoteByProvider = rows.associateBy { it.provider.lowercase() }
        return copy(
            values = values.map { local ->
                val remote = remoteByProvider[local.provider.lowercase()] ?: return@map local.copy(value = "")
                val element = remote.credentialJson[local.field] as? JsonPrimitive
                    ?: error("Invalid credential payload for ${local.provider}")
                val value = element.contentOrNull
                    ?: error("Invalid credential value for ${local.provider}")
                local.copy(value = value.trim())
            },
        )
    }
}

/**
 * Providers whose local value differs from the last value known to be on the server.
 * With no baseline nothing is considered unpushed.
 */
internal fun ProviderCredentialSnapshot.unpushedProviders(baseline: ProviderCredentialSnapshot?): Set<String> {
    if (baseline == null) return emptySet()
    val baselineByProvider = baseline.values.associateBy { it.provider }
    return values.filter { local ->
        val known = baselineByProvider[local.provider] ?: return@filter false
        known.value != local.value
    }.map { it.provider }.toSet()
}

/** This snapshot, with the value of every provider in [providers] taken from [source]. */
internal fun ProviderCredentialSnapshot.withValuesFrom(
    source: ProviderCredentialSnapshot,
    providers: Set<String>,
): ProviderCredentialSnapshot {
    if (providers.isEmpty()) return this
    val sourceByProvider = source.values.associateBy { it.provider }
    return copy(
        values = values.map { current ->
            if (current.provider in providers) {
                sourceByProvider[current.provider]?.let { current.copy(value = it.value) } ?: current
            } else {
                current
            }
        },
    )
}

@Serializable
internal data class SupabaseProviderCredential(
    val provider: String,
    @SerialName("credential_json") val credentialJson: JsonObject,
    @SerialName("updated_at") val updatedAt: String? = null,
)
