#include <Arduino.h>
#include <Wire.h>
#include <U8g2lib.h>
#include <driver/i2s_std.h>
#include <math.h>
#include "pins.h"
#include "button_manager.h"

// Full-buffer hardware I2C SSD1306 128x64 display
U8G2_SSD1306_128X64_NONAME_F_HW_I2C u8g2(U8G2_R0, U8X8_PIN_NONE, OLED_SCL, OLED_SDA);

static ButtonManager buttons;
static i2s_chan_handle_t rx_chan = nullptr;
static bool i2c_ok = false;
static bool i2s_ok = false;

static int32_t i2s_buf[256];
static float current_rms = 0.0f;
static uint32_t last_oled_ms = 0;
static uint32_t last_serial_ms = 0;
static uint32_t last_total_filtered = 0;
static char last_event_str[24] = "LAST: ---";
static bool oled_dirty = true;

static constexpr uint32_t OLED_REFRESH_MS = 60;
static constexpr uint32_t SERIAL_REPORT_MS = 250;

static bool check_i2c_oled() {
    Wire.beginTransmission(OLED_ADDR);
    return (Wire.endTransmission() == 0);
}

static bool init_i2s_mic() {
    i2s_chan_config_t chan_cfg = I2S_CHANNEL_DEFAULT_CONFIG(I2S_NUM_0, I2S_ROLE_MASTER);
    if (i2s_new_channel(&chan_cfg, nullptr, &rx_chan) != ESP_OK) {
        return false;
    }

    i2s_std_config_t std_cfg = {
        .clk_cfg = I2S_STD_CLK_DEFAULT_CONFIG(16000),
        .slot_cfg = I2S_STD_PHILIPS_SLOT_DEFAULT_CONFIG(I2S_DATA_BIT_WIDTH_32BIT, I2S_SLOT_MODE_MONO),
        .gpio_cfg = {
            .mclk = I2S_GPIO_UNUSED,
            .bclk = (gpio_num_t)I2S_SCK,
            .ws = (gpio_num_t)I2S_WS,
            .dout = I2S_GPIO_UNUSED,
            .din = (gpio_num_t)I2S_SD,
            .invert_flags = {
                .mclk_inv = false,
                .bclk_inv = false,
                .ws_inv = false,
            },
        },
    };
    // INMP441 with L/R tied to GND outputs on Left channel
    std_cfg.slot_cfg.slot_mask = I2S_STD_SLOT_LEFT;

    if (i2s_channel_init_std_mode(rx_chan, &std_cfg) != ESP_OK) {
        return false;
    }
    if (i2s_channel_enable(rx_chan) != ESP_OK) {
        return false;
    }
    return true;
}

static float read_mic_rms() {
    if (!i2s_ok || rx_chan == nullptr) return 0.0f;

    // Non-blocking read so I2S never stalls the 10ms button poll loop
    size_t bytes_read = 0;
    esp_err_t err = i2s_channel_read(rx_chan, i2s_buf, sizeof(i2s_buf), &bytes_read, 0);
    if (err != ESP_OK || bytes_read == 0) return current_rms;

    size_t count = bytes_read / sizeof(int32_t);
    double sum_sq = 0.0;
    for (size_t i = 0; i < count; ++i) {
        // INMP441 sends 24-bit signed audio aligned in MSB of 32-bit word
        int32_t sample = i2s_buf[i] >> 8;
        double norm = (double)sample / 8388608.0; // scale to ~[-1.0, 1.0]
        sum_sq += norm * norm;
    }
    return (float)sqrt(sum_sq / (double)count) * 1000.0f; // scaled for readable display
}

static void draw_btn_box(int x, int y, int w, int h, const char* label, bool pressed) {
    if (pressed) {
        u8g2.setDrawColor(1);
        u8g2.drawBox(x, y, w, h);
        u8g2.setDrawColor(0);
    } else {
        u8g2.setDrawColor(1);
        u8g2.drawFrame(x, y, w, h);
    }
    int tx = x + (w - u8g2.getStrWidth(label)) / 2;
    int ty = y + h - 4;
    u8g2.drawStr(tx, ty, label);
    u8g2.setDrawColor(1);
}

static void render_oled(uint32_t psram_bytes, uint32_t filtered_total) {
    const bool up_held = buttons.isHeld(ButtonId::UP);
    const bool ok_held = buttons.isHeld(ButtonId::OK);
    const bool dn_held = buttons.isHeld(ButtonId::DOWN);

    // Full 128x64 layout, no header
    u8g2.clearBuffer();

    // 1) Debounced buttons status: [UP] [OK] [DN] (y: 0..14)
    draw_btn_box(2,  0, 38, 15, "UP", up_held);
    draw_btn_box(45, 0, 38, 15, "OK", ok_held);
    draw_btn_box(88, 0, 38, 15, "DN", dn_held);

    // 2) Last button event (y: 26)
    u8g2.drawStr(2, 26, last_event_str);

    // 3) Live audio RMS + VU meter bar (y: 31..39)
    char rms_str[16];
    snprintf(rms_str, sizeof(rms_str), "RMS:%5.1f", current_rms);
    u8g2.drawStr(2, 38, rms_str);

    const int bar_x = 59, bar_y = 31, bar_w = 67, bar_h = 8;
    u8g2.drawFrame(bar_x, bar_y, bar_w, bar_h);
    const int fill_w = (int)constrain(current_rms * 0.32f, 0.0f, (float)(bar_w - 2));
    if (fill_w > 0) {
        u8g2.drawBox(bar_x + 1, bar_y + 1, fill_w, bar_h - 2);
    }

    // 4) PSRAM size and filtered bounce counter (y: 50)
    char psram_str[28];
    if (psram_bytes >= 1024 * 1024) {
        snprintf(psram_str, sizeof(psram_str), "PSRAM:%.1fMB F:%lu",
                 psram_bytes / (1024.0f * 1024.0f),
                 (unsigned long)filtered_total);
    } else {
        snprintf(psram_str, sizeof(psram_str), "PSRAM:%luKB F:%lu",
                 (unsigned long)(psram_bytes / 1024),
                 (unsigned long)filtered_total);
    }
    u8g2.drawStr(2, 50, psram_str);

    // 5) Bus diagnostics (y: 62)
    char bus_str[28];
    snprintf(bus_str, sizeof(bus_str), "I2C:%s  I2S:%s",
             i2c_ok ? "OK" : "ERR",
             i2s_ok ? "OK" : "ERR");
    u8g2.drawStr(2, 62, bus_str);

    u8g2.sendBuffer();
}

void setup() {
    Serial.begin(115200);
    delay(300);

    buttons.begin();
    pinMode(BAT_ADC, INPUT);

    Wire.begin(OLED_SDA, OLED_SCL);
    i2c_ok = check_i2c_oled();

    u8g2.setBusClock(400000);
    u8g2.begin();
    u8g2.setFont(u8g2_font_6x10_tf);

    i2s_ok = init_i2s_mic();

    const ButtonConfig& cfg = buttons.getConfig();
    const uint32_t psram_size = ESP.getPsramSize();
    Serial.println("=== Voice AI Cheat: Stage 0.1 Self-Test ===");
    Serial.printf("PSRAM: %lu bytes (%.2f MB)\n", (unsigned long)psram_size, psram_size / (1024.0 * 1024.0));
    Serial.printf("I2C OLED (0x%02X): %s\n", OLED_ADDR, i2c_ok ? "OK" : "FAIL");
    Serial.printf("I2S INMP441: %s\n", i2s_ok ? "OK" : "FAIL");
    Serial.printf("BTN cfg: poll=%lums press=%lums release=%lums cooldown=%lums long=%lums\n",
                  (unsigned long)cfg.pollIntervalMs,
                  (unsigned long)cfg.pressDebounceMs,
                  (unsigned long)cfg.releaseDebounceMs,
                  (unsigned long)cfg.postReleaseCooldownMs,
                  (unsigned long)cfg.longPressMs);
}

void loop() {
    const uint32_t now = millis();

    // 1) Fixed 10ms polling & asymmetric debounce
    buttons.update(now);

    ButtonEvent ev;
    while (buttons.pollEvent(ev)) {
        // Keep CLICK / HOLD visible on OLED after release instead of overwriting with REL
        if (ev.type != ButtonEventType::RELEASED) {
            snprintf(last_event_str, sizeof(last_event_str), "LAST: %s %s",
                     buttonIdName(ev.button), buttonEventShortName(ev.type));
        }
        oled_dirty = true;

        Serial.printf("[BTN] %s %s | t=%lums | held=%d | filtered=%lu (raw=%lu)\n",
                      buttonIdName(ev.button),
                      buttonEventName(ev.type),
                      (unsigned long)ev.timestampMs,
                      buttons.isHeld(ev.button) ? 1 : 0,
                      (unsigned long)buttons.getFilteredBounces(ev.button),
                      (unsigned long)buttons.getRawTransitions(ev.button));
    }

    const uint32_t total_filtered = buttons.getTotalFilteredBounces();
    if (total_filtered != last_total_filtered) {
        const uint32_t delta = total_filtered - last_total_filtered;
        last_total_filtered = total_filtered;
        oled_dirty = true;
        Serial.printf("[BTN] filtered bounce +%lu (UP:%lu OK:%lu DN:%lu total:%lu)\n",
                      (unsigned long)delta,
                      (unsigned long)buttons.getFilteredBounces(ButtonId::UP),
                      (unsigned long)buttons.getFilteredBounces(ButtonId::OK),
                      (unsigned long)buttons.getFilteredBounces(ButtonId::DOWN),
                      (unsigned long)total_filtered);
    }

    // 2) Non-blocking microphone RMS update
    current_rms = read_mic_rms();

    // 3) Throttled OLED refresh (or immediate on button event)
    const uint32_t psram_bytes = ESP.getPsramSize();
    if (oled_dirty || (now - last_oled_ms >= OLED_REFRESH_MS)) {
        last_oled_ms = now;
        oled_dirty = false;
        render_oled(psram_bytes, total_filtered);
    }

    // 4) Periodic diagnostics to Serial every 250ms
    if (now - last_serial_ms >= SERIAL_REPORT_MS) {
        last_serial_ms = now;
        Serial.printf("BTN[UP:%d OK:%d DN:%d] FLT:%lu RMS:%.1f PSRAM:%luB I2C:%s I2S:%s\n",
                      buttons.isHeld(ButtonId::UP) ? 1 : 0,
                      buttons.isHeld(ButtonId::OK) ? 1 : 0,
                      buttons.isHeld(ButtonId::DOWN) ? 1 : 0,
                      (unsigned long)total_filtered,
                      current_rms,
                      (unsigned long)psram_bytes,
                      i2c_ok ? "OK" : "ERR",
                      i2s_ok ? "OK" : "ERR");
    }
}
