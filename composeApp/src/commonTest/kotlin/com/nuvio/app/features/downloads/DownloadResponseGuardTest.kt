package com.nuvio.app.features.downloads

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DownloadResponseGuardTest {
    private fun bytes(text: String) = text.encodeToByteArray()

    @Test
    fun flagsTextContentTypes() {
        assertTrue(looksLikeNonMediaResponse("text/html; charset=utf-8", null))
        assertTrue(looksLikeNonMediaResponse("TEXT/HTML", null))
        assertTrue(looksLikeNonMediaResponse("application/json", null))
        assertTrue(looksLikeNonMediaResponse("application/problem+json", null))
        assertTrue(looksLikeNonMediaResponse("text/plain", null))
        assertTrue(looksLikeNonMediaResponse("application/xml", null))
        assertTrue(looksLikeNonMediaResponse("text/xml", null))
    }

    @Test
    fun flagsPageBodiesWhateverTheType() {
        assertTrue(looksLikeNonMediaResponse("application/octet-stream", bytes("<!DOCTYPE html><html>")))
        assertTrue(looksLikeNonMediaResponse(null, bytes("  \r\n<html lang=en>")))
        assertTrue(looksLikeNonMediaResponse(null, bytes("<HTML>")))
        assertTrue(looksLikeNonMediaResponse("video/mp4", bytes("{\"error\":\"expired\"}")))
        assertTrue(looksLikeNonMediaResponse(null, bytes("<?xml version=\"1.0\"?>")))
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + bytes("\n<!doctype html>")
        assertTrue(looksLikeNonMediaResponse(null, bom))
    }

    @Test
    fun realMediaPasses() {
        assertFalse(looksLikeNonMediaResponse("video/mp4", null))
        assertFalse(looksLikeNonMediaResponse("video/x-matroska", null))
        assertFalse(looksLikeNonMediaResponse("video/mp2t", null))
        assertFalse(looksLikeNonMediaResponse("application/octet-stream", null))
        assertFalse(looksLikeNonMediaResponse("binary/octet-stream", null))
        assertFalse(looksLikeNonMediaResponse(null, null))
        val mp4 = byteArrayOf(0, 0, 0, 0x20, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte())
        assertFalse(looksLikeNonMediaResponse("video/mp4", mp4))
        val mkv = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte())
        assertFalse(looksLikeNonMediaResponse("application/octet-stream", mkv))
        val ts = byteArrayOf(0x47, 0x40, 0x00, 0x10)
        assertFalse(looksLikeNonMediaResponse(null, ts))
        assertFalse(looksLikeNonMediaResponse(null, ByteArray(0)))
    }

    @Test
    fun mislabelledMediaBodyPasses() {
        val mp4 = byteArrayOf(0, 0, 0, 0x20) + "ftypisom".encodeToByteArray()
        val mkv = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x01)
        kotlin.test.assertFalse(looksLikeNonMediaResponse("text/plain", mp4))
        kotlin.test.assertFalse(looksLikeNonMediaResponse("text/html; charset=utf-8", mkv))
    }

    @Test
    fun pageBodyFailsWhateverItsType() {
        kotlin.test.assertTrue(looksLikeNonMediaResponse("video/mp4", "<!DOCTYPE html><html>".encodeToByteArray()))
    }

    @Test
    fun pageContentTypeOnlyCountsPagesAndJson() {
        assertTrue(looksLikePageContentType("text/html; charset=utf-8"))
        assertTrue(looksLikePageContentType("application/xhtml+xml"))
        assertTrue(looksLikePageContentType("Application/JSON"))
        assertTrue(looksLikePageContentType("text/json"))
        assertTrue(looksLikePageContentType("application/problem+json"))
        assertFalse(looksLikePageContentType("text/plain"))
        assertFalse(looksLikePageContentType("text/xml"))
        assertFalse(looksLikePageContentType("application/xml"))
        assertFalse(looksLikePageContentType("video/mp4"))
        assertFalse(looksLikePageContentType("application/octet-stream"))
        assertFalse(looksLikePageContentType(null))
        assertFalse(looksLikePageContentType(""))
    }
}
