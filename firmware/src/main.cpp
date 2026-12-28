#include <Arduino.h>
#include <string.h>
#include "pins.h"
#include "protocol.h"
#include "ble_transport.h"
#include "button_manager.h"
#include "audio_streamer.h"
#include "feed_viewer.h"
#include "storage_manager.h"
#include "oled_keyboard.h"
#include "ui_oled.h"

namespace {
constexpr uint32_t OLED_REFRESH_MS     = 50;
constexpr uint32_t OLED_MIN_FRAME_MS   = 40;
constexpr uint32_t TELEMETRY_MS       = 1000;
constexpr uint32_t BAT_SAMPLE_MS      = 2000;
constexpr uint32_t SERIAL_MS          = 1500;
constexpr uint32_t WAITING_TIMEOUT_MS = 30000; // 30s safety timeout from LAST WAITING transition
constexpr size_t MAX_SUBJECTS      = 12;
constexpr size_t MAX_SUBPROMPTS    = 12;
constexpr size_t MAX_NAME_LEN      = 24;
constexpr size_t MAX_REMOTE_HIST   = 40;
constexpr size_t MAX_MENU_ITEMS    = StorageManager::MAX_LOCAL_CHATS;
constexpr uint32_t TOGGLE_DOUBLE_OK_MS   = 320;
constexpr uint32_t HOLD_SHORT_TAP_MS     = 260;
constexpr uint32_t HOLD_DOUBLE_OK_MS     = 380;
constexpr uint32_t HOLD_CLARIFY_ARMED_MS = 4000;

struct SubpromptItem {
    uint16_t id = proto::ID_NONE;
    char name[MAX_NAME_LEN + 1] = {};
};

struct SubjectItem {
    uint16_t id = proto::ID_NONE;
    char name[MAX_NAME_LEN + 1] = {};
    uint8_t subCount = 0;
    SubpromptItem subs[MAX_SUBPROMPTS];
};

struct RemoteHistoryItem {
    uint32_t chatId = 0;
    bool pinned = false;
    char title[23] = {};
};

struct MergedHistoryItem {
    uint32_t chatId = 0;
    bool pinned = false;
    bool isLocal = false;
    uint32_t orderSeq = 0;
    char title[StorageManager::MAX_TITLE_BYTES + 1] = {};
};

BleTransport transport;
ButtonManager buttons;
AudioStreamer audio(transport);
FeedViewer feed;
StorageManager storage;
OledKeyboard keyboard;
UiOled oled;

proto::DeviceConfig deviceCfg;
proto::UiLayoutConfig uiLayout;
UiScreenMode screenMode = UiScreenMode::IDLE;
UiScreenMode modeBeforeBoss = UiScreenMode::IDLE;

// Offline clock state (synced by phone via 0x16 TIME_SYNC)
bool timeSynced = false;
uint32_t syncUtcSec = 0;
int16_t syncTzOffsetMin = 0;
uint32_t syncMillis = 0;

// Battery ADC moving average (sampled ONLY when !audio.isRecording())
uint32_t batSamples[8] = {};
uint8_t batSampleCount = 0;
uint8_t batSampleIdx = 0;
uint32_t lastBatSampleMs = 0;
uint16_t currentBatMv = 0;
uint8_t currentBatPct = 255; // 255 = USB powered / divider absent

uint8_t visibleMenuIds[proto::UI_MENU_ITEM_COUNT] = {0, 1, 9, 2, 3, 4, 5, 6, 7, 8};
uint8_t visibleMenuCount = proto::UI_MENU_ITEM_COUNT;
int8_t menuCheckedIdx = -1;

SubjectItem subjects[MAX_SUBJECTS];
uint8_t subjectCount = 0;
uint16_t activeSubjectId = proto::ID_NONE;
uint16_t activeSubpromptId = proto::ID_NONE;
char subjectLabel[MAX_NAME_LEN + 1] = "";
char subpromptLabel[MAX_NAME_LEN + 1] = "";
char contextLabel[64] = "";

// Stage 3.2: Active chat, remote history index, and double-OK continuation state
uint32_t activeChatId = 0;
uint32_t streamChatId = 0;
char activeChatTitle[StorageManager::MAX_TITLE_BYTES + 1] = "";
bool continueChatPending = false;
bool lastRecContinueChat = false;
uint32_t lastRecChatId = 0;
bool toggleOkWaitActive = false;
uint32_t toggleOkFirstClickMs = 0;
bool holdDoubleWaitActive = false;
uint32_t holdShortReleaseMs = 0;
uint32_t holdRecPressStartMs = 0;
bool holdRecFromDoubleTap = false;
bool holdClarifyArmed = false;
uint32_t holdClarifyArmedMs = 0;

RemoteHistoryItem remoteHistory[MAX_REMOTE_HIST];
uint8_t remoteHistoryCount = 0;
MergedHistoryItem mergedHistory[MAX_MENU_ITEMS];
uint8_t mergedHistoryCount = 0;
StorageManager::NoteMeta noteList[StorageManager::MAX_NOTES];
uint8_t noteListCount = 0;

char previewBuf[proto::MAX_PAYLOAD_SIZE + 1] = {};
uint8_t previewAutoSec = 0;
uint32_t previewStartMs = 0;
bool previewAccepted = false;
bool voiceSubpromptPending = false;
char waitingLabel[32] = "Думаю";
uint32_t waitingStartMs = 0;

// Menu state: 0=root, 1=subjects, 2=subprompts, 3=brightness, 4=status, 5=history, 6=notes
uint8_t menuLevel = 0;
int8_t menuIndex = 0;
char menuLineBufs[MAX_MENU_ITEMS][40];
const char* menuPtrs[MAX_MENU_ITEMS];
uint8_t menuRowFlags[MAX_MENU_ITEMS];

bool prevSubscribed = false;
bool oledDirty = true;
bool recScreenDrawn = false; // 100% static OLED during RECORDING (0 I2C noise)
uint32_t lastOledMs = 0;
uint32_t lastTelemetryMs = 0;
uint32_t lastSerialMs = 0;

const char* uiModeName(UiScreenMode m) {
    switch (m) {
        case UiScreenMode::IDLE:       return "IDLE";
        case UiScreenMode::RECORDING:  return "REC";
        case UiScreenMode::WAITING:    return "WAITING";
        case UiScreenMode::PREVIEW:    return "PREVIEW";
        case UiScreenMode::FEED:       return "FEED";
        case UiScreenMode::MENU:       return "MENU";
        case UiScreenMode::BOSS_BLANK: return "BOSS";
        case UiScreenMode::KEYBOARD:   return "KBD";
        default:                       return "?";
    }
}

void setScreenMode(UiScreenMode next) {
    if (screenMode != next) {
        Serial.printf("[UI] %s -> %s\n", uiModeName(screenMode), uiModeName(next));
        screenMode = next;
        if (next == UiScreenMode::RECORDING) {
            recScreenDrawn = false;
            oledDirty = true;
        } else {
            recScreenDrawn = false;
        }
    }
}

void enterWaiting(const char* label) {
    snprintf(waitingLabel, sizeof(waitingLabel), "%s", label ? label : "Думаю");
    waitingStartMs = millis();
    setScreenMode(UiScreenMode::WAITING);
    oled.setPowerSave(false);
    oledDirty = true;
}

SubjectItem* findSubject(uint16_t id) {
    for (uint8_t i = 0; i < subjectCount; ++i) {
        if (subjects[i].id == id) return &subjects[i];
    }
    return nullptr;
}

void refreshContextLabel() {
    SubjectItem* sub = findSubject(activeSubjectId);
    if (!sub) {
        subjectLabel[0] = '\0';
        subpromptLabel[0] = '\0';
        contextLabel[0] = '\0';
        return;
    }
    snprintf(subjectLabel, sizeof(subjectLabel), "%s", sub->name);

    const char* spName = nullptr;
    for (uint8_t j = 0; j < sub->subCount; ++j) {
        if (sub->subs[j].id == activeSubpromptId) {
            spName = sub->subs[j].name;
            break;
        }
    }
    if (spName && spName[0] != '\0') {
        snprintf(subpromptLabel, sizeof(subpromptLabel), "%s", spName);
        snprintf(contextLabel, sizeof(contextLabel), "%s · %s", sub->name, spName);
    } else {
        subpromptLabel[0] = '\0';
        snprintf(contextLabel, sizeof(contextLabel), "%s", sub->name);
    }
}

void getLocalTime(uint8_t& hh, uint8_t& mm, bool& synced) {
    synced = timeSynced;
    if (!timeSynced) {
        hh = 0;
        mm = 0;
        return;
    }
    const uint32_t elapsedSec = (millis() - syncMillis) / 1000UL;
    const int64_t localSec = static_cast<int64_t>(syncUtcSec) +
                             static_cast<int64_t>(elapsedSec) +
                             static_cast<int64_t>(syncTzOffsetMin) * 60LL;
    int64_t daySec = localSec % 86400LL;
    if (daySec < 0) daySec += 86400LL;
    hh = static_cast<uint8_t>(daySec / 3600LL);
    mm = static_cast<uint8_t>((daySec % 3600LL) / 60LL);
}

uint8_t lipoMvToPercent(uint32_t mv) {
    // Piecewise-linear LiPo discharge curve 3300..4200 mV -> 0..100%
    if (mv <= 3300) return 0;
    if (mv >= 4200) return 100;
    if (mv < 3600) return static_cast<uint8_t>(((mv - 3300) * 15) / 300);
    if (mv < 3750) return static_cast<uint8_t>(15 + ((mv - 3600) * 25) / 150);
    if (mv < 3950) return static_cast<uint8_t>(40 + ((mv - 3750) * 35) / 200);
    return static_cast<uint8_t>(75 + ((mv - 3950) * 25) / 250);
}

void sampleBatteryIfAllowed(uint32_t now) {
    if (audio.isRecording()) return; // Keep ADC silent during mic capture
    if (lastBatSampleMs != 0 && (now - lastBatSampleMs) < BAT_SAMPLE_MS) return;
    lastBatSampleMs = now;

    const uint32_t rawMv = analogReadMilliVolts(BAT_ADC);
    batSamples[batSampleIdx] = rawMv * 2U; // 100k+100k divider
    batSampleIdx = static_cast<uint8_t>((batSampleIdx + 1) % 8);
    if (batSampleCount < 8) batSampleCount++;

    uint32_t sum = 0;
    for (uint8_t i = 0; i < batSampleCount; ++i) sum += batSamples[i];
    const uint32_t avgMv = sum / batSampleCount;
    if (avgMv < 2500 || avgMv > 4450) {
        currentBatMv = 0;
        currentBatPct = 255; // USB powered / divider not connected / floating ADC
    } else {
        currentBatMv = static_cast<uint16_t>(avgMv);
        currentBatPct = lipoMvToPercent(avgMv);
    }
}

void sendUiLayoutState() {
    uint8_t payload[21];
    const size_t len = proto::encodeUiLayoutState(uiLayout, payload);
    transport.sendFrame(proto::PacketType::UI_LAYOUT_STATE, payload, static_cast<uint16_t>(len));
}

void sendKeyboardConfigState() {
    uint8_t payload[proto::KEYBOARD_CONFIG_MAX_BYTES];
    const size_t len = keyboard.serializeConfig(payload, sizeof(payload));
    if (len > 0) {
        transport.sendFrame(proto::PacketType::KEYBOARD_CONFIG_STATE, payload, static_cast<uint16_t>(len));
    }
}

ButtonId kbButtonId(uint8_t idx) {
    switch (idx) {
        case 0:  return ButtonId::UP;
        case 1:  return ButtonId::OK;
        case 2:  return ButtonId::DOWN;
        default: return ButtonId::UP;
    }
}

void openKeyboard(const char* initialText, bool fromPreview, bool continueChat, uint32_t chatId) {
    toggleOkWaitActive = false;
    holdDoubleWaitActive = false;
    const bool useMath = keyboard.isMathSubject(activeSubjectId);
    keyboard.open(initialText, useMath, fromPreview, continueChat, chatId);
    setScreenMode(UiScreenMode::KEYBOARD);
    oled.setPowerSave(false);
    oledDirty = true;
}

void sendConfigState() {
    uint8_t payload[14];
    const size_t len = proto::encodeConfigState(deviceCfg, payload);
    transport.sendFrame(proto::PacketType::CONFIG_STATE, payload, static_cast<uint16_t>(len));
}

void sendContextSelect() {
    uint8_t payload[4];
    const size_t len = proto::encodeContextSelect(activeSubjectId, activeSubpromptId, payload);
    transport.sendFrame(proto::PacketType::CONTEXT_SELECT, payload, static_cast<uint16_t>(len));
}

void sendTelemetry() {
    proto::DeviceState st = proto::DeviceState::IDLE;
    if (audio.isRecording()) {
        st = proto::DeviceState::RECORDING;
    } else if (screenMode == UiScreenMode::FEED) {
        st = proto::DeviceState::SHOWING_FEED;
    } else if (screenMode == UiScreenMode::PREVIEW) {
        st = proto::DeviceState::PREVIEW;
    } else if (screenMode == UiScreenMode::MENU) {
        st = proto::DeviceState::MENU;
    }
    uint8_t payload[13];
    const size_t len = proto::encodeTelemetry(
        millis() / 1000,
        ESP.getFreePsram() / 1024,
        transport.getRssi(),
        st,
        currentBatMv,
        currentBatPct,
        payload
    );
    transport.sendFrame(proto::PacketType::TELEMETRY, payload, static_cast<uint16_t>(len));
}

void parseContextSync(const uint8_t* p, size_t len) {
    if (!p || len < 5) return;
    size_t pos = 0;
    activeSubjectId = proto::readU16LE(&p[pos]); pos += 2;
    activeSubpromptId = proto::readU16LE(&p[pos]); pos += 2;
    const uint8_t count = p[pos++];
    subjectCount = 0;

    for (uint8_t i = 0; i < count && pos + 3 <= len; ++i) {
        const uint16_t sId = proto::readU16LE(&p[pos]); pos += 2;
        const uint8_t nLen = p[pos++];
        if (pos + nLen + 1 > len) break;

        if (subjectCount < MAX_SUBJECTS) {
            SubjectItem& item = subjects[subjectCount];
            item.id = sId;
            const size_t cpy = (nLen < MAX_NAME_LEN) ? nLen : MAX_NAME_LEN;
            memcpy(item.name, &p[pos], cpy);
            item.name[cpy] = '\0';
            pos += nLen;
            const uint8_t spCount = p[pos++];
            item.subCount = 0;

            for (uint8_t j = 0; j < spCount && pos + 3 <= len; ++j) {
                const uint16_t spId = proto::readU16LE(&p[pos]); pos += 2;
                const uint8_t spLen = p[pos++];
                if (pos + spLen > len) break;
                if (item.subCount < MAX_SUBPROMPTS) {
                    SubpromptItem& sp = item.subs[item.subCount++];
                    sp.id = spId;
                    const size_t sc = (spLen < MAX_NAME_LEN) ? spLen : MAX_NAME_LEN;
                    memcpy(sp.name, &p[pos], sc);
                    sp.name[sc] = '\0';
                }
                pos += spLen;
            }
            subjectCount++;
        } else {
            pos += nLen;
            const uint8_t spCount = p[pos++];
            for (uint8_t j = 0; j < spCount && pos + 3 <= len; ++j) {
                pos += 2;
                const uint8_t spLen = p[pos++];
                pos += spLen;
            }
        }
    }

    refreshContextLabel();
    oledDirty = true;
    Serial.printf("[CTX] Synced %u subjects, active=%u/%u (%s)\n",
                  subjectCount, activeSubjectId, activeSubpromptId, contextLabel);
}

int8_t findVisibleMenuIndex(uint8_t itemId) {
    if (visibleMenuCount == 0) return 0;
    for (uint8_t i = 0; i < visibleMenuCount; ++i) {
        if (visibleMenuIds[i] == itemId) return static_cast<int8_t>(i);
    }
    if (menuIndex < 0) return 0;
    if (menuIndex >= static_cast<int8_t>(visibleMenuCount)) {
        return static_cast<int8_t>(visibleMenuCount - 1);
    }
    return menuIndex;
}

bool isChatPinnedAnywhere(uint32_t chatId) {
    if (chatId == 0) return false;
    if (storage.hasLocalChat(chatId)) return storage.isChatPinned(chatId);
    for (uint8_t i = 0; i < remoteHistoryCount; ++i) {
        if (remoteHistory[i].chatId == chatId) return remoteHistory[i].pinned;
    }
    return false;
}

void setRemoteHistoryPinned(uint32_t chatId, bool pinned) {
    for (uint8_t i = 0; i < remoteHistoryCount; ++i) {
        if (remoteHistory[i].chatId == chatId) {
            remoteHistory[i].pinned = pinned;
            break;
        }
    }
}

void rebuildMergedHistory() {
    mergedHistoryCount = 0;
    StorageManager::ChatMeta locals[StorageManager::MAX_LOCAL_CHATS];
    const size_t localCnt = storage.listLocalChats(locals, StorageManager::MAX_LOCAL_CHATS);

    for (size_t i = 0; i < localCnt && mergedHistoryCount < MAX_MENU_ITEMS; ++i) {
        MergedHistoryItem& dst = mergedHistory[mergedHistoryCount++];
        dst.chatId = locals[i].chatId;
        dst.pinned = locals[i].pinned;
        dst.isLocal = true;
        dst.orderSeq = locals[i].orderSeq;
        snprintf(dst.title, sizeof(dst.title), "%s", locals[i].title);
    }

    // Append remote entries not already cached locally
    for (uint8_t r = 0; r < remoteHistoryCount && mergedHistoryCount < MAX_MENU_ITEMS; ++r) {
        const uint32_t cid = remoteHistory[r].chatId;
        if (cid == 0) continue;
        bool exists = false;
        for (uint8_t m = 0; m < mergedHistoryCount; ++m) {
            if (mergedHistory[m].chatId == cid) {
                exists = true;
                break;
            }
        }
        if (exists) continue;
        MergedHistoryItem& dst = mergedHistory[mergedHistoryCount++];
        dst.chatId = cid;
        dst.pinned = remoteHistory[r].pinned;
        dst.isLocal = false;
        dst.orderSeq = 0;
        if (remoteHistory[r].title[0] != '\0') {
            snprintf(dst.title, sizeof(dst.title), "%s", remoteHistory[r].title);
        } else {
            snprintf(dst.title, sizeof(dst.title), "Чат #%lu", static_cast<unsigned long>(cid));
        }
    }

    // Keep pinned first, then local recent (orderSeq desc), then remote order
    for (uint8_t i = 0; i < mergedHistoryCount; ++i) {
        for (uint8_t j = i + 1; j < mergedHistoryCount; ++j) {
            const MergedHistoryItem& a = mergedHistory[i];
            const MergedHistoryItem& b = mergedHistory[j];
            const bool swapNeeded =
                (!a.pinned && b.pinned) ||
                (a.pinned == b.pinned && !a.isLocal && b.isLocal) ||
                (a.pinned == b.pinned && a.isLocal && b.isLocal && b.orderSeq > a.orderSeq);
            if (swapNeeded) {
                const MergedHistoryItem tmp = mergedHistory[i];
                mergedHistory[i] = mergedHistory[j];
                mergedHistory[j] = tmp;
            }
        }
    }
}

void parseHistoryIndexSync(const uint8_t* p, size_t len) {
    if (!p || len < 1) return;
    uint8_t count = p[0];
    if (count > MAX_REMOTE_HIST) count = MAX_REMOTE_HIST;
    size_t pos = 1;
    remoteHistoryCount = 0;

    for (uint8_t i = 0; i < count && pos + 6 <= len; ++i) {
        const uint32_t chatId = proto::readU32LE(&p[pos]); pos += 4;
        const bool pinned = (p[pos++] != 0);
        uint8_t tLen = p[pos++];
        if (pos + tLen > len) break;

        if (chatId != 0 && remoteHistoryCount < MAX_REMOTE_HIST) {
            RemoteHistoryItem& item = remoteHistory[remoteHistoryCount++];
            item.chatId = chatId;
            item.pinned = pinned;
            const size_t cpy = (tLen < sizeof(item.title) - 1) ? tLen : (sizeof(item.title) - 1);
            if (cpy > 0) memcpy(item.title, &p[pos], cpy);
            item.title[cpy] = '\0';
        }
        pos += tLen;
    }

    oledDirty = true;
    Serial.printf("[HIST] Synced %u remote index entries\n", remoteHistoryCount);
}

void buildMenuItems(uint8_t& outCount) {
    outCount = 0;
    menuCheckedIdx = -1;
    memset(menuRowFlags, 0, sizeof(menuRowFlags));
    if (menuLevel == 0) {
        visibleMenuCount = 0;
        SubjectItem* s = findSubject(activeSubjectId);
        const char* spName = "—";
        if (s) {
            for (uint8_t j = 0; j < s->subCount; ++j) {
                if (s->subs[j].id == activeSubpromptId) { spName = s->subs[j].name; break; }
            }
        }
        const char* qm = (deviceCfg.queryMode == 0) ? "Турбо" :
                         (deviceCfg.queryMode == 1 ? "Пров" : "Авто2с");
        const char* pinLabel = (activeChatId == 0)
            ? "Закрепить: —"
            : (isChatPinnedAnywhere(activeChatId) ? "Открепить чат" : "Закрепить чат");

        for (uint8_t k = 0; k < proto::UI_MENU_ITEM_COUNT; ++k) {
            const uint8_t id = uiLayout.menuOrder[k];
            if (id >= proto::UI_MENU_ITEM_COUNT || !(uiLayout.menuVisibleMask & (1U << id))) continue;
            switch (id) {
                case 0: snprintf(menuLineBufs[outCount], sizeof(menuLineBufs[0]), "Предм: %s", s ? s->name : "—"); break;
                case 1: snprintf(menuLineBufs[outCount], sizeof(menuLineBufs[0]), "Подпр: %s", spName); break;
                case 2: snprintf(menuLineBufs[outCount], sizeof(menuLineBufs[0]), "История"); break;
                case 3: snprintf(menuLineBufs[outCount], sizeof(menuLineBufs[0]), "%s", pinLabel); break;
                case 4: snprintf(menuLineBufs[outCount], sizeof(menuLineBufs[0]), "Заметки"); break;
                case 5: snprintf(menuLineBufs[outCount], sizeof(menuLineBufs[0]), "+ Подпр. голосом"); break;
                case 6: snprintf(menuLineBufs[outCount], sizeof(menuLineBufs[0]), "Режим: %s", qm); break;
                case 7: snprintf(menuLineBufs[outCount], sizeof(menuLineBufs[0]), "Яркость: %u", deviceCfg.oledContrast); break;
                case 8: snprintf(menuLineBufs[outCount], sizeof(menuLineBufs[0]), "Статус BLE/RAM"); break;
                case 9: snprintf(menuLineBufs[outCount], sizeof(menuLineBufs[0]), "Клавиатура"); break;
            }
            visibleMenuIds[visibleMenuCount++] = id;
            outCount++;
        }
    } else if (menuLevel == 1) {
        for (uint8_t i = 0; i < subjectCount && outCount < MAX_MENU_ITEMS; ++i) {
            snprintf(menuLineBufs[outCount], sizeof(menuLineBufs[0]), "%s", subjects[i].name);
            if (subjects[i].id == activeSubjectId) menuCheckedIdx = static_cast<int8_t>(outCount);
            outCount++;
        }
    } else if (menuLevel == 2) {
        SubjectItem* s = findSubject(activeSubjectId);
        snprintf(menuLineBufs[0], sizeof(menuLineBufs[0]), "Без подпромпта");
        if (activeSubpromptId == proto::ID_NONE) menuCheckedIdx = 0;
        outCount = 1;
        if (s) {
            for (uint8_t j = 0; j < s->subCount && outCount < MAX_MENU_ITEMS; ++j) {
                snprintf(menuLineBufs[outCount], sizeof(menuLineBufs[0]), "%s", s->subs[j].name);
                if (s->subs[j].id == activeSubpromptId) menuCheckedIdx = static_cast<int8_t>(outCount);
                outCount++;
            }
        }
    } else if (menuLevel == 5) {
        rebuildMergedHistory();
        if (mergedHistoryCount == 0) {
            snprintf(menuLineBufs[0], sizeof(menuLineBufs[0]), "История пуста");
            outCount = 1;
        } else {
            for (uint8_t i = 0; i < mergedHistoryCount && outCount < MAX_MENU_ITEMS; ++i) {
                snprintf(menuLineBufs[outCount], sizeof(menuLineBufs[0]), "%s", mergedHistory[i].title);
                if (mergedHistory[i].pinned) menuRowFlags[outCount] |= 0x01;
                outCount++;
            }
        }
    } else if (menuLevel == 6) {
        noteListCount = static_cast<uint8_t>(storage.listNotes(noteList, StorageManager::MAX_NOTES));
        if (noteListCount == 0) {
            snprintf(menuLineBufs[0], sizeof(menuLineBufs[0]), "Заметок нет");
            outCount = 1;
        } else {
            for (uint8_t i = 0; i < noteListCount && outCount < MAX_MENU_ITEMS; ++i) {
                snprintf(menuLineBufs[outCount], sizeof(menuLineBufs[0]), "%s", noteList[i].title);
                outCount++;
            }
        }
    }
    for (uint8_t i = 0; i < outCount; ++i) {
        menuPtrs[i] = menuLineBufs[i];
    }
    if (outCount > 0 && menuIndex >= static_cast<int8_t>(outCount)) {
        menuIndex = static_cast<int8_t>(outCount - 1);
    }
}

void startVoiceRecording(bool asSubprompt, bool continueChat, uint32_t chatId) {
    voiceSubpromptPending = asSubprompt;
    continueChatPending = (!asSubprompt && continueChat && chatId != 0);
    lastRecContinueChat = continueChatPending;
    lastRecChatId = continueChatPending ? chatId : 0;
    toggleOkWaitActive = false;
    previewAccepted = false;
    if (asSubprompt) {
        uint8_t p[2];
        proto::encodeSubpromptVoiceStart(activeSubjectId, p);
        transport.sendFrame(proto::PacketType::SUBPROMPT_VOICE_START, p, 2);
    }
    if (audio.startRecording(continueChatPending, continueChatPending ? chatId : 0)) {
        setScreenMode(UiScreenMode::RECORDING);
        oledDirty = true;
    }
}

void handleIncomingFrame(const proto::ParsedFrame& frame) {
    const auto type = static_cast<proto::PacketType>(frame.type);
    Serial.printf("[RX] TYPE=0x%02X SEQ=%u LEN=%u CRC=OK (mode=%s)\n",
                  static_cast<unsigned>(frame.type),
                  static_cast<unsigned>(frame.seq),
                  static_cast<unsigned>(frame.len),
                  uiModeName(screenMode));
    switch (type) {
        case proto::PacketType::CONFIG_SET: {
            proto::DeviceConfig incoming = deviceCfg;
            if (proto::decodeConfigSet(frame.payload, frame.len, incoming)) {
                if (buttons.saveDeviceConfig(incoming)) {
                    deviceCfg = buttons.loadDeviceConfig();
                    oled.setContrast(deviceCfg.oledContrast);
                    audio.setMicSensitivity(static_cast<proto::MicSensitivity>(deviceCfg.micSensitivity));
                    audio.setAudioCodec(deviceCfg.audioCodec);
                    audio.setAudioTxMode(deviceCfg.audioTxMode);
                    feed.setWordWrapMode(deviceCfg.wordWrapMode);
                    oledDirty = true;
                    sendConfigState();
                }
            }
            break;
        }

        case proto::PacketType::CONFIG_GET:
            sendConfigState();
            break;

        case proto::PacketType::TIME_SYNC: {
            uint32_t utc = 0;
            int16_t tz = 0;
            if (proto::decodeTimeSync(frame.payload, frame.len, utc, tz)) {
                syncUtcSec = utc;
                syncTzOffsetMin = tz;
                syncMillis = millis();
                timeSynced = true;
                uint8_t hh = 0, mm = 0;
                bool ok = false;
                getLocalTime(hh, mm, ok);
                oledDirty = true;
                Serial.printf("[TIME] Synced %02u:%02u (tz=%d min)\n", hh, mm, tz);
            }
            break;
        }

        case proto::PacketType::UI_LAYOUT_SET: {
            proto::UiLayoutConfig incoming = uiLayout;
            if (proto::decodeUiLayoutSet(frame.payload, frame.len, incoming)) {
                if (buttons.saveUiLayout(incoming)) {
                    uiLayout = buttons.loadUiLayout();
                    oledDirty = true;
                    sendUiLayoutState();
                    Serial.printf("[UI_LAYOUT] Saved v%u clk=%u sig=%u bat=%u boss=%u mask=0x%03X\n",
                                  uiLayout.version, uiLayout.idleClockStyle, uiLayout.signalStyle,
                                  uiLayout.batteryStyle, uiLayout.bossMode, uiLayout.menuVisibleMask);
                }
            }
            break;
        }

        case proto::PacketType::UI_LAYOUT_GET:
            sendUiLayoutState();
            break;

        case proto::PacketType::KEYBOARD_CONFIG_SET:
            if (frame.payload && frame.len >= 8) {
                if (keyboard.deserializeConfig(frame.payload, frame.len)) {
                    uint8_t buf[proto::KEYBOARD_CONFIG_MAX_BYTES];
                    const size_t serLen = keyboard.serializeConfig(buf, sizeof(buf));
                    if (serLen > 0) {
                        storage.saveKeyboardConfig(buf, serLen);
                    }
                    sendKeyboardConfigState();
                    oledDirty = true;
                }
            }
            break;

        case proto::PacketType::KEYBOARD_CONFIG_GET:
            sendKeyboardConfigState();
            break;

        case proto::PacketType::CONTEXT_SYNC:
            parseContextSync(frame.payload, frame.len);
            break;

        case proto::PacketType::CONTEXT_SELECT:
            if (frame.len >= 4 && frame.payload) {
                activeSubjectId = proto::readU16LE(&frame.payload[0]);
                activeSubpromptId = proto::readU16LE(&frame.payload[2]);
                refreshContextLabel();
                oledDirty = true;
            }
            break;

        case proto::PacketType::DISPLAY_TEXT:
            if (frame.len == 0 || !frame.payload) {
                feed.clear(0);
                activeChatId = 0;
                activeChatTitle[0] = '\0';
                setScreenMode(UiScreenMode::IDLE);
            } else {
                char tmp[proto::MAX_PAYLOAD_SIZE + 1];
                const size_t cpy = (frame.len < proto::MAX_PAYLOAD_SIZE) ? frame.len : proto::MAX_PAYLOAD_SIZE;
                memcpy(tmp, frame.payload, cpy);
                tmp[cpy] = '\0';
                feed.setPlainText(tmp);
                feed.setStreaming(false);
                previewAccepted = false;
                setScreenMode(UiScreenMode::FEED);
                oled.setPowerSave(false);
            }
            oledDirty = true;
            break;

        case proto::PacketType::PROMPT_PREVIEW:
            // Only ignore duplicate preview if answer stream is actively running.
            // Reset previewAccepted and feed scroll so the question is ALWAYS visible on OLED.
            if (feed.isStreaming()) {
                Serial.printf("[OLED] Ignored PROMPT_PREVIEW while streaming answer\n");
                break;
            }
            if (frame.len >= 1 && frame.payload) {
                previewAccepted = false;
                previewAutoSec = frame.payload[0];
                const size_t textLen = frame.len - 1;
                const size_t cpy = (textLen < proto::MAX_PAYLOAD_SIZE) ? textLen : proto::MAX_PAYLOAD_SIZE;
                if (cpy > 0) memcpy(previewBuf, &frame.payload[1], cpy);
                previewBuf[cpy] = '\0';
                feed.scrollToTop();
                previewStartMs = millis();
                setScreenMode(UiScreenMode::PREVIEW);
                oled.setPowerSave(false);
                oledDirty = true;
                Serial.printf("[PREVIEW] auto=%us text=\"%s\"\n", previewAutoSec, previewBuf);
            }
            break;

        case proto::PacketType::STREAM_START:
            if (frame.len >= 4 && frame.payload) {
                const uint32_t ansId = proto::readU32LE(frame.payload);
                streamChatId = (frame.len >= 8) ? proto::readU32LE(&frame.payload[4]) : 0;
                if (streamChatId != 0) {
                    activeChatId = streamChatId;
                } else {
                    activeChatId = 0;
                }
                activeChatTitle[0] = '\0';
                previewAccepted = true;
                // ALWAYS unconditionally wipe previous answer/timeout/error notice and reset scroll
                feed.clear(ansId);
                feed.scrollToTop();
                feed.setStreaming(true);
                Serial.printf("[FEED] START id=%lu chat=%lu (hard clear)\n",
                              static_cast<unsigned long>(ansId),
                              static_cast<unsigned long>(streamChatId));
                // Reset waitingStartMs freshly on every STREAM_START
                enterWaiting("Думаю");
            }
            break;

        case proto::PacketType::STREAM_TEXT_CHUNK:
            if (frame.len > 4 && frame.payload) {
                const uint32_t ansId = proto::readU32LE(frame.payload);
                feed.appendText(ansId, reinterpret_cast<const char*>(&frame.payload[4]), frame.len - 4);
                waitingStartMs = millis(); // Keep alive while chunks flow
                setScreenMode(UiScreenMode::FEED);
                oled.setPowerSave(false);
                oledDirty = true;
            }
            break;

        case proto::PacketType::STREAM_BITMAP_RLE:
            if (frame.len >= 10 && frame.payload) {
                const uint32_t ansId = proto::readU32LE(&frame.payload[0]);
                const uint16_t blockIdx = proto::readU16LE(&frame.payload[4]);
                const uint8_t w = frame.payload[6];
                const uint8_t h = frame.payload[7];
                const uint16_t rleLen = proto::readU16LE(&frame.payload[8]);
                if (10U + rleLen <= frame.len) {
                    if (feed.appendBitmapRle(ansId, blockIdx, w, h, &frame.payload[10], rleLen)) {
                        waitingStartMs = millis();
                        setScreenMode(UiScreenMode::FEED);
                        oled.setPowerSave(false);
                        oledDirty = true;
                    }
                }
            }
            break;

        case proto::PacketType::STREAM_END: {
            uint32_t ansId = feed.getAnswerId();
            uint8_t status = 0;
            if (frame.len >= 5 && frame.payload) {
                ansId = proto::readU32LE(&frame.payload[0]);
                status = frame.payload[4];
                if (frame.len > 5) {
                    size_t tLen = frame.len - 5;
                    if (tLen > StorageManager::MAX_TITLE_BYTES) tLen = StorageManager::MAX_TITLE_BYTES;
                    while (tLen > 0 && tLen < (frame.len - 5) &&
                           ((frame.payload[5 + tLen] & 0xC0) == 0x80)) {
                        tLen--;
                    }
                    memcpy(activeChatTitle, &frame.payload[5], tLen);
                    activeChatTitle[tLen] = '\0';
                }
            }
            feed.setStreaming(false);
            previewAccepted = false;
            oledDirty = true;

            // status == 0 means OK in Android ProtocolCodec.encodeStreamEnd
            if (status == 0 && feed.hasContent()) {
                const uint32_t saveChatId = (streamChatId != 0) ? streamChatId : ansId;
                if (saveChatId != 0) {
                    storage.saveChat(saveChatId, activeChatTitle, feed, true);
                }
            }
            break;
        }

        case proto::PacketType::HISTORY_INDEX_SYNC:
            parseHistoryIndexSync(frame.payload, frame.len);
            break;

        case proto::PacketType::CHAT_PIN_SET: {
            uint32_t chatId = 0;
            bool pinned = false;
            if (proto::decodeChatPinSet(frame.payload, frame.len, chatId, pinned)) {
                storage.setChatPinned(chatId, pinned);
                setRemoteHistoryPinned(chatId, pinned);
                oledDirty = true;
            }
            break;
        }

        case proto::PacketType::CACHE_LIMIT_SET: {
            uint16_t limitKb = proto::CACHE_LIMIT_DEFAULT_KB;
            if (proto::decodeCacheLimitSet(frame.payload, frame.len, limitKb)) {
                buttons.saveCacheLimitKb(limitKb);
                storage.setCacheLimitKb(limitKb);
                oledDirty = true;
                Serial.printf("[FS] Cache limit updated to %u KB\n", static_cast<unsigned>(limitKb));
            }
            break;
        }

        case proto::PacketType::NOTE_UPSERT: {
            if (frame.len >= 4 && frame.payload) {
                const uint16_t noteId = proto::readU16LE(&frame.payload[0]);
                const uint8_t chunkIdx = frame.payload[2];
                const bool isLast = (frame.payload[3] != 0);
                if (chunkIdx == 0) {
                    if (frame.len >= 5) {
                        const uint8_t tLen = frame.payload[4];
                        if (5U + tLen <= frame.len) {
                            const char* titlePtr = (tLen > 0)
                                ? reinterpret_cast<const char*>(&frame.payload[5])
                                : nullptr;
                            const size_t dataOff = 5U + tLen;
                            const uint8_t* dataPtr = (dataOff < frame.len) ? &frame.payload[dataOff] : nullptr;
                            const size_t dataLen = frame.len - dataOff;
                            storage.upsertNoteChunk(noteId, 0, isLast, titlePtr, tLen, dataPtr, dataLen);
                            if (isLast) oledDirty = true;
                        }
                    }
                } else {
                    const uint8_t* dataPtr = (frame.len > 4) ? &frame.payload[4] : nullptr;
                    const size_t dataLen = (frame.len > 4) ? (frame.len - 4) : 0;
                    storage.upsertNoteChunk(noteId, chunkIdx, isLast, nullptr, 0, dataPtr, dataLen);
                    if (isLast) oledDirty = true;
                }
            }
            break;
        }

        case proto::PacketType::NOTE_DELETE:
            if (frame.len >= 2 && frame.payload) {
                const uint16_t noteId = proto::readU16LE(frame.payload);
                storage.deleteNote(noteId);
                oledDirty = true;
            }
            break;

        default:
            break;
    }
}

void handleMenuButton(const ButtonEvent& ev) {
    uint8_t count = 0;
    buildMenuItems(count);

    // Long DOWN exits menu (or back to root with cursor restored to its parent item)
    if (ev.button == ButtonId::DOWN && ev.type == ButtonEventType::LONG_PRESS) {
        if (menuLevel != 0) {
            const uint8_t prevLevel = menuLevel;
            menuLevel = 0;
            if (prevLevel == 1) menuIndex = findVisibleMenuIndex(0);
            else if (prevLevel == 2) menuIndex = findVisibleMenuIndex(1);
            else if (prevLevel == 3) menuIndex = findVisibleMenuIndex(7);
            else if (prevLevel == 4) menuIndex = findVisibleMenuIndex(8);
            else if (prevLevel == 5) menuIndex = findVisibleMenuIndex(2);
            else if (prevLevel == 6) menuIndex = findVisibleMenuIndex(4);
            else menuIndex = 0;
        } else {
            screenMode = feed.hasContent() ? UiScreenMode::FEED : UiScreenMode::IDLE;
        }
        return;
    }

    if (menuLevel == 3) {
        // Brightness control
        if (ev.button == ButtonId::UP && ev.type == ButtonEventType::SHORT_CLICK) {
            int c = deviceCfg.oledContrast + 25;
            deviceCfg.oledContrast = (c > 255) ? 255 : c;
            oled.setContrast(deviceCfg.oledContrast);
        } else if (ev.button == ButtonId::DOWN && ev.type == ButtonEventType::SHORT_CLICK) {
            int c = deviceCfg.oledContrast - 25;
            deviceCfg.oledContrast = (c < 10) ? 10 : c;
            oled.setContrast(deviceCfg.oledContrast);
        } else if (ev.button == ButtonId::OK && ev.type == ButtonEventType::SHORT_CLICK) {
            buttons.saveDeviceConfig(deviceCfg);
            sendConfigState();
            menuLevel = 0;
            menuIndex = findVisibleMenuIndex(7);
        }
        return;
    }

    if (menuLevel == 4) {
        if (ev.button == ButtonId::OK && ev.type == ButtonEventType::SHORT_CLICK) {
            menuLevel = 0;
            menuIndex = findVisibleMenuIndex(8);
        }
        return;
    }

    if (ev.button == ButtonId::UP && ev.type == ButtonEventType::SHORT_CLICK && count > 0) {
        menuIndex = (menuIndex <= 0) ? (count - 1) : (menuIndex - 1);
    } else if (ev.button == ButtonId::DOWN && ev.type == ButtonEventType::SHORT_CLICK && count > 0) {
        menuIndex = (menuIndex + 1) % count;
    } else if (ev.button == ButtonId::OK && ev.type == ButtonEventType::SHORT_CLICK) {
        if (menuLevel == 0 && menuIndex < visibleMenuCount) {
            switch (visibleMenuIds[menuIndex]) {
                case 0: // Предмет
                    if (subjectCount > 0) { menuLevel = 1; menuIndex = 0; }
                    break;
                case 1: // Подпромпт
                    if (findSubject(activeSubjectId)) { menuLevel = 2; menuIndex = 0; }
                    break;
                case 2: // История
                    menuLevel = 5;
                    menuIndex = 0;
                    break;
                case 3: // Закрепить / Открепить activeChatId
                    if (activeChatId != 0) {
                        const bool nextPin = !isChatPinnedAnywhere(activeChatId);
                        storage.setChatPinned(activeChatId, nextPin);
                        setRemoteHistoryPinned(activeChatId, nextPin);
                        uint8_t p[5];
                        const size_t n = proto::encodeChatPinSet(activeChatId, nextPin, p);
                        transport.sendFrame(proto::PacketType::CHAT_PIN_SET, p, static_cast<uint16_t>(n));
                    }
                    break;
                case 4: // Заметки
                    menuLevel = 6;
                    menuIndex = 0;
                    break;
                case 5: // +Подпр. голосом
                    startVoiceRecording(true, false, 0);
                    break;
                case 6: // Режим
                    deviceCfg.queryMode = (deviceCfg.queryMode + 1) % 3;
                    buttons.saveDeviceConfig(deviceCfg);
                    sendConfigState();
                    break;
                case 7: // Яркость
                    menuLevel = 3;
                    break;
                case 8: // Статус
                    menuLevel = 4;
                    break;
                case 9: // Клавиатура
                    openKeyboard("", false, false, 0);
                    break;
            }
        } else if (menuLevel == 1 && menuIndex < subjectCount) {
            activeSubjectId = subjects[menuIndex].id;
            activeSubpromptId = proto::ID_NONE;
            refreshContextLabel();
            sendContextSelect();
            menuLevel = 0;
            menuIndex = findVisibleMenuIndex(0);
        } else if (menuLevel == 2) {
            SubjectItem* s = findSubject(activeSubjectId);
            if (menuIndex == 0) {
                activeSubpromptId = proto::ID_NONE;
            } else if (s && (menuIndex - 1) < s->subCount) {
                activeSubpromptId = s->subs[menuIndex - 1].id;
            }
            refreshContextLabel();
            sendContextSelect();
            menuLevel = 0;
            menuIndex = findVisibleMenuIndex(1);
        } else if (menuLevel == 5 && mergedHistoryCount > 0 && menuIndex < mergedHistoryCount) {
            const MergedHistoryItem& item = mergedHistory[menuIndex];
            if (item.isLocal && storage.loadChat(item.chatId, feed, activeChatTitle, sizeof(activeChatTitle))) {
                activeChatId = item.chatId;
                feed.setStreaming(false);
                setScreenMode(UiScreenMode::FEED);
                oled.setPowerSave(false);
                oledDirty = true;
            } else {
                activeChatId = item.chatId;
                snprintf(activeChatTitle, sizeof(activeChatTitle), "%s", item.title);
                uint8_t p[4];
                const size_t n = proto::encodeHistoryLoadReq(item.chatId, p);
                transport.sendFrame(proto::PacketType::HISTORY_LOAD_REQ, p, static_cast<uint16_t>(n));
                enterWaiting("Загрузка");
            }
        } else if (menuLevel == 6 && noteListCount > 0 && menuIndex < noteListCount) {
            const StorageManager::NoteMeta& nm = noteList[menuIndex];
            if (storage.loadNoteToFeed(nm.noteId, feed)) {
                activeChatId = 0;
                activeChatTitle[0] = '\0';
                feed.setStreaming(false);
                setScreenMode(UiScreenMode::FEED);
                oled.setPowerSave(false);
                oledDirty = true;
            }
        }
    }
}

void handleButtonEvents() {
    ButtonEvent ev;
    while (buttons.pollEvent(ev)) {
        oledDirty = true;

        // Boss key wake-up on ANY press
        if (screenMode == UiScreenMode::BOSS_BLANK) {
            if (ev.type == ButtonEventType::PRESSED) {
                oled.setPowerSave(false);
                screenMode = modeBeforeBoss;
            }
            continue;
        }

        // Active recording cancellation via DOWN
        if (screenMode == UiScreenMode::RECORDING) {
            if (ev.button == ButtonId::DOWN && ev.type == ButtonEventType::PRESSED) {
                audio.stopRecording(true);
                transport.sendFrame(proto::PacketType::AUDIO_CANCEL, nullptr, 0);
                voiceSubpromptPending = false;
                continueChatPending = false;
                holdDoubleWaitActive = false;
                holdRecFromDoubleTap = false;
                holdClarifyArmed = false;
                screenMode = feed.hasContent() ? UiScreenMode::FEED : UiScreenMode::IDLE;
                continue;
            }
            const bool holdMode = (deviceCfg.recordMode == static_cast<uint8_t>(proto::RecordMode::HOLD));
            if (ev.button == ButtonId::OK) {
                if (holdMode && ev.type == ButtonEventType::RELEASED) {
                    const uint32_t heldMs = (ev.timestampMs >= holdRecPressStartMs)
                        ? (ev.timestampMs - holdRecPressStartMs)
                        : audio.getRecordingDurationMs();
                    if (activeChatId != 0 && !voiceSubpromptPending && heldMs < HOLD_SHORT_TAP_MS) {
                        if (holdRecFromDoubleTap) {
                            // Classic double-tap in Hold mode: arm clarification for 4s (awaiting press+hold OK)
                            audio.stopRecording(true);
                            holdRecFromDoubleTap = false;
                            holdDoubleWaitActive = false;
                            continueChatPending = false;
                            holdClarifyArmed = true;
                            holdClarifyArmedMs = millis();
                            screenMode = feed.hasContent() ? UiScreenMode::FEED : UiScreenMode::IDLE;
                            Serial.printf("[UI] Hold double-tap (%lums) -> CLARIFY ARMED (%lums)\n",
                                          static_cast<unsigned long>(heldMs),
                                          static_cast<unsigned long>(HOLD_CLARIFY_ARMED_MS));
                            continue;
                        }
                        if (!continueChatPending) {
                            // 1st short tap in Hold mode: cancel locally (no BLE TX) & open 380ms window
                            audio.stopRecording(true);
                            holdDoubleWaitActive = true;
                            holdShortReleaseMs = millis();
                            screenMode = feed.hasContent() ? UiScreenMode::FEED : UiScreenMode::IDLE;
                            Serial.printf("[UI] Hold short tap (%lums) -> waiting %lums for continue\n",
                                          static_cast<unsigned long>(heldMs),
                                          static_cast<unsigned long>(HOLD_DOUBLE_OK_MS));
                            continue;
                        }
                    }
                    const bool wasSubprompt = voiceSubpromptPending;
                    audio.stopRecording(false);
                    voiceSubpromptPending = false;
                    continueChatPending = false;
                    holdDoubleWaitActive = false;
                    holdRecFromDoubleTap = false;
                    holdClarifyArmed = false;
                    previewAccepted = false;
                    if (wasSubprompt || deviceCfg.queryMode != static_cast<uint8_t>(proto::QueryMode::TURBO)) {
                        enterWaiting("Распознаю");
                    } else {
                        enterWaiting("Думаю");
                    }
                } else if (!holdMode && ev.type == ButtonEventType::SHORT_CLICK) {
                    const bool wasSubprompt = voiceSubpromptPending;
                    audio.stopRecording(false);
                    voiceSubpromptPending = false;
                    continueChatPending = false;
                    previewAccepted = false;
                    if (wasSubprompt || deviceCfg.queryMode != static_cast<uint8_t>(proto::QueryMode::TURBO)) {
                        enterWaiting("Распознаю");
                    } else {
                        enterWaiting("Думаю");
                    }
                }
            }
            continue;
        }

        // Waiting screen cancellation via DOWN
        if (screenMode == UiScreenMode::WAITING) {
            if (ev.button == ButtonId::DOWN && ev.type == ButtonEventType::SHORT_CLICK) {
                previewAccepted = false;
                transport.sendFrame(proto::PacketType::AUDIO_CANCEL, nullptr, 0);
                setScreenMode(feed.hasContent() ? UiScreenMode::FEED : UiScreenMode::IDLE);
            }
            continue;
        }

        // Prompt preview confirmation / edit via UP
        if (screenMode == UiScreenMode::PREVIEW) {
            if (ev.button == ButtonId::OK && ev.type == ButtonEventType::SHORT_CLICK) {
                previewAccepted = true;
                uint8_t act = 1;
                transport.sendFrame(proto::PacketType::PROMPT_CONFIRM, &act, 1);
                enterWaiting("Думаю");
            } else if (ev.button == ButtonId::UP && ev.type == ButtonEventType::SHORT_CLICK) {
                openKeyboard(previewBuf, true, lastRecContinueChat, lastRecChatId);
            } else if (ev.button == ButtonId::DOWN && ev.type == ButtonEventType::SHORT_CLICK) {
                previewAccepted = false;
                uint8_t act = 0;
                transport.sendFrame(proto::PacketType::PROMPT_CONFIRM, &act, 1);
                transport.sendFrame(proto::PacketType::AUDIO_CANCEL, nullptr, 0);
                screenMode = feed.hasContent() ? UiScreenMode::FEED : UiScreenMode::IDLE;
            }
            continue;
        }

        // OLED 3-button keyboard (v3: remappable btn_row/btn_col/btn_select, ROWS or LINEAR)
        if (screenMode == UiScreenMode::KEYBOARD) {
            const uint32_t evNow = millis();
            const ButtonId bRow = kbButtonId(keyboard.getBtnRow());
            const ButtonId bCol = kbButtonId(keyboard.getBtnCol());
            const ButtonId bSel = kbButtonId(keyboard.getBtnSelect());
            const bool isRows = (keyboard.getNavMode() == OledKeyboard::NAV_MODE_ROWS);
            if (isRows) {
                if (ev.button == bRow && ev.type == ButtonEventType::SHORT_CLICK) {
                    keyboard.onUpShortClick();
                    oledDirty = true;
                } else if (ev.button == bRow && ev.type == ButtonEventType::LONG_PRESS) {
                    const KbAction act = keyboard.onUpLongPress();
                    if (act == KbAction::CANCELLED) {
                        setScreenMode(keyboard.isFromPreview()
                            ? UiScreenMode::PREVIEW
                            : (feed.hasContent() ? UiScreenMode::FEED : UiScreenMode::IDLE));
                    }
                    oledDirty = true;
                } else if (ev.button == bCol && ev.type == ButtonEventType::PRESSED) {
                    keyboard.onDownPressed(evNow);
                    oledDirty = true;
                }
            } else {
                if (ev.button == bRow && ev.type == ButtonEventType::PRESSED) {
                    keyboard.onUpPressed(evNow);
                    oledDirty = true;
                } else if (ev.button == bCol && ev.type == ButtonEventType::PRESSED) {
                    keyboard.onDownPressed(evNow);
                    oledDirty = true;
                }
            }

            if (ev.button == bSel && ev.type == ButtonEventType::SHORT_CLICK) {
                const KbAction act = keyboard.onOkShortClick();
                if (act == KbAction::CANCELLED) {
                    setScreenMode(keyboard.isFromPreview()
                        ? UiScreenMode::PREVIEW
                        : (feed.hasContent() ? UiScreenMode::FEED : UiScreenMode::IDLE));
                }
                oledDirty = true;
            } else if (ev.button == bSel && ev.type == ButtonEventType::LONG_PRESS) {
                const KbAction act = keyboard.onOkLongPress();
                if (act == KbAction::SUBMITTED) {
                    uint8_t flags = 0;
                    if (keyboard.isContinueChat()) flags |= proto::TEXT_QUERY_FLAG_CONTINUE_CHAT;
                    if (keyboard.isFromPreview()) flags |= proto::TEXT_QUERY_FLAG_FROM_PREVIEW;
                    uint8_t payload[5 + proto::TEXT_QUERY_MAX_BYTES];
                    const size_t n = proto::encodeTextQuerySend(
                        flags,
                        keyboard.getChatId(),
                        keyboard.getText(),
                        payload,
                        sizeof(payload)
                    );
                    if (n > 5) {
                        transport.sendFrame(proto::PacketType::TEXT_QUERY_SEND, payload, static_cast<uint16_t>(n));
                    }
                    previewAccepted = true;
                    enterWaiting("Думаю");
                } else {
                    setScreenMode(keyboard.isFromPreview()
                        ? UiScreenMode::PREVIEW
                        : (feed.hasContent() ? UiScreenMode::FEED : UiScreenMode::IDLE));
                }
                oledDirty = true;
            }
            continue;
        }

        // Menu mode
        if (screenMode == UiScreenMode::MENU) {
            handleMenuButton(ev);
            continue;
        }

        // IDLE / FEED modes:
        const bool holdMode = (deviceCfg.recordMode == static_cast<uint8_t>(proto::RecordMode::HOLD));

        // Long UP -> Boss key (black screen OR clock disguise per uiLayout.bossMode)
        if (ev.button == ButtonId::UP && ev.type == ButtonEventType::LONG_PRESS) {
            toggleOkWaitActive = false;
            holdDoubleWaitActive = false;
            holdClarifyArmed = false;
            modeBeforeBoss = screenMode;
            screenMode = UiScreenMode::BOSS_BLANK;
            oled.setPowerSave(uiLayout.bossMode == 0);
            oledDirty = true;
            continue;
        }

        // Long DOWN -> ALWAYS open Compact Menu (both Hold & Toggle, symmetric with long DOWN exit)
        if (ev.button == ButtonId::DOWN && ev.type == ButtonEventType::LONG_PRESS) {
            toggleOkWaitActive = false;
            holdDoubleWaitActive = false;
            holdClarifyArmed = false;
            menuLevel = 0;
            menuIndex = 0;
            screenMode = UiScreenMode::MENU;
            continue;
        }

        // In Toggle mode, Long OK also continues to open Compact Menu
        if (!holdMode && ev.button == ButtonId::OK && ev.type == ButtonEventType::LONG_PRESS) {
            toggleOkWaitActive = false;
            menuLevel = 0;
            menuIndex = 0;
            screenMode = UiScreenMode::MENU;
            continue;
        }

        // IDLE: short UP opens empty dual OLED keyboard immediately
        if (screenMode == UiScreenMode::IDLE &&
            ev.button == ButtonId::UP && ev.type == ButtonEventType::SHORT_CLICK) {
            openKeyboard("", false, false, 0);
            continue;
        }

        // Hold clarify-armed overlay: DOWN cancels, OK press+hold records clarification
        if (holdClarifyArmed) {
            if (ev.button == ButtonId::DOWN && ev.type == ButtonEventType::PRESSED) {
                holdClarifyArmed = false;
                oledDirty = true;
                continue;
            }
            if (ev.button == ButtonId::OK && ev.type == ButtonEventType::PRESSED) {
                holdClarifyArmed = false;
                holdRecFromDoubleTap = false;
                holdRecPressStartMs = ev.timestampMs;
                startVoiceRecording(false, true, activeChatId);
                continue;
            }
            continue;
        }

        // Dynamic pixel scrolling on FEED based on deviceCfg.scrollLines (1..5 lines, 6 = Page 55px)
        if (screenMode == UiScreenMode::FEED) {
            const int stepPx = (deviceCfg.scrollLines >= 6)
                ? 55
                : (static_cast<int>(deviceCfg.scrollLines) * static_cast<int>(FeedViewer::LINE_HEIGHT));
            if (ev.button == ButtonId::UP && ev.type == ButtonEventType::SHORT_CLICK) {
                feed.scrollPixels(-stepPx);
                continue;
            }
            if (ev.button == ButtonId::DOWN && ev.type == ButtonEventType::SHORT_CLICK) {
                feed.scrollPixels(stepPx);
                continue;
            }
        }

        // OK starts recording (with double-OK dialog continuation when activeChatId != 0)
        if (ev.button == ButtonId::OK) {
            if (holdMode && ev.type == ButtonEventType::PRESSED) {
                const uint32_t pressNow = millis();
                holdRecPressStartMs = ev.timestampMs;
                if (holdDoubleWaitActive && activeChatId != 0 &&
                    (pressNow - holdShortReleaseMs) <= HOLD_DOUBLE_OK_MS) {
                    holdDoubleWaitActive = false;
                    holdRecFromDoubleTap = true;
                    startVoiceRecording(false, true, activeChatId);
                } else {
                    holdDoubleWaitActive = false;
                    holdRecFromDoubleTap = false;
                    startVoiceRecording(false, false, 0);
                }
            } else if (!holdMode && ev.type == ButtonEventType::SHORT_CLICK) {
                if (activeChatId == 0) {
                    startVoiceRecording(false, false, 0);
                } else {
                    const uint32_t clickNow = millis();
                    if (toggleOkWaitActive && (clickNow - toggleOkFirstClickMs) <= TOGGLE_DOUBLE_OK_MS) {
                        toggleOkWaitActive = false;
                        startVoiceRecording(false, true, activeChatId);
                    } else {
                        toggleOkWaitActive = true;
                        toggleOkFirstClickMs = clickNow;
                    }
                }
            }
        }
    }
}
} // namespace

void setup() {
    Serial.begin(115200);
    delay(300);

    pinMode(BAT_ADC, INPUT);
    buttons.begin();
    deviceCfg = buttons.loadDeviceConfig();
    uiLayout = buttons.loadUiLayout();

    const bool feedOk = feed.begin();
    feed.setWordWrapMode(deviceCfg.wordWrapMode);
    const uint16_t cacheLimitKb = buttons.loadCacheLimitKb();
    const bool fsOk = storage.begin(cacheLimitKb);
    if (fsOk) {
        uint8_t kbBuf[proto::KEYBOARD_CONFIG_MAX_BYTES];
        size_t kbLen = 0;
        if (storage.loadKeyboardConfig(kbBuf, sizeof(kbBuf), kbLen)) {
            keyboard.deserializeConfig(kbBuf, kbLen);
        }
    }
    const bool i2cOk = oled.begin(deviceCfg.oledContrast);
    audio.setMicSensitivity(static_cast<proto::MicSensitivity>(deviceCfg.micSensitivity));
    audio.setAudioCodec(deviceCfg.audioCodec);
    audio.setAudioTxMode(deviceCfg.audioTxMode);
    const bool i2sOk = audio.begin();

    transport.onFrameReceived(handleIncomingFrame);
    const bool bleOk = transport.begin();

    Serial.println("=== Voice AI Cheat: Stage 3.5a Firmware ===");
    Serial.printf("I2C:%s I2S:%s BLE:%s FEED:%s(%s) FS:%s(%lu/%uKB) KBD:OK(v4,nav=%u,sz=%u,btn=%u/%u/%u,UiV%u) PSRAM_FREE:%luKB\n",
                  i2cOk ? "OK" : "ER",
                  i2sOk ? "OK" : "ER",
                  bleOk ? "OK" : "ER",
                  feedOk ? "OK" : "ER",
                  feed.isUsingPsram() ? "PSRAM" : "SRAM",
                  fsOk ? "OK" : "ER",
                  static_cast<unsigned long>(storage.getChatsUsedKb()),
                  static_cast<unsigned>(storage.getCacheLimitKb()),
                  static_cast<unsigned>(keyboard.getNavMode()),
                  static_cast<unsigned>(keyboard.getRowSize()),
                  static_cast<unsigned>(keyboard.getBtnRow()),
                  static_cast<unsigned>(keyboard.getBtnCol()),
                  static_cast<unsigned>(keyboard.getBtnSelect()),
                  static_cast<unsigned>(uiLayout.version),
                  static_cast<unsigned long>(ESP.getFreePsram() / 1024));
}

void loop() {
    const uint32_t now = millis();

    buttons.update(now);
    handleButtonEvents();

    transport.poll();
    audio.poll();

    // Deferred single-click OK in Toggle mode (waits 260ms for possible 2nd click to continue chat)
    if (toggleOkWaitActive && (millis() - toggleOkFirstClickMs) >= TOGGLE_DOUBLE_OK_MS) {
        toggleOkWaitActive = false;
        if ((screenMode == UiScreenMode::IDLE || screenMode == UiScreenMode::FEED) && !audio.isRecording()) {
            startVoiceRecording(false, false, 0);
        }
    }
    // Expire Hold double-tap continuation window after 380ms
    if (holdDoubleWaitActive && (millis() - holdShortReleaseMs) > HOLD_DOUBLE_OK_MS) {
        holdDoubleWaitActive = false;
    }
    // Expire Hold clarify-armed state after 4000ms
    if (holdClarifyArmed && (millis() - holdClarifyArmedMs) >= HOLD_CLARIFY_ARMED_MS) {
        holdClarifyArmed = false;
        oledDirty = true;
    }

    // Sync initial state on subscribe
    const bool subNow = transport.isSubscribed();
    if (subNow && !prevSubscribed) {
        sendConfigState();
        sendUiLayoutState();
        sendKeyboardConfigState();
        sendTelemetry();
        oledDirty = true;
    }
    prevSubscribed = subNow;

    // Circular hold-to-scroll auto-repeat on OLED keyboard
    if (screenMode == UiScreenMode::KEYBOARD &&
        keyboard.tick(millis(),
                      buttons.isHeld(kbButtonId(keyboard.getBtnRow())),
                      buttons.isHeld(kbButtonId(keyboard.getBtnCol())))) {
        oledDirty = true;
    }

    sampleBatteryIfAllowed(now);

    // Safety timeout on WAITING — ALWAYS re-read fresh millis() to prevent uint32_t underflow!
    const uint32_t waitCheckMs = millis();
    if (screenMode == UiScreenMode::WAITING &&
        waitCheckMs >= waitingStartMs &&
        (waitCheckMs - waitingStartMs >= WAITING_TIMEOUT_MS)) {
        Serial.println("[UI] WAITING timeout (30s) -> isolated status notice");
        previewAccepted = false;
        feed.setStreaming(false);
        feed.clear(0);
        feed.scrollToTop();
        feed.setPlainText("Таймаут ответа");
        setScreenMode(UiScreenMode::FEED);
        oledDirty = true;
    }

    // Preview auto-send countdown (VERIFY_AUTO_2S gives 2.5s real reading time on OLED)
    uint8_t previewCountdown = 0;
    if (screenMode == UiScreenMode::PREVIEW && previewAutoSec > 0) {
        const uint32_t autoMs = (previewAutoSec == 2) ? 2500UL : (static_cast<uint32_t>(previewAutoSec) * 1000UL);
        const uint32_t elapsedMs = now - previewStartMs;
        if (elapsedMs >= autoMs) {
            previewAccepted = true;
            uint8_t act = 1;
            transport.sendFrame(proto::PacketType::PROMPT_CONFIRM, &act, 1);
            enterWaiting("Думаю");
        } else {
            previewCountdown = static_cast<uint8_t>((autoMs - elapsedMs + 999UL) / 1000UL);
        }
    }

    // Telemetry (skip during RF-silent AFTER_STOP recording!)
    const bool suppressBleDuringRec = audio.isRecording() && (deviceCfg.audioTxMode == proto::AUDIO_TX_AFTER_STOP);
    if (subNow && !suppressBleDuringRec && (now - lastTelemetryMs >= TELEMETRY_MS)) {
        lastTelemetryMs = now;
        sendTelemetry();
    }

    // Smooth feed scroll animation
    if (screenMode == UiScreenMode::FEED && feed.tickAnimation()) {
        oledDirty = true;
    }

    // OLED refresh: 100% STATIC screen during RECORDING (ZERO I2C transactions during voice capture!)
    const uint32_t oledNow = millis();
    const uint32_t sinceLastOled = (oledNow >= lastOledMs) ? (oledNow - lastOledMs) : 0;
    const bool skipStaticRecording = (screenMode == UiScreenMode::RECORDING && recScreenDrawn);
    const bool shouldRender = !skipStaticRecording && (
        (screenMode == UiScreenMode::RECORDING && !recScreenDrawn) ||
        (oledDirty && sinceLastOled >= OLED_MIN_FRAME_MS) ||
        (sinceLastOled >= OLED_REFRESH_MS)
    );
    if (shouldRender) {
        lastOledMs = oledNow;
        oledDirty = false;
        if (screenMode == UiScreenMode::RECORDING) {
            recScreenDrawn = true;
        }

        uint8_t mCount = 0;
        if (screenMode == UiScreenMode::MENU) {
            buildMenuItems(mCount);
        }

        UiSnapshot snap;
        snap.mode = screenMode;
        snap.bleConnected = transport.isConnected();
        snap.bleMtu = transport.getMtu();
        snap.bleRssi = transport.getRssi();
        snap.recordMode = (deviceCfg.recordMode == 1) ? proto::RecordMode::HOLD : proto::RecordMode::TOGGLE;
        snap.queryMode = static_cast<proto::QueryMode>(deviceCfg.queryMode);
        snap.contrast = deviceCfg.oledContrast;
        snap.voiceSubprompt = voiceSubpromptPending;
        snap.continueChat = continueChatPending;
        snap.clarifyArmed = holdClarifyArmed;
        snap.uiLayout = uiLayout;
        getLocalTime(snap.hour, snap.minute, snap.timeSynced);
        snap.batMv = currentBatMv;
        snap.batPct = currentBatPct;
        snap.fsUsedKb = storage.getChatsUsedKb();
        snap.fsLimitKb = storage.getCacheLimitKb();
        snap.subjectLabel = subjectLabel;
        snap.subpromptLabel = subpromptLabel;
        snap.contextLabel = contextLabel;
        snap.waitingLabel = waitingLabel;
        const uint32_t elNow = millis();
        snap.waitingElapsedMs = (screenMode == UiScreenMode::WAITING && elNow >= waitingStartMs)
            ? (elNow - waitingStartMs)
            : 0;
        snap.previewText = previewBuf;
        snap.previewCountdownSec = previewCountdown;
        snap.recording = audio.isRecording();
        snap.recDurationMs = audio.getRecordingDurationMs();
        snap.chunksSent = audio.getChunksSent();
        snap.droppedChunks = audio.getDroppedChunks();
        snap.micRms = audio.getMicRms();
        snap.upHeld = buttons.isHeld(ButtonId::UP);
        snap.okHeld = buttons.isHeld(ButtonId::OK);
        snap.dnHeld = buttons.isHeld(ButtonId::DOWN);
        snap.i2cOk = oled.isI2cOk();
        snap.i2sOk = audio.isI2sOk();
        snap.psramFreeKb = ESP.getFreePsram() / 1024;
        snap.filteredBounces = buttons.getTotalFilteredBounces();
        snap.menuLevel = menuLevel;
        snap.menuIndex = menuIndex;
        snap.menuCheckedIndex = menuCheckedIdx;
        snap.menuRowFlags = menuRowFlags;
        snap.menuItems = menuPtrs;
        snap.menuItemCount = mCount;
        oled.render(snap, feed, keyboard);
    }

    if (now - lastSerialMs >= SERIAL_MS) {
        lastSerialMs = now;
        if (currentBatPct == 255 || currentBatMv == 0) {
            Serial.printf("BLE:%d MTU:%u RSSI:%d MODE:%u REC:%d CHK:%lu DRP:%lu RMS:%.1f BAT:USB FS:%lu/%uKB PSRAM:%luKB\n",
                          transport.isConnected() ? 1 : 0,
                          transport.getMtu(),
                          transport.getRssi(),
                          static_cast<unsigned>(screenMode),
                          audio.isRecording() ? 1 : 0,
                          static_cast<unsigned long>(audio.getChunksSent()),
                          static_cast<unsigned long>(audio.getDroppedChunks()),
                          audio.getMicRms(),
                          static_cast<unsigned long>(storage.getChatsUsedKb()),
                          static_cast<unsigned>(storage.getCacheLimitKb()),
                          static_cast<unsigned long>(ESP.getFreePsram() / 1024));
        } else {
            Serial.printf("BLE:%d MTU:%u RSSI:%d MODE:%u REC:%d CHK:%lu DRP:%lu RMS:%.1f BAT:%umV(%u%%) FS:%lu/%uKB PSRAM:%luKB\n",
                          transport.isConnected() ? 1 : 0,
                          transport.getMtu(),
                          transport.getRssi(),
                          static_cast<unsigned>(screenMode),
                          audio.isRecording() ? 1 : 0,
                          static_cast<unsigned long>(audio.getChunksSent()),
                          static_cast<unsigned long>(audio.getDroppedChunks()),
                          audio.getMicRms(),
                          static_cast<unsigned>(currentBatMv),
                          static_cast<unsigned>(currentBatPct),
                          static_cast<unsigned long>(storage.getChatsUsedKb()),
                          static_cast<unsigned>(storage.getCacheLimitKb()),
                          static_cast<unsigned long>(ESP.getFreePsram() / 1024));
        }
    }
}
