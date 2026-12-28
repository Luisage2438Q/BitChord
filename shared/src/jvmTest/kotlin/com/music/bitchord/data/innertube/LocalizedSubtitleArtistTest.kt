package com.music.bitchord.data.innertube

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals

class LocalizedSubtitleArtistTest {

    @Test
    fun `strips localized Spanish type labels from shelf subtitles`() {
        assertEquals("Nsqk", InnertubeParser.artistFromSubtitle("Canción • Nsqk"))
        assertEquals("RØZ y Peso Pluma", InnertubeParser.artistFromSubtitle("Canción · RØZ y Peso Pluma"))
        assertEquals("Rauw Alejandro", InnertubeParser.artistFromSubtitle("Álbum • Rauw Alejandro"))
        assertEquals("Alvaro Diaz", InnertubeParser.artistFromSubtitle("Sencillo • Alvaro Diaz • 2024"))
        assertEquals("Bad Bunny", InnertubeParser.artistFromSubtitle("Vídeo • Bad Bunny • 12M vistas"))
    }

    @Test
    fun `strips localized Spanish type label from watch queue panelSong byline`() {
        val json = Json.parseToJsonElement(
            """
            {
              "playlistPanelVideoRenderer": {
                "videoId": "abc123def45",
                "title": { "runs": [ { "text": "piel" } ] },
                "longBylineText": {
                  "runs": [
                    { "text": "Canción" },
                    { "text": " · " },
                    { "text": "Nsqk" }
                  ]
                }
              }
            }
            """.trimIndent(),
        )
        val song = InnertubeParser.parseWatchQueue(json).single()
        assertEquals("Nsqk", song.artist)
    }
}
