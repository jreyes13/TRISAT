#include <Arduino.h>
#include <SPI.h>
#include <WiFi.h>
#include <WiFiUdp.h>
#include <string.h>

#if defined(ESP_ARDUINO_VERSION_MAJOR) && (ESP_ARDUINO_VERSION_MAJOR >= 4)
  #include <BLE.h>
  #define TRISAT_BLE_V4 1
#else
  #include <BLEDevice.h>
  #include <BLEServer.h>
  #include <BLEUtils.h>
  #include <BLE2902.h>
  #define TRISAT_BLE_V4 0
#endif

// =========================================================================
// TRISAT ESP32 Hybrid Telemetry Bridge
// NMEA + Galileo E1 I/NAV (OSNMA) + Galileo UBX-RXM-RAWX ($PTRSRAWX)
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
#define GNSS_SPI_SCK   18
#define GNSS_SPI_MISO  19
#define GNSS_SPI_MOSI  23
#define GNSS_SPI_CS    33
#define GNSS_SPI_HZ    2000000

// WiFi Configuration
const char* AP_SSID = "TRISAT-GNSS";
const char* AP_PASS = "trisat4ever";

WiFiUDP udp;
const int UDP_PORT = 9090;
IPAddress broadcastIp(192, 168, 4, 255);

// Unicast UDP clients registered via "TRISAT_PING" (e.g. iPhone/iPad TRISAT app).
// Unicast avoids iOS Wi-Fi power-save broadcast drops and duplicate reception.
static const int MAX_UDP_CLIENTS = 4;
static const unsigned long UDP_CLIENT_TIMEOUT_MS = 15000;

struct UdpClient {
  IPAddress ip;
  unsigned long lastSeenMs;
  bool active;
};

UdpClient udpClients[MAX_UDP_CLIENTS];

// BLE Nordic UART Service (NUS)
#define SERVICE_UUID           "6E400001-B5A3-F393-E0A9-E50E24DCCA9E"
#define CHARACTERISTIC_UUID_RX "6E400002-B5A3-F393-E0A9-E50E24DCCA9E"
#define CHARACTERISTIC_UUID_TX "6E400003-B5A3-F393-E0A9-E50E24DCCA9E"

#if TRISAT_BLE_V4
BLEStream bleSerial;
bool bleIsConnected() {
  return bleSerial.isConnected();
}
void bleSendPaced(const uint8_t* data, size_t len, uint8_t chunkDelayMs) {
  if (!bleSerial.isConnected()) return;
  size_t offset = 0;
  while (offset < len) {
    size_t chunk = min((size_t)20, len - offset);
    bleSerial.write(data + offset, chunk);
    offset += chunk;
    if (chunkDelayMs > 0) delay(chunkDelayMs);
  }
}
#else
BLEServer *pServer = NULL;
BLECharacteristic *pTxCharacteristic = NULL;
bool deviceConnected = false;
bool oldDeviceConnected = false;

class MyServerCallbacks: public BLEServerCallbacks {
    void onConnect(BLEServer* pServer) {
      deviceConnected = true;
      Serial.println("\n[BLE] Client connected (iPhone / iPad / macOS)!");
    };
    void onDisconnect(BLEServer* pServer) {
      deviceConnected = false;
      Serial.println("\n[BLE] Client disconnected.");
    }
};

bool bleIsConnected() {
  return deviceConnected;
}

void bleSendPaced(const uint8_t* data, size_t len, uint8_t chunkDelayMs) {
  if (!deviceConnected || pTxCharacteristic == NULL) return;
  size_t offset = 0;
  while (offset < len) {
    size_t chunk = min((size_t)20, len - offset);
    pTxCharacteristic->setValue((uint8_t*)(data + offset), chunk);
    pTxCharacteristic->notify();
    offset += chunk;
    if (chunkDelayMs > 0) delay(chunkDelayMs);
  }
}
#endif

// Forward declaration for full-duplex SPI byte ingestion
void processGnssByte(uint8_t b);

// =========================================================================
// UDP Unicast Client Registry & Telemetry Sender
// =========================================================================
void registerUdpClient(const IPAddress& remoteIp) {
  unsigned long now = millis();
  int freeSlot = -1;
  int oldestSlot = 0;
  unsigned long oldestAge = 0;

  for (int i = 0; i < MAX_UDP_CLIENTS; i++) {
    if (udpClients[i].active && udpClients[i].ip == remoteIp) {
      udpClients[i].lastSeenMs = now;
      return;
    }
    if (!udpClients[i].active && freeSlot < 0) {
      freeSlot = i;
    } else if (udpClients[i].active) {
      unsigned long age = now - udpClients[i].lastSeenMs;
      if (age >= oldestAge) {
        oldestAge = age;
        oldestSlot = i;
      }
    }
  }

  int slot = (freeSlot >= 0) ? freeSlot : oldestSlot;
  udpClients[slot].ip = remoteIp;
  udpClients[slot].lastSeenMs = now;
  udpClients[slot].active = true;
  Serial.printf("[UDP] Registered unicast client: %s\n", remoteIp.toString().c_str());
}

void pollUdpClients() {
  int packetSize = udp.parsePacket();
  while (packetSize > 0) {
    IPAddress remoteIp = udp.remoteIP();
    char buf[32];
    int toRead = min(packetSize, (int)(sizeof(buf) - 1));
    int n = udp.read((uint8_t*)buf, toRead);
    while (udp.available()) {
      udp.read();
    }
    if (n > 0) {
      buf[n] = '\0';
      if (strncmp(buf, "TRISAT_PING", 11) == 0 && remoteIp != IPAddress(0, 0, 0, 0)) {
        registerUdpClient(remoteIp);
      }
    }
    packetSize = udp.parsePacket();
  }
}

void sendUdpTelemetry(const uint8_t* data, size_t len) {
  unsigned long now = millis();
  int sentUnicast = 0;

  for (int i = 0; i < MAX_UDP_CLIENTS; i++) {
    if (!udpClients[i].active) continue;
    if (now - udpClients[i].lastSeenMs > UDP_CLIENT_TIMEOUT_MS) {
      Serial.printf("[UDP] Expired unicast client: %s\n", udpClients[i].ip.toString().c_str());
      udpClients[i].active = false;
      continue;
    }
    udp.beginPacket(udpClients[i].ip, UDP_PORT);
    udp.write(data, len);
    udp.endPacket();
    sentUnicast++;
  }

  if (sentUnicast == 0) {
    udp.beginPacket(broadcastIp, UDP_PORT);
    udp.write(data, len);
    udp.endPacket();
  }
}

int countActiveUdpClients() {
  unsigned long now = millis();
  int active = 0;
  for (int i = 0; i < MAX_UDP_CLIENTS; i++) {
    if (udpClients[i].active && (now - udpClients[i].lastSeenMs <= UDP_CLIENT_TIMEOUT_MS)) {
      active++;
    }
  }
  return active;
}

// =========================================================================
// u-blox ZED-F9P SPI Transport & Configuration (UBX-CFG-VALSET + CFG-MSG)
// =========================================================================
void sendUbxMessageSpi(uint8_t msgClass, uint8_t msgId, const uint8_t* payload, uint16_t len) {
  uint8_t hdr[6] = {
    0xB5, 0x62,
    msgClass, msgId,
    (uint8_t)(len & 0xFF), (uint8_t)((len >> 8) & 0xFF)
  };
  uint8_t ckA = 0, ckB = 0;
  for (int i = 2; i < 6; i++) {
    ckA += hdr[i];
    ckB += ckA;
  }
  for (uint16_t i = 0; i < len; i++) {
    ckA += payload[i];
    ckB += ckA;
  }
  uint8_t ck[2] = { ckA, ckB };

  SPI.beginTransaction(SPISettings(GNSS_SPI_HZ, MSBFIRST, SPI_MODE0));
  digitalWrite(GNSS_SPI_CS, LOW);
  delayMicroseconds(10);
  for (int i = 0; i < 6; i++) {
    processGnssByte(SPI.transfer(hdr[i]));
  }
  for (uint16_t i = 0; i < len; i++) {
    processGnssByte(SPI.transfer(payload[i]));
  }
  processGnssByte(SPI.transfer(ck[0]));
  processGnssByte(SPI.transfer(ck[1]));
  digitalWrite(GNSS_SPI_CS, HIGH);
  SPI.endTransaction();
}

void configureUbloxSpi() {
  // 1. UBX-CFG-VALSET (RAM layer 0x01): ensure SPI UBX + NMEA out and SFRBX + RAWX on SPI at 1 Hz
  static const uint8_t valsetPayload[] = {
    0x00, 0x01, 0x00, 0x00,             // version=0, layers=RAM(0x01), reserved
    0x01, 0x00, 0x79, 0x10, 0x01,       // CFG-SPIINPROT-UBX = 1
    0x01, 0x00, 0x7A, 0x10, 0x01,       // CFG-SPIOUTPROT-UBX = 1
    0x02, 0x00, 0x7A, 0x10, 0x01,       // CFG-SPIOUTPROT-NMEA = 1
    0x35, 0x02, 0x91, 0x20, 0x01,       // CFG-MSGOUT-UBX_RXM_SFRBX_SPI = 1
    0xA8, 0x02, 0x91, 0x20, 0x01        // CFG-MSGOUT-UBX_RXM_RAWX_SPI  = 1
  };
  sendUbxMessageSpi(0x06, 0x8A, valsetPayload, sizeof(valsetPayload));
  delay(20);

  // 2. 3-byte UBX-CFG-MSG sets the rate on the current port (SPI) in RAM
  static const uint8_t msgs[][2] = {
    { 0xF0, 0x00 }, // NMEA GGA
    { 0xF0, 0x02 }, // NMEA GSA
    { 0xF0, 0x03 }, // NMEA GSV
    { 0xF0, 0x04 }, // NMEA RMC
    { 0xF0, 0x07 }, // NMEA GST
    { 0x02, 0x13 }, // UBX-RXM-SFRBX
    { 0x02, 0x15 }  // UBX-RXM-RAWX
  };
  for (size_t i = 0; i < sizeof(msgs) / sizeof(msgs[0]); i++) {
    uint8_t payload[3] = { msgs[i][0], msgs[i][1], 1 };
    sendUbxMessageSpi(0x06, 0x01, payload, 3);
    delay(10);
  }
  Serial.println("[UBX] Sent SPI CFG-VALSET + CFG-MSG init (NMEA + SFRBX + RAWX at 1 Hz)");
}

// =========================================================================
// UBX Binary Decoder & NMEA Line Framer
//   - UBX-RXM-SFRBX (0x02 0x13): Galileo E1 I/NAV -> $GALINAV (Wi-Fi + BLE paced)
//   - UBX-RXM-RAWX  (0x02 0x15): Galileo pseudoranges -> $PTRSRAWX (Wi-Fi UDP only)
// =========================================================================
enum UbxState {
  UBX_WAIT_SYNC1,
  UBX_WAIT_SYNC2,
  UBX_CLASS,
  UBX_ID,
  UBX_LEN_LSB,
  UBX_LEN_MSB,
  UBX_PAYLOAD,
  UBX_SKIP_PAYLOAD,
  UBX_CK_A,
  UBX_CK_B
};

static const uint16_t UBX_MAX_PAYLOAD = 3072; // Holds multi-GNSS RAWX up to 95 measurements
static const uint8_t MAX_GALILEO_RAWX_MEAS = 22; // 11 dual-freq Galileo SVs -> <= 1454 B UDP (no IP frag)
static const char HEX_CHARS[] = "0123456789ABCDEF";

UbxState ubxState = UBX_WAIT_SYNC1;
uint8_t ubxClass = 0;
uint8_t ubxId = 0;
uint16_t ubxLen = 0;
uint16_t ubxPayloadIdx = 0;
uint8_t ubxPayload[UBX_MAX_PAYLOAD];
uint8_t ubxCkA = 0;
uint8_t ubxCkB = 0;
uint8_t calcCkA = 0;
uint8_t calcCkB = 0;

String nmeaBuffer = "";
bool isNmea = false;

unsigned long spiRxBytes = 0;
unsigned long nmeaSentencesOk = 0;
unsigned long ubxPacketsReceived = 0;
unsigned long galInavForwarded = 0;
unsigned long galRawxForwarded = 0;

bool retriedUbloxConfig = false;
unsigned long lastStatMs = 0;
unsigned long bootMs = 0;
unsigned long lastInavBleMs = 0;

static uint8_t galRawxPayload[16 + 32 * MAX_GALILEO_RAWX_MEAS];
static char rawxSentence[1500];

void handleGalileoSfrbx(uint16_t len, const uint8_t* payload) {
  if (len < 8) return;
  uint8_t gnssId   = payload[0];
  uint8_t svId     = payload[1];
  uint8_t sigId    = payload[2];
  uint8_t numWords = payload[4];

  // Galileo (gnssId == 2) I/NAV pages are 8 words. Forward E1 only (sigId 0 = E1-C, also the
  // reserved value on M8; 1 = E1-B). E5b-I pages (sigId 5) carry no OSNMA, and the $GALINAV
  // sentence has no band field, so forwarding them would make clients treat them as E1-B.
  if (gnssId != 2 || numWords < 8 || (sigId != 0 && sigId != 1)) return;
  if (len < (uint16_t)(8 + numWords * 4)) return;

  int dataBytes = min((int)(numWords * 4), 32);
  const uint8_t* frameBytes = payload + 8;

  // SFRBX words are little-endian. Read MSB first, word 0 holds the even/odd bit (31),
  // the page-type bit (30) and the 6-bit word type (bits 29..24), as in RTKLIB decode_enav.
  uint32_t w0 = (uint32_t)frameBytes[0] |
                ((uint32_t)frameBytes[1] << 8) |
                ((uint32_t)frameBytes[2] << 16) |
                ((uint32_t)frameBytes[3] << 24);
  uint8_t wordType = (w0 >> 24) & 0x3F;

  char hexBuf[65];
  for (int i = 0; i < dataBytes; i++) {
    hexBuf[i * 2]     = HEX_CHARS[frameBytes[i] >> 4];
    hexBuf[i * 2 + 1] = HEX_CHARS[frameBytes[i] & 0x0F];
  }
  hexBuf[dataBytes * 2] = '\0';

  char inavLine[112];
  int pos = snprintf(inavLine, sizeof(inavLine) - 5, "$GALINAV,%u,%u,%s", svId, wordType, hexBuf);
  if (pos <= 0 || pos >= (int)(sizeof(inavLine) - 5)) return;

  uint8_t chk = 0;
  for (int i = 1; i < pos; i++) {
    chk ^= (uint8_t)inavLine[i];
  }
  inavLine[pos++] = '*';
  inavLine[pos++] = HEX_CHARS[chk >> 4];
  inavLine[pos++] = HEX_CHARS[chk & 0x0F];
  inavLine[pos++] = '\n';
  inavLine[pos] = '\0';

  sendUdpTelemetry((const uint8_t*)inavLine, (size_t)pos);
  galInavForwarded++;

  Serial.printf("[GALILEO I/NAV] E%02u (WT %02u): %s\n", svId, wordType, hexBuf);

  // Pacing: Stream at most 1 I/NAV frame every 1200ms to BLE to prevent buffer congestion
  if (bleIsConnected() && (millis() - lastInavBleMs >= 1200)) {
    lastInavBleMs = millis();
    bleSendPaced((const uint8_t*)inavLine, (size_t)pos, 4);
  }
}

void handleGalileoRawx(uint16_t len, const uint8_t* payload) {
  if (len < 16) return;
  uint8_t numMeas = payload[11];
  if (len < (uint16_t)(16 + 32 * (uint16_t)numMeas)) return;

  // Copy 16-byte RAWX header and keep only Galileo measurements (gnssId == 2),
  // matching Windows UbxRawxParser.BuildGalileoRelaySentence ($PTRSRAWX,<hex>*CS).
  memcpy(galRawxPayload, payload, 16);
  uint8_t kept = 0;
  for (uint8_t i = 0; i < numMeas; i++) {
    const uint8_t* m = payload + 16 + (uint16_t)i * 32;
    if (m[20] != 2) continue; // gnssId == 2 is Galileo
    if (kept >= MAX_GALILEO_RAWX_MEAS) break;
    memcpy(galRawxPayload + 16 + (uint16_t)kept * 32, m, 32);
    kept++;
  }
  if (kept == 0) return;

  galRawxPayload[11] = kept;
  size_t outBytes = 16 + (size_t)kept * 32;

  size_t pos = 0;
  memcpy(rawxSentence, "$PTRSRAWX,", 10);
  pos = 10;
  for (size_t i = 0; i < outBytes; i++) {
    rawxSentence[pos++] = HEX_CHARS[galRawxPayload[i] >> 4];
    rawxSentence[pos++] = HEX_CHARS[galRawxPayload[i] & 0x0F];
  }

  uint8_t chk = 0;
  for (size_t i = 1; i < pos; i++) {
    chk ^= (uint8_t)rawxSentence[i];
  }
  rawxSentence[pos++] = '*';
  rawxSentence[pos++] = HEX_CHARS[chk >> 4];
  rawxSentence[pos++] = HEX_CHARS[chk & 0x0F];
  rawxSentence[pos++] = '\n';

  sendUdpTelemetry((const uint8_t*)rawxSentence, pos);
  galRawxForwarded++;

  double rcvTow = 0.0;
  memcpy(&rcvTow, payload, sizeof(double));
  Serial.printf("[GALILEO RAWX] %u/%u meas (TOW %.1fs) -> UDP %u B\n",
                kept, numMeas, rcvTow, (unsigned)pos);
}

void handleUbxPacket(uint8_t mClass, uint8_t mId, uint16_t len, const uint8_t* payload) {
  ubxPacketsReceived++;
  if (mClass == 0x02 && mId == 0x13) {
    handleGalileoSfrbx(len, payload);
  } else if (mClass == 0x02 && mId == 0x15) {
    handleGalileoRawx(len, payload);
  }
}

void processUbxByte(uint8_t b) {
  switch (ubxState) {
    case UBX_WAIT_SYNC1:
      if (b == 0xB5) ubxState = UBX_WAIT_SYNC2;
      break;
    case UBX_WAIT_SYNC2:
      if (b == 0x62) {
        ubxState = UBX_CLASS;
        calcCkA = 0;
        calcCkB = 0;
      } else {
        ubxState = (b == 0xB5) ? UBX_WAIT_SYNC2 : UBX_WAIT_SYNC1;
      }
      break;
    case UBX_CLASS:
      ubxClass = b;
      calcCkA += b; calcCkB += calcCkA;
      ubxState = UBX_ID;
      break;
    case UBX_ID:
      ubxId = b;
      calcCkA += b; calcCkB += calcCkA;
      ubxState = UBX_LEN_LSB;
      break;
    case UBX_LEN_LSB:
      ubxLen = b;
      calcCkA += b; calcCkB += calcCkA;
      ubxState = UBX_LEN_MSB;
      break;
    case UBX_LEN_MSB:
      ubxLen |= ((uint16_t)b << 8);
      calcCkA += b; calcCkB += calcCkA;
      ubxPayloadIdx = 0;
      if (ubxLen == 0) {
        ubxState = UBX_CK_A;
      } else if (ubxLen > UBX_MAX_PAYLOAD) {
        ubxState = UBX_SKIP_PAYLOAD;
      } else {
        ubxState = UBX_PAYLOAD;
      }
      break;
    case UBX_PAYLOAD:
      ubxPayload[ubxPayloadIdx++] = b;
      calcCkA += b; calcCkB += calcCkA;
      if (ubxPayloadIdx >= ubxLen) {
        ubxState = UBX_CK_A;
      }
      break;
    case UBX_SKIP_PAYLOAD:
      ubxPayloadIdx++;
      calcCkA += b; calcCkB += calcCkA;
      if (ubxPayloadIdx >= ubxLen) {
        ubxState = UBX_CK_A;
      }
      break;
    case UBX_CK_A:
      ubxCkA = b;
      ubxState = UBX_CK_B;
      break;
    case UBX_CK_B:
      ubxCkB = b;
      if (ubxLen <= UBX_MAX_PAYLOAD && calcCkA == ubxCkA && calcCkB == ubxCkB) {
        handleUbxPacket(ubxClass, ubxId, ubxLen, ubxPayload);
      }
      ubxState = UBX_WAIT_SYNC1;
      break;
  }
}

void processGnssByte(uint8_t c) {
  // On u-blox SPI, 0xFF is idle padding ONLY when outside a binary UBX frame.
  // Inside a UBX frame, 0xFF is valid binary payload/checksum data and MUST NOT be dropped.
  if (ubxState == UBX_WAIT_SYNC1 && !isNmea && c == 0xFF) {
    return;
  }
  spiRxBytes++;

  // 1. Feed UBX binary decoder
  if (!isNmea) {
    processUbxByte(c);
  }

  // 2. Buffer NMEA sentences when not inside a UBX packet
  if (ubxState == UBX_WAIT_SYNC1) {
    if (c == '$') {
      nmeaBuffer = "$";
      isNmea = true;
    } else if (isNmea) {
      if (c == '\n' || c == '\r') {
        if (nmeaBuffer.length() > 6 && (nmeaBuffer.startsWith("$GP") || nmeaBuffer.startsWith("$GA") || nmeaBuffer.startsWith("$GL") || nmeaBuffer.startsWith("$GB") || nmeaBuffer.startsWith("$GN"))) {
          nmeaSentencesOk++;
          nmeaBuffer += "\n";
          Serial.print(nmeaBuffer);
          sendUdpTelemetry((const uint8_t*)nmeaBuffer.c_str(), nmeaBuffer.length());

          if (bleIsConnected() && (nmeaBuffer.startsWith("$GNGGA") || nmeaBuffer.startsWith("$GPGGA") ||
              nmeaBuffer.startsWith("$GNRMC") || nmeaBuffer.startsWith("$GAGSV") ||
              nmeaBuffer.startsWith("$GPGSV"))) {
            bleSendPaced((const uint8_t*)nmeaBuffer.c_str(), nmeaBuffer.length(), 3);
          }
        }
        nmeaBuffer = "";
        isNmea = false;
      } else if (c >= 0x20 && c <= 0x7E && nmeaBuffer.length() < 120) {
        nmeaBuffer += (char)c;
      } else {
        nmeaBuffer = "";
        isNmea = false;
      }
    }
  }
}

// Drain available SPI bytes from ZED-F9P in short 64-byte bursts so CS is never
// held LOW while Wi-Fi UDP, BLE, or Serial I/O runs. Returns true if data arrived.
bool pollUbloxSpi() {
  bool gotAnyData = false;
  uint8_t chunk[64];

  for (int burst = 0; burst < 16; burst++) {
    bool allIdleFF = true;
    SPI.beginTransaction(SPISettings(GNSS_SPI_HZ, MSBFIRST, SPI_MODE0));
    digitalWrite(GNSS_SPI_CS, LOW);
    delayMicroseconds(5);
    for (size_t i = 0; i < sizeof(chunk); i++) {
      uint8_t b = SPI.transfer(0xFF);
      chunk[i] = b;
      if (b != 0xFF) allIdleFF = false;
    }
    digitalWrite(GNSS_SPI_CS, HIGH);
    SPI.endTransaction();

    if (allIdleFF && ubxState == UBX_WAIT_SYNC1 && !isNmea) {
      break;
    }

    gotAnyData = true;
    for (size_t i = 0; i < sizeof(chunk); i++) {
      processGnssByte(chunk[i]);
    }
  }
  return gotAnyData;
}

// =========================================================================
// Setup
// =========================================================================
void setup() {
  Serial.begin(115200);
  delay(500);
  Serial.println("\n=========================================================");
  Serial.println("  TRISAT ESP32 SPI Bridge (NMEA + I/NAV + Galileo RAWX)  ");
  Serial.println("=========================================================");

  memset(udpClients, 0, sizeof(udpClients));

  // 1. Initialize hardware SPI towards ZED-F9P (SCK=18, MISO=19, MOSI=23, CS=33)
  pinMode(GNSS_SPI_CS, OUTPUT);
  digitalWrite(GNSS_SPI_CS, HIGH);
  SPI.begin(GNSS_SPI_SCK, GNSS_SPI_MISO, GNSS_SPI_MOSI, GNSS_SPI_CS);
  delay(200);
  configureUbloxSpi();

  // 2. Initialize WiFi Access Point
  WiFi.mode(WIFI_AP);
  WiFi.softAP(AP_SSID, AP_PASS);
  udp.begin(UDP_PORT);
  Serial.printf("[+] WiFi AP '%s' active, UDP streaming on :%d (unicast via TRISAT_PING + broadcast fallback)\n",
                AP_SSID, UDP_PORT);

  // 3. Initialize BLE (Nordic UART Service)
#if TRISAT_BLE_V4
  bleSerial.onConnect([](const BLEConnInfo &connInfo) {
    (void)connInfo;
    Serial.println("\n[BLE] Client connected (iPhone / iPad / macOS)!");
  });
  bleSerial.onDisconnect([](const BLEConnInfo &connInfo, uint8_t reason) {
    (void)connInfo;
    (void)reason;
    Serial.println("\n[BLE] Client disconnected.");
  });
  BTStatus bleStatus = bleSerial.begin("TRISAT-GNSS-BLE");
  if (!bleStatus) {
    Serial.printf("[!] BLE init failed: %s (Wi-Fi UDP still active)\n", bleStatus.toString());
  } else {
    Serial.println("[+] BLE Advertising active as: TRISAT-GNSS-BLE");
  }
#else
  BLEDevice::init("TRISAT-GNSS-BLE");
  pServer = BLEDevice::createServer();
  pServer->setCallbacks(new MyServerCallbacks());

  BLEService *pService = pServer->createService(SERVICE_UUID);
  pTxCharacteristic = pService->createCharacteristic(
                        CHARACTERISTIC_UUID_TX,
                        BLECharacteristic::PROPERTY_NOTIFY
                      );
  pTxCharacteristic->addDescriptor(new BLE2902());

  BLECharacteristic *pRxCharacteristic = pService->createCharacteristic(
                        CHARACTERISTIC_UUID_RX,
                        BLECharacteristic::PROPERTY_WRITE
                      );
  (void)pRxCharacteristic;

  pService->start();
  BLEAdvertising *pAdvertising = BLEDevice::getAdvertising();
  pAdvertising->addServiceUUID(SERVICE_UUID);
  pAdvertising->setScanResponse(true);
  pAdvertising->setMinPreferred(0x06);
  pAdvertising->setMinPreferred(0x12);
  BLEDevice::startAdvertising();
  Serial.println("[+] BLE Advertising active as: TRISAT-GNSS-BLE");
#endif

  Serial.println("[+] System ready (SPI @ 2 MHz). Streaming NMEA + Galileo I/NAV + Galileo RAWX...\n");

  bootMs = millis();
  lastStatMs = bootMs;
}

// =========================================================================
// Main Loop
// =========================================================================
void loop() {
  unsigned long now = millis();

  // Check for incoming TRISAT_PING UDP discovery packets from iPhone/iPad
  pollUdpClients();

  // Periodic serial diagnostic heartbeat every 5 seconds
  if (now - lastStatMs >= 5000) {
    lastStatMs = now;
    Serial.printf("[STAT] SPI rx=%lu B | NMEA=%lu UBX=%lu (I/NAV=%lu RAWX=%lu) | UDP_clients=%d BLE=%d\n",
                  spiRxBytes,
                  nmeaSentencesOk,
                  ubxPacketsReceived,
                  galInavForwarded,
                  galRawxForwarded,
                  countActiveUdpClients(),
                  bleIsConnected() ? 1 : 0);
  }

  // If no UBX arrived after 5 s, resend SPI CFG-VALSET + CFG-MSG once
  if (!retriedUbloxConfig && ubxPacketsReceived == 0 && (now - bootMs > 5000)) {
    retriedUbloxConfig = true;
    configureUbloxSpi();
  }

  // Drain ZED-F9P SPI output buffer; pause briefly when idle so WiFi/BLE tasks stay responsive
  if (!pollUbloxSpi()) {
    delay(5);
  }

  // Handle BLE reconnection (Arduino-ESP32 2.x/3.x; BLEStream auto-advertises on 4.x)
#if !TRISAT_BLE_V4
  if (!deviceConnected && oldDeviceConnected) {
    delay(500);
    pServer->startAdvertising();
    Serial.println("\n[BLE] Restarting advertising...");
    oldDeviceConnected = deviceConnected;
  }
  if (deviceConnected && !oldDeviceConnected) {
    oldDeviceConnected = deviceConnected;
  }
#endif
}
