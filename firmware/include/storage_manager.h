#pragma once

#include <Arduino.h>
#include <stdint.h>
#include <stddef.h>
#include "feed_viewer.h"

class StorageManager {
public:
    static constexpr size_t MAX_LOCAL_CHATS = 48;
    static constexpr size_t MAX_NOTES = 32;
    static constexpr size_t MAX_TITLE_BYTES = 32;

    struct ChatMeta {
        uint32_t chatId = 0;
        bool pinned = false;
        uint32_t orderSeq = 0;
        uint32_t fileSize = 0;
        char title[MAX_TITLE_BYTES + 1] = {};
    };

    struct NoteMeta {
        uint16_t noteId = 0;
        uint32_t fileSize = 0;
        char title[MAX_TITLE_BYTES + 1] = {};
    };

    StorageManager() = default;

    // Mount LittleFS (format on fail), create /chats and /notes, and scan existing files
    bool begin(uint16_t cacheLimitKb = 512);
    bool isMounted() const { return mounted_; }

    void setCacheLimitKb(uint16_t limitKb);
    uint16_t getCacheLimitKb() const { return cacheLimitKb_; }

    uint32_t getChatsUsedBytes() const { return chatsUsedBytes_; }
    uint32_t getChatsUsedKb() const;
    uint32_t getTotalKb() const;
    uint32_t getUsedKb() const;
    uint8_t getChatCount() const { return chatCount_; }
    uint8_t getNoteCount() const { return noteCount_; }

    // Chats: /chats/<chatId>.bin
    bool saveChat(uint32_t chatId, const char* title, const FeedViewer& feed, bool preservePinned = true);
    bool loadChat(uint32_t chatId, FeedViewer& feed, char* outTitle = nullptr, size_t titleCap = 0);
    bool setChatPinned(uint32_t chatId, bool pinned);
    bool isChatPinned(uint32_t chatId) const;
    bool hasLocalChat(uint32_t chatId) const;
    size_t listLocalChats(ChatMeta* out, size_t maxCount) const;

    // Offline notes: /notes/<noteId>.txt (line 1 = title, rest = UTF-8 text)
    bool upsertNoteChunk(uint16_t noteId, uint8_t chunkIdx, bool isLast,
                         const char* title, size_t titleLen,
                         const uint8_t* data, size_t dataLen);
    bool deleteNote(uint16_t noteId);
    size_t listNotes(NoteMeta* out, size_t maxCount) const;
    bool loadNote(uint16_t noteId, char* outBuf, size_t outCap, size_t& outLen) const;
    bool loadNoteToFeed(uint16_t noteId, FeedViewer& feed) const;

    // Keyboard config: /kb_cfg.bin
    bool saveKeyboardConfig(const uint8_t* data, size_t len);
    bool loadKeyboardConfig(uint8_t* outBuf, size_t outCap, size_t& outLen) const;

private:
    static constexpr const char* kChatsDir = "/chats";
    static constexpr const char* kNotesDir = "/notes";
    static constexpr const char* kKbCfgPath = "/kb_cfg.bin";
    static constexpr const char* kKbCfgTmpPath = "/kb_cfg.tmp";
    static constexpr uint32_t kChatMagic = 0x56434831UL; // "VCH1"
    static constexpr uint16_t kChatVersion = 1;
    static constexpr size_t kChatHeaderBytes = 52;

    static void copyUtf8Clipped(char* dst, size_t dstCap, const char* src, size_t srcLen);
    static void makeChatPath(uint32_t chatId, bool tmp, char* out, size_t outCap);
    static void makeNotePath(uint16_t noteId, bool tmp, char* out, size_t outCap);
    static bool parseIdFromName(const char* name, const char* ext, uint32_t& outId);

    void scanChats();
    void scanNotes();
    int findChatIndex(uint32_t chatId) const;
    int findNoteIndex(uint16_t noteId) const;
    void evictIfNeeded();
    bool removeChatAt(int idx);

    bool mounted_ = false;
    uint16_t cacheLimitKb_ = 512;
    uint32_t chatsUsedBytes_ = 0;
    uint32_t nextOrderSeq_ = 1;

    ChatMeta chats_[MAX_LOCAL_CHATS];
    uint8_t chatCount_ = 0;

    NoteMeta notes_[MAX_NOTES];
    uint8_t noteCount_ = 0;
};
