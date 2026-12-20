#include <Arduino.h>
#include <SPI.h>

// =========================================================================
// TRISAT - u-blox ZED-F9P Live SPI Sniffer & Bus Diagnostic Tool
// =========================================================================
// Verified hardware wiring (LOLIN32 ESP32 <-> SparkFun GPS-RTK-SMA ZED-F9P,
// D_SEL closed -> SPI mode):
//   Black  : GND     <-> GND
//   Red    : 3V      <-> 3V3
//   Green  : GPIO 33 <-> CS      (SPI Chip Select, active LOW)
//   Orange : GPIO 23 <-> RX/MOSI (SPI Master Out -> u-blox In)
//   White  : GPIO 19 <-> TX/MISO (u-blox Out -> SPI Master In)
//   Pink   : GPIO 18 <-> SCK     (SPI Clock)
// =========================================================================
#define PIN_SCK   18
#define PIN_MISO  19
#define PIN_MOSI  23
#define PIN_CS    33

static const uint8_t MON_VER_POLL[] = { 0xB5, 0x62, 0x0A, 0x04, 0x00, 0x00, 0x0E, 0x34 };

void setup() {
  Serial.begin(115200);
  delay(1000);
  Serial.println("\n=============================================");
  Serial.println("  TRISAT - u-blox Live SPI Sniffer & Diagnostic");
  Serial.println("=============================================");

  // 1. DIGITAL LOGIC LEVEL VOLTAGE CHECK
  pinMode(PIN_MISO, INPUT);
  pinMode(PIN_MOSI, INPUT);
  pinMode(PIN_SCK, INPUT);
  pinMode(PIN_CS, INPUT);

  Serial.println("\n--- 1. DIGITAL LOGIC LEVEL CHECK (3.3V vs 0V) ---");
  Serial.printf("White/Grey (GPIO 19 - TX/MISO): %s [Level: %d]\n",
                digitalRead(PIN_MISO) ? "HIGH (3.3V)" : "LOW (0V)", digitalRead(PIN_MISO));
  Serial.printf("Orange     (GPIO 23 - RX/MOSI): %s [Level: %d]\n",
                digitalRead(PIN_MOSI) ? "HIGH (3.3V)" : "LOW (0V)", digitalRead(PIN_MOSI));
  Serial.printf("Pink       (GPIO 18 - SCK)    : %s [Level: %d]\n",
                digitalRead(PIN_SCK)  ? "HIGH (3.3V)" : "LOW (0V)", digitalRead(PIN_SCK));
  Serial.printf("Green      (GPIO 33 - CS)     : %s [Level: %d]\n",
                digitalRead(PIN_CS)   ? "HIGH (3.3V)" : "LOW (0V)", digitalRead(PIN_CS));

  // 2. SYNCHRONOUS SPI BUS PROBE (UBX-MON-VER poll @ 1 MHz, Mode 0)
  Serial.println("\n--- 2. SYNCHRONOUS SPI BUS PROBE (UBX-MON-VER) ---");
  pinMode(PIN_CS, OUTPUT);
  digitalWrite(PIN_CS, HIGH);
  SPI.begin(PIN_SCK, PIN_MISO, PIN_MOSI, PIN_CS);

  SPI.beginTransaction(SPISettings(1000000, MSBFIRST, SPI_MODE0));
  digitalWrite(PIN_CS, LOW);
  delayMicroseconds(50);
  for (size_t i = 0; i < sizeof(MON_VER_POLL); i++) {
    SPI.transfer(MON_VER_POLL[i]);
  }
  digitalWrite(PIN_CS, HIGH);
  SPI.endTransaction();

  delay(80);

  SPI.beginTransaction(SPISettings(1000000, MSBFIRST, SPI_MODE0));
  digitalWrite(PIN_CS, LOW);
  delayMicroseconds(50);
  int nonFF = 0;
  Serial.print("SPI response (first 128 non-0xFF bytes): ");
  for (int i = 0; i < 512; i++) {
    uint8_t b = SPI.transfer(0xFF);
    if (b != 0xFF) {
      if (nonFF < 128) {
        if (b >= 0x20 && b <= 0x7E) Serial.print((char)b);
        else Serial.printf("[%02X]", b);
      }
      nonFF++;
    }
  }
  digitalWrite(PIN_CS, HIGH);
  SPI.endTransaction();
  Serial.printf("\nTotal non-0xFF bytes: %d\n", nonFF);

  if (nonFF > 0) {
    Serial.println("[*** SUCCESS ***] u-blox ZED-F9P is answering over SPI!");
  } else {
    Serial.println("[-] No SPI response (check 3V3 power, CS=GPIO33, and D_SEL SPI jumper).");
  }

  Serial.println("\n--- 3. CONTINUOUS SPI STREAM MONITOR ---");
}

void loop() {
  SPI.beginTransaction(SPISettings(1000000, MSBFIRST, SPI_MODE0));
  digitalWrite(PIN_CS, LOW);
  delayMicroseconds(10);
  int printed = 0;
  for (int i = 0; i < 128; i++) {
    uint8_t b = SPI.transfer(0xFF);
    if (b != 0xFF) {
      if (b == '\n' || b == '\r' || (b >= 0x20 && b <= 0x7E)) {
        Serial.write(b);
      }
      printed++;
    }
  }
  digitalWrite(PIN_CS, HIGH);
  SPI.endTransaction();

  if (printed == 0) {
    delay(20);
  }
}
