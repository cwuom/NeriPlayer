package moe.ouom.neriplayer.core.download.storage.operation.content

import moe.ouom.neriplayer.core.download.*
import moe.ouom.neriplayer.core.download.TreeChildNameRefresh
import moe.ouom.neriplayer.core.download.storage.facade.*
import moe.ouom.neriplayer.core.download.storage.naming.ManagedDownloadStorageNaming
import moe.ouom.neriplayer.core.download.storage.operation.*
import moe.ouom.neriplayer.core.download.storage.operation.lifecycle.*
import moe.ouom.neriplayer.core.download.storage.recovery.*
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeChildRegistry
import moe.ouom.neriplayer.core.download.storage.tree.ManagedDownloadTreeNaming

internal fun mergeTreeChildNamesAfterRefresh(
    refreshedNames: Collection<String>,
    cachedNames: Collection<String>?,
    cachedNamesComplete: Boolean?,
    refreshedComplete: Boolean
): TreeChildNameRefresh {
    return ManagedDownloadTreeChildRegistry.mergeTreeChildNamesAfterRefresh(
        refreshedNames,
        cachedNames,
        cachedNamesComplete,
        refreshedComplete
    )
}

internal fun resolveTreeStoredName(actualName: String?, expectedName: String): String {
    return ManagedDownloadTreeNaming.resolveTreeStoredName(actualName, expectedName)
}

internal fun documentCreateMimeType(desiredName: String, mimeType: String): String {
    return ManagedDownloadTreeNaming.documentCreateMimeType(desiredName, mimeType)
}

internal fun shouldCreateNoMediaMarker(subdirectory: String): Boolean {
    return ManagedDownloadTreeNaming.shouldCreateNoMediaMarker(subdirectory)
}

internal fun matchesManagedSubdirectoryName(actualName: String, desiredName: String): Boolean {
    return ManagedDownloadTreeNaming.matchesManagedSubdirectoryName(actualName, desiredName)
}

internal fun createUniqueName(existingNames: Set<String>, desiredName: String): String {
    return ManagedDownloadStorageNaming.createUniqueName(existingNames, desiredName)
}

internal fun mimeTypeFromName(name: String, fallback: String?): String {
    return ManagedDownloadStorageNaming.mimeTypeFromName(name, fallback)
}

