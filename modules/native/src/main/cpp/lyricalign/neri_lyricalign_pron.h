#pragma once

#include <cstddef>
#include <cstdint>
#include <string>
#include <string_view>
#include <vector>

namespace neri::lyricalign {

enum class Language { kMandarin = 0, kEnglish = 1, kJapanese = 2, kCantonese = 3 };

/** 数据文件里的一小段，不持有内存 */
struct Bytes {
    const uint8_t* data = nullptr;
    std::size_t size = 0;

    const uint8_t* begin() const { return data; }
    const uint8_t* end() const { return data + size; }
    uint8_t operator[](std::size_t index) const { return data[index]; }
};

/**
 * 把歌词文字查成模型认识的读音符号
 *
 * 直接在数据文件的内容里查找，不展开成别的结构，所以可以映射文件后马上使用，
 * 对象存在期间这块内存必须一直有效
 */
class PronunciationTable {
public:
    /** 内容不对时 valid() 为 false */
    PronunciationTable(const uint8_t* data, std::size_t size);

    bool valid() const { return valid_; }

    /**
     * 查一行歌词。unitEnds[i] 是第 i 个字在 text 里的终点，空格算在它前面的字里
     * 返回每个字的符号编号，标点和读不出的字是空的
     * language 决定汉字按哪种语言读，英文单词在哪种语言里都能读，数字除了日语里的 2人、6畳 都按英文读；数据文件里没有粤语时，按粤语读的汉字都是空的
     */
    std::vector<std::vector<int>> read(
        std::u16string_view text,
        const std::vector<int>& unitEnds,
        Language language
    ) const;

private:
    struct Reading {
        int length;
        Bytes kana;
    };

    struct Spelling {
        std::string_view letters;
        Bytes symbols;
    };

    /** 每个汉字的默认读音 */
    struct Hanzi {
        std::vector<Bytes> syllables;
        const uint8_t* index = nullptr;

        /** 没有读音的字是空的 */
        Bytes read(char16_t character) const;
    };

    using UnitSymbols = std::vector<std::vector<int>>;

    bool loadCantonese(Bytes section);
    int findCantoneseWord(std::u16string_view word) const;

    void readHanzi(std::u16string_view text, const std::vector<int>& owner, UnitSymbols& out) const;
    void readCantonese(std::u16string_view text, const std::vector<int>& owner, UnitSymbols& out) const;
    std::u16string readJapaneseLine(std::u16string_view text, const std::vector<int>& owner, UnitSymbols& out) const;
    void readJapanese(std::u16string_view text, const std::vector<int>& owner, UnitSymbols& out) const;
    void readWords(std::u16string_view text, const std::vector<int>& owner, UnitSymbols& out) const;

    std::size_t readKanjiRun(
        std::u16string_view text,
        std::size_t start,
        const std::vector<int>& owner,
        std::vector<std::vector<uint8_t>>& kana
    ) const;
    static std::vector<uint8_t> inflectionAt(std::u16string_view text, std::size_t at);
    std::size_t countGlossedKanji(
        std::u16string_view run,
        const std::vector<uint8_t>& gloss,
        const std::vector<uint8_t>& after
    ) const;
    void appendKana(const std::vector<uint8_t>& kana, std::vector<int>& out) const;

    void spellWord(const std::string& word, std::vector<int>& out) const;
    void guessSpelling(std::string_view letters, std::vector<int>& out) const;
    bool findWord(std::string_view word, Bytes& out) const;

    int compareKanji(int index, std::u16string_view kanji, const uint8_t* after, int afterCount) const;
    int findKanji(std::u16string_view kanji, const uint8_t* after, int afterCount) const;
    int bestKanji(std::u16string_view kanji, const uint8_t* after, int afterCount, bool insideRun) const;
    std::vector<Reading> splitKanji(std::u16string_view kanji, const uint8_t* after, int afterCount) const;

    bool valid_ = false;
    Hanzi mandarin_;

    Hanzi cantonese_;
    const uint8_t* cantoneseWords_ = nullptr;
    const uint8_t* cantoneseReadings_ = nullptr;
    std::vector<uint32_t> cantoneseWordAt_;
    int longestCantoneseWord_ = 0;

    const char* words_ = nullptr;
    const uint8_t* wordSymbols_ = nullptr;
    std::vector<uint32_t> wordAt_;
    std::vector<uint32_t> wordSymbolsAt_;
    std::vector<Spelling> spellings_;

    std::vector<Bytes> kana_;
    Bytes vowels_;
    Bytes glide_;
    const uint8_t* kanji_ = nullptr;
    const uint8_t* after_ = nullptr;
    const uint8_t* readings_ = nullptr;
    const uint8_t* cost_ = nullptr;
    std::vector<uint32_t> kanjiAt_;
    std::vector<uint32_t> afterAt_;
    std::vector<uint32_t> readingsAt_;
    int longestKanji_ = 1;
};

} // namespace neri::lyricalign
