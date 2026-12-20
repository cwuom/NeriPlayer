#include "lyricalign/neri_lyricalign_pron.h"

#include <algorithm>
#include <cstring>

namespace neri::lyricalign {
namespace {

constexpr char kMagic[] = {'N', 'P', 'R', '1'};
/** 粤语接在文件末尾，不认识它的旧版本读到前面就停了 */
constexpr char kCantoneseMagic[] = {'Y', 'U', 'E', '1'};
constexpr int kHanziFirst = 0x3400;
constexpr int kHanziCount = 0xA000 - kHanziFirst;
constexpr int kKanaFirst = 0x30A0;
constexpr int kKanaCount = 0x60;
constexpr int kHiraganaToKatakana = 0x60;
constexpr uint8_t kLongVowelMark = 0xFC;
constexpr int kMaxInflection = 2;
/** 表里没有的单个汉字，比任何查得到的读法都差 */
constexpr float kUnknownKanjiCost = 30.0f;
constexpr float kCostScale = 8.0f;
/** 注音里一个汉字最多这么多拍：承(うけたまわ)。再长就是唱出来的词 */
constexpr int kMaxBeatsPerKanji = 5;
/** 同一拍连着这么多次是垫词：夏(ラララ)。母(はは) 还是注音 */
constexpr int kHummedBeats = 3;

bool isKanji(char16_t c) {
    return (c >= 0x3400 && c <= 0x9FFF) || c == u'々' || c == u'〆' || c == u'ヶ';
}

bool isHiragana(char16_t c) {
    return c >= u'ぁ' && c <= u'ゖ';
}

bool isKatakana(char16_t c) {
    return c >= u'ァ' && c <= u'ヺ';
}

/** 1/3、3.5 的后半截不单独当数字 */
bool isNumberMark(char16_t c) {
    return c == u'.' || c == u',' || c == u'/' || c == u':';
}

bool isSmallKana(uint8_t low) {
    constexpr std::u16string_view kSmall = u"ァィゥェォャュョヮ";
    return kSmall.find(static_cast<char16_t>(0x3000 | low)) != std::u16string_view::npos;
}

bool isWordCharacter(char16_t c) {
    return (c >= u'a' && c <= u'z') || (c >= u'A' && c <= u'Z') || (c >= u'0' && c <= u'9');
}

bool isApostrophe(char16_t c) {
    return c == u'\'' || c == u'’';
}

char lowerAscii(char16_t c) {
    if (isApostrophe(c)) {
        return '\'';
    }
    return static_cast<char>(c >= u'A' && c <= u'Z' ? c + 32 : c);
}

bool endsWith(std::string_view text, std::string_view suffix) {
    return text.size() >= suffix.size() && text.substr(text.size() - suffix.size()) == suffix;
}

std::string_view withoutQuotes(std::string_view word) {
    const std::size_t first = word.find_first_not_of('\'');
    return first == std::string_view::npos
        ? std::string_view()
        : word.substr(first, word.find_last_not_of('\'') - first + 1);
}

bool isOpeningBracket(char16_t c) {
    return c == u'(' || c == u'（';
}

bool isClosingBracket(char16_t c) {
    return c == u')' || c == u'）';
}

bool isDigit(char16_t c) {
    return c >= u'0' && c <= u'9';
}

/** 没有 0 开头、不超过四位的数字写成汉字：110 是 百十；别的返回空的 */
std::u16string kanjiNumber(std::u16string_view digits) {
    constexpr std::u16string_view kDigits = u"〇一二三四五六七八九";
    constexpr std::u16string_view kPlaces = u"　十百千";
    if (digits.empty() || digits.size() > kPlaces.size() || digits[0] == u'0') {
        return {};
    }
    std::u16string number;
    for (std::size_t i = 0; i < digits.size(); ++i) {
        const int digit = digits[i] - u'0';
        const std::size_t place = digits.size() - 1 - i;
        if (digit > 1 || (digit == 1 && place == 0)) {
            number += kDigits[digit];
        }
        if (digit > 0 && place > 0) {
            number += kPlaces[place];
        }
    }
    return number;
}

/** 每一拍从哪里开始，最后多一个总长 */
std::vector<int> beatsOf(const std::vector<uint8_t>& kana) {
    std::vector<int> beats;
    for (int i = 0; i < static_cast<int>(kana.size()); ++i) {
        if (i == 0 || (!isSmallKana(kana[i]) && kana[i] != kLongVowelMark)) {
            beats.push_back(i);
        }
    }
    beats.push_back(static_cast<int>(kana.size()));
    return beats;
}

/** 有没有同一拍连着好几次 */
bool isHummed(const std::vector<uint8_t>& kana, const std::vector<int>& beats) {
    int repeated = 1;
    for (std::size_t i = 1; i + 1 < beats.size() && repeated < kHummedBeats; ++i) {
        const bool same = std::equal(
            kana.begin() + beats[i - 1], kana.begin() + beats[i], kana.begin() + beats[i], kana.begin() + beats[i + 1]
        );
        repeated = same ? repeated + 1 : 1;
    }
    return repeated >= kHummedBeats;
}

/** [at] 处的括号里全是假名时返回它们，[at] 移到括号后面；不是这样时返回空的 */
std::vector<uint8_t> takeBracketedKana(std::u16string_view text, std::size_t& at) {
    if (at >= text.size() || !isOpeningBracket(text[at])) {
        return {};
    }
    std::vector<uint8_t> kana;
    std::size_t i = at + 1;
    for (; i < text.size() && !isClosingBracket(text[i]); ++i) {
        const char16_t sound = isHiragana(text[i]) ? static_cast<char16_t>(text[i] + kHiraganaToKatakana) : text[i];
        const bool isSpace = sound == u' ' || sound == u'　';
        if (!isSpace && !isKatakana(sound) && sound != u'ー') {
            return {};
        }
        if (!isSpace) {
            kana.push_back(static_cast<uint8_t>(sound & 255));
        }
    }
    if (i == text.size() || kana.empty()) {
        return {};
    }
    at = i + 1;
    return kana;
}

/** は 和 へ 当助词时读作 ワ 和 エ。后面跟着这些假名时多半是词头，不是助词 */
char16_t particleSound(char16_t c, char16_t previous, char16_t next) {
    constexpr std::u16string_view kStartsWithHa = u"じずなるしやらねれげくぐがか";
    constexpr std::u16string_view kStartsWithHe = u"やんこ";
    if (c == u'は' && (isKanji(previous) || kStartsWithHa.find(next) == std::u16string_view::npos)) {
        return u'ワ';
    }
    if (c == u'へ' && previous != u' ' && kStartsWithHe.find(next) == std::u16string_view::npos) {
        return u'エ';
    }
    return isHiragana(c) ? static_cast<char16_t>(c + kHiraganaToKatakana) : c;
}

/** 名词后面常见的助词；[kana] 是平假名编码的低 8 位 */
bool isNounParticle(uint8_t kana) {
    constexpr std::u16string_view kParticles = u"のをにはでもがへとだ";
    return std::any_of(kParticles.begin(), kParticles.end(), [kana](char16_t c) { return (c & 255) == kana; });
}

/** 顺序读取数据文件，越界之后 ok 变成 false，再读什么都是空的 */
struct Reader {
    const uint8_t* cursor;
    const uint8_t* end;
    bool ok = true;

    Bytes take(std::size_t count) {
        if (static_cast<std::size_t>(end - cursor) < count) {
            ok = false;
            return {};
        }
        const Bytes part{cursor, count};
        cursor += count;
        return part;
    }

    uint32_t number() {
        const Bytes raw = take(4);
        return ok ? raw[0] | raw[1] << 8 | raw[2] << 16 | static_cast<uint32_t>(raw[3]) << 24 : 0;
    }

    Bytes block() { return take(number()); }
};

/** 一串 [长度, 内容] */
bool readList(Bytes source, std::size_t count, std::vector<Bytes>& out) {
    Reader reader{source.begin(), source.end()};
    for (std::size_t i = 0; i < count && reader.ok; ++i) {
        const Bytes length = reader.take(1);
        out.push_back(reader.ok ? reader.take(length[0]) : Bytes{});
    }
    return reader.ok && out.size() == count;
}

int shortAt(const uint8_t* values, std::size_t index) {
    return values[2 * index] | values[2 * index + 1] << 8;
}

bool allBelow(const uint8_t* values, std::size_t count, uint32_t limit) {
    for (std::size_t i = 0; i < count; ++i) {
        if (static_cast<uint32_t>(shortAt(values, i)) >= limit) {
            return false;
        }
    }
    return true;
}

/** 每项的长度换成每项的起点，最后多一个总长 */
std::vector<uint32_t> startsOf(Bytes lengths, int shift = 0, int mask = 255) {
    std::vector<uint32_t> starts(lengths.size + 1);
    for (std::size_t i = 0; i < lengths.size; ++i) {
        starts[i + 1] = starts[i] + ((lengths[i] >> shift) & mask);
    }
    return starts;
}

} // namespace

PronunciationTable::PronunciationTable(const uint8_t* data, std::size_t size) {
    Reader reader{data, data + size};
    const Bytes magic = reader.take(sizeof(kMagic));
    if (!reader.ok || std::memcmp(magic.data, kMagic, sizeof(kMagic)) != 0) {
        return;
    }
    const uint32_t syllableCount = reader.number();
    const Bytes syllables = reader.block();
    mandarin_.index = reader.take(static_cast<std::size_t>(kHanziCount) * 2).data;

    const uint32_t wordCount = reader.number();
    const Bytes wordLengths = reader.block();
    const Bytes words = reader.block();
    const Bytes symbolLengths = reader.block();
    const Bytes symbols = reader.block();

    const uint32_t spellingCount = reader.number();
    const Bytes spellings = reader.block();
    const Bytes kana = reader.block();
    vowels_ = reader.block();
    glide_ = reader.block();

    const uint32_t kanjiCount = reader.number();
    const Bytes keyLengths = reader.block();
    const Bytes kanji = reader.block();
    const Bytes after = reader.block();
    const Bytes readingLengths = reader.block();
    const Bytes readings = reader.block();
    const Bytes cost = reader.block();

    const bool countsMatch = wordLengths.size == wordCount && symbolLengths.size == wordCount &&
        keyLengths.size == kanjiCount && readingLengths.size == kanjiCount && cost.size == kanjiCount &&
        glide_.size == 3;
    if (!reader.ok || !countsMatch) {
        return;
    }

    wordAt_ = startsOf(wordLengths);
    wordSymbolsAt_ = startsOf(symbolLengths);
    kanjiAt_ = startsOf(keyLengths, 4, 15);
    afterAt_ = startsOf(keyLengths, 0, 15);
    readingsAt_ = startsOf(readingLengths);
    const bool lengthsMatch = wordAt_.back() == words.size && wordSymbolsAt_.back() == symbols.size &&
        static_cast<std::size_t>(kanjiAt_.back()) * 2 == kanji.size && afterAt_.back() == after.size &&
        readingsAt_.back() == readings.size;
    std::vector<Bytes> rules;
    if (!lengthsMatch || !readList(syllables, syllableCount, mandarin_.syllables) || !readList(kana, kKanaCount, kana_) ||
        !readList(spellings, static_cast<std::size_t>(spellingCount) * 2, rules)) {
        return;
    }
    if (!allBelow(mandarin_.index, kHanziCount, syllableCount) || !loadCantonese({reader.cursor, static_cast<std::size_t>(reader.end - reader.cursor)})) {
        return;
    }
    for (std::size_t i = 0; i < rules.size(); i += 2) {
        spellings_.push_back({{reinterpret_cast<const char*>(rules[i].data), rules[i].size}, rules[i + 1]});
    }
    for (const uint8_t length : keyLengths) {
        longestKanji_ = std::max(longestKanji_, length >> 4);
    }
    words_ = reinterpret_cast<const char*>(words.data);
    wordSymbols_ = symbols.data;
    kanji_ = kanji.data;
    after_ = after.data;
    readings_ = readings.data;
    cost_ = cost.data;
    valid_ = true;
}

/** 没有粤语的数据文件也是好的；有却读不通就是损坏了 */
bool PronunciationTable::loadCantonese(Bytes section) {
    if (section.size == 0) {
        return true;
    }
    Reader reader{section.begin(), section.end()};
    const Bytes magic = reader.take(sizeof(kCantoneseMagic));
    if (!reader.ok || std::memcmp(magic.data, kCantoneseMagic, sizeof(kCantoneseMagic)) != 0) {
        return false;
    }
    const uint32_t syllableCount = reader.number();
    const Bytes syllables = reader.block();
    const Bytes index = reader.take(static_cast<std::size_t>(kHanziCount) * 2);
    const Bytes lengths = reader.block();
    const Bytes words = reader.block();
    const Bytes readings = reader.block();
    if (!reader.ok || !readList(syllables, syllableCount, cantonese_.syllables)) {
        return false;
    }
    cantoneseWordAt_ = startsOf(lengths);
    const std::size_t characters = cantoneseWordAt_.back();
    if (words.size != characters * 2 || readings.size != characters * 2 ||
        !allBelow(index.data, kHanziCount, syllableCount) || !allBelow(readings.data, characters, syllableCount)) {
        return false;
    }
    cantonese_.index = index.data;
    cantoneseWords_ = words.data;
    cantoneseReadings_ = readings.data;
    longestCantoneseWord_ = lengths.size == 0 ? 0 : *std::max_element(lengths.begin(), lengths.end());
    return true;
}

Bytes PronunciationTable::Hanzi::read(char16_t character) const {
    const int position = character - kHanziFirst;
    return index == nullptr || position < 0 || position >= kHanziCount ? Bytes{} : syllables[shortAt(index, position)];
}

std::vector<std::vector<int>> PronunciationTable::read(
    std::u16string_view text,
    const std::vector<int>& unitEnds,
    Language language
) const {
    UnitSymbols out(unitEnds.size());
    std::vector<int> owner;
    for (std::size_t unit = 0; unit < unitEnds.size(); ++unit) {
        const std::size_t end = std::min(static_cast<std::size_t>(std::max(unitEnds[unit], 0)), text.size());
        owner.resize(std::max(end, owner.size()), static_cast<int>(unit));
    }
    if (!valid_) {
        return out;
    }
    const std::u16string_view covered = text.substr(0, owner.size());
    if (language == Language::kMandarin) {
        readHanzi(covered, owner, out);
    } else if (language == Language::kJapanese) {
        const std::u16string words = readJapaneseLine(covered, owner, out);
        readWords(words, owner, out);
        return out;
    } else if (language == Language::kCantonese) {
        readCantonese(covered, owner, out);
    }
    readWords(covered, owner, out);
    return out;
}

void PronunciationTable::readHanzi(
    std::u16string_view text,
    const std::vector<int>& owner,
    UnitSymbols& out
) const {
    for (std::size_t i = 0; i < text.size(); ++i) {
        const Bytes syllable = mandarin_.read(text[i]);
        out[owner[i]].insert(out[owner[i]].end(), syllable.begin(), syllable.end());
    }
}

/** 从左到右，每次取表里最长的词；不在词里的字用默认读音 */
void PronunciationTable::readCantonese(
    std::u16string_view text,
    const std::vector<int>& owner,
    UnitSymbols& out
) const {
    for (std::size_t i = 0; i < text.size();) {
        int length = static_cast<int>(std::min<std::size_t>(longestCantoneseWord_, text.size() - i));
        int word = -1;
        while (length > 1 && (word = findCantoneseWord(text.substr(i, length))) < 0) {
            --length;
        }
        length = std::max(length, 1);
        for (int k = 0; k < length; ++k, ++i) {
            const Bytes syllable = word < 0
                ? cantonese_.read(text[i])
                : cantonese_.syllables[shortAt(cantoneseReadings_, cantoneseWordAt_[word] + k)];
            out[owner[i]].insert(out[owner[i]].end(), syllable.begin(), syllable.end());
        }
    }
}

/** 词按文字排序，短的在前 */
int PronunciationTable::findCantoneseWord(std::u16string_view word) const {
    const auto compare = [&](int index) {
        const uint32_t from = cantoneseWordAt_[index];
        const int length = static_cast<int>(cantoneseWordAt_[index + 1] - from);
        for (int i = 0; i < std::min(length, static_cast<int>(word.size())); ++i) {
            if (const int difference = shortAt(cantoneseWords_, from + i) - word[i]; difference != 0) {
                return difference;
            }
        }
        return length - static_cast<int>(word.size());
    };
    const int count = static_cast<int>(cantoneseWordAt_.size()) - 1;
    int low = 0;
    int high = count;
    while (low < high) {
        const int middle = (low + high) / 2;
        if (compare(middle) < 0) {
            low = middle + 1;
        } else {
            high = middle;
        }
    }
    return low < count && compare(low) == 0 ? low : -1;
}

/**
 * 后面跟着汉字或假名的数字按日语读：2人 查 二人，读 ふたり
 *
 * 返回还没有读的文字，读过的数字换成了空格
 */
std::u16string PronunciationTable::readJapaneseLine(
    std::u16string_view text,
    const std::vector<int>& owner,
    UnitSymbols& out
) const {
    std::u16string words(text);
    std::u16string spelled;
    std::vector<int> spelledOwner;
    for (std::size_t start = 0; start < text.size();) {
        std::size_t end = start;
        while (end < text.size() && isDigit(text[end])) {
            ++end;
        }
        const bool isCounted = end > start && end < text.size() &&
            (isKanji(text[end]) || isHiragana(text[end]) || isKatakana(text[end])) &&
            (start == 0 || !(isWordCharacter(text[start - 1]) || isNumberMark(text[start - 1])));
        const std::u16string number = isCounted ? kanjiNumber(text.substr(start, end - start)) : std::u16string();
        end = std::max(end, start + 1);
        if (number.empty()) {
            spelled += text.substr(start, end - start);
            spelledOwner.insert(spelledOwner.end(), owner.begin() + start, owner.begin() + end);
        } else {
            spelled += number;
            spelledOwner.insert(spelledOwner.end(), number.size(), owner[start]);
            std::fill(words.begin() + start, words.begin() + end, u' ');
        }
        start = end;
    }
    readJapanese(spelled, spelledOwner, out);
    return words;
}

void PronunciationTable::readJapanese(
    std::u16string_view text,
    const std::vector<int>& owner,
    UnitSymbols& out
) const {
    std::vector<std::vector<uint8_t>> kana(out.size());
    // 汉字带着注音时，后面的助词前面是汉字，不是括号
    char16_t previous = u' ';
    for (std::size_t i = 0; i < text.size();) {
        if (isKanji(text[i])) {
            previous = text[i];
            i = readKanjiRun(text, i, owner, kana);
            continue;
        }
        const char16_t next = i + 1 < text.size() ? text[i + 1] : u' ';
        const char16_t sound = particleSound(text[i], previous, next);
        if (sound >= kKanaFirst && sound < kKanaFirst + kKanaCount) {
            kana[owner[i]].push_back(static_cast<uint8_t>(sound & 255));
        }
        previous = text[i];
        ++i;
    }
    for (std::size_t unit = 0; unit < kana.size(); ++unit) {
        appendKana(kana[unit], out[unit]);
    }
}

/**
 * 读从 start 开始的一串汉字，返回读到哪里
 *
 * 后面的括号里是注音时用它的读法，宙(そら) 里的括号不再唱一遍
 */
std::size_t PronunciationTable::readKanjiRun(
    std::u16string_view text,
    std::size_t start,
    const std::vector<int>& owner,
    std::vector<std::vector<uint8_t>>& kana
) const {
    std::size_t end = start;
    while (end < text.size() && isKanji(text[end])) {
        ++end;
    }
    const std::u16string_view run = text.substr(start, end - start);
    std::size_t afterGloss = end;
    const std::vector<uint8_t> gloss = takeBracketedKana(text, afterGloss);
    const std::size_t glossed = gloss.empty() ? 0 : countGlossedKanji(run, gloss, inflectionAt(text, afterGloss));

    std::size_t position = start;
    const auto give = [&](std::size_t length, const std::vector<uint8_t>& reading) {
        const std::vector<int> beats = beatsOf(reading);
        for (std::size_t i = 0; i < length; ++i, ++position) {
            const int from = beats[(beats.size() - 1) * i / length];
            const int to = beats[(beats.size() - 1) * (i + 1) / length];
            std::vector<uint8_t>& target = kana[owner[position]];
            target.insert(target.end(), reading.begin() + from, reading.begin() + to);
        }
    };
    const std::vector<uint8_t> after = glossed > 0 ? std::vector<uint8_t>() : inflectionAt(text, end);
    for (const Reading& reading : splitKanji(run.substr(0, run.size() - glossed), after.data(), static_cast<int>(after.size()))) {
        give(reading.length, {reading.kana.begin(), reading.kana.end()});
    }
    if (glossed == 0) {
        return end;
    }
    give(glossed, gloss);
    return afterGloss;
}

/** 从 [at] 开始的送假名，平假名编码的低 8 位 */
std::vector<uint8_t> PronunciationTable::inflectionAt(std::u16string_view text, std::size_t at) {
    std::vector<uint8_t> after;
    while (after.size() < kMaxInflection && at < text.size() && isHiragana(text[at])) {
        after.push_back(static_cast<uint8_t>(text[at++] & 255));
    }
    return after;
}

/** 注音管着这一串的最后几个汉字；不是注音时返回 0 */
std::size_t PronunciationTable::countGlossedKanji(
    std::u16string_view run,
    const std::vector<uint8_t>& gloss,
    const std::vector<uint8_t>& after
) const {
    const std::vector<int> beats = beatsOf(gloss);
    const std::size_t beatCount = beats.size() - 1;
    if (beatCount > run.size() * kMaxBeatsPerKanji || isHummed(gloss, beats)) {
        return 0;
    }
    for (std::size_t length = run.size(); length > 0; --length) {
        std::vector<uint8_t> usual;
        for (const Reading& reading : splitKanji(run.substr(run.size() - length), after.data(), static_cast<int>(after.size()))) {
            usual.insert(usual.end(), reading.kana.begin(), reading.kana.end());
        }
        if (usual == gloss) {
            return length;
        }
    }
    // 字典里没有这种读法：宙(そら)。一个字至少一拍
    return std::min(run.size(), beatCount);
}

void PronunciationTable::appendKana(const std::vector<uint8_t>& kana, std::vector<int>& out) const {
    for (const uint8_t character : kana) {
        const int index = (0x3000 | character) - kKanaFirst;
        // 只有数据文件损坏时才会不是片假名
        if (index < 0 || index >= kKanaCount) {
            continue;
        }
        Bytes symbols = kana_[index];
        // 拗音要换掉前一个假名的元音
        if (isSmallKana(character) && !out.empty()) {
            if (std::find(vowels_.begin(), vowels_.end(), out.back()) != vowels_.end()) {
                out.pop_back();
            }
            const bool glideAbsorbed = symbols.size > 0 && symbols[0] == glide_[0] && !out.empty() &&
                (out.back() == glide_[1] || out.back() == glide_[2]);
            if (glideAbsorbed) {
                symbols = {symbols.data + 1, symbols.size - 1};
            }
        }
        out.insert(out.end(), symbols.begin(), symbols.end());
    }
}

void PronunciationTable::readWords(
    std::u16string_view text,
    const std::vector<int>& owner,
    UnitSymbols& out
) const {
    for (std::size_t start = 0; start < text.size();) {
        if (!isWordCharacter(text[start])) {
            ++start;
            continue;
        }
        std::size_t end = start;
        std::string word;
        while (end < text.size() && (isWordCharacter(text[end]) || isApostrophe(text[end]))) {
            word += lowerAscii(text[end]);
            ++end;
        }
        std::vector<int> symbols;
        spellWord(word, symbols);
        // 一个词拆在几个字里时，符号按字母数分
        const std::size_t length = end - start;
        for (std::size_t from = start; from < end;) {
            std::size_t to = from;
            while (to < end && owner[to] == owner[from]) {
                ++to;
            }
            std::vector<int>& target = out[owner[from]];
            target.insert(
                target.end(),
                symbols.begin() + static_cast<std::ptrdiff_t>(symbols.size() * (from - start) / length),
                symbols.begin() + static_cast<std::ptrdiff_t>(symbols.size() * (to - start) / length)
            );
            from = to;
        }
        start = end;
    }
}

void PronunciationTable::spellWord(const std::string& word, std::vector<int>& out) const {
    constexpr const char* kDigits[] = {
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine"
    };
    Bytes symbols;
    const bool isNumber = std::all_of(word.begin(), word.end(), [](char c) { return c >= '0' && c <= '9'; });
    if (isNumber) {
        for (const char digit : word) {
            if (findWord(kDigits[digit - '0'], symbols)) {
                out.insert(out.end(), symbols.begin(), symbols.end());
            }
        }
        return;
    }
    const std::string bare(withoutQuotes(word));
    std::string letters = word;
    letters.erase(std::remove(letters.begin(), letters.end(), '\''), letters.end());
    // singin' 和 singin 都当作 singing
    const bool droppedG = endsWith(word, "in'") || endsWith(word, "in");
    const bool known = findWord(word, symbols) || findWord(bare, symbols) ||
        (droppedG && findWord(bare + "g", symbols)) || findWord(letters, symbols);
    if (known) {
        out.insert(out.end(), symbols.begin(), symbols.end());
    } else {
        guessSpelling(letters, out);
    }
}

/** 词典里没有的词按拼写猜，规则里长的排在前面 */
void PronunciationTable::guessSpelling(std::string_view letters, std::vector<int>& out) const {
    for (std::size_t i = 0; i < letters.size();) {
        const std::string_view rest = letters.substr(i);
        const auto rule = std::find_if(spellings_.begin(), spellings_.end(), [&](const Spelling& spelling) {
            return !spelling.letters.empty() && rest.substr(0, spelling.letters.size()) == spelling.letters;
        });
        if (rule == spellings_.end()) {
            ++i;
            continue;
        }
        out.insert(out.end(), rule->symbols.begin(), rule->symbols.end());
        i += rule->letters.size();
    }
}

bool PronunciationTable::findWord(std::string_view word, Bytes& out) const {
    const auto wordAt = [&](int index) {
        return std::string_view(words_ + wordAt_[index], wordAt_[index + 1] - wordAt_[index]);
    };
    const int count = static_cast<int>(wordAt_.size()) - 1;
    int low = 0;
    int high = count;
    while (low < high) {
        const int middle = (low + high) / 2;
        if (wordAt(middle) < word) {
            low = middle + 1;
        } else {
            high = middle;
        }
    }
    if (low == count || wordAt(low) != word) {
        return false;
    }
    out = {wordSymbols_ + wordSymbolsAt_[low], wordSymbolsAt_[low + 1] - wordSymbolsAt_[low]};
    return true;
}

/** 键按 (汉字, 后面的假名) 排序 */
int PronunciationTable::compareKanji(
    int index,
    std::u16string_view kanji,
    const uint8_t* after,
    int afterCount
) const {
    const int kanjiLength = static_cast<int>(kanjiAt_[index + 1] - kanjiAt_[index]);
    const uint8_t* storedKanji = kanji_ + static_cast<std::size_t>(kanjiAt_[index]) * 2;
    const int wanted = static_cast<int>(kanji.size());
    for (int i = 0; i < std::min(kanjiLength, wanted); ++i) {
        const int stored = storedKanji[2 * i] | storedKanji[2 * i + 1] << 8;
        if (stored != kanji[i]) {
            return stored < kanji[i] ? -1 : 1;
        }
    }
    if (kanjiLength != wanted) {
        return kanjiLength < wanted ? -1 : 1;
    }
    const int storedCount = static_cast<int>(afterAt_[index + 1] - afterAt_[index]);
    const uint8_t* storedAfter = after_ + afterAt_[index];
    for (int i = 0; i < std::min(storedCount, afterCount); ++i) {
        if (storedAfter[i] != after[i]) {
            return storedAfter[i] < after[i] ? -1 : 1;
        }
    }
    return storedCount - afterCount;
}

int PronunciationTable::findKanji(std::u16string_view kanji, const uint8_t* after, int afterCount) const {
    const int count = static_cast<int>(kanjiAt_.size()) - 1;
    int low = 0;
    int high = count;
    while (low < high) {
        const int middle = (low + high) / 2;
        if (compareKanji(middle, kanji, after, afterCount) < 0) {
            low = middle + 1;
        } else {
            high = middle;
        }
    }
    return low < count && compareKanji(low, kanji, after, afterCount) == 0 ? low : -1;
}

/**
 * 先按后面两个假名找，找不到再放宽
 *
 * 不在一串汉字开头、后面又没有假名或者接着助词时，是复合词的后半截，优先用后缀读音：冷蔵庫の 的 庫 读 コ。
 * 后面两个假名都对得上的是动词，比如 百円落とせ 的 落，不算
 */
int PronunciationTable::bestKanji(
    std::u16string_view kanji,
    const uint8_t* after,
    int afterCount,
    bool insideRun
) const {
    constexpr uint8_t kInsideRun = 0;
    const bool isVerb = afterCount == kMaxInflection && findKanji(kanji, after, kMaxInflection) >= 0;
    if (insideRun && (afterCount == 0 || (isNounParticle(after[0]) && !isVerb))) {
        if (const int found = findKanji(kanji, &kInsideRun, 1); found >= 0) {
            return found;
        }
    }
    for (int count = std::min(afterCount, kMaxInflection); count >= 0; --count) {
        if (const int found = findKanji(kanji, after, count); found >= 0) {
            return found;
        }
    }
    return -1;
}

/** 把一串汉字切成表里有的词，总代价最小的切法最像真的 */
std::vector<PronunciationTable::Reading> PronunciationTable::splitKanji(
    std::u16string_view kanji,
    const uint8_t* after,
    int afterCount
) const {
    struct Step {
        float cost = 1e30f;
        int from = 0;
        int entry = -1;
    };
    const int count = static_cast<int>(kanji.size());
    std::vector<Step> steps(count + 1);
    steps[0].cost = 0.0f;
    for (int end = 1; end <= count; ++end) {
        for (int start = std::max(0, end - longestKanji_); start < end; ++start) {
            const int available = end == count ? afterCount : 0;
            const int entry = bestKanji(kanji.substr(start, end - start), after, available, start > 0);
            if (entry < 0 && end > start + 1) {
                continue;
            }
            const float own = entry < 0 ? kUnknownKanjiCost : static_cast<float>(cost_[entry]) / kCostScale;
            const float total = steps[start].cost + own;
            if (total < steps[end].cost) {
                steps[end] = {total, start, entry};
            }
        }
    }
    std::vector<Reading> readings;
    for (int end = count; end > 0; end = steps[end].from) {
        const int entry = steps[end].entry;
        const Bytes kana = entry < 0
            ? Bytes{}
            : Bytes{readings_ + readingsAt_[entry], readingsAt_[entry + 1] - readingsAt_[entry]};
        readings.push_back({end - steps[end].from, kana});
    }
    std::reverse(readings.begin(), readings.end());
    return readings;
}

} // namespace neri::lyricalign
