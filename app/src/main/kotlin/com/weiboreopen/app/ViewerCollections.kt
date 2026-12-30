package com.weiboreopen.app

import com.weiboreopen.app.ui.components.StatusAction
import com.weiboreopen.app.ui.profile.ProfileTab
import com.weiboreopen.core.Status

internal fun ProfileTab.viewerAction(self: Boolean): StatusAction? =
    when {
        !self -> null
        this == ProfileTab.Favorites -> StatusAction.Favorite
        this == ProfileTab.Liked -> StatusAction.Like
        else -> null
    }

internal fun AppWorkspace.collectionRows(
    posts: List<Status>,
    action: StatusAction,
    query: String = "",
): List<Status> =
    posts.mapNotNull { post ->
        val matches = query.isBlank() || post.text.contains(query, true) || post.author.name.contains(query, true)
        if (!matches || confirmedRemoved(post.id, action)) return@mapNotNull null
        val details =
            when (action) {
                StatusAction.Favorite -> post.details.copy(favorited = true)
                StatusAction.Like -> post.details.copy(liked = true)
                else -> error("Expected a viewer collection")
            }
        post.copy(details = details)
    }
