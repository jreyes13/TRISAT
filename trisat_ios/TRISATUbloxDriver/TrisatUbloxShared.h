//
//  TrisatUbloxShared.h
//  Constants and the shared ring-buffer layout used by the TRISATUbloxDriver DriverKit extension
//  and by the TRISAT app (IpadUsbGnssManager.swift). Plain C so both sides can include it.
//

#ifndef TrisatUbloxShared_h
#define TrisatUbloxShared_h

#include <stdint.h>

/// IOUserClass of the driver service; the app finds it with IOServiceNameMatching.
#define TRISAT_UBLOX_SERVICE_NAME "TRISATUbloxDriver"

/// u-blox AG USB vendor ID (0x1546).
#define TRISAT_UBLOX_VENDOR_ID 0x1546

/// ExternalMethod selectors.
enum {
    /// Structure input: raw bytes (at most TRISAT_UBLOX_MAX_WRITE) sent to the bulk OUT endpoint.
    kTrisatUbloxMethodWrite = 0,
    /// Scalar output: [0] bytes received, [1] completed reads, [2] read errors, [3] idProduct.
    kTrisatUbloxMethodStatus = 1,
    kTrisatUbloxMethodCount = 2
};

/// CopyClientMemoryForType type of the receive ring (mapped read-only into the app).
enum { kTrisatUbloxMemoryRing = 0 };

#define TRISAT_UBLOX_MAX_WRITE 4096u
#define TRISAT_UBLOX_RING_CAPACITY (256u * 1024u)
#define TRISAT_UBLOX_RING_MAGIC 0x54524955u /* "TRIU" */
#define TRISAT_UBLOX_RING_HEADER_SIZE 64u

/// Header at the start of the shared memory; TRISAT_UBLOX_RING_CAPACITY data bytes follow it.
/// The driver is the only writer: it copies each USB read to data[writeCount % capacity] and then
/// publishes the new writeCount with a release store. The app keeps its own read count; if it falls
/// more than `capacity` bytes behind, the oldest bytes were overwritten and it resynchronises.
typedef struct {
    uint64_t writeCount;
    uint32_t capacity;
    uint32_t magic;
    uint64_t completedReads;
    uint64_t readErrors;
    uint32_t idVendor;
    uint32_t idProduct;
    uint8_t reserved[24];
} TrisatUbloxRingHeader;

/// Acquire load of the ring's writeCount: data bytes read after it are at least as new as the count.
static inline uint64_t TrisatUbloxLoadWriteCount(const void *ringBase) {
    return __atomic_load_n(&((const TrisatUbloxRingHeader *)ringBase)->writeCount, __ATOMIC_ACQUIRE);
}

#endif /* TrisatUbloxShared_h */
