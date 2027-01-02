package moe.ouom.neriplayer.data.model.settings.download

data class DownloadAudioQualitySelection(
    val neteaseQuality: String,
    val youtubeQuality: String,
    val biliQuality: String,
    /** 下载前单独给模组选的档位，模组编号对应档位的键。没有选过的模组照旧用它自己的设置 */
    val modQualities: Map<String, String> = emptyMap()
) {
    companion object
}
