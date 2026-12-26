# Android App — Voice AI Cheat (Stage 1)

Нативное Android-приложение на **Kotlin + Jetpack Compose** (Material 3, `minSdk 26`, `targetSdk 35`).

## Возможности Этапа 1
- `BleForegroundService` (`connectedDevice`) — удержание BLE 5.0 соединения с `VoiceAI-Cheat` в фоне, запрос MTU 517 и 2M PHY, автопереподключение.
- `ProtocolCodec.kt` — зеркальный парсер/сборщик бинарного протокола v0.2 (`CRC16-CCITT`, контроль пропусков `SEQ`).
- `ImaAdpcmDecoder.kt` — декодирование самосинхронизирующихся блоков IMA-ADPCM в 16-bit PCM WAV.
- Диагностический экран `Stage1Screen`:
  1. Статус BLE, RSSI, MTU, PHY, счётчики пакетов / пропусков `SEQ` / ошибок CRC.
  2. Настройка режима записи (`Toggle` / `Hold`) и `releaseDebounceMs` (сохраняется в NVS платы).
  3. Индикатор записи и воспроизведение последнего WAV-файла с микрофона INMP441.
  4. Отправка UTF-8 текста (включая кириллицу) на OLED 128×64.

## Сборка
```powershell
cd android-app
.\gradlew.bat assembleDebug
```
