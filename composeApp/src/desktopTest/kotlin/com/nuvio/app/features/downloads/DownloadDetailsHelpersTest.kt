package com.nuvio.app.features.downloads

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DownloadDetailsHelpersTest {
    private fun item(torrentFilename: String?) = DownloadItem(
        id = "id", contentType = "series", parentMetaId = "show", parentMetaType = "series", videoId = "v", title = "Show",
        streamTitle = "1080p", providerName = "Fixture", sourceUrl = "", torrentHash = "a".repeat(40),
        torrentFilename = torrentFilename, fileName = "Show.S01E02.mkv", status = DownloadStatus.Downloading,
        createdAtEpochMs = 0, updatedAtEpochMs = 0,
    )

    @Test fun sourceHostDropsCredentialsPathAndQuery() {
        assertEquals("cdn.example:8443", sourceHost("https://user:secret@cdn.example:8443/files/a.mkv?token=abc#frag"))
        assertEquals("cdn.example", sourceHost("https://cdn.example?token=abc"))
        assertNull(sourceHost(""))
        assertNull(sourceHost("not a url"))
    }

    @Test fun transferFileMatchesTheRecordedNameNotTheAddonIndex() {
        val pack = item("Season 1/Show.S01E02.mkv")
        assertTrue(pack.isTransferFile(DownloadTransferFile(7, "Show Pack/Season 1/Show.S01E02.mkv", 1)))
        assertFalse(pack.isTransferFile(DownloadTransferFile(1, "Show Pack/Season 1/Show.S01E03.mkv", 1)))
        // A bare recorded name matches the file's own name in any folder.
        assertTrue(item("Show.S01E02.mkv").isTransferFile(DownloadTransferFile(0, "Pack\\Show.S01E02.mkv", 1)))
        // Without a recorded name no file is claimed, even if an index happens to line up.
        assertFalse(item(null).isTransferFile(DownloadTransferFile(0, "Show.S01E02.mkv", 1)))
    }
}
