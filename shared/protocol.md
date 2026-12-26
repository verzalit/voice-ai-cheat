# Voice AI Cheat — Binary Protocol Specification (v0.3)

Единый транспортно-независимый бинарный протокол поверх абстракции `ITransport` (**BLE 5.0 GATT** / будущий **Wi-Fi TCP/WebSocket**).

---

## 1. Структура фрейма

Все многобайтовые поля передаются в **Little-Endian**.

| Поле | Размер (байт) | Описание |
| :--- | :---: | :--- |
| `MAGIC` | 2 | Маркер начала пакета: `0xAA`, `0x55` |
| `TYPE` | 1 | Код типа пакета (`PacketType`) |
| `SEQ` | 2 | Монотонный порядковый номер (`uint16_t` LE, 0..65535, атомарно под `txMutex_`, инкремент только после успешной отправки) |
| `LEN` | 2 | Длина `PAYLOAD` в байтах (`uint16_t` LE, `0..512`) |
| `PAYLOAD` | `LEN` | Полезная нагрузка |
| `CRC16` | 2 | `CRC16-CCITT` (`poly = 0x1021`, `init = 0xFFFF`) LE по байтам `TYPE .. PAYLOAD` |

- Overhead: **9 байт**. Максимальный `PAYLOAD` (BLE Stage 2.1): **512 байт**.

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
| `0x01` | `AUDIO_START` | ESP32 → Phone | Начало аудиопотока (`sample_rate`, `codec`, `block_samples`) |
| `0x02` | `AUDIO_CHUNK` | ESP32 → Phone | Самосинхронизирующийся блок IMA-ADPCM (`predictor`, `step_index`, `0x00`, nibbles) |
| `0x03` | `AUDIO_STOP` | ESP32 → Phone | Завершение потока (`total_chunks`, `total_bytes`, `duration_ms`, `dropped_chunks`, `cancelled`) |
| `0x04` | `AUDIO_CANCEL` | ESP32 → Phone | Отмена текущей записи или этапа `PROMPT_PREVIEW` |
| `0x10` | `CONFIG_SET` | Phone → ESP32 | Записать конфиг устройства (сохраняется в NVS) |
| `0x11` | `CONFIG_GET` | Phone → ESP32 | Запросить текущий конфиг устройства |
| `0x12` | `CONFIG_STATE` | ESP32 → Phone | Текущий конфиг устройства |
| `0x13` | `CONTEXT_SYNC` | Phone → ESP32 | Компактный индекс предметов/подпромптов (ID + UTF-8 имя ≤ 20Б) |
| `0x14` | `CONTEXT_SELECT` | ESP32 ↔ Phone | Смена активного `subject_id` / `subprompt_id` |
| `0x15` | `SUBPROMPT_VOICE_START` | ESP32 → Phone | Следующая запись создаёт новый подпромпт в активном предмете |
| `0x20` | `DISPLAY_TEXT` | Phone → ESP32 | Прямой вывод UTF-8 текста на OLED |
| `0x21` | `PROMPT_PREVIEW` | Phone → ESP32 | Распознанный вопрос для режима «Проверка» (`auto_send_sec` + UTF-8) |
| `0x22` | `PROMPT_CONFIRM` | ESP32 → Phone | Решение по `PROMPT_PREVIEW`: `1=CONFIRM`, `0=CANCEL` |
| `0x23` | `STREAM_START` | Phone → ESP32 | Начать новый потоковый ответ (`answer_id`) |
| `0x24` | `STREAM_TEXT_CHUNK` | Phone → ESP32 | Чанк ответа (`answer_id` + UTF-8 с `**жирным**`) |
| `0x25` | `STREAM_BITMAP_RLE` | Phone → ESP32 | Задел Stage 2.2: `answer_id`, `width`, `height`, RLE 1-bit XBM |
| `0x26` | `STREAM_END` | Phone → ESP32 | Завершение потокового ответа (`answer_id`, `status`) |
| `0x30` | `TELEMETRY` | ESP32 → Phone | Телеметрия (`uptime_s`, `psram_free_kb`, `rssi_dbm`, `state`) |

---

## 4. Форматы Payload

### Аудио (`0x01`–`0x04`)
- `0x01 AUDIO_START` (7Б): `sample_rate: u32`, `codec: u8` (`1=IMA-ADPCM`), `block_samples: u16` (`481`).
- `0x02 AUDIO_CHUNK` (4+N Б): `predictor: i16` (сэмпл `s[0]`, **не дублируется в nibble**), `step_index: u8` (`0..88`, непрерывный между чанками одной записи), `reserved: u8` (`0`), `adpcm_data[N]` (low nibble first, `N=240` → 480 сэмплов).
- `0x03 AUDIO_STOP` (17Б): `total_chunks: u32`, `total_bytes: u32`, `duration_ms: u32`, `dropped_chunks: u32`, `cancelled: u8`.
- `0x04 AUDIO_CANCEL` (0Б): пустой payload.

### Конфиг (`0x10` / `0x12`, 9Б — обратная совместимость с 8Б)
| Поле | Тип | Описание |
| :--- | :--- | :--- |
| `record_mode` | `u8` | `0=TOGGLE`, `1=HOLD` |
| `press_debounce_ms` | `u16` | Антидребезг нажатия (default `25`) |
| `release_debounce_ms` | `u16` | Антидребезг отпускания (default `90`) |
| `long_press_ms` | `u16` | Порог долгого нажатия (default `550`) |
| `oled_contrast` | `u8` | Контраст OLED (`0..255`, default `180`) |
| `query_mode` | `u8` | `0=TURBO`, `1=VERIFY`, `2=VERIFY_AUTO_2S` |

### Контекст (`0x13`–`0x15`)
- `0x13 CONTEXT_SYNC`: `active_subject_id: u16`, `active_subprompt_id: u16` (`0xFFFF` = нет), `subject_count: u8`, далее для каждого предмета: `subject_id: u16`, `name_len: u8` (≤20), `name_utf8[name_len]`, `subprompt_count: u8`, для каждого подпромпта: `subprompt_id: u16`, `name_len: u8` (≤20), `name_utf8[name_len]`. Тексты промптов хранятся только на смартфоне.
- `0x14 CONTEXT_SELECT` (4Б): `subject_id: u16`, `subprompt_id: u16` (`0xFFFF` = нет).
- `0x15 SUBPROMPT_VOICE_START` (2Б): `subject_id: u16`.

### Проверка вопроса (`0x21`–`0x22`)
- `0x21 PROMPT_PREVIEW`: `auto_send_sec: u8` (`0` = ждать OK, `2` = автоотправка через 2с), `text_utf8[]`.
- `0x22 PROMPT_CONFIRM` (1Б): `action: u8` (`1=CONFIRM`, `0=CANCEL`).

### Потоковый ответ (`0x23`–`0x26`)
- `0x23 STREAM_START` (4Б): `answer_id: u32`.
- `0x24 STREAM_TEXT_CHUNK`: `answer_id: u32`, `text_utf8[]` (поддерживает разметку `**жирный**`).
- `0x25 STREAM_BITMAP_RLE`: `answer_id: u32`, `width: u8`, `height: u8`, `rle_xbm[]` (Stage 2.2).
- `0x26 STREAM_END` (5Б): `answer_id: u32`, `status: u8` (`0=OK`, `1=ERR`).

### Телеметрия (`0x30`, 10Б)
- `uptime_s: u32`, `psram_free_kb: u32`, `rssi_dbm: i8` (`-128` если нет), `state: u8` (`0=IDLE`, `1=RECORDING`, `2=SHOWING_FEED`, `3=PREVIEW`, `4=MENU`).
