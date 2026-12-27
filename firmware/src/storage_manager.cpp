#include "storage_manager.h"
#include "protocol.h"
#include <LittleFS.h>
#include <stdlib.h>
#include <string.h>

namespace {
void* allocTemp(size_t bytes) {
    void* p = ps_malloc(bytes);
    if (p) return p;
    return malloc(bytes);
}

bool readFileExact(File& f, uint8_t* dst, size_t len) {
    size_t got = 0;
    while (got < len) {
        const size_t n = f.read(dst + got, len - got);
        if (n == 0) return false;
        got += n;
    }
    return true;
}

bool writeFileExact(File& f, const uint8_t* src, size_t len) {
    size_t put = 0;
    while (put < len) {
        const size_t n = f.write(src + put, len - put);
        if (n == 0) return false;
        put += n;
    }
    return true;
}

uint16_t clampLimit(uint16_t kb) {
    if (kb < proto::CACHE_LIMIT_MIN_KB) return proto::CACHE_LIMIT_MIN_KB;
    if (kb > proto::CACHE_LIMIT_MAX_KB) return proto::CACHE_LIMIT_MAX_KB;
    return kb;
}

bool readChatHeader(File& f, StorageManager::ChatMeta& meta, uint32_t& outSnapLen) {
    uint8_t hdr[52];
    if (!readFileExact(f, hdr, sizeof(hdr))) return false;
    const uint32_t magic = proto::readU32LE(&hdr[0]);
    const uint16_t ver = proto::readU16LE(&hdr[4]);
    if (magic != 0x56434831UL || ver != 1) return false;

    meta.pinned = (hdr[6] != 0);
    meta.chatId = proto::readU32LE(&hdr[8]);
    meta.orderSeq = proto::readU32LE(&hdr[12]);
    memcpy(meta.title, &hdr[16], StorageManager::MAX_TITLE_BYTES);
    meta.title[StorageManager::MAX_TITLE_BYTES] = '\0';
    outSnapLen = proto::readU32LE(&hdr[48]);
    return (meta.chatId != 0);
}

void writeChatHeaderBuf(uint8_t hdr[52], uint32_t chatId, bool pinned, uint32_t orderSeq,
                        const char* title, uint32_t snapLen) {
    memset(hdr, 0, 52);
    proto::writeU32LE(&hdr[0], 0x56434831UL);
    proto::writeU16LE(&hdr[4], 1);
    hdr[6] = pinned ? 1 : 0;
    hdr[7] = 0;
    proto::writeU32LE(&hdr[8], chatId);
    proto::writeU32LE(&hdr[12], orderSeq);
    if (title && title[0] != '\0') {
        size_t len = strlen(title);
        if (len > StorageManager::MAX_TITLE_BYTES) len = StorageManager::MAX_TITLE_BYTES;
        memcpy(&hdr[16], title, len);
    }
    proto::writeU32LE(&hdr[48], snapLen);
}
} // namespace

void StorageManager::copyUtf8Clipped(char* dst, size_t dstCap, const char* src, size_t srcLen) {
    if (!dst || dstCap == 0) return;
    dst[0] = '\0';
    if (!src || srcLen == 0) return;

    size_t limit = (srcLen < (dstCap - 1)) ? srcLen : (dstCap - 1);
    while (limit > 0 && limit < srcLen && ((static_cast<uint8_t>(src[limit]) & 0xC0) == 0x80)) {
        limit--;
    }
    memcpy(dst, src, limit);
    dst[limit] = '\0';
}

void StorageManager::makeChatPath(uint32_t chatId, bool tmp, char* out, size_t outCap) {
    snprintf(out, outCap, "%s/%lu.%s", kChatsDir, static_cast<unsigned long>(chatId), tmp ? "tmp" : "bin");
}

void StorageManager::makeNotePath(uint16_t noteId, bool tmp, char* out, size_t outCap) {
    snprintf(out, outCap, "%s/%u.%s", kNotesDir, static_cast<unsigned>(noteId), tmp ? "tmp" : "txt");
}

bool StorageManager::parseIdFromName(const char* name, const char* ext, uint32_t& outId) {
    if (!name || !ext) return false;
    // LittleFS File::name() may return basename or full path
    const char* slash = strrchr(name, '/');
    const char* base = slash ? (slash + 1) : name;
    const char* dot = strrchr(base, '.');
    if (!dot || strcmp(dot, ext) != 0) return false;
    const size_t numLen = static_cast<size_t>(dot - base);
    if (numLen == 0 || numLen > 10) return false;
    uint32_t val = 0;
    for (size_t i = 0; i < numLen; ++i) {
        const char c = base[i];
        if (c < '0' || c > '9') return false;
        val = val * 10U + static_cast<uint32_t>(c - '0');
    }
    outId = val;
    return true;
}

bool StorageManager::begin(uint16_t cacheLimitKb) {
    cacheLimitKb_ = clampLimit(cacheLimitKb);
    if (!LittleFS.begin(true)) {
        Serial.println("[FS] LittleFS mount FAILED");
        mounted_ = false;
        return false;
    }
    mounted_ = true;

    if (!LittleFS.exists(kChatsDir)) LittleFS.mkdir(kChatsDir);
    if (!LittleFS.exists(kNotesDir)) LittleFS.mkdir(kNotesDir);

    scanChats();
    scanNotes();
    evictIfNeeded();

    Serial.printf("[FS] LittleFS OK total=%luKB used=%luKB chats=%u(%luKB) notes=%u limit=%uKB\n",
                  static_cast<unsigned long>(getTotalKb()),
                  static_cast<unsigned long>(getUsedKb()),
                  static_cast<unsigned>(chatCount_),
                  static_cast<unsigned long>(getChatsUsedKb()),
                  static_cast<unsigned>(noteCount_),
                  static_cast<unsigned>(cacheLimitKb_));
    return true;
}

void StorageManager::setCacheLimitKb(uint16_t limitKb) {
    cacheLimitKb_ = clampLimit(limitKb);
    if (mounted_) {
        evictIfNeeded();
    }
}

uint32_t StorageManager::getChatsUsedKb() const {
    return (chatsUsedBytes_ == 0) ? 0 : ((chatsUsedBytes_ + 1023U) / 1024U);
}

uint32_t StorageManager::getTotalKb() const {
    if (!mounted_) return 0;
    return static_cast<uint32_t>(LittleFS.totalBytes() / 1024U);
}

uint32_t StorageManager::getUsedKb() const {
    if (!mounted_) return 0;
    return static_cast<uint32_t>(LittleFS.usedBytes() / 1024U);
}

void StorageManager::scanChats() {
    chatCount_ = 0;
    chatsUsedBytes_ = 0;
    nextOrderSeq_ = 1;

    File dir = LittleFS.open(kChatsDir);
    if (!dir || !dir.isDirectory()) return;

    File f = dir.openNextFile();
    while (f) {
        if (!f.isDirectory()) {
            const char* name = f.name();
            uint32_t id = 0;
            if (parseIdFromName(name, ".tmp", id)) {
                char path[40];
                makeChatPath(id, true, path, sizeof(path));
                f.close();
                LittleFS.remove(path);
                f = dir.openNextFile();
                continue;
            }
            if (parseIdFromName(name, ".bin", id)) {
                const uint32_t fsize = static_cast<uint32_t>(f.size());
                ChatMeta meta;
                uint32_t snapLen = 0;
                if (readChatHeader(f, meta, snapLen) && (kChatHeaderBytes + snapLen == fsize)) {
                    meta.fileSize = fsize;
                    if (meta.orderSeq >= nextOrderSeq_) nextOrderSeq_ = meta.orderSeq + 1;
                    chatsUsedBytes_ += fsize;
                    if (chatCount_ < MAX_LOCAL_CHATS) {
                        chats_[chatCount_++] = meta;
                    }
                }
            }
        }
        f.close();
        f = dir.openNextFile();
    }
    dir.close();
}

void StorageManager::scanNotes() {
    noteCount_ = 0;

    File dir = LittleFS.open(kNotesDir);
    if (!dir || !dir.isDirectory()) return;

    File f = dir.openNextFile();
    while (f) {
        if (!f.isDirectory()) {
            const char* name = f.name();
            uint32_t id = 0;
            if (parseIdFromName(name, ".tmp", id)) {
                char path[40];
                makeNotePath(static_cast<uint16_t>(id), true, path, sizeof(path));
                f.close();
                LittleFS.remove(path);
                f = dir.openNextFile();
                continue;
            }
            if (parseIdFromName(name, ".txt", id) && id <= 0xFFFFU && noteCount_ < MAX_NOTES) {
                NoteMeta meta;
                meta.noteId = static_cast<uint16_t>(id);
                meta.fileSize = static_cast<uint32_t>(f.size());

                // Line 1 is UTF-8 title
                char lineBuf[MAX_TITLE_BYTES + 16];
                size_t pos = 0;
                while (pos < sizeof(lineBuf) - 1 && f.available()) {
                    const int ch = f.read();
                    if (ch < 0 || ch == '\n') break;
                    if (ch == '\r') continue;
                    lineBuf[pos++] = static_cast<char>(ch);
                }
                lineBuf[pos] = '\0';
                if (pos > 0) {
                    copyUtf8Clipped(meta.title, sizeof(meta.title), lineBuf, pos);
                } else {
                    snprintf(meta.title, sizeof(meta.title), "Заметка #%u", static_cast<unsigned>(meta.noteId));
                }
                notes_[noteCount_++] = meta;
            }
        }
        f.close();
        f = dir.openNextFile();
    }
    dir.close();
}

int StorageManager::findChatIndex(uint32_t chatId) const {
    for (uint8_t i = 0; i < chatCount_; ++i) {
        if (chats_[i].chatId == chatId) return i;
    }
    return -1;
}

int StorageManager::findNoteIndex(uint16_t noteId) const {
    for (uint8_t i = 0; i < noteCount_; ++i) {
        if (notes_[i].noteId == noteId) return i;
    }
    return -1;
}

bool StorageManager::removeChatAt(int idx) {
    if (idx < 0 || idx >= chatCount_) return false;
    char path[40];
    makeChatPath(chats_[idx].chatId, false, path, sizeof(path));
    LittleFS.remove(path);

    if (chatsUsedBytes_ >= chats_[idx].fileSize) {
        chatsUsedBytes_ -= chats_[idx].fileSize;
    } else {
        chatsUsedBytes_ = 0;
    }

    for (uint8_t i = static_cast<uint8_t>(idx); i + 1 < chatCount_; ++i) {
        chats_[i] = chats_[i + 1];
    }
    chatCount_--;
    return true;
}

void StorageManager::evictIfNeeded() {
    const uint32_t limitBytes = static_cast<uint32_t>(cacheLimitKb_) * 1024U;
    while (chatsUsedBytes_ > limitBytes || chatCount_ >= MAX_LOCAL_CHATS) {
        int victim = -1;
        uint32_t oldestSeq = 0xFFFFFFFFUL;
        for (uint8_t i = 0; i < chatCount_; ++i) {
            if (chats_[i].pinned) continue; // NEVER evict pinned chats!
            if (chats_[i].orderSeq < oldestSeq) {
                oldestSeq = chats_[i].orderSeq;
                victim = i;
            }
        }
        if (victim < 0) break; // Only pinned chats left
        if (chatsUsedBytes_ <= limitBytes && chatCount_ < MAX_LOCAL_CHATS) break;
        Serial.printf("[FS] Evict unpinned chat id=%lu (%luB)\n",
                      static_cast<unsigned long>(chats_[victim].chatId),
                      static_cast<unsigned long>(chats_[victim].fileSize));
        removeChatAt(victim);
    }
}

bool StorageManager::saveChat(uint32_t chatId, const char* title, const FeedViewer& feed, bool preservePinned) {
    if (!mounted_ || chatId == 0 || !feed.hasContent()) return false;

    const int existingIdx = findChatIndex(chatId);
    bool pinned = false;
    char finalTitle[MAX_TITLE_BYTES + 1] = {};

    if (existingIdx >= 0) {
        if (preservePinned) pinned = chats_[existingIdx].pinned;
        if (title && title[0] != '\0') {
            copyUtf8Clipped(finalTitle, sizeof(finalTitle), title, strlen(title));
        } else {
            copyUtf8Clipped(finalTitle, sizeof(finalTitle), chats_[existingIdx].title, strlen(chats_[existingIdx].title));
        }
    } else {
        if (title && title[0] != '\0') {
            copyUtf8Clipped(finalTitle, sizeof(finalTitle), title, strlen(title));
        } else {
            snprintf(finalTitle, sizeof(finalTitle), "Чат #%lu", static_cast<unsigned long>(chatId));
        }
    }

    const size_t snapCap = feed.getSnapshotSize();
    if (snapCap == 0) return false;
    uint8_t* snapBuf = static_cast<uint8_t*>(allocTemp(snapCap));
    if (!snapBuf) {
        Serial.println("[FS] saveChat OOM");
        return false;
    }

    size_t snapLen = 0;
    if (!feed.exportSnapshot(snapBuf, snapCap, snapLen)) {
        free(snapBuf);
        return false;
    }

    // Evict oldest unpinned before writing if we need room
    const uint32_t newFileSize = static_cast<uint32_t>(kChatHeaderBytes + snapLen);
    const uint32_t limitBytes = static_cast<uint32_t>(cacheLimitKb_) * 1024U;
    int curExisting = existingIdx;
    while (true) {
        const uint32_t curOldSize = (curExisting >= 0) ? chats_[curExisting].fileSize : 0;
        const uint32_t projected = (chatsUsedBytes_ >= curOldSize)
            ? (chatsUsedBytes_ - curOldSize + newFileSize)
            : newFileSize;
        if (projected <= limitBytes) break;

        int victim = -1;
        uint32_t oldestSeq = 0xFFFFFFFFUL;
        for (uint8_t i = 0; i < chatCount_; ++i) {
            if (i == curExisting || chats_[i].pinned) continue;
            if (chats_[i].orderSeq < oldestSeq) {
                oldestSeq = chats_[i].orderSeq;
                victim = i;
            }
        }
        if (victim < 0) break;
        removeChatAt(victim);
        if (existingIdx >= 0) {
            curExisting = findChatIndex(chatId);
        }
    }

    const uint32_t orderSeq = nextOrderSeq_++;
    uint8_t hdr[kChatHeaderBytes];
    writeChatHeaderBuf(hdr, chatId, pinned, orderSeq, finalTitle, static_cast<uint32_t>(snapLen));

    char tmpPath[40];
    char finalPath[40];
    makeChatPath(chatId, true, tmpPath, sizeof(tmpPath));
    makeChatPath(chatId, false, finalPath, sizeof(finalPath));

    File f = LittleFS.open(tmpPath, "w");
    if (!f) {
        free(snapBuf);
        Serial.printf("[FS] open(%s) FAILED\n", tmpPath);
        return false;
    }
    const bool ok = writeFileExact(f, hdr, kChatHeaderBytes) && writeFileExact(f, snapBuf, snapLen);
    f.close();
    free(snapBuf);

    if (!ok) {
        LittleFS.remove(tmpPath);
        Serial.printf("[FS] write(%s) FAILED\n", tmpPath);
        return false;
    }

    if (LittleFS.exists(finalPath)) LittleFS.remove(finalPath);
    if (!LittleFS.rename(tmpPath, finalPath)) {
        LittleFS.remove(tmpPath);
        Serial.printf("[FS] rename(%s->%s) FAILED\n", tmpPath, finalPath);
        return false;
    }

    // Update index
    const int curIdx = findChatIndex(chatId);
    if (curIdx >= 0) {
        if (chatsUsedBytes_ >= chats_[curIdx].fileSize) {
            chatsUsedBytes_ -= chats_[curIdx].fileSize;
        } else {
            chatsUsedBytes_ = 0;
        }
        chats_[curIdx].pinned = pinned;
        chats_[curIdx].orderSeq = orderSeq;
        chats_[curIdx].fileSize = newFileSize;
        copyUtf8Clipped(chats_[curIdx].title, sizeof(chats_[curIdx].title), finalTitle, strlen(finalTitle));
        chatsUsedBytes_ += newFileSize;
    } else {
        if (chatCount_ >= MAX_LOCAL_CHATS) {
            // Make room by evicting oldest unpinned
            int victim = -1;
            uint32_t oldestSeq = 0xFFFFFFFFUL;
            for (uint8_t i = 0; i < chatCount_; ++i) {
                if (chats_[i].pinned) continue;
                if (chats_[i].orderSeq < oldestSeq) {
                    oldestSeq = chats_[i].orderSeq;
                    victim = i;
                }
            }
            if (victim >= 0) removeChatAt(victim);
        }
        if (chatCount_ < MAX_LOCAL_CHATS) {
            ChatMeta& m = chats_[chatCount_++];
            m.chatId = chatId;
            m.pinned = pinned;
            m.orderSeq = orderSeq;
            m.fileSize = newFileSize;
            copyUtf8Clipped(m.title, sizeof(m.title), finalTitle, strlen(finalTitle));
            chatsUsedBytes_ += newFileSize;
        }
    }

    evictIfNeeded();
    Serial.printf("[FS] Saved chat id=%lu title=\"%s\" pin=%u size=%luB (used=%lu/%uKB)\n",
                  static_cast<unsigned long>(chatId),
                  finalTitle,
                  pinned ? 1U : 0U,
                  static_cast<unsigned long>(newFileSize),
                  static_cast<unsigned long>(getChatsUsedKb()),
                  static_cast<unsigned>(cacheLimitKb_));
    return true;
}

bool StorageManager::loadChat(uint32_t chatId, FeedViewer& feed, char* outTitle, size_t titleCap) {
    if (!mounted_ || chatId == 0) return false;
    char path[40];
    makeChatPath(chatId, false, path, sizeof(path));
    File f = LittleFS.open(path, "r");
    if (!f) return false;

    ChatMeta meta;
    uint32_t snapLen = 0;
    if (!readChatHeader(f, meta, snapLen) || snapLen == 0) {
        f.close();
        return false;
    }

    uint8_t* snapBuf = static_cast<uint8_t*>(allocTemp(snapLen));
    if (!snapBuf) {
        f.close();
        return false;
    }
    const bool readOk = readFileExact(f, snapBuf, snapLen);
    f.close();
    if (!readOk) {
        free(snapBuf);
        return false;
    }

    const bool importOk = feed.importSnapshot(snapBuf, snapLen, 0);
    free(snapBuf);
    if (!importOk) return false;

    if (outTitle && titleCap > 0) {
        copyUtf8Clipped(outTitle, titleCap, meta.title, strlen(meta.title));
    }
    Serial.printf("[FS] Loaded chat id=%lu pin=%u snap=%luB\n",
                  static_cast<unsigned long>(chatId),
                  meta.pinned ? 1U : 0U,
                  static_cast<unsigned long>(snapLen));
    return true;
}

bool StorageManager::setChatPinned(uint32_t chatId, bool pinned) {
    if (!mounted_ || chatId == 0) return false;
    const int idx = findChatIndex(chatId);
    if (idx < 0) return false;

    char path[40];
    makeChatPath(chatId, false, path, sizeof(path));
    File f = LittleFS.open(path, "r+");
    if (f) {
        const uint8_t b = pinned ? 1 : 0;
        const bool ok = f.seek(6) && (f.write(&b, 1) == 1);
        f.close();
        if (ok) {
            chats_[idx].pinned = pinned;
            Serial.printf("[FS] Chat id=%lu pinned=%u\n",
                          static_cast<unsigned long>(chatId),
                          pinned ? 1U : 0U);
            return true;
        }
    }
    return false;
}

bool StorageManager::isChatPinned(uint32_t chatId) const {
    const int idx = findChatIndex(chatId);
    return (idx >= 0) ? chats_[idx].pinned : false;
}

bool StorageManager::hasLocalChat(uint32_t chatId) const {
    return findChatIndex(chatId) >= 0;
}

size_t StorageManager::listLocalChats(ChatMeta* out, size_t maxCount) const {
    if (!out || maxCount == 0) return 0;
    ChatMeta sorted[MAX_LOCAL_CHATS];
    for (uint8_t i = 0; i < chatCount_; ++i) sorted[i] = chats_[i];

    // Sort: pinned first, then newest (orderSeq descending)
    for (uint8_t i = 0; i < chatCount_; ++i) {
        for (uint8_t j = i + 1; j < chatCount_; ++j) {
            const bool swapNeeded =
                (!sorted[i].pinned && sorted[j].pinned) ||
                (sorted[i].pinned == sorted[j].pinned && sorted[j].orderSeq > sorted[i].orderSeq);
            if (swapNeeded) {
                const ChatMeta tmp = sorted[i];
                sorted[i] = sorted[j];
                sorted[j] = tmp;
            }
        }
    }

    const size_t n = (chatCount_ < maxCount) ? chatCount_ : maxCount;
    for (size_t i = 0; i < n; ++i) out[i] = sorted[i];
    return n;
}

bool StorageManager::upsertNoteChunk(uint16_t noteId, uint8_t chunkIdx, bool isLast,
                                     const char* title, size_t titleLen,
                                     const uint8_t* data, size_t dataLen) {
    if (!mounted_ || noteId == 0) return false;
    char tmpPath[40];
    char finalPath[40];
    makeNotePath(noteId, true, tmpPath, sizeof(tmpPath));
    makeNotePath(noteId, false, finalPath, sizeof(finalPath));

    File f;
    if (chunkIdx == 0) {
        f = LittleFS.open(tmpPath, "w");
        if (!f) return false;
        char safeTitle[MAX_TITLE_BYTES + 1] = {};
        if (title && titleLen > 0) {
            copyUtf8Clipped(safeTitle, sizeof(safeTitle), title, titleLen);
        } else {
            snprintf(safeTitle, sizeof(safeTitle), "Заметка #%u", static_cast<unsigned>(noteId));
        }
        const size_t tlen = strlen(safeTitle);
        if (tlen > 0 && !writeFileExact(f, reinterpret_cast<const uint8_t*>(safeTitle), tlen)) {
            f.close();
            LittleFS.remove(tmpPath);
            return false;
        }
        const uint8_t nl = '\n';
        if (f.write(&nl, 1) != 1) {
            f.close();
            LittleFS.remove(tmpPath);
            return false;
        }
    } else {
        f = LittleFS.open(tmpPath, "a");
        if (!f) return false;
    }

    if (data && dataLen > 0) {
        if (!writeFileExact(f, data, dataLen)) {
            f.close();
            LittleFS.remove(tmpPath);
            return false;
        }
    }
    f.close();

    if (isLast) {
        if (LittleFS.exists(finalPath)) LittleFS.remove(finalPath);
        if (!LittleFS.rename(tmpPath, finalPath)) {
            LittleFS.remove(tmpPath);
            return false;
        }
        scanNotes();
        Serial.printf("[FS] Saved note id=%u (notes=%u)\n",
                      static_cast<unsigned>(noteId),
                      static_cast<unsigned>(noteCount_));
    }
    return true;
}

bool StorageManager::deleteNote(uint16_t noteId) {
    if (!mounted_ || noteId == 0) return false;
    char tmpPath[40];
    char finalPath[40];
    makeNotePath(noteId, true, tmpPath, sizeof(tmpPath));
    makeNotePath(noteId, false, finalPath, sizeof(finalPath));
    LittleFS.remove(tmpPath);
    const bool removed = LittleFS.exists(finalPath) ? LittleFS.remove(finalPath) : false;
    scanNotes();
    Serial.printf("[FS] Deleted note id=%u ok=%u (notes=%u)\n",
                  static_cast<unsigned>(noteId),
                  removed ? 1U : 0U,
                  static_cast<unsigned>(noteCount_));
    return removed;
}

size_t StorageManager::listNotes(NoteMeta* out, size_t maxCount) const {
    if (!out || maxCount == 0) return 0;
    const size_t n = (noteCount_ < maxCount) ? noteCount_ : maxCount;
    for (size_t i = 0; i < n; ++i) out[i] = notes_[i];
    return n;
}

bool StorageManager::loadNote(uint16_t noteId, char* outBuf, size_t outCap, size_t& outLen) const {
    outLen = 0;
    if (!mounted_ || noteId == 0 || !outBuf || outCap < 2) return false;
    char path[40];
    makeNotePath(noteId, false, path, sizeof(path));
    File f = LittleFS.open(path, "r");
    if (!f) return false;

    const size_t maxRead = outCap - 1;
    const size_t n = f.read(reinterpret_cast<uint8_t*>(outBuf), maxRead);
    f.close();
    outBuf[n] = '\0';
    outLen = n;
    return true;
}

bool StorageManager::loadNoteToFeed(uint16_t noteId, FeedViewer& feed) const {
    char* buf = static_cast<char*>(allocTemp(FeedViewer::RAW_TEXT_POOL_SIZE));
    if (!buf) return false;
    size_t len = 0;
    const bool ok = loadNote(noteId, buf, FeedViewer::RAW_TEXT_POOL_SIZE, len);
    if (ok) {
        feed.clear(0);
        feed.setStreaming(false);
        feed.appendText(0, buf, len);
        feed.scrollToTop();
    }
    free(buf);
    return ok;
}

bool StorageManager::saveKeyboardConfig(const uint8_t* data, size_t len) {
    if (!mounted_ || !data || len == 0 || len > proto::KEYBOARD_CONFIG_MAX_BYTES) return false;
    File f = LittleFS.open(kKbCfgTmpPath, "w");
    if (!f) return false;
    const bool ok = writeFileExact(f, data, len);
    f.close();
    if (!ok) {
        LittleFS.remove(kKbCfgTmpPath);
        return false;
    }
    if (LittleFS.exists(kKbCfgPath)) LittleFS.remove(kKbCfgPath);
    if (!LittleFS.rename(kKbCfgTmpPath, kKbCfgPath)) {
        LittleFS.remove(kKbCfgTmpPath);
        return false;
    }
    Serial.printf("[FS] Saved keyboard config (%luB)\n", static_cast<unsigned long>(len));
    return true;
}

bool StorageManager::loadKeyboardConfig(uint8_t* outBuf, size_t outCap, size_t& outLen) const {
    outLen = 0;
    if (!mounted_ || !outBuf || outCap == 0) return false;
    if (!LittleFS.exists(kKbCfgPath)) return false;
    File f = LittleFS.open(kKbCfgPath, "r");
    if (!f) return false;
    const size_t fsize = f.size();
    if (fsize == 0 || fsize > outCap) {
        f.close();
        return false;
    }
    const bool ok = readFileExact(f, outBuf, fsize);
    f.close();
    if (ok) {
        outLen = fsize;
        Serial.printf("[FS] Loaded keyboard config (%luB)\n", static_cast<unsigned long>(fsize));
    }
    return ok;
}
