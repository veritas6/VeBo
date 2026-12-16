package com.weiboreopen.core

import com.weiboreopen.core.engine.DlnaCastEngine
import com.weiboreopen.core.engine.MediaStoreSaver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn

class WeiboRepository private constructor(
    timeline: TimelineRepository,
    rules: MuteRulesRepository,
    content: ContentRepository,
    discovery: DiscoveryRepository,
    composer: ComposerRepository,
    media: MediaRepository,
    social: SocialRepository,
    private val database: WeiboDatabase,
    private val postInteractions: PostInteractions,
) : WeiboTimeline by timeline,
    WeiboContent by content,
    WeiboPostDetails by content.posts,
    WeiboMuteRules by rules,
    WeiboDiscovery by discovery,
    WeiboComposer by composer,
    WeiboMedia by media,
    WeiboSocial by social,
    WeiboHistory by LocalHistoryRepository(database),
    WeiboMessageCache by LocalMessageCache(database.messageCache()) {
    constructor(
        api: WeiboAjaxClient,
        database: WeiboDatabase,
        payloads: WeiboPayloads = WeiboPayloads(),
        mediaSaver: Lazy<MediaStoreSaver>? = null,
        castEngine: DlnaCastEngine = DlnaCastEngine(),
    ) : this(
        api,
        database,
        payloads,
        mediaSaver,
        castEngine,
        PostInteractions(api, payloads, database::saveInteraction),
    )

    private constructor(
        api: WeiboAjaxClient,
        database: WeiboDatabase,
        payloads: WeiboPayloads,
        mediaSaver: Lazy<MediaStoreSaver>?,
        castEngine: DlnaCastEngine,
        interactions: PostInteractions,
        content: ContentRepository = ContentRepository(api, payloads, database),
        rules: MuteRulesRepository = MuteRulesRepository(database.muteRules()),
    ) : this(
        TimelineRepository(
            api,
            payloads,
            RoomTimelineCache(database),
            rules.observeMuteRules(),
            interactions,
            content::rememberInlineEmojis,
        ),
        rules,
        content,
        DiscoveryRepository(api, payloads),
        ComposerRepository(api, payloads, database),
        MediaRepository(api, payloads, mediaSaver, castEngine),
        SocialRepository(api),
        database,
        interactions,
    )

    suspend fun sentComments(
        query: String,
        limit: Int,
        offset: Int,
    ): List<SentCommentEntity> = database.sentComments().search(query.trim(), limit, offset)

    fun observeSentComments(
        query: String,
        limit: Int,
    ): Flow<List<SentCommentEntity>> = database.sentComments().observeSearch(query.trim(), limit)

    fun observeStatus(id: String): Flow<Status?> =
        combine(database.timelineRows().observeStatus(id), postInteractions.optimistic) { saved, overlays ->
            saved?.toStatus()?.let { overlays.applyTo(it) }
        }.flowOn(Dispatchers.Default)

    suspend fun setLike(
        post: Status,
        enabled: Boolean,
    ): WeiboWriteResult = postInteractions.set(post, WriteAction.Like, enabled)

    suspend fun setFavorite(
        post: Status,
        enabled: Boolean,
    ): WeiboWriteResult = postInteractions.set(post, WriteAction.Favorite, enabled)
}
