#!/usr/bin/env python3
"""生成模组改界面文字用的对照表 app/NeriPlayer/Resources/mod-texts.json。

模组写的是安卓的资源名, iOS 的文案以中文为键, 两边靠同样的中文对上。

  mod-texts.py          重新生成, 安卓或 iOS 的文案改了以后运行
  mod-texts.py check    只检查, 表已经过时就报错

表里每个名字对应安卓的原文和 iOS 的键, 键后面是安卓第 1、2… 个占位在 iOS 的写法。
模组管理、授权、登录、安全模式和第一次打开时用到的文案不进表, 谁也改不了。
"""
import collections
import glob
import json
import os
import re
import sys

from strings import ROOT, android, load, placeholders, shape

OUT = os.path.join(ROOT, "ios/app/NeriPlayer/Resources/mod-texts.json")
APP = os.path.join(ROOT, "ios/app/NeriPlayer")
# 这些文件里出现过的文案一律保留原样, 别的页面也用到同一句时跟着保留
OWN = [
    "UI/Mods/Mod[!SL]*.swift", "UI/Mods/ModSignInSheet.swift", "App/ModsModel.swift", "App/ModTouch.swift", "UI/SafeModeView.swift", "App/LaunchGuard.swift", "UI/Welcome/*.swift",
    "UI/Settings/*Login*.swift", "UI/Settings/AccountSheet.swift", "Support/Interop.swift",
]
# 页面和弹窗里的字是模组写的, 应用只补上“刷新”“全选”这类到处都有的说法
DRAWN = {"ModPageView.swift", "ModPartView.swift", "ModBarButtons.swift", "ModDialogView.swift"}
# 同一句中文在 iOS 拆成了两个键, 或者两边说法不一样的, 靠中文对不上, 写明是哪一个。iOS 还没有那个键时照旧用中文对
SPLIT = {
    "app_icon_classic": "经典图标", "playlist_import_done_again": "再导入一个",
    # 不喜欢名单管到电台和歌单以后的说法，安卓跟上以后可以删
    "heartbeat_dislike_both_hint": "两项都开启时，任意一项到期就不再跳过。",
    "heartbeat_dislike_confirm_remove_message": "移出后，这些歌可能会重新被推荐和播放。",
    "heartbeat_dislike_footer": "心动模式始终按名单跳过，私人漫游和歌单播放是否跳过由播放设置里的开关决定；失效的条目会在 2 天后自动移出。",
    "heartbeat_dislike_hero_date_body": "%@ 后不再跳过",
    "heartbeat_dislike_hero_permanent_body": "移出名单之前一直跳过。",
    "heartbeat_dislike_released_artist": "%@ 的歌已跳过 %d 次，这次照常播放「%@」",
    "heartbeat_dislike_released_song": "「%@」已跳过 %d 次，这次照常播放",
    "settings_server_favorite_sync_held": "服务器上一下子少了很多喜欢的歌，这里先全部留着。想加回服务器，请在“编辑服务器”里关掉再打开“音乐服务器收藏同步”；确实不要了，请在“我喜欢的音乐”里取消喜欢",
}
# 和安卓 TextOverrides.PROTECTED_PREFIXES 一致
PROTECTED = ("mod_", "mcp_")


def literals(source):
    """Swift 源码里的每个字符串, 插值换成一个 %"""
    found, index = [], 0
    while (index := source.find('"', index)) >= 0:
        index += 1
        text = ""
        while index < len(source) and source[index] not in '"\n':
            if source.startswith("\\(", index):
                depth, index = 1, index + 2
                while depth and index < len(source):
                    depth += {"(": 1, ")": -1}.get(source[index], 0)
                    index += 1
                text += "%"
            elif source[index] == "\\":
                text += source[index + 1:index + 2]
                index += 2
            else:
                text += source[index]
                index += 1
        index += 1
        found.append(text)
    return found


def table():
    paths = [path for pattern in OWN for path in glob.glob(os.path.join(APP, pattern)) if os.path.basename(path) not in DRAWN]
    own = {shape(text) for path in paths for text in literals(open(path, encoding="utf-8").read())}
    keys = collections.defaultdict(list)
    for key in load("app")["strings"]:
        if key.strip() and shape(key) not in own:
            keys[shape(key)].append(key)
    found = {}
    for name, forms in sorted(android("values-zh").items()):
        text = forms.get(None)
        if text is None or name.startswith(PROTECTED):
            continue
        order = [number for number, _ in placeholders(text)]
        matches = {}
        for key in keys.get(shape(SPLIT.get(name, text))) or keys.get(shape(text), []):
            kinds = [f"%{index}${kind}" for index, kind in placeholders(key)]
            if len(kinds) == len(order) == len(set(order)):
                matches[key] = [kind for _, kind in sorted(zip(order, kinds))]
        if matches:
            found[name] = {"text": text, "keys": matches}
    return found


def main():
    lines = [f" {json.dumps(name)}: {json.dumps(entry, ensure_ascii=False)}" for name, entry in table().items()]
    text = "{\n" + ",\n".join(lines) + "\n}\n"
    if sys.argv[1:] == ["check"]:
        if not os.path.exists(OUT) or open(OUT, encoding="utf-8").read() != text:
            sys.exit("mod-texts.json 过时了, 运行 python3 tools/mod-texts.py 重新生成")
    else:
        with open(OUT, "w", encoding="utf-8") as file:
            file.write(text)
    print(f"{len(lines)} 条文案可以由模组替换")


if __name__ == "__main__":
    main()
