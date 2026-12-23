package moe.ouom.neriplayer.data.sync.store.secure

import java.io.IOException

class SyncStorageUnavailableException(cause: Throwable? = null) : IOException("Secure sync storage is unavailable", cause)
