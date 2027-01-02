package com.nuvio.app.features.sim.pinfo

import android.app.Application
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.common.DataReader
import androidx.media3.common.util.ParsableByteArray
import com.google.common.collect.ImmutableList
import com.nuvio.app.features.fork.ForkInfoKey
import com.nuvio.app.features.fork.ForkExoMediaInfo
import com.nuvio.app.features.fork.ForkSectionKind
import com.nuvio.app.features.fork.forkAverageBitrate
import com.nuvio.app.features.fork.forkFormatBitrate
import com.nuvio.app.features.fork.forkMediaInfoSections
import com.nuvio.app.features.player.resolutionLabel
import java.io.File
import java.util.Properties
import kotlin.math.abs
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/*
 * Media info simulation (issue 450). CI writes two real files with ffmpeg (an MP4 and an MKV with two audio tracks and a
 * subtitle) and what ffprobe says about each (.github/scripts/ci-sim.sh, build/pinfo-sim/env.properties). Here ExoPlayer's
 * own container parsers read the file, and the production mapping (ForkExoMediaInfo, forkMediaInfoSections) turns what they
 * report into the rows of the info sheet. The rows must match ffprobe: resolution, codec, whole-file bitrate, and the
 * track lists. The decoders (MediaCodec) and libmpv do not exist on the host; the mpv mapping is covered by the
 * ForkMediaInfoTest host tests on mpv property sets.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PinfoSimTest {
    private val env: Properties? = run {
        val file = generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
            .map { File(it, "build/pinfo-sim/env.properties") }
            .firstOrNull { it.isFile }
        file?.let { f -> Properties().also { p -> f.inputStream().use(p::load) } }
    }

    private fun fixture(name: String): Pair<File, JsonObject> {
        Assume.assumeTrue("pinfo sim is not configured (build/pinfo-sim/env.properties)", env != null)
        val dir = File(env!!.getProperty("dir"))
        val file = File(dir, name)
        assertTrue(file.isFile, "sample missing: $file")
        val probe = Json.parseToJsonElement(File(dir, "$name.ffprobe.json").readText()).jsonObject
        return file to probe
    }

    @Test
    fun mp4MatchesFfprobe() = check("sample.mp4", audioTracks = 1, subtitleTracks = 0)

    @Test
    fun mkvMatchesFfprobe() = check("sample.mkv", audioTracks = 2, subtitleTracks = 1)

    private fun check(name: String, audioTracks: Int, subtitleTracks: Int) {
        val (file, probe) = fixture(name)
        val parsed = readWithExoExtractor(file)
        val raw = ForkExoMediaInfo.fromTracks(
            tracks = tracksOf(parsed.formats),
            durationMs = parsed.durationUs?.let { it / 1000 },
            fileSizeBytes = file.length(),
            videoDecoder = null,
        )
        val sections = forkMediaInfoSections(raw, null)
        val streams = probe["streams"]!!.jsonArray.map { it.jsonObject }
        val format = probe["format"]!!.jsonObject

        // video: resolution and codec
        val video = streams.first { it.str("codec_type") == "video" }
        val vSection = sections.single { it.kind == ForkSectionKind.Video }
        val w = video.str("width")!!.toInt()
        val h = video.str("height")!!.toInt()
        assertEquals("$w × $h (${resolutionLabel(w, h)})", vSection.rows.first { it.key == ForkInfoKey.Resolution }.value, "$name resolution")
        val expectedCodec = mapOf("h264" to "H.264 (AVC)", "hevc" to "H.265 (HEVC)", "av1" to "AV1")[video.str("codec_name")]
        assertNotNull(expectedCodec, "no expected label for ffprobe codec ${video.str("codec_name")}")
        assertEquals(expectedCodec, vSection.rows.first { it.key == ForkInfoKey.Codec }.value, "$name video codec")
        println("PINFO $name video ${w}x$h ${video.str("codec_name")} -> rows ${vSection.rows.map { it.key.name + "=" + it.value }}")

        // whole-file bitrate: the sheet's value is size over duration and ffprobe's format bit_rate says the same
        val probeBitrate = format.str("bit_rate")!!.toLong()
        val shown = sections.single { it.kind == ForkSectionKind.General }.rows.first { it.key == ForkInfoKey.Bitrate }.value
        val derived = forkAverageBitrate(raw.fileSizeBytes, raw.durationMs)
        assertNotNull(derived, "$name: bitrate needs size and duration")
        assertEquals(forkFormatBitrate(derived), shown, "$name bitrate row")
        assertTrue(abs(derived - probeBitrate) <= probeBitrate / 100, "$name bitrate $derived vs ffprobe $probeBitrate (1% allowed)")
        println("PINFO $name bitrate shown=$shown derived=$derived ffprobe=$probeBitrate")

        // the video track's own bitrate, when the container carries one, is within 10% of ffprobe's; never shown otherwise
        val videoBps = raw.video?.bitrateBps
        val probeVideoBps = video.str("bit_rate")?.toLongOrNull()
        if (videoBps != null && probeVideoBps != null) {
            assertTrue(abs(videoBps - probeVideoBps) <= probeVideoBps / 10, "$name video bitrate $videoBps vs ffprobe $probeVideoBps")
        }
        println("PINFO $name video track bitrate exo=$videoBps ffprobe=$probeVideoBps")

        // tracks
        val probeAudio = streams.filter { it.str("codec_type") == "audio" }
        val audioSections = sections.filter { it.kind == ForkSectionKind.Audio }
        assertEquals(audioTracks, probeAudio.size, "$name fixture audio track count")
        assertEquals(audioTracks, audioSections.size, "$name audio sections")
        probeAudio.forEachIndexed { i, a ->
            val rows = audioSections[i].rows.associate { it.key to it.value }
            assertEquals(a.str("sample_rate")!!.toInt().let { com.nuvio.app.features.player.formatSampleRate(it) }, rows[ForkInfoKey.SampleRate], "$name audio $i rate")
            val channels = a.str("channels")!!.toInt()
            assertEquals(if (channels == 2) "Stereo" else "5.1", rows[ForkInfoKey.Channels], "$name audio $i channels")
            val lang = a["tags"]?.jsonObject?.get("language")?.jsonPrimitive?.content
            if (lang == null || lang == "und") {
                assertEquals(null, rows[ForkInfoKey.Language], "$name audio $i: an undetermined language is hidden")
            } else {
                assertEquals(lang.take(2), rows[ForkInfoKey.Language]?.take(2), "$name audio $i language")
            }
        }
        assertTrue(audioSections.first().selected && audioSections.drop(1).none { it.selected }, "$name: the first audio track is the selected one")
        val subSections = sections.filter { it.kind == ForkSectionKind.Subtitle }
        assertEquals(subtitleTracks, streams.count { it.str("codec_type") == "subtitle" }, "$name fixture subtitle count")
        assertEquals(subtitleTracks, subSections.size, "$name subtitle sections")
    }

    private fun JsonObject.str(key: String): String? = this[key]?.jsonPrimitive?.content

    private class Parsed(val formats: List<Format>, val durationUs: Long?)

    /** Runs the real Exo extractor for the file until it has reported its tracks and its seek map. */
    private fun readWithExoExtractor(file: File): Parsed {
        val uri = Uri.fromFile(file)
        val length = file.length()
        val source = FileDataSource()
        source.open(DataSpec(uri))
        var input = DefaultExtractorInput(source, 0, length)
        val extractor: Extractor = DefaultExtractorsFactory().createExtractors(uri, emptyMap()).firstOrNull { candidate ->
            val sniffed = candidate.sniff(input)
            input.resetPeekPosition()
            sniffed
        } ?: error("no Exo extractor accepts ${file.name}")
        val formats = mutableListOf<Format>()
        var seekMap: SeekMap? = null
        var tracksEnded = false
        extractor.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput = object : TrackOutput {
                override fun format(format: Format) { formats += format }
                override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
                    val n = input.read(ByteArray(minOf(length, 8192)), 0, minOf(length, 8192))
                    return if (n == -1 && !allowEndOfInput) 0 else n
                }
                override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) = data.skipBytes(length)
                override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) = Unit
            }
            override fun endTracks() { tracksEnded = true }
            override fun seekMap(seekMap0: SeekMap) { seekMap = seekMap0 }
        })
        val holder = PositionHolder()
        var steps = 0
        while (!(tracksEnded && seekMap != null) && steps++ < 200_000) {
            when (extractor.read(input, holder)) {
                Extractor.RESULT_CONTINUE -> Unit
                Extractor.RESULT_SEEK -> {
                    source.close()
                    source.open(DataSpec(uri, holder.position, C.LENGTH_UNSET.toLong()))
                    input = DefaultExtractorInput(source, holder.position, length)
                }
                else -> break
            }
        }
        source.close()
        assertTrue(tracksEnded, "${file.name}: the extractor never reported its tracks")
        return Parsed(formats.toList(), seekMap?.durationUs?.takeIf { it != C.TIME_UNSET })
    }

    /** The track list ExoPlayer would hold: one group per format, the first of each type selected. */
    private fun tracksOf(formats: List<Format>): Tracks {
        val seen = mutableSetOf<Int>()
        val groups = formats.map { f ->
            val type = MimeTypes.getTrackType(f.sampleMimeType)
            Tracks.Group(TrackGroup(f), false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(seen.add(type)))
        }
        return Tracks(ImmutableList.copyOf(groups))
    }
}
