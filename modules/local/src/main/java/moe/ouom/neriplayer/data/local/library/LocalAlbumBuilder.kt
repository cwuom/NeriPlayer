package moe.ouom.neriplayer.data.local.library

import java.util.Locale
import moe.ouom.neriplayer.data.local.media.displayArtist
import moe.ouom.neriplayer.data.local.media.libraryAlbumTitle
import moe.ouom.neriplayer.data.local.playlist.artist.splitLocalArtistNames
import moe.ouom.neriplayer.data.model.SongItem
import moe.ouom.neriplayer.data.model.library.LocalAlbumSummary
import moe.ouom.neriplayer.data.model.library.LocalAlbumTrack
import moe.ouom.neriplayer.data.model.library.LocalTrackTags

const val LOCAL_UNKNOWN_ALBUM_KEY = "unknown"

/**
 * 把本地歌曲按专辑聚合
 *
 * 只看专辑名会把不同歌手的同名专辑（各种《精选集》）并在一起，只看“专辑名 + 歌手”又会把
 * 合辑拆成一首一张。这里的口径是：
 * 1. 有专辑艺术家标签的，同名同专辑艺术家算一张
 * 2. 旧版本下载的合作曲，专辑艺术家只是照抄了单曲歌手，归到同目录里其中一位歌手的那张
 * 3. 没有标签的，同名且在同一个目录下算一张（多碟专辑的 CD1/CD2 子目录算同一个目录）
 * 4. 同目录下如果出现了曲目号相同而歌手不同的歌，说明其实是两张专辑，按歌手拆开
 *
 * 歌单的“专辑曲序”也用这里的结果，见 [localAlbumSortPositions]
 */
fun buildLocalAlbums(
    songs: List<SongItem>,
    tagsOf: (SongItem) -> LocalTrackTags?,
    directoryOf: (SongItem) -> String?,
    unknownArtist: String
): List<LocalAlbumSummary> {
    if (songs.isEmpty()) return emptyList()
    val entries = songs.map { song -> albumEntry(song, tagsOf(song), directoryOf(song), unknownArtist) }
    val numberedFolders = entries.groupBy { it.titleKey to it.directory }.filterValues { it.mostlyNumbered() }.keys
    val (untitled, titled) = entries.partition { entry ->
        entry.title.isEmpty() || entry.isOnlyFolderName(entry.titleKey to entry.directory in numberedFolders)
    }
    val usedKeys = HashSet<String>()
    val albums = ArrayList<LocalAlbumSummary>()
    titled.groupByTo(LinkedHashMap()) { it.titleKey }.forEach { (titleKey, bucket) ->
        splitSameTitleBucket(bucket).forEach { group ->
            albums += group.toSummary(uniqueKey(usedKeys, "$titleKey$KEY_SEPARATOR${group.discriminator}"))
        }
    }
    albums.sortWith(compareBy(NaturalNameOrder) { it.title })
    if (untitled.isNotEmpty()) {
        albums += LocalAlbumSummary(
            key = LOCAL_UNKNOWN_ALBUM_KEY,
            title = "",
            artist = "",
            variousArtists = false,
            year = null,
            // 没有专辑信息时曲目号没有意义，按文件名排更接近用户整理文件时的顺序
            tracks = untitled
                .sortedWith(compareBy(NaturalNameOrder) { localSongFileName(it.song) })
                .map { LocalAlbumTrack(it.song, discNumber = 1, trackNumber = null) }
        )
    }
    return albums
}

private class AlbumEntry(
    val song: SongItem,
    val title: String,
    val titleKey: String,
    /** 专辑名其实是系统媒体库拿文件夹名顶替的，见 [isFolderNameStandIn] */
    val folderStandIn: Boolean,
    val albumArtist: String?,
    /** 旧版本下载的合作曲，专辑艺术家只是照抄了这几位歌手；其余情况为空 */
    val copiedArtists: List<String>,
    val primaryArtist: String?,
    val directory: String?,
    val discNumber: Int,
    val trackNumber: Int?,
    val looseTrackNumber: Int?,
    val year: Int?
) {
    val albumArtistKey: String? = albumArtist?.let(::normalizedKey)
    val primaryArtistKey: String? = primaryArtist?.let(::normalizedKey)
    val position: Long? = trackNumber?.let { albumTrackPosition(discNumber, it) }

    /** 这首歌归到 [ownerKey] 名下时，专辑艺术家该显示的名字 */
    fun albumArtistOwnedBy(ownerKey: String?): String? =
        if (albumArtistKey == ownerKey) albumArtist else copiedArtists.firstOrNull { normalizedKey(it) == ownerKey }

    /**
     * `Download`、`Recordings` 这样的“专辑”只会把专辑页弄乱，归到未知专辑里；
     * 文件名带着曲目编号的例外：那多半是一张没打标签的专辑放在以专辑命名的文件夹里
     *
     * `10 Encore.mp3` 这种单看分不清的编号，要等 [folderNumbered] 确认同一文件夹大多带编号才算数
     */
    fun isOnlyFolderName(folderNumbered: Boolean): Boolean =
        folderStandIn && trackNumber == null && !(folderNumbered && looseTrackNumber != null)
}

private fun List<AlbumEntry>.mostlyNumbered(): Boolean = count { it.trackNumber != null } * 2 >= size

private class AlbumGroup(val discriminator: String, val ownerKey: String?, val entries: List<AlbumEntry>) {
    fun toSummary(key: String): LocalAlbumSummary {
        val albumArtist = entries.mapNotNull { it.albumArtistOwnedBy(ownerKey) }.mostFrequent()
        val trackArtists = entries.mapNotNull { it.primaryArtist }.distinctBy(::normalizedKey)
        val various = albumArtist == null && trackArtists.size > 1
        return LocalAlbumSummary(
            key = key,
            title = entries.map { it.title }.mostFrequent().orEmpty(),
            artist = albumArtist ?: trackArtists.singleOrNull().orEmpty(),
            variousArtists = various,
            year = entries.mapNotNull { it.year }.mostFrequent(),
            tracks = orderedTracks()
        )
    }

    /**
     * `10 Encore.mp3` 单看分不清是第 10 首还是歌名，整张专辑大多数文件都带编号时才当编号用
     */
    private fun orderedTracks(): List<LocalAlbumTrack> {
        val trustLooseNumbers = entries.mostlyNumbered()
        return entries
            .map { entry ->
                val track = entry.trackNumber ?: entry.looseTrackNumber.takeIf { trustLooseNumbers }
                LocalAlbumTrack(entry.song, entry.discNumber, track)
            }
            .sortedWith(ALBUM_TRACK_ORDER)
    }
}

private fun albumEntry(
    song: SongItem,
    tags: LocalTrackTags?,
    directory: String?,
    unknownArtist: String
): AlbumEntry {
    val fileName = localSongFileName(song)
    val fileNumbering = parseFileNameNumbering(fileName)
    val title = song.libraryAlbumTitle()
    val primaryArtist = localSongPrimaryArtist(song, unknownArtist)
    val discDirectory = directory?.let(::discFolderNumber)
    return AlbumEntry(
        song = song,
        title = title,
        titleKey = normalizedKey(title),
        folderStandIn = isFolderNameStandIn(song.album, title, tags, directory),
        albumArtist = tags?.albumArtist?.trim()?.takeIf { it.isNotEmpty() },
        copiedArtists = copiedTrackArtists(song, tags),
        primaryArtist = primaryArtist,
        // 多碟专辑常见的 CD1、Disc 2 子目录不算独立位置，否则一张专辑会被拆成几张
        directory = if (discDirectory != null) directory.substringBeforeLast('/') else directory,
        discNumber = tags?.discNumber?.takeIf { it > 0 } ?: discDirectory ?: fileNumbering?.disc ?: 1,
        trackNumber = tags?.trackNumber?.takeIf { it > 0 } ?: fileNumbering?.track,
        looseTrackNumber = LOOSE_FILE_NAME_NUMBERING.find(fileName)?.groups?.get(1)?.value?.toIntOrNull()
            ?.takeIf { it in 1..MAX_FILE_NAME_TRACK },
        year = tags?.year?.takeIf { it in VALID_YEARS }
    )
}

/** 文件没有专辑标签时，系统媒体库会把所在文件夹的名字当成专辑名 */
private fun isFolderNameStandIn(album: String, title: String, tags: LocalTrackTags?, directory: String?): Boolean {
    if (title.isEmpty() || tags?.albumMissing != true || directory == null) return false
    val folder = directory.substringAfterLast('/')
    return title.equals(folder, ignoreCase = true) || album.trim().equals(folder, ignoreCase = true)
}

/**
 * 旧版本下载的合作曲，专辑艺术家照抄了单曲的几位歌手时返回他们，否则返回空
 *
 * 这样的合作曲各写各的，不能拿来区分专辑。旧版本从不写曲目号，所以有曲目号的（文件自带、新版本写的、
 * 平台上查到的）都照原样算；别处来的文件写着几位歌手，那多半也是专辑真正的署名
 */
private fun copiedTrackArtists(song: SongItem, tags: LocalTrackTags?): List<String> {
    val albumArtist = tags?.albumArtist?.takeIf(String::isNotBlank)
    if (albumArtist == null || tags.trackNumber != null || song.sourceStableKey.isNullOrBlank()) return emptyList()
    if (!copiesTrackArtists(song, albumArtist)) return emptyList()
    return splitLocalArtistNames(albumArtist, "").takeIf { it.size > 1 }.orEmpty()
}

/** [albumArtist] 就是这首歌自己的那几位歌手。在应用里改过歌手的歌，文件里写的可能还是原来的，所以几种写法都比 */
internal fun copiesTrackArtists(song: SongItem, albumArtist: String): Boolean {
    fun keysOf(artists: String) = splitLocalArtistNames(artists, "").mapTo(HashSet(), ::normalizedKey)
    val named = keysOf(albumArtist)
    return listOfNotNull(song.artist, song.originalArtist, song.customArtist).any { keysOf(it) == named }
}

/** 歌曲的第一位歌手，和“歌手”分类用同一套拆分规则；没有歌手信息时返回 null */
fun localSongPrimaryArtist(song: SongItem, unknownArtist: String): String? =
    splitLocalArtistNames(song.displayArtist(), unknownArtist)
        .firstOrNull()
        ?.takeUnless { it.equals(unknownArtist, ignoreCase = true) }

/**
 * 歌曲在专辑里的排序位置：碟号在高位、曲目号在低位，没有曲目号的排在同一碟的最后
 *
 * 标签没读到时退回文件名里的编号，和专辑页的曲目顺序用同一套规则
 */
internal fun localAlbumTrackSortPosition(song: SongItem, tags: LocalTrackTags?): Long {
    val fileNumbering = parseFileNameNumbering(localSongFileName(song))
    val disc = tags?.discNumber?.takeIf { it > 0 }
        ?: localSongDirectory(song, tags)?.let(::discFolderNumber)
        ?: fileNumbering?.disc
        ?: 1
    val track = tags?.trackNumber?.takeIf { it > 0 } ?: fileNumbering?.track
    return albumTrackPosition(disc, track)
}

internal fun albumTrackPosition(disc: Int, track: Int?): Long =
    disc.toLong() shl 32 or (track ?: Int.MAX_VALUE).toLong()

private fun splitSameTitleBucket(bucket: List<AlbumEntry>): List<AlbumGroup> {
    val (tagged, untagged) = bucket.partition { it.albumArtistKey != null }
    val ownerKeys = albumOwnerKeys(tagged)
    val taggedGroups = tagged.groupByTo(LinkedHashMap()) { ownerKeys.getValue(it) }
    val groups = LinkedHashMap<String, MutableList<AlbumEntry>>()
    taggedGroups.forEach { (artistKey, entries) -> groups["artist:$artistKey"] = entries.toMutableList() }

    // 同一张专辑里只有部分歌写了专辑艺术家时，其余的歌靠所在目录归回去
    val taggedArtistsByDirectory = HashMap<String, MutableSet<String>>()
    tagged.forEach { entry ->
        entry.directory?.let { taggedArtistsByDirectory.getOrPut(it) { HashSet() } += ownerKeys.getValue(entry) }
    }
    untagged.groupByTo(LinkedHashMap()) { it.directory }.forEach { (directory, entries) ->
        val ownerKey = directory?.let { taggedArtistsByDirectory[it] }?.singleOrNull()
        val owner = ownerKey?.let { groups.getValue("artist:$it") }
        val byArtist = entries.groupBy { it.primaryArtistKey.orEmpty() }
        when {
            owner != null -> {
                val outside = artistsOutsideOwner(ownerKey, owner.filter { it.directory == directory }, byArtist)
                byArtist.forEach { (artistKey, split) ->
                    (if (artistKey in outside) groups.getOrPut("track-artist:$artistKey") { ArrayList() } else owner) += split
                }
            }
            directory == null || clashingArtists(emptyList(), byArtist).isNotEmpty() ->
                byArtist.forEach { (artistKey, split) ->
                    groups.getOrPut("track-artist:$artistKey") { ArrayList() } += split
                }
            else -> groups["dir:$directory"] = entries.toMutableList()
        }
    }
    return groups.map { (discriminator, entries) ->
        AlbumGroup(discriminator, entries.firstNotNullOfOrNull(ownerKeys::get), entries)
    }
}

/**
 * [tagged] 里每首歌该算在哪位专辑艺术家名下
 *
 * 照抄单曲歌手的歌只在自己的目录里找主人：别处的同名专辑可能确实是另外几位合出的，不知道目录的也就不猜。
 * 找不到时，全部写法一致的是真正的合作专辑，保持原样；写法不一的按第一位歌手归在一起
 */
private fun albumOwnerKeys(tagged: List<AlbumEntry>): Map<AlbumEntry, String> {
    val ownerKeys = HashMap<AlbumEntry, String>()
    tagged.groupBy { it.directory }.values.forEach { entries ->
        val (copied, named) = entries.partition { it.directory != null && it.copiedArtists.isNotEmpty() }
        named.forEach { ownerKeys[it] = requireNotNull(it.albumArtistKey) }
        val owners = named.mapTo(HashSet()) { requireNotNull(it.albumArtistKey) }
        val ownerless = copied.filter { entry ->
            val candidates = listOf(requireNotNull(entry.albumArtistKey)) + entry.copiedArtists.map(::normalizedKey)
            val owner = candidates.firstOrNull(owners::contains)
            if (owner != null) ownerKeys[entry] = owner
            owner == null
        }
        ownerless.groupBy { normalizedKey(it.copiedArtists.first()) }.forEach { (primaryKey, group) ->
            val shared = group.mapTo(HashSet()) { requireNotNull(it.albumArtistKey) }.singleOrNull()
            group.forEach { ownerKeys[it] = shared ?: primaryKey }
        }
    }
    return ownerKeys
}

/**
 * [owner] 是目录里算在 [ownerKey] 名下的歌，[untagged] 是同目录里没写专辑艺术家的、按歌手分好；返回不属于这张专辑的歌手
 *
 * 必须在合并之前一次算完：边合并边判断的话，谁能并进去取决于歌单顺序。
 * 专辑艺术家自己的歌先归回去，其余歌手和专辑里的歌撞号、或者互相撞号，就都当成另外的同名专辑
 */
private fun artistsOutsideOwner(
    ownerKey: String,
    owner: List<AlbumEntry>,
    untagged: Map<String, List<AlbumEntry>>
): Set<String> {
    val own = untagged.filterKeys { it == ownerKey }
    val ownOutside = clashingArtists(owner, own)
    val settled = owner + (own - ownOutside).values.flatten()
    return ownOutside + clashingArtists(settled, untagged - own.keys)
}

/** [byArtist] 里有哪些歌手的某个曲目号，在 [others] 或者别的歌手那里也出现了：目录里混放着不止一张同名专辑 */
private fun clashingArtists(others: List<AlbumEntry>, byArtist: Map<String, List<AlbumEntry>>): Set<String> {
    val artistsAt = HashMap<Long, MutableSet<String>>()
    (others + byArtist.values.flatten()).forEach { entry ->
        entry.position?.let { artistsAt.getOrPut(it) { HashSet() } += entry.primaryArtistKey.orEmpty() }
    }
    return byArtist.filterValues { split -> split.any { (artistsAt[it.position]?.size ?: 0) > 1 } }.keys
}

internal class FileNameNumbering(val disc: Int?, val track: Int)

/**
 * 没有曲目号标签时从文件名猜：`01 Intro`、`1. Intro`、`2-05 Title`
 *
 * 只认补零的数字，或者后面紧跟 `.`、`-`、`_` 的数字；`7 Years.mp3` 这种本身以数字开头的歌名不算
 */
internal fun parseFileNameNumbering(fileName: String): FileNameNumbering? {
    val match = FILE_NAME_NUMBERING.find(fileName) ?: return null
    val disc = match.groups[1]?.value?.toIntOrNull()
    val digits = match.groups[2]?.value ?: return null
    val separator = match.groups[3]?.value.orEmpty()
    val zeroPadded = digits.length >= 2 && digits.startsWith("0")
    if (disc == null && !zeroPadded && separator.none { it == '.' || it == '-' || it == '_' }) return null
    val track = digits.toIntOrNull()?.takeIf { it in 1..MAX_FILE_NAME_TRACK } ?: return null
    return FileNameNumbering(disc?.takeIf { it > 0 }, track)
}

internal fun discFolderNumber(directory: String): Int? {
    val name = directory.substringAfterLast('/')
    return DISC_FOLDER.matchEntire(name)?.groups?.get(1)?.value?.toIntOrNull()?.takeIf { it in 1..MAX_DISC_NUMBER }
}

private fun <T : Any> List<T>.mostFrequent(): T? {
    if (isEmpty()) return null
    val counts = LinkedHashMap<T, Int>()
    forEach { counts[it] = (counts[it] ?: 0) + 1 }
    return counts.maxByOrNull { it.value }?.key
}

private fun uniqueKey(used: MutableSet<String>, base: String): String {
    var key = base
    var suffix = 2
    while (!used.add(key)) key = "$base#${suffix++}"
    return key
}

private fun normalizedKey(value: String): String =
    value.trim().lowercase(Locale.ROOT).replace(WHITESPACE_RUN, " ")

private val ALBUM_TRACK_ORDER: Comparator<LocalAlbumTrack> = compareBy<LocalAlbumTrack> { it.discNumber }
    .thenBy { it.trackNumber ?: Int.MAX_VALUE }
    .thenBy(NaturalNameOrder) { localSongFileName(it.song) }

private const val KEY_SEPARATOR = "\u001F"
private const val MAX_FILE_NAME_TRACK = 999
private const val MAX_DISC_NUMBER = 99
private val VALID_YEARS = 1000..9999
private val WHITESPACE_RUN = Regex("\\s+")
private val FILE_NAME_NUMBERING = Regex("""^\s*(?:(\d)[-.])?(\d{1,3})(?!\d)(\s*[-._]?\s*)""")
private val LOOSE_FILE_NAME_NUMBERING = Regex("""^\s*(\d{1,3})(?!\d)\s""")
private val DISC_FOLDER = Regex("""(?i)(?:cd|disc|disk)\s*[-_.]?\s*(\d{1,2})""")
