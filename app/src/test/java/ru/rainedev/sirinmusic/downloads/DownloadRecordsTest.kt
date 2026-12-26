package ru.rainedev.sirinmusic.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Кодировка сохранённых записей загрузок: кругооборот и повреждённые данные. */
class DownloadRecordsTest {
    @Test fun recordsRoundTripWithIdAndStreamPath() {
        val records = listOf(
            DownloadRecord(1, "/api/stream/1"),
            DownloadRecord(42, "/api/stream/42?foo=bar"),
        )
        assertEquals(records, DownloadRecordCodec.decode(DownloadRecordCodec.encode(records)))
    }

    @Test fun metadataRoundTripsWithTheRecord() {
        val records = listOf(DownloadRecord(7, "/api/stream/7", "Title", "Artist", "Album", 123.4))
        assertEquals(records, DownloadRecordCodec.decode(DownloadRecordCodec.encode(records)))
    }

    @Test fun legacyRecordsDecodeWithoutMetadata() {
        val decoded = DownloadRecordCodec.decode("""[{"trackId":7,"streamPath":"/api/stream/7"}]""")
        assertEquals(listOf(DownloadRecord(7, "/api/stream/7")), decoded)
    }

    @Test fun toTrackCarriesIdStreamAndMetadata() {
        val track = DownloadRecord(7, "/api/stream/7", "Title", "Artist", "Album", 123.4).toTrack()
        assertEquals(7L, track.key)
        assertEquals("/api/stream/7", track.streamPath)
        assertEquals("Title", track.title)
        assertEquals("Artist", track.artist)
        assertEquals("Album", track.album)
        assertEquals(123.4, track.duration)
    }

    @Test fun toTrackOfALegacyRecordIsPlayableButUntitled() {
        val track = DownloadRecord(7, "/api/stream/7").toTrack()
        assertEquals(7L, track.key)
        assertEquals("/api/stream/7", track.streamPath)
        assertNull(track.title)
    }

    @Test fun emptyRecordListRoundTrips() {
        val encoded = DownloadRecordCodec.encode(emptyList())
        assertEquals(emptyList<DownloadRecord>(), DownloadRecordCodec.decode(encoded))
    }

    @Test fun corruptPayloadDecodesToNull() {
        assertNull(DownloadRecordCodec.decode(""))
        assertNull(DownloadRecordCodec.decode("{"))
        assertNull(DownloadRecordCodec.decode("""[{"trackId":"not-a-long"}]"""))
    }

    @Test fun unknownFutureFieldsAreIgnored() {
        val decoded = DownloadRecordCodec.decode("""[{"trackId":7,"streamPath":"/api/stream/7","future":true}]""")
        assertEquals(listOf(DownloadRecord(7, "/api/stream/7")), decoded)
    }
}