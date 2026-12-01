package com.hhst.youtubelite.data.media

import com.hhst.youtubelite.settings.domain.YouTubePreference
import com.hhst.youtubelite.settings.domain.YouTubePreferenceGroup
import com.hhst.youtubelite.settings.domain.YouTubePreferenceRun
import com.hhst.youtubelite.settings.domain.YouTubePreferencesPage
import com.hhst.youtubelite.settings.domain.YouTubePreferencesRepository
import com.hhst.youtubelite.settings.domain.YouTubePreferencesSection
import com.liskovsoft.youtubeapi.videoinfo.V2.AccountPreference
import com.liskovsoft.youtubeapi.videoinfo.V2.AccountPreferenceSelection
import com.liskovsoft.youtubeapi.videoinfo.V2.AccountPreferenceToggle
import com.liskovsoft.youtubeapi.videoinfo.V2.AccountPreferencesPage
import com.liskovsoft.youtubeapi.videoinfo.V2.AccountPreferencesSection
import com.liskovsoft.youtubeapi.videoinfo.V2.AccountPreferencesSession
import com.liskovsoft.youtubeapi.videoinfo.V2.AccountSession
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestError
import com.liskovsoft.youtubeapi.videoinfo.V2.RequestFailure
import java.util.UUID

/** Only retains server-issued capabilities for the identity that loaded them. */
class MediaYouTubePreferencesRepository(
    private val client: MediaClient,
    private val account: () -> AccountSession = MediaSession::coreSession,
) : YouTubePreferencesRepository {
    private data class Issued(val owner: AccountSession, val generation: Long,
        val session: AccountPreferencesSession, val settings: Map<String, AccountPreference>)
    private val lock = Any()
    private val issued = mutableMapOf<AccountPreferencesSection, Issued>()
    private var namespace = UUID.randomUUID().toString()

    override suspend fun load(section: YouTubePreferencesSection): YouTubePreferencesPage =
        client.readIdempotent { context, http ->
            val owner = account()
            val session = AccountPreferencesSession(owner)
            val page = session.load(section.core(), http).requireValue()
            publish(owner, context.generation, session, page)
        }

    override suspend fun setToggle(key: String, enabled: Boolean): YouTubePreferencesPage = client.write(invalidateKeys = null) { context, http ->
        val current = current(key, context.generation)
        val setting = current.settings[key] as? AccountPreferenceToggle
            ?: throw expired()
        publish(current.owner, current.generation, current.session,
            current.session.set(setting, enabled, http).requireValue())
    }

    override suspend fun select(key: String, choiceKey: String): YouTubePreferencesPage = client.write(invalidateKeys = null) { context, http ->
        val current = current(key, context.generation)
        val setting = current.settings[key] as? AccountPreferenceSelection
            ?: throw expired()
        publish(current.owner, current.generation, current.session,
            current.session.select(setting, choiceKey, http).requireValue())
    }

    private fun current(key: String, generation: Long): Issued = synchronized(lock) {
        val owner = account()
        issued.values.firstOrNull { it.owner === owner && it.generation == generation && key in it.settings }
            ?: throw expired()
    }

    private fun publish(owner: AccountSession, generation: Long, session: AccountPreferencesSession,
        page: AccountPreferencesPage): YouTubePreferencesPage = synchronized(lock) {
        if (owner !== account() || owner.snapshot().generation != generation)
            throw expired()
        if (issued.values.any { it.owner !== owner || it.generation != generation }) {
            issued.clear()
            namespace = UUID.randomUUID().toString()
        }
        fun appKey(key: String) = "$namespace:$key"
        issued[page.section] = Issued(owner, generation, session, page.preferences.associateBy { appKey(it.key) })
        YouTubePreferencesPage(page.section.app(), page.groups.map { group ->
            YouTubePreferenceGroup(group.title, group.preferences.map { setting ->
                when (setting) {
                    is AccountPreferenceToggle -> YouTubePreference.Toggle(
                        appKey(setting.key),
                        setting.title,
                        setting.summary,
                        setting.enabled,
                        setting.summaryRuns.map { YouTubePreferenceRun(it.text, it.url) },
                    )
                    is AccountPreferenceSelection -> YouTubePreference.Selection(appKey(setting.key), setting.title, setting.choices.map {
                        YouTubePreference.Choice(it.key, it.label, it.selected)
                    })
                }
            })
        })
    }

    private fun expired() = MediaException(RequestError(RequestFailure.AUTH, "account_preference_expired"))
}

private fun YouTubePreferencesSection.core() = when (this) {
    YouTubePreferencesSection.Privacy -> AccountPreferencesSection.PRIVACY
    YouTubePreferencesSection.Notifications -> AccountPreferencesSection.NOTIFICATIONS
}
private fun AccountPreferencesSection.app() = when (this) {
    AccountPreferencesSection.PRIVACY -> YouTubePreferencesSection.Privacy
    AccountPreferencesSection.NOTIFICATIONS -> YouTubePreferencesSection.Notifications
}
