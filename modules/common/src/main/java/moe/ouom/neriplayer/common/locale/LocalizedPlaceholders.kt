package moe.ouom.neriplayer.common.locale

import java.util.Locale

/**
 * 各语言界面里的占位名字
 *
 * 歌曲和系统歌单里存的是当时界面语言的文字，换了语言、同步到别的设备后也要认得出来
 * 与字符串资源是否一致由 LocalizedPlaceholdersTest 检查
 */
object LocalizedPlaceholders {
    /** 对应 music_unknown_artist */
    val unknownArtists: Set<String> = setOf(
        "Unknown Artist", "未知艺术家", "未知藝人", "不明なアーティスト", "알 수 없는 아티스트",
        "Artista desconocido", "Artista desconhecido", "Artiste inconnu", "Unbekannter Künstler",
        "Artista sconosciuto", "Неизвестный исполнитель", "Bilinmeyen sanatçı", "Artis tidak dikenal",
        "Không rõ nghệ sĩ", "ไม่ทราบศิลปิน"
    )

    private val unknownArtistKeys = unknownArtists.mapTo(HashSet()) { it.lowercase(Locale.ROOT) }

    /** [name] 是不是某种语言里的“未知艺术家” */
    fun isUnknownArtist(name: String): Boolean = name.trim().lowercase(Locale.ROOT) in unknownArtistKeys

    /** 对应 local_files */
    val localFiles: Set<String> = setOf(
        "Local Files", "本地文件", "本機檔案", "ローカルファイル", "로컬 파일",
        "Archivos locales", "Arquivos locais", "Fichiers locaux", "Lokale Dateien",
        "File locali", "Локальные файлы", "Yerel dosyalar", "File lokal",
        "Tệp cục bộ", "ไฟล์ในเครื่อง"
    )

    /** 对应 favorite_my_music */
    val favorites: Set<String> = setOf(
        "My Favorite Music", "我喜欢的音乐", "我喜歡的音樂", "お気に入りの音楽", "내가 좋아하는 음악",
        "Mi música favorita", "Minhas músicas favoritas", "Ma musique préférée", "Meine Lieblingsmusik",
        "La mia musica preferita", "Моя любимая музыка", "Favori müziklerim", "Musik favoritku",
        "Nhạc yêu thích của tôi", "เพลงโปรดของฉัน"
    )
}
