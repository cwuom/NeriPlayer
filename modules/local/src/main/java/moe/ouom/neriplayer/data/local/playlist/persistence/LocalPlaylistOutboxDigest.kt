package moe.ouom.neriplayer.data.local.playlist.persistence

import java.security.MessageDigest
import moe.ouom.neriplayer.data.local.playlist.LocalPlaylistSyncMutationOutbox
import moe.ouom.neriplayer.data.local.playlist.decodeLocalPlaylistSyncMutationOutbox

internal fun decodeCommittedSyncMutationOutbox(
    text: String,
    committedDomainDigest: String,
    legacyPrimaryText: String?
): LocalPlaylistSyncMutationOutbox? {
    val outbox = decodeLocalPlaylistSyncMutationOutbox(text)
    return trimCommittedSyncMutationOutbox(
        outbox = outbox,
        committedDomainDigest = committedDomainDigest,
        legacyPrimaryText = legacyPrimaryText
    )
}

internal fun trimCommittedSyncMutationOutbox(
    outbox: LocalPlaylistSyncMutationOutbox,
    committedDomainDigest: String,
    legacyPrimaryText: String?
): LocalPlaylistSyncMutationOutbox? {
    if (outbox.mutations.isEmpty()) return null
    val legacyDigest = legacyPrimaryText?.let(::primaryDigest)
    val committedIndex = outbox.mutations.indexOfLast { mutation ->
        mutation.expectedPrimaryDigest == committedDomainDigest ||
            (legacyDigest != null && mutation.expectedPrimaryDigest == legacyDigest)
    }
    if (committedIndex < 0) return null
    return LocalPlaylistSyncMutationOutbox(
        mutations = outbox.mutations.take(committedIndex + 1)
    )
}

internal fun primaryDigest(text: String): String {
    return MessageDigest.getInstance("SHA-256")
        .digest(text.toByteArray(Charsets.UTF_8))
        .joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xff) }
}
