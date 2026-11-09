package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.channel.data.ChannelScenario
import com.hhst.youtubelite.channel.data.FixtureChannelRepository
import com.hhst.youtubelite.comments.data.CommentsScenario
import com.hhst.youtubelite.comments.data.FixtureCommentsRepository
import com.hhst.youtubelite.explore.data.ExploreScenario
import com.hhst.youtubelite.explore.data.FixtureExploreRepository
import com.hhst.youtubelite.home.data.FixtureHomeRepository
import com.hhst.youtubelite.home.data.HomeScenario
import com.hhst.youtubelite.library.data.FixtureLibraryRepository
import com.hhst.youtubelite.library.data.LibraryScenario
import com.hhst.youtubelite.playlist.data.FixturePlaylistRepository
import com.hhst.youtubelite.playlist.data.PlaylistScenario
import com.hhst.youtubelite.post.data.FixturePostCommentsRepository
import com.hhst.youtubelite.post.data.FixturePostRepository
import com.hhst.youtubelite.post.data.PostScenario
import com.hhst.youtubelite.saves.domain.SavePlaylist
import com.hhst.youtubelite.search.data.FixtureSearchRepository
import com.hhst.youtubelite.search.data.SearchScenario
import com.hhst.youtubelite.shorts.data.FixtureShortsRepository
import com.hhst.youtubelite.shorts.data.ShortsScenario
import com.hhst.youtubelite.subscriptions.data.FixtureSubscriptionsRepository
import com.hhst.youtubelite.subscriptions.data.SubscriptionsScenario
import com.hhst.youtubelite.subscriptions.domain.SubscriptionsPage
import com.hhst.youtubelite.watch.data.FixtureWatchRepository
import com.hhst.youtubelite.watch.data.WatchScenario

internal class DebugFixtureCatalog : FixtureCatalog {
    override val defaultChannelId: String get() = FixtureChannelRepository.profile().channelId
    override val defaultPlaylistId: String get() = FixturePlaylistRepository.MOVIES
    override val defaultPostId: String get() = FixturePostRepository.HOME_POST_ID

    override fun savePlaylists(): List<SavePlaylist> = FixturePlaylistRepository.personalLists()
        .filter { it.id != FixturePlaylistRepository.WATCH_LATER }
        .map { SavePlaylist(it.id, it.title) }

    override fun channelEmptyProfile(channelId: String) = FixtureChannelRepository.profile(channelId)
    override fun homeSamplePage() = FixtureHomeRepository.samplePage()
    override fun subscriptionsSamplePage(nextKey: String?) =
        SubscriptionsPage(FixtureSubscriptionsRepository.sampleVideos(), FixtureSubscriptionsRepository.channels(), nextKey = nextKey)

    override fun channel(scenario: ChannelScenario) = FixtureChannelRepository(scenario)
    override fun comments(scenario: CommentsScenario) = FixtureCommentsRepository(scenario)
    override fun explore(scenario: ExploreScenario) = FixtureExploreRepository(scenario)
    override fun home(scenario: HomeScenario) = FixtureHomeRepository(scenario)
    override fun library(scenario: LibraryScenario) = FixtureLibraryRepository(scenario)
    override fun playlist(scenario: PlaylistScenario) = FixturePlaylistRepository(scenario)
    override fun post(scenario: PostScenario) = FixturePostRepository(scenario)
    override fun postComments() = FixturePostCommentsRepository()
    override fun search(scenario: SearchScenario) = FixtureSearchRepository(scenario)
    override fun shorts(scenario: ShortsScenario, channelId: String?) = FixtureShortsRepository(scenario, channelId)
    override fun subscriptions(scenario: SubscriptionsScenario) = FixtureSubscriptionsRepository(scenario)
    override fun watch(scenario: WatchScenario, chatKey: String?) = FixtureWatchRepository(scenario, chatKey)
}
