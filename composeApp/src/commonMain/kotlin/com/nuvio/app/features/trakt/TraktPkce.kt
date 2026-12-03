package com.nuvio.app.features.trakt

import okio.ByteString.Companion.encodeUtf8
import okio.ByteString.Companion.toByteString
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

@OptIn(ExperimentalUuidApi::class)
internal fun generateCodeVerifier(): String =
    Uuid.random().toHexString() + Uuid.random().toHexString()

internal fun codeChallengeS256(verifier: String): String =
    verifier.encodeUtf8().sha256().base64Url().trimEnd('=')

internal fun sha256(input: ByteArray): ByteArray = input.toByteString().sha256().toByteArray()
