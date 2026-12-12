package com.nuvio.app.features.webresolver

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WebResolverDetectionTest {

    private fun bytes(text: String) = text.encodeToByteArray()

    @Test
    fun htmlContentTypesAreLandingPages() {
        assertTrue(isLandingPageContentType("text/html"))
        assertTrue(isLandingPageContentType("text/html; charset=UTF-8"))
        assertTrue(isLandingPageContentType("TEXT/HTML"))
        assertTrue(isLandingPageContentType("application/xhtml+xml"))
    }

    @Test
    fun mediaJsonAndMissingTypesAreNotLandingPages() {
        assertFalse(isLandingPageContentType("video/mp4"))
        assertFalse(isLandingPageContentType("application/octet-stream"))
        assertFalse(isLandingPageContentType("application/json"))
        assertFalse(isLandingPageContentType("text/plain"))
        assertFalse(isLandingPageContentType(null))
        assertFalse(isLandingPageContentType(""))
    }

    @Test
    fun pageBodyDecidesEvenWhenTypeSaysBinary() {
        assertTrue(isLandingPageResponse("application/octet-stream", bytes("<!DOCTYPE html><html>")))
        assertTrue(isLandingPageResponse(null, bytes("  \n<html lang=\"en\">")))
        assertTrue(isLandingPageResponse("video/mp4", bytes("﻿<html>")))
    }

    @Test
    fun typeDecidesWhenBodyWasNotRead() {
        assertTrue(isLandingPageResponse("text/html", null))
        assertTrue(isLandingPageResponse("text/html", ByteArray(0)))
        assertFalse(isLandingPageResponse("video/mp4", null))
    }

    @Test
    fun manifestsAndJsonBodiesAreNotLandingPages() {
        assertFalse(isLandingPageResponse(null, bytes("<?xml version=\"1.0\"?><MPD>")))
        assertFalse(isLandingPageResponse("application/json", bytes("{\"error\":\"expired\"}")))
        assertFalse(isLandingPageResponse(null, bytes("#EXTM3U")))
        assertFalse(isLandingPageResponse("video/mp4", bytes("\u0000\u0000\u0000\u0018ftypmp42")))
    }

    @Test
    fun loopbackAndNonHttpSourcesAreNeverProbed() {
        assertTrue(isLoopbackUrl("http://127.0.0.1:11470/stream"))
        assertTrue(isLoopbackUrl("http://localhost:8080/x"))
        assertFalse(isLoopbackUrl("https://host.example/localhost/x"))
        assertFalse(isHttpUrl("magnet:?xt=urn:btih:abc"))
        assertFalse(isHttpUrl("file:///data/video.mp4"))
        assertEquals(true, isHttpUrl("https://host.example/file"))
    }
}
