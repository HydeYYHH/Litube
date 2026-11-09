package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.channel.data.ChannelScenario
import com.hhst.youtubelite.channel.domain.ChannelProfile
import com.hhst.youtubelite.channel.domain.ChannelRepository
import com.hhst.youtubelite.comments.data.CommentsScenario
import com.hhst.youtubelite.comments.domain.CommentsRepository
import com.hhst.youtubelite.explore.data.ExploreRepository
import com.hhst.youtubelite.explore.data.ExploreScenario
import com.hhst.youtubelite.home.data.HomeScenario
import com.hhst.youtubelite.home.domain.HomePage
import com.hhst.youtubelite.home.domain.HomeRepository
import com.hhst.youtubelite.library.data.LibraryRepository
import com.hhst.youtubelite.library.data.LibraryScenario
import com.hhst.youtubelite.playlist.data.PlaylistScenario
import com.hhst.youtubelite.playlist.domain.PlaylistRepository
import com.hhst.youtubelite.post.data.PostScenario
import com.hhst.youtubelite.post.domain.PostRepository
import com.hhst.youtubelite.saves.domain.SavePlaylist
import com.hhst.youtubelite.search.data.SearchScenario
import com.hhst.youtubelite.search.domain.SearchRepository
import com.hhst.youtubelite.shorts.data.ShortsRepository
import com.hhst.youtubelite.shorts.data.ShortsScenario
import com.hhst.youtubelite.subscriptions.data.SubscriptionsRepository
import com.hhst.youtubelite.subscriptions.data.SubscriptionsScenario
import com.hhst.youtubelite.subscriptions.domain.SubscriptionsPage
import com.hhst.youtubelite.watch.data.WatchScenario
import com.hhst.youtubelite.watch.domain.WatchRepository

internal interface FixtureCatalog {
    val defaultChannelId: String
    val defaultPlaylistId: String
    val defaultPostId: String
    fun savePlaylists(): List<SavePlaylist>
    fun channelEmptyProfile(channelId: String): ChannelProfile
    fun homeSamplePage(): HomePage
    fun subscriptionsSamplePage(nextKey: String?): SubscriptionsPage
    fun channel(scenario: ChannelScenario): ChannelRepository
    fun comments(scenario: CommentsScenario = CommentsScenario.Content): CommentsRepository
    fun explore(scenario: ExploreScenario): ExploreRepository
    fun home(scenario: HomeScenario): HomeRepository
    fun library(scenario: LibraryScenario): LibraryRepository
    fun playlist(scenario: PlaylistScenario): PlaylistRepository
    fun post(scenario: PostScenario): PostRepository
    fun postComments(): CommentsRepository
    fun search(scenario: SearchScenario): SearchRepository
    fun shorts(scenario: ShortsScenario, channelId: String?): ShortsRepository
    fun subscriptions(scenario: SubscriptionsScenario): SubscriptionsRepository
    fun watch(scenario: WatchScenario, chatKey: String?): WatchRepository
}
