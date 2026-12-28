# Voice AI Cheat — Binary Protocol Specification (v0.12)

Единый транспортно-независимый бинарный протокол поверх абстракции `ITransport` (**BLE 5.0 GATT** / будущий **Wi-Fi TCP/WebSocket**).

---

## 1. Структура фрейма

Все многобайтовые поля передаются в **Little-Endian**.

| Поле | Размер (байт) | Описание |
| :--- | :---: | :--- |
| `MAGIC` | 2 | Маркер начала пакета: `0xAA`, `0x55` |
| `TYPE` | 1 | Код типа пакета (`PacketType`) |
| `SEQ` | 2 | Монотонный порядковый номер (`uint16_t` LE, 0..65535, атомарно под `txMutex_`, инкремент только после успешной отправки) |
| `LEN` | 2 | Длина `PAYLOAD` в байтах (`uint16_t` LE, `0..1500`) |
| `PAYLOAD` | `LEN` | Полезная нагрузка |
| `CRC16` | 2 | `CRC16-CCITT` (`poly = 0x1021`, `init = 0xFFFF`) LE по байтам `TYPE .. PAYLOAD` |

- Overhead: **9 байт**. Максимальный `PAYLOAD` (Stage 2.2+): **1500 байт** (длинные фреймы автоматически фрагментируются по `MTU - 3`).

---

## 2. Транспорт BLE 5.0 (GATT)

- **Имя устройства:** `VoiceAI-Cheat`
- **Service UUID:** `7a540001-b5a3-f393-e0a9-e50e24dcca9e`
- **TX Characteristic** (`ESP32 → Phone`, `Notify`): `7a540002-b5a3-f393-e0a9-e50e24dcca9e`
- **RX Characteristic** (`Phone → ESP32`, `Write` / `Write NR`): `7a540003-b5a3-f393-e0a9-e50e24dcca9e`
- **Целевой MTU:** `517` байт, **PHY:** `2M PHY` (fallback `1M`).

---

## 3. Типы пакетов (`TYPE`)

| Код | Название | Направление | Описание |
| :---: | :--- | :---: | :--- |
| `0x01` | `AUDIO_START` | ESP32 → Phone | Начало аудиопотока (16 Б, совместимо с 7/11 Б) |
| `0x02` | `AUDIO_CHUNK` | ESP32 → Phone | Блок аудио (`codec=0`: RAW_PCM_16 LE 480Б; `codec=1`: самосинхронизирующийся IMA-ADPCM 244Б) |
| `0x03` | `AUDIO_STOP` | ESP32 → Phone | Завершение потока (`total_chunks`, `total_bytes`, `duration_ms`, `dropped_chunks`, `cancelled`[, `session_id: u32`]) |
| `0x04` | `AUDIO_CANCEL` | ESP32 → Phone | Отмена записи или ожидания |
| `0x10` | `CONFIG_SET` | Phone → ESP32 | Записать конфиг (сохраняется в NVS, 14 байт) |
| `0x11` | `CONFIG_GET` | Phone → ESP32 | Запросить текущий конфиг |
| `0x12` | `CONFIG_STATE` | ESP32 → Phone | Текущий конфиг (14 байт, обратная совместимость с 8..13 Б) |
| `0x13` | `CONTEXT_SYNC` | Phone → ESP32 | Компактный индекс предметов/подпромптов (ID + имя ≤ 20 Б) |
| `0x14` | `CONTEXT_SELECT` | ESP32 ↔ Phone | Смена активного `subject_id` / `subprompt_id` |
| `0x15` | `SUBPROMPT_VOICE_START` | ESP32 → Phone | Следующая запись создаёт новый подпромпт в активном предмете |
| `0x16` | `TIME_SYNC` | Phone → ESP32 | Синхронизация времени (6 Б: `utc_sec: u32 LE`, `tz_offset_min: i16 LE`) |
| `0x17` | `UI_LAYOUT_SET` | Phone → ESP32 | Записать конфиг OLED-интерфейса `UiLayoutConfig` v3 в NVS (21 Б, совместимо с v1 16 Б / v2 20 Б) |
| `0x18` | `UI_LAYOUT_GET` | Phone → ESP32 | Запросить текущий `UiLayoutConfig` (0 Б) |
| `0x19` | `UI_LAYOUT_STATE` | ESP32 → Phone | Текущий `UiLayoutConfig` v3 (21 Б) |
| `0x20` | `DISPLAY_TEXT` | Phone → ESP32 | Прямой вывод UTF-8 текста на OLED |
| `0x21` | `PROMPT_PREVIEW` | Phone → ESP32 | Распознанный вопрос для «Проверки» (`auto_send_sec` + UTF-8) |
| `0x22` | `PROMPT_CONFIRM` | ESP32 → Phone | `1=CONFIRM`, `0=CANCEL` |
| `0x23` | `STREAM_START` | Phone → ESP32 | Начать новый ответ (8 Б: `answer_id: u32`, `chat_id: u32`; совместимо с 4 Б) |
| `0x24` | `STREAM_TEXT_CHUNK` | Phone → ESP32 | Чанк текста (`answer_id: u32` + UTF-8 с `**жирным**`) |
| `0x25` | `STREAM_BITMAP_RLE` | Phone → ESP32 | 1-bit XBM изображение (формула/таблица/график) в PackBits RLE |
| `0x26` | `STREAM_END` | Phone → ESP32 | Завершение ответа (5 Б + опционально UTF-8 `title` до 32 Б) |
| `0x27` | `TEXT_QUERY_SEND` | ESP32 → Phone | Текстовый вопрос с OLED-клавиатуры (`flags`, `chat_id`, UTF-8 до 256 Б) |
| `0x30` | `TELEMETRY` | ESP32 → Phone | Телеметрия (13 Б: `uptime_s`, `psram_free_kb`, `rssi_dbm`, `state`, `bat_mv`, `bat_pct`) |
| `0x40` | `HISTORY_INDEX_SYNC` | Phone → ESP32 | Индекс чатов с телефона (`count: u8` + до 40 записей) |
| `0x41` | `HISTORY_LOAD_REQ` | ESP32 → Phone | Запрос загрузки чата с телефона (4 Б: `chat_id: u32 LE`) |
| `0x42` | `CHAT_PIN_SET` | ESP32 ↔ Phone | Закрепить/открепить чат (5 Б: `chat_id: u32 LE`, `pinned: u8`) |
| `0x43` | `CACHE_LIMIT_SET` | Phone → ESP32 | Лимит кэша чатов в LittleFS (2 Б: `limit_kb: u16 LE`, `64..2048`, default `512`) |
| `0x44` | `NOTE_UPSERT` | Phone → ESP32 | Запись/обновление оффлайн-заметки (чанками в `/notes/<noteId>.txt`) |
| `0x45` | `NOTE_DELETE` | Phone → ESP32 | Удаление оффлайн-заметки (2 Б: `note_id: u16 LE`) |
| `0x46` | `KEYBOARD_CONFIG_SET` | Phone → ESP32 | Сохранить раскладки и параметры автоповтора OLED-клавиатуры в `/kb_cfg.bin` |
| `0x47` | `KEYBOARD_CONFIG_GET` | Phone → ESP32 | Запросить текущий `KeyboardConfig` (0 Б) |
| `0x48` | `KEYBOARD_CONFIG_STATE` | ESP32 → Phone | Текущий `KeyboardConfig` (до 1450 Б) |

---

## 4. Изменения и новые пакеты v0.12

### `0x46 KEYBOARD_CONFIG_SET` / `0x47 KEYBOARD_CONFIG_GET` / `0x48 KEYBOARD_CONFIG_STATE` — `KeyboardConfig` v4
Бинарный формат `KeyboardConfig` v4 (совместим с чтением v2 и v3; хранится в `/kb_cfg.bin` в LittleFS, всегда `<= 1450` байт):
- `[0]` `version: u8` (`4`)
- `[1..2]` `repeat_ms: u16 LE` (интервал автопрокрутки при удержании `btn_col` / `btn_row`, `60..400`, default `130`)
- `[3..4]` `hold_delay_ms: u16 LE` (пауза до начала автопрокрутки, `180..600`, default `320`)
- `[5]` `nav_mode: u8` (`0 = ROWS` default: `btn_row` переключает ряд по кругу, `btn_col` клик/удержание перебирает клавиши ряда; `1 = LINEAR`: `btn_row`/`btn_col` перебирают все клавиши по порядку)
- `[6]` `long_row_action: u8` (`0 = PREV_ROW` default, `1 = BACKSPACE`, `2 = SWITCH_LAYOUT`, `3 = CANCEL` — выполняется при долгом нажатии `btn_row` в режиме `ROWS`)
- `[7]` `btn_row: u8` (`0=UP, 1=OK, 2=DOWN`, default `0` = `UP`)
- `[8]` `btn_col: u8` (`0=UP, 1=OK, 2=DOWN`, default `2` = `DOWN`)
- `[9]` `btn_select: u8` (`0=UP, 1=OK, 2=DOWN`, default `1` = `OK`)
- `[10]` `row_size: u8` (`0 = COMPACT_4_ROWS` default: 4 ряда `5x8`, `1 = LARGE_ACTIVE_ROW`: активный ряд `6x12` 14 px + 2 соседних `5x8` 10 px)
- `[11]` `math_subj_count: u8` (`0..12`), далее `math_subj_count` × `u16 LE` (`subject_id` предметов с автооткрытием математической раскладки)
- **Текстовая раскладка (по рядам):**
  - `text_row_count: u8` (`1..6`)
  - Для каждого ряда: `key_count: u8` (`1..20`), далее для каждой клавиши: `len: u8` (`1..8`) + `utf8[len]`
- **Математическая раскладка (по рядам):**
  - `math_row_count: u8` (`1..6`)
  - Для каждого ряда: `key_count: u8` (`1..20`), далее для каждой клавиши: `len: u8` (`1..8`) + `utf8[len]`

Специальные однобайтовые служебные токены (общие с Android):
- `0x20` (`" "`) — Пробел (`␣`)
- `0x08` (`"\b"`) — Backspace: удалить символ перед курсором (`⌫`)
- `0x0F` — Сменить раскладку (`123` / `АБВ`)
- `0x1B` — Выход без отправки (`✕`)
- `0x11` — Курсор влево (`←`)
- `0x12` — Курсор вправо (`→`)
- `0x13` — Шаблон дроби (`a/b`: вставляет `()/()` в позицию курсора и ставит курсор внутрь числителя)

---

## 4.1. Пакеты v0.11

### `0x27 TEXT_QUERY_SEND` (ESP32 → Phone)
- `[0]` `flags: u8` (`bit0 = 1` — продолжение диалога, `bit1 = 1` — отредактированный `PROMPT_PREVIEW`)
- `[1..4]` `chat_id: u32 LE` (`0` = новый чат)
- `[5..]` UTF-8 текст вопроса (до `256` байт).

### `0x17 UI_LAYOUT_SET` / `0x19 UI_LAYOUT_STATE` — `UiLayoutConfig` v3 (21 байт, совместимо с v1 16 Б / v2 20 Б)
| Байты | Поле | Описание |
| :--- | :--- | :--- |
| `[0]` | `version` | Версия структуры (`3`) |
| `[1]` | `idleClockStyle` | `0=HIDDEN`, `1=LARGE_CENTER` (default), `2=COMPACT_TOP` |
| `[2]` | `signalStyle` | `0=HIDDEN`, `1=ICON_BARS` (default), `2=ICON_PLUS_DBM` |
| `[3]` | `batteryStyle` | `0=HIDDEN`, `1=ICON_ONLY` (default), `2=ICON_PLUS_PCT`, `3=ICON_PLUS_VOLTS` |
| `[4]` | `showContextOnIdle` | `0=OFF`, `1=ON` (default) |
| `[5]` | `waitingMiniClock` | `0=OFF`, `1=ON` (default) |
| `[6]` | `bossMode` | `0=BLACK_SCREEN` (default), `1=CLOCK_DISGUISE` |
| `[7..8]` | `menuVisibleMask` | `u16 LE`, биты `0..9` пунктов меню (default `0x03FF`; `0` санитизируется в `0x03FF`) |
| `[9..18]` | `menuOrder[10]` | Перестановка ID `0..9` (default `{0,1,9,2,3,4,5,6,7,8}`) |
| `[19]` | `flags` | `bit0`: мелкая подсказка внизу IDLE при пустом подпромпте (default `0`) |
| `[20]` | `reserved` | `0` |

**ID пунктов корневого меню (v3):**
`0` = Предмет, `1` = Подпромпт, `2` = История, `3` = Закрепить, `4` = Заметки, `5` = +Подпр. голосом, `6` = Режим, `7` = Яркость, `8` = Статус, `9` = Клавиатура.

При приёме старых пакетов: v1 (16 Б) и v2 (20 Б) автоматически мигрируются к v3 с включённым пунктом `9` (`Клавиатура`).

---

## 5. Пакеты v0.10

### `0x40 HISTORY_INDEX_SYNC` (Phone → ESP32)
- `[0]` `count: u8` (`0..40`)
- Далее `count` записей:
  - `chat_id: u32 LE`
  - `pinned: u8` (`0` / `1`)
  - `title_len: u8` (`0..22`)
  - `title_utf8: u8[title_len]`

### `0x41 HISTORY_LOAD_REQ` (ESP32 → Phone, 4 байта)
- `[0..3]` `chat_id: u32 LE`

### `0x42 CHAT_PIN_SET` (ESP32 ↔ Phone, 5 байт)
- `[0..3]` `chat_id: u32 LE`
- `[4]` `pinned: u8` (`0` / `1`)

### `0x43 CACHE_LIMIT_SET` (Phone → ESP32, 2 байта)
- `[0..1]` `limit_kb: u16 LE` (диапазон `64..2048` КБ, по умолчанию `512`, сохраняется в NVS).

### `0x44 NOTE_UPSERT` (Phone → ESP32)
- `[0..1]` `note_id: u16 LE`
- `[2]` `chunk_idx: u8` (`0` = начало заметки)
- `[3]` `is_last: u8` (`1` = последний чанк, финализирует файл `/notes/<noteId>.txt`)
- В чанке `0`: `[4]` `title_len: u8`, `[5..5+title_len-1]` UTF-8 заголовок, далее UTF-8 текст чанка.
- В чанках `> 0`: `[4..]` UTF-8 текст чанка.

### `0x45 NOTE_DELETE` (Phone → ESP32, 2 байта)
- `[0..1]` `note_id: u16 LE`

---

## 5. Базовые поля (v0.9)

### `0x16 TIME_SYNC` (6 байт)
- `[0..3]` `utc_sec: u32 LE` — Unix timestamp (UTC, секунды).
- `[4..5]` `tz_offset_min: i16 LE` — смещение часового пояса в минутах (напр. `+180` для UTC+3).

### `0x30 TELEMETRY` (13 байт, обратная совместимость с 10 Б)
- `[0..3]` `uptime_s: u32 LE`, `[4..7]` `psram_free_kb: u32 LE`, `[8]` `rssi_dbm: i8`, `[9]` `state: u8`
- `[10..11]` `bat_mv: u16 LE` (`0` = питание USB / делитель не подключён / > 4450 мВ)
- `[12]` `bat_pct: u8` (`0..100`, или `255` = USB)

### Кодеки аудио (`0x01 AUDIO_START` / `0x10 CONFIG_SET`)
- `codec = 0` (**`RAW_PCM_16`**, по умолчанию): 16 kHz, mono, signed 16-bit LE без потерь. Блок `240` сэмплов = `480` байт (15 мс, ~67 пакетов/с, помещается в 1 BLE-пакет при `MTU = 517`). Буферизуется в 512 КБ кольцевом буфере PSRAM на ESP32.
- `codec = 1` (**`IMA_ADPCM`**, опционально): 4-bit ADPCM, блок `481` сэмпл = `4 + 240 = 244` байта (30.06 мс) для экономии канала.

### Режим передачи аудио (`audio_tx_mode`)
- `0` (**`AFTER_STOP`**, по умолчанию): запись идёт в 512 КБ PSRAM при полностью молчащем BLE-передатчике (ноль радиопомех в микрофон), затем после остановки плавно выгружается по BLE 2M PHY (1 кадр / 10 мс).
- `1` (**`LIVE_STREAM`**): потоковая отправка во время речи (1 кадр / 10 мс).

### `0x10 CONFIG_SET` / `0x12 CONFIG_STATE` (14 байт)
| Поле | Тип | Описание |
| :--- | :--- | :--- |
| `record_mode` | `u8` | `0=TOGGLE`, `1=HOLD` |
| `press_debounce_ms` | `u16` | Антидребезг нажатия (default `25`) |
| `release_debounce_ms` | `u16` | Антидребезг отпускания (default `90`) |
| `long_press_ms` | `u16` | Порог долгого нажатия (default `550`) |
| `oled_contrast` | `u8` | Контраст OLED (`0..255`, default `180`) |
| `query_mode` | `u8` | `0=TURBO`, `1=VERIFY`, `2=VERIFY_AUTO_2S` |
| `mic_sensitivity` | `u8` | `0=WHISPER` (default), `1=NORMAL` |
| `audio_codec` | `u8` | `0=RAW_PCM_16` (default), `1=IMA_ADPCM` |
| `audio_tx_mode` | `u8` | `0=AFTER_STOP` (default), `1=LIVE_STREAM` |
| `scroll_lines` | `u8` | `1..5`: шаг `scroll_lines * LINE_HEIGHT`; `6`: «Страница» (`55 px`) (default `2`) |
| `word_wrap_mode` | `u8` | `0=BY_WORD` (без разрыва, default), `1=COMPACT_BREAK` (посимвольно без `-`) |

### `0x25 STREAM_BITMAP_RLE` (10 + `rle_len` байт, до 1500 Б)
| Поле | Тип | Описание |
| :--- | :--- | :--- |
| `answer_id` | `u32` LE | ID активного ответа |
| `block_idx` | `u16` LE | Порядковый индекс блока внутри ответа |
| `width` | `u8` | Ширина битмапа (`1..124` px) |
| `height` | `u8` | Высота битмапа (`1..64` px) |
| `rle_len` | `u16` LE | Длина сжатых RLE-данных в байтах |
| `rle_data` | `u8[rle_len]` | **PackBits RLE** поверх 1-bit XBM (LSB first, stride = `(width + 7) / 8`) |

- Формат **PackBits RLE**: управляющий байт `ctrl`:
  - Если `(ctrl & 0x80) != 0`: повторить следующий байт `(ctrl & 0x7F) + 1` раз (run 1..128).
  - Иначе: скопировать следующие `(ctrl + 1)` литеральных байт (literal 1..128).
- На ESP32 битмап декодируется напрямую в пул **PSRAM** (64 КБ) и рисуется через `u8g2.drawXBM(xCentered, y, w, h, ptr)` с отступом `2 px`.
