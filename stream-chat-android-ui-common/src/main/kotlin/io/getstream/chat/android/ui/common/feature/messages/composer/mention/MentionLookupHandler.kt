/*
 * Copyright (c) 2014-2026 Stream.io Inc. All rights reserved.
 *
 * Licensed under the Stream License;
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *    https://github.com/GetStream/stream-chat-android/blob/main/LICENSE
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package io.getstream.chat.android.ui.common.feature.messages.composer.mention

import io.getstream.chat.android.client.ChatClient
import io.getstream.chat.android.client.channel.state.ChannelState
import io.getstream.chat.android.models.UserGroup
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Aggregates every source the composer needs for mention suggestions —
 * `@channel`, `@here`, user groups, users (via [UserLookupHandler]) and roles —
 * into a single ordered [List] of [Mention].
 *
 * Groups are fetched on every query via [ChatClient.searchUserGroups]. Roles are
 * intentionally returned empty: the backend's `GET /roles` is `ServerSideOnly`
 * and rejects client-token requests, and there's no other client-callable
 * source. The one-shot cache is left in place so when an endpoint ships,
 * swapping the stub in [fetchRoles] is a one-line change.
 */
internal class MentionLookupHandler(
    private val chatClient: ChatClient,
    private val channelState: StateFlow<ChannelState?>,
    private val userLookupHandler: UserLookupHandler,
) {
    private val mutex = Mutex()
    private var cachedRoles: List<String>? = null

    /**
     * Returns the mention suggestions for [query] in popup order:
     * `@channel`, `@here`, groups, users, roles.
     */
    suspend fun handleMentionLookup(query: String): List<Mention> = coroutineScope {
        val getGroups = async { searchGroups(query) }
        val getUsers = async { userLookupHandler.handleUserLookup(query) }
        val getRoles = async { roles() }

        buildList {
            if (Mention.Channel.display.matchesMentionQuery(query)) add(Mention.Channel)
            if (Mention.Here.display.matchesMentionQuery(query)) add(Mention.Here)

            getGroups.await().forEach { add(Mention.Group(it)) }
            getUsers.await().forEach { add(Mention.User(it)) }
            getRoles.await().forEach {
                if (it.matchesMentionQuery(query)) add(Mention.Role(it))
            }
        }
    }

    private suspend fun searchGroups(query: String): List<UserGroup> {
        if (query.isEmpty()) return emptyList()
        val team = channelState.value?.channelData?.value?.team?.takeIf(String::isNotEmpty)
        return chatClient.searchUserGroups(query = query, teamId = team).await()
            .getOrNull()
            .orEmpty()
    }

    private suspend fun roles(): List<String> = mutex.withLock {
        cachedRoles ?: fetchRoles()?.also { cachedRoles = it }.orEmpty()
    }

    // TODO [G.] swap stub for a real client-callable roles fetch once the backend ships one.
    @Suppress("FunctionOnlyReturningConstant")
    private suspend fun fetchRoles(): List<String>? = null

    companion object {
        private fun String.matchesMentionQuery(query: String): Boolean =
            query.isEmpty() || startsWith(query, ignoreCase = true)
    }
}
