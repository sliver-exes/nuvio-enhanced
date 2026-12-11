package com.nuvio.app.features.player

/**
 * Whether the source startup countdown may begin. A torrent still waiting for its loopback URL is
 * in the metadata phase, which the P2P engine bounds with its own timeouts, so the countdown only
 * starts once [p2pResolvedSourceUrl] is known.
 */
internal fun shouldStartSourceStartupCountdown(
    awaitingP2pUrl: Boolean,
    p2pResolvedSourceUrl: String?,
): Boolean = !awaitingP2pUrl || p2pResolvedSourceUrl != null
