# Voice AI Cheat — Binary Protocol Specification (v0.1)

Единый бинарный фрейминг, независимый от транспорта (`TransportInterface`: **BLE GATT** / **Wi-Fi TCP/WebSocket**).

---

## 1. Структура фрейма

Все многобайтовые поля передаются в **Little-Endian**.

| Поле | Размер (байт) | Описание |
| :--- | :---: | :--- |
| `MAGIC` | 2 | Маркер начала пакета: `0xAA`, `0x55` |
| `VERSION` | 1 | Версия протокола (`0x01` для v0.1) |
| `TYPE` | 1 | Тип пакета (`PacketType`) |
| `SEQ` | 1 | Порядковый номер пакета (0–255, для трекинга и склейки) |
| `LEN` | 2 | Длина `PAYLOAD` в байтах (`uint16_t`, Little-Endian) |
| `PAYLOAD` | `LEN` | Полезная нагрузка (0 .. `MAX_PAYLOAD`) |
| `CRC16` | 2 | CRC16-CCITT (poly `0x1021`, init `0xFFFF`) по полям `VERSION .. PAYLOAD` |

### Ограничения MTU
- **BLE 5.0 (NimBLE):** фрагментация выполняется на уровне фреймов или чанками по `MTU - 3`.
- **Wi-Fi:** допускаются крупные фреймы (до 4096 байт payload).

---

## 2. Типы пакетов (`TYPE`)

| Код | Название | Направление | Описание |
| :---: | :--- | :---: | :--- |
| `0x01` | `AUDIO_CHUNK` | ESP32 → App | Чанк PCM/ADPCM аудио с микрофона INMP441 |
| `0x02` | `CMD_CONTROL` | Двунаправленный | Команды управления (start/stop записи, кнопка, ping/pong, ACK, выбор транспорта) |
| `0x03` | `SYNC_INDEX` | App → ESP32 | Синхронизация индексов предметов и подпромптов |
| `0x04` | `OUTPUT_BLOCK` | App → ESP32 | Гибридный блок ответа: UTF-8 текст + RLE 1-bit картинки (128×64) |
| `0x05` | `STATUS_REPORT` | ESP32 → App | Телеметрия (заряд АКБ, PSRAM, RSSI, статус кэша LittleFS) |
| `0xFE` | `ERROR` | Двунаправленный | Код ошибки и опциональное UTF-8 сообщение |

---

## 3. Форматы Payload (v0.1 draft)

### `0x01` — `AUDIO_CHUNK`
- `flags` (`uint8_t`): bit0 = `start_of_stream`, bit1 = `end_of_stream`
- `codec` (`uint8_t`): `0x00` = PCM 16-bit LE 16kHz mono
- `samples[]`: сырые сэмплы

### `0x02` — `CMD_CONTROL`
- `cmd_id` (`uint8_t`):
  - `0x01` `REC_START`
  - `0x02` `REC_STOP`
  - `0x03` `PING` / `PONG`
  - `0x04` `SET_TRANSPORT` (`0x00` = BLE, `0x01` = Wi-Fi)
  - `0x05` `ACK` (payload: `uint8_t ack_seq`)
- `arg[]`: опциональные параметры команды

### `0x03` — `SYNC_INDEX`
- `count` (`uint16_t`): количество элементов
- Для каждого элемента:
  - `id` (`uint16_t`)
  - `parent_id` (`uint16_t`, `0xFFFF` для корневого предмета)
  - `name_len` (`uint8_t`)
  - `name_utf8` (`name_len` байт)

### `0x04` — `OUTPUT_BLOCK`
Гибридный блок для последовательной отрисовки на 128×64 OLED:
- `block_id` (`uint16_t`): ID ответа (для кэширования в LittleFS)
- `part_idx` (`uint8_t`), `part_total` (`uint8_t`): для пагинации длинных ответов
- `section_count` (`uint8_t`): количество секций
- Для каждой секции:
  - `sec_type` (`uint8_t`):
    - `0x01` = **UTF-8 текст** (`len: uint16_t`, `bytes[len]`)
    - `0x02` = **RLE 1-bit картинка** (`width: uint8_t`, `height: uint8_t`, `rle_len: uint16_t`, `rle_data[rle_len]`)

---

## 4. Версионирование
Любые несовместимые изменения структуры фрейма увеличивают `VERSION`.
