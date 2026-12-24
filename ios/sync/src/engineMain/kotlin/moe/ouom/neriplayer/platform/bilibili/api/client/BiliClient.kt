package moe.ouom.neriplayer.platform.bilibili.api.client

import moe.ouom.neriplayer.engine.imports.PlaylistImporter

/** 安卓的歌单导入按这个名字找哔哩哔哩接口，这里转给 iOS 自己的实现 */
class BiliClient internal constructor(internal val bridge: PlaylistImporter.Bridge)
