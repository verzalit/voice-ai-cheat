# Voice AI Cheat — Binary Protocol Specification (v0.8)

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

- Overhead: **9 байт**. Максимальный `PAYLOAD` (Stage 2.2): **1500 байт** (длинные фреймы автоматически фрагментируются по `MTU - 3`).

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
| `0x01` | `AUDIO_START` | ESP32 → Phone | Начало аудиопотока (`sample_rate: u32`, `codec: u8`, `block_samples: u16`[, `session_id: u32`]) |
| `0x02` | `AUDIO_CHUNK` | ESP32 → Phone | Блок аудио (`codec=0`: RAW_PCM_16 LE 480Б; `codec=1`: самосинхронизирующийся IMA-ADPCM 244Б) |
| `0x03` | `AUDIO_STOP` | ESP32 → Phone | Завершение потока (`total_chunks`, `total_bytes`, `duration_ms`, `dropped_chunks`, `cancelled`[, `session_id: u32`]) |
| `0x04` | `AUDIO_CANCEL` | ESP32 → Phone | Отмена записи или ожидания |
| `0x10` | `CONFIG_SET` | Phone → ESP32 | Записать конфиг (сохраняется в NVS, 14 байт) |
| `0x11` | `CONFIG_GET` | Phone → ESP32 | Запросить текущий конфиг |
| `0x12` | `CONFIG_STATE` | ESP32 → Phone | Текущий конфиг (14 байт, обратная совместимость с 8..13 Б) |
| `0x13` | `CONTEXT_SYNC` | Phone → ESP32 | Компактный индекс предметов/подпромптов (ID + имя ≤ 20 Б) |
| `0x14` | `CONTEXT_SELECT` | ESP32 ↔ Phone | Смена активного `subject_id` / `subprompt_id` |
| `0x15` | `SUBPROMPT_VOICE_START` | ESP32 → Phone | Следующая запись создаёт новый подпромпт в активном предмете |
| `0x20` | `DISPLAY_TEXT` | Phone → ESP32 | Прямой вывод UTF-8 текста на OLED |
| `0x21` | `PROMPT_PREVIEW` | Phone → ESP32 | Распознанный вопрос для «Проверки» (`auto_send_sec` + UTF-8) |
| `0x22` | `PROMPT_CONFIRM` | ESP32 → Phone | `1=CONFIRM`, `0=CANCEL` |
| `0x23` | `STREAM_START` | Phone → ESP32 | Начать новый ответ (`answer_id: u32`) |
| `0x24` | `STREAM_TEXT_CHUNK` | Phone → ESP32 | Чанк текста (`answer_id: u32` + UTF-8 с `**жирным**`) |
| `0x25` | `STREAM_BITMAP_RLE` | Phone → ESP32 | 1-bit XBM изображение (формула/таблица/график) в PackBits RLE |
| `0x26` | `STREAM_END` | Phone → ESP32 | Завершение ответа (`answer_id: u32`, `status: u8`) |
| `0x30` | `TELEMETRY` | ESP32 → Phone | Телеметрия (`uptime_s`, `psram_free_kb`, `rssi_dbm`, `state`) |

---

## 4. Новые / обновлённые поля v0.8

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
- На ESP32 битмап декодируется напрямую в пул **PSRAM** (128 КБ) и рисуется через `u8g2.drawXBM(xCentered, y, w, h, ptr)` с отступом `2 px`.
