package com.hhst.youtubelite.data.media

/** The same WEB_REMIX renderer envelopes accepted by MSC's Music protocol corpus. */
internal fun musicProtocolItem(id: String = "abcdefghijk", title: String = "Song") = """{
  "musicResponsiveListItemRenderer":{
    "playlistItemData":{"videoId":"$id","playlistSetVideoId":"set-$id"},
    "flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"$title"}]}}},
      {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Artist","navigationEndpoint":{"browseEndpoint":{"browseId":"UCartist"}}}]}}}],
    "fixedColumns":[{"musicResponsiveListItemFixedColumnRenderer":{"text":{"runs":[{"text":"3:42"}]}}}],
    "thumbnail":{"musicThumbnailRenderer":{"thumbnail":{"thumbnails":[{"url":"https://lh3.googleusercontent.com/art"}]}}}
  }}"""

internal fun musicProtocolPage(token: String? = "page-next", controls: Boolean = true): String = """{
  "header":{"musicDetailHeaderRenderer":{"title":{"simpleText":"Music"},"buttons":[{"buttonRenderer":{
    "text":{"simpleText":"Save"},"serviceEndpoint":{"feedbackEndpoint":{"feedbackToken":"save-track"}}}}]}},
  "contents":{"singleColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"selected":true,"content":{
    "sectionListRenderer":{
      ${if (controls) """"header":{"chipCloudRenderer":{"chips":[{"chipCloudChipRenderer":{"text":{"simpleText":"Songs"},
        "isSelected":false,"navigationEndpoint":{"browseEndpoint":{"browseId":"FEmusic_home","params":"filter-songs"}}}}]}},""" else ""}
      "contents":[{"musicShelfRenderer":{"title":{"runs":[{"text":"Songs"}]},"contents":[${musicProtocolItem()}]
        ${token?.let { ",\"continuations\":[{\"nextContinuationData\":{\"continuation\":\"$it\"}}]" }.orEmpty()}
      }}]}}}}]}}}"""

internal fun musicProtocolQueue(continuation: Boolean = false): String {
    val panel = """{"contents":[{"playlistPanelVideoRenderer":{"videoId":"abcdefghijk","title":{"runs":[{"text":"Song"}]},
      "longBylineText":{"runs":[{"text":"Artist","navigationEndpoint":{"browseEndpoint":{"browseId":"UCartist"}}}]},
      "lengthText":{"simpleText":"3:20"},"thumbnail":{"thumbnails":[{"url":"https://i.ytimg.com/track"}]}}}],
      "continuations":[{"nextRadioContinuationData":{"continuation":"radio-next"}}]}"""
    return if (continuation) """{"continuationContents":{"playlistPanelContinuation":$panel}}""" else """{
      "contents":{"singleColumnMusicWatchNextResultsRenderer":{"tabbedRenderer":{"watchNextTabbedResultsRenderer":{"tabs":[
        {"tabRenderer":{"content":{"musicQueueRenderer":{"content":{"playlistPanelRenderer":$panel}}}}},
        {"tabRenderer":{"endpoint":{"browseEndpoint":{"browseId":"lyrics-id","params":"lyrics-params","browseEndpointContextSupportedConfigs":{
          "browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_TRACK_LYRICS"}}}}}},
        {"tabRenderer":{"endpoint":{"browseEndpoint":{"browseId":"related-id","browseEndpointContextSupportedConfigs":{
          "browseEndpointContextMusicConfig":{"pageType":"MUSIC_PAGE_TYPE_TRACK_RELATED"}}}}}}
      ]}}}}}"""
}
