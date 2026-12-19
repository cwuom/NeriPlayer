package moe.ouom.neriplayer.data.sync.archive.budget

import java.io.IOException

/** 数据本身有效，只是超出旧格式或本机的容量 */
class SyncArchiveCapacityException(message: String) : IOException(message)
