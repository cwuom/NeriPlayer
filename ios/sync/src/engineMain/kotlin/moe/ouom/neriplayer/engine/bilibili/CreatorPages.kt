package moe.ouom.neriplayer.engine.bilibili

import moe.ouom.neriplayer.data.model.bilibili.uploader.UploaderContentPage
import moe.ouom.neriplayer.data.model.bilibili.uploader.UploaderVideoPage
import moe.ouom.neriplayer.platform.bilibili.api.parser.parseBiliUploaderContentPage
import moe.ouom.neriplayer.platform.bilibili.api.parser.parseBiliUploaderVideoPage
import org.json.JSONObject

/** 用安卓的解析器读 UP 主空间，入参是响应里 data 的原文 */
object CreatorPages {
    fun videos(data: String, mid: Long, page: Int, size: Int): UploaderVideoPage = parseBiliUploaderVideoPage(JSONObject(data), page, size, mid)

    fun contents(data: String, mid: Long, page: Int, size: Int): UploaderContentPage = parseBiliUploaderContentPage(JSONObject(data), page, size, mid)
}
