package moe.ouom.neriplayer.core.download.storage.operation

import java.io.File
import moe.ouom.neriplayer.core.download.manager.catalog.metadata.FolderScanTestHarness
import moe.ouom.neriplayer.core.download.storage.migration.plan.CopiedMigrationEntry
import moe.ouom.neriplayer.core.download.storage.migration.plan.ManagedMigrationEntry
import moe.ouom.neriplayer.core.download.storage.operation.content.storedEntryFromTreeChild
import moe.ouom.neriplayer.core.download.storage.operation.content.toStoredEntry

internal fun FolderScanTestHarness.copyToMigrationTree(
    subdirectory: String?,
    name: String,
    targetContent: String = "original"
): CopiedMigrationEntry {
    val path = if (subdirectory == null) name else "$subdirectory/$name"
    val source = File(defaultFolder, path)
    source.parentFile?.mkdirs()
    source.writeText("original")
    val target = card.file(path)
    target.parentFile?.mkdirs()
    target.writeText(targetContent)
    return CopiedMigrationEntry(
        original = ManagedMigrationEntry(subdirectory, source.toStoredEntry()),
        copiedEntry = storedEntryFromTreeChild(
            name, card.document(path).toString(), target.length(), target.lastModified(), false
        ),
        createdNew = true
    )
}
