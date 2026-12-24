import pathlib
import sys
import urllib.request

OPENCC = "https://raw.githubusercontent.com/BYVoid/OpenCC/025f371dc76b598d77384fbdab90c937471844d8/"
JIEBA = "https://raw.githubusercontent.com/fxsjy/jieba/67fa2e36e72f69d9134b8a1037b83fbb070b9775/"
OUTPUT = pathlib.Path(__file__).resolve().parents[2] / "modules/lyrics/src/main/resources/chinese-script"
COMMON_WORD_FREQUENCY = 300

# OpenCC 当作另一个字保留、但简体歌词里不这么写的字
SIMPLIFIED_EXTRAS = {
    "妳": "你", "牠": "它", "徬": "彷", "暱": "昵", "儍": "傻", "衹": "只", "祇": "只",
    "敍": "叙", "枱": "台", "粧": "妆", "衞": "卫", "糭": "粽", "痺": "痹", "簷": "檐",
    "揹": "背", "諠": "喧", "伕": "夫",
}
SIMPLIFIED_EXTRA_PHRASES = {
    "甚麼": "什么", "甚麽": "什么", "明暸": "明了", "神祇": "神祇", "地祇": "地祇",
    "原著": "原著", "專著": "专著", "土著": "土著", "卓著": "卓著", "論著": "论著", "編著": "编著",
    "譯著": "译著", "遺著": "遗著", "拙著": "拙著", "著有": "著有", "藉著": "借着", "慰藉著": "慰藉着",
    "低沈": "低沉", "下沈": "下沉", "消沈": "消沉", "昏沈": "昏沉", "昏沈沈": "昏沉沉", "沈入": "沉入", "沈沈": "沉沉", "沈穩": "沉稳", "沈著": "沉着",
}
# 台湾和香港两种写法都通行，跟着原文写“了解”不会错，按词转反而会把“得到了解脱”转坏
INTERCHANGEABLE = ("了解", "瞭解")
# OpenCC 词典里各有一个字漏了转
UPSTREAM_TYPOS = {"不可貲計": "不可赀计", "类别范本": "類別範本"}
# 词频不高，但在两万多行热门歌词里实测会和例外词相撞
LYRIC_GUARDS = frozenset("椅里 梦里 断念 撤回 找回 速回 心向 无尽 云天 烟波 舞娘 便签".split())


class Source:
    def __init__(self, cache):
        self.cache = cache

    def read(self, base, path):
        name = path.rsplit("/", 1)[-1]
        cached = self.cache / name if self.cache else None
        if cached and cached.exists():
            return cached.read_text("utf-8")
        with urllib.request.urlopen(base + path, timeout=60) as response:
            text = response.read().decode("utf-8")
        if cached:
            cached.parent.mkdir(parents=True, exist_ok=True)
            cached.write_text(text, "utf-8", newline="\n")
        return text

    def table(self, name):
        entries = {}
        for line in self.read(OPENCC, f"data/dictionary/{name}.txt").splitlines():
            if line and not line.startswith("#"):
                key, values = line.split("\t")[:2]
                entries[key] = values.split(" ")
        return entries

    def first(self, name):
        return {key: values[0] for key, values in self.table(name).items()}

    def frequencies(self):
        rows = (line.split(" ") for line in self.read(JIEBA, "jieba/dict.txt").splitlines() if line)
        return {row[0]: int(row[1]) for row in rows}


def substitute(text, chars):
    return "".join(chars.get(char, char) for char in text)


def reverse(table):
    reversed_table = {}
    for key, values in table.items():
        for value in values:
            reversed_table.setdefault(value, key)
    return reversed_table


class Longest:
    def __init__(self, chars, phrases=()):
        self.chars = chars
        self.phrases = {}
        self.widths = {}
        for key, value in dict(phrases).items():
            self.add(key, value)

    def add(self, key, value):
        self.phrases[key] = value
        self.widths[key[0]] = max(self.widths.get(key[0], 0), len(key))

    def convert(self, text):
        output, index = [], 0
        while index < len(text):
            width = min(self.widths.get(text[index], 0), len(text) - index)
            while width > 1 and text[index:index + width] not in self.phrases:
                width -= 1
            if width > 1:
                output.append(self.phrases[text[index:index + width]])
                index += width
            else:
                output.append(self.chars.get(text[index], text[index]))
                index += 1
        return "".join(output)


def fits(key, value):
    # 换字不能改变长度，否则逐字歌词的时间会错位；基本平面以外的字多数字体也没有
    return len(key) == len(value) and all(ord(char) < 0x10000 for char in key + value)


def changed(entries):
    return {key: value for key, value in entries.items() if key != value and fits(key, value)}


def correct(phrases):
    phrases.update({key: value for key, value in UPSTREAM_TYPOS.items() if key in phrases})


def exceptions(chars, phrases):
    # 短词先定，长词才能借用短词的结果
    kept = Longest(chars)
    for key, value in sorted(phrases.items(), key=lambda entry: (len(entry[0]), entry[0])):
        if fits(key, value) and kept.convert(key) != value:
            kept.add(key, value)
    return kept.phrases


def with_guards(kept, phrases, frequencies):
    # “思念”自己不会转错，但少了它，后半截的“念”会跟下一个字凑成“念的”，变成“唸的”
    openings = {key[:width] for key in kept for width in range(1, len(key))}
    guards = {
        key: value for key, value in phrases.items()
        if key not in kept and fits(key, value)
        and (key in LYRIC_GUARDS or frequencies.get(key, 0) >= COMMON_WORD_FREQUENCY)
        and any(key[start:] in openings for start in range(1, len(key)))
    }
    return {**kept, **guards}


def to_simplified(source):
    chars = source.first("TSCharacters")
    standard = Longest(chars, source.first("TSPhrases"))
    taiwan = reverse(source.table("TWVariants"))
    # 台湾把“着”写成“著”，反过来只有“著”需要换，其余异体字上面的字表已经收了
    single = changed({**chars, "著": taiwan["著"], **SIMPLIFIED_EXTRAS})
    phrases = dict(source.first("TSPhrases"))
    for name in ("TWVariantsRevPhrases", "HKVariantsRevPhrases"):
        phrases.update({key: standard.convert(value) for key, value in source.first(name).items()})
    phrases = {key: substitute(value, SIMPLIFIED_EXTRAS) for key, value in phrases.items()}
    phrases.update(SIMPLIFIED_EXTRA_PHRASES)
    correct(phrases)
    return single, exceptions(single, phrases)


def to_traditional(source):
    taiwan, hong_kong = changed(source.first("TWVariants")), changed(source.first("HKVariants"))
    shared = {key: value for key, value in taiwan.items() if hong_kong.get(key) == value}
    single = {key: substitute(value, shared) for key, value in changed(source.first("STCharacters")).items()}
    single = changed({**shared, **single})
    standard = Longest(source.first("TSCharacters"), source.first("TSPhrases"))
    phrases = {}
    for name in ("HKPhrases", "TWPhrases"):
        for key, values in source.table(name).items():
            for word in [key, *values]:
                if len(word) > 1:
                    phrases.setdefault(standard.convert(word), word)
    phrases.update(source.first("STPhrases"))
    phrases = {key: substitute(value, shared) for key, value in phrases.items()}
    simplified_form, traditional_form = INTERCHANGEABLE
    phrases = {key: value.replace(traditional_form, simplified_form) for key, value in phrases.items()}
    correct(phrases)
    kept = with_guards(exceptions(single, phrases), phrases, source.frequencies())
    own = lambda variants: {key: value for key, value in variants.items() if key not in shared}
    return single, kept, own(taiwan), own(hong_kong)


def pairs(chars):
    return "".join(key + value for key, value in sorted(chars.items()))


def lines(phrases):
    grouped = {}
    for key, value in sorted(phrases.items()):
        grouped.setdefault(key[0], []).append(key + value)
    return "\n".join(" ".join(entries) for entries in grouped.values())


def main():
    source = Source(pathlib.Path(sys.argv[1]) if len(sys.argv) > 1 else None)
    OUTPUT.mkdir(parents=True, exist_ok=True)
    single, phrases = to_simplified(source)
    tables = {"to-simplified.txt": [pairs(single), lines(phrases)]}
    single, phrases, taiwan, hong_kong = to_traditional(source)
    tables["to-traditional.txt"] = [pairs(single), lines(phrases), pairs(taiwan), pairs(hong_kong)]
    for name, blocks in tables.items():
        (OUTPUT / name).write_text("\n\n".join(blocks) + "\n", "utf-8", newline="\n")
        print(name, [len(block.split()) if index == 1 else len(block) // 2 for index, block in enumerate(blocks)])
    (OUTPUT / "LICENSE").write_text(source.read(OPENCC, "LICENSE"), "utf-8", newline="\n")


if __name__ == "__main__":
    main()
