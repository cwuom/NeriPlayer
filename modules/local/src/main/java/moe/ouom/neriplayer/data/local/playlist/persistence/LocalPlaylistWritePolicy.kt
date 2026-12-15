package moe.ouom.neriplayer.data.local.playlist.persistence


internal class LocalPlaylistWritePolicy(roomAvailable: Boolean) {
    var preserveBackupOnNextWrite = false
        private set
    var corruptPrimaryNeedsQuarantine = false
        private set
    var replaceBackupOnNextWrite = false
        private set

    @Volatile
    var initialLoadFailure: Exception? = null
        private set

    @Volatile
    var roomStorageEnabled = roomAvailable
        private set

    fun preserveBackup() {
        preserveBackupOnNextWrite = true
    }

    fun requirePrimaryQuarantine() {
        corruptPrimaryNeedsQuarantine = true
    }

    fun finishPrimaryQuarantine() {
        corruptPrimaryNeedsQuarantine = false
    }

    fun replaceBackup() {
        replaceBackupOnNextWrite = true
    }

    fun finishLegacyWrite() {
        preserveBackupOnNextWrite = false
        replaceBackupOnNextWrite = false
    }

    fun recordInitialLoadFailure(error: Exception) {
        initialLoadFailure = error
    }

    fun clearInitialLoadFailure() {
        initialLoadFailure = null
    }

    fun disableRoomStorage() {
        roomStorageEnabled = false
    }

    fun resumeRoomStorage() {
        roomStorageEnabled = true
    }
}
