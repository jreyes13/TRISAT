//
//  TRISATUbloxDriver.cpp
//  DriverKit driver for the CDC-ACM data interface of u-blox GNSS receivers on M-series iPads.
//
//  The receiver's byte stream (NMEA + UBX) is read from the bulk IN endpoint with a re-armed AsyncIO
//  and copied into a ring buffer that the TRISAT app maps read-only. Framing and all GNSS decoding
//  happen in the app (SerialStreamFramer); the driver only moves bytes.
//
//  Battery: reads run only while a connected app asks for data (kTrisatUbloxMethodSetStreaming), so the
//  driver is idle while TRISAT is closed or in the background. After a read error the next read waits
//  10 ms, doubling up to 1 s while the errors continue, instead of retrying at once in a tight loop.
//

#include <os/log.h>
#include <string.h>

#include <time.h>

#include <DriverKit/IOLib.h>
#include <DriverKit/IODispatchQueue.h>
#include <DriverKit/IOTimerDispatchSource.h>
#include <DriverKit/IOUserClient.h>
#include <DriverKit/OSData.h>
#include <USBDriverKit/AppleUSBDescriptorParsing.h>
#include <USBDriverKit/IOUSBHostDevice.h>
#include <USBDriverKit/IOUSBHostFamilyDefinitions.h>
#include <USBDriverKit/USBDriverKitDefs.h>

#include "TRISATUbloxDriver.h"
#include "TrisatUbloxShared.h"

#define LOG_PREFIX "TRISATUbloxDriver: "

static const uint32_t kReadBufferSize = 4096;
static const uint32_t kWriteTimeoutMs = 2000;
static const uint64_t kRetryFirstDelayNs = 10ull * 1000 * 1000;
static const uint64_t kRetryMaxDelayNs = 1000ull * 1000 * 1000;

struct TRISATUbloxDriver_IVars {
    IOUSBHostInterface * interface;
    IOUSBHostPipe * inPipe;
    IOUSBHostPipe * outPipe;
    IOBufferMemoryDescriptor * readBuffer;
    uint8_t * readBytes;
    OSAction * readAction;
    IOBufferMemoryDescriptor * ring;
    TrisatUbloxRingHeader * ringHeader;
    uint8_t * ringData;
    uint32_t idProduct;
    bool stopping;
    // Read scheduling; touched only on the driver's default queue.
    IODispatchQueue * queue;
    IOTimerDispatchSource * retryTimer;
    OSAction * retryAction;
    int32_t streamingClients;
    bool readPending;
    uint32_t consecutiveErrors;
};

bool TRISATUbloxDriver::init()
{
    if (!super::init()) {
        return false;
    }
    ivars = IONewZero(TRISATUbloxDriver_IVars, 1);
    return ivars != nullptr;
}

void TRISATUbloxDriver::free()
{
    if (ivars != nullptr) {
        OSSafeReleaseNULL(ivars->readAction);
        OSSafeReleaseNULL(ivars->retryAction);
        OSSafeReleaseNULL(ivars->retryTimer);
        OSSafeReleaseNULL(ivars->queue);
        OSSafeReleaseNULL(ivars->readBuffer);
        OSSafeReleaseNULL(ivars->ring);
        OSSafeReleaseNULL(ivars->inPipe);
        OSSafeReleaseNULL(ivars->outPipe);
        OSSafeReleaseNULL(ivars->interface);
    }
    IOSafeDeleteNULL(ivars, TRISATUbloxDriver_IVars, 1);
    super::free();
}

kern_return_t IMPL(TRISATUbloxDriver, Start)
{
    kern_return_t ret = Start(provider, SUPERDISPATCH);
    if (ret != kIOReturnSuccess) {
        os_log(OS_LOG_DEFAULT, LOG_PREFIX "super Start failed 0x%x", ret);
        return ret;
    }

    ivars->interface = OSDynamicCast(IOUSBHostInterface, provider);
    if (ivars->interface == nullptr) {
        Stop(provider, SUPERDISPATCH);
        return kIOReturnNoDevice;
    }
    ivars->interface->retain();

    // Accept only u-blox devices: the generic CDC-data personality matches any vendor.
    uint16_t idVendor = 0;
    IOUSBHostDevice * device = nullptr;
    if (ivars->interface->CopyDevice(&device) == kIOReturnSuccess && device != nullptr) {
        const IOUSBDeviceDescriptor * dd = device->CopyDeviceDescriptor();
        if (dd != nullptr) {
            idVendor = dd->idVendor;
            ivars->idProduct = dd->idProduct;
            IOUSBHostFreeDescriptor(dd);
        }
        device->release();
    }
    if (idVendor != TRISAT_UBLOX_VENDOR_ID) {
        os_log(OS_LOG_DEFAULT, LOG_PREFIX "not a u-blox device (VID 0x%04x), declining", idVendor);
        Stop(provider, SUPERDISPATCH);
        return kIOReturnUnsupported;
    }

    ret = ivars->interface->Open(this, 0, nullptr);
    if (ret != kIOReturnSuccess) {
        os_log(OS_LOG_DEFAULT, LOG_PREFIX "interface Open failed 0x%x", ret);
        Stop(provider, SUPERDISPATCH);
        return ret;
    }

    // Find the bulk IN and bulk OUT endpoints of this (CDC data) interface.
    const IOUSBConfigurationDescriptor * config = ivars->interface->CopyConfigurationDescriptor();
    uint8_t inAddress = 0;
    uint8_t outAddress = 0;
    uint8_t interfaceNumber = 0;
    if (config != nullptr) {
        const IOUSBInterfaceDescriptor * intf = ivars->interface->GetInterfaceDescriptor(config);
        if (intf != nullptr) {
            interfaceNumber = intf->bInterfaceNumber;
            const IOUSBEndpointDescriptor * ep = nullptr;
            while ((ep = IOUSBGetNextEndpointDescriptor(config, intf, reinterpret_cast<const IOUSBDescriptorHeader *>(ep))) != nullptr) {
                if (IOUSBGetEndpointType(ep) != kIOUSBEndpointTypeBulk) {
                    continue;
                }
                if (IOUSBGetEndpointDirection(ep) == kIOUSBEndpointDirectionIn) {
                    if (inAddress == 0) inAddress = IOUSBGetEndpointAddress(ep);
                } else if (outAddress == 0) {
                    outAddress = IOUSBGetEndpointAddress(ep);
                }
            }
        }
        IOUSBHostFreeDescriptor(config);
    }
    if (inAddress == 0) {
        os_log(OS_LOG_DEFAULT, LOG_PREFIX "no bulk IN endpoint on interface %u", interfaceNumber);
        ivars->interface->Close(this, 0);
        Stop(provider, SUPERDISPATCH);
        return kIOReturnUnsupported;
    }

    ret = ivars->interface->CopyPipe(inAddress, &ivars->inPipe);
    if (ret == kIOReturnSuccess && outAddress != 0) {
        if (ivars->interface->CopyPipe(outAddress, &ivars->outPipe) != kIOReturnSuccess) {
            ivars->outPipe = nullptr; // read-only operation is still useful
        }
    }
    if (ret == kIOReturnSuccess) {
        ret = ivars->interface->CreateIOBuffer(kIOMemoryDirectionIn, kReadBufferSize, &ivars->readBuffer);
    }
    if (ret == kIOReturnSuccess) {
        IOAddressSegment segment = {};
        ret = ivars->readBuffer->GetAddressRange(&segment);
        ivars->readBytes = reinterpret_cast<uint8_t *>(segment.address);
    }
    if (ret == kIOReturnSuccess) {
        const uint64_t ringSize = TRISAT_UBLOX_RING_HEADER_SIZE + TRISAT_UBLOX_RING_CAPACITY;
        ret = IOBufferMemoryDescriptor::Create(kIOMemoryDirectionInOut, ringSize, 0, &ivars->ring);
        if (ret == kIOReturnSuccess) {
            ivars->ring->SetLength(ringSize);
            IOAddressSegment segment = {};
            ret = ivars->ring->GetAddressRange(&segment);
            if (ret == kIOReturnSuccess) {
                uint8_t * base = reinterpret_cast<uint8_t *>(segment.address);
                memset(base, 0, ringSize);
                ivars->ringHeader = reinterpret_cast<TrisatUbloxRingHeader *>(base);
                ivars->ringData = base + TRISAT_UBLOX_RING_HEADER_SIZE;
                ivars->ringHeader->capacity = TRISAT_UBLOX_RING_CAPACITY;
                ivars->ringHeader->magic = TRISAT_UBLOX_RING_MAGIC;
                ivars->ringHeader->idVendor = idVendor;
                ivars->ringHeader->idProduct = ivars->idProduct;
                ivars->ringHeader->inEndpoint = inAddress;
                ivars->ringHeader->outEndpoint = outAddress;
                ivars->ringHeader->interfaceNumber = interfaceNumber;
            }
        }
    }
    if (ret == kIOReturnSuccess) {
        ret = CreateActionReadComplete(0, &ivars->readAction);
    }
    if (ret == kIOReturnSuccess) {
        ret = CopyDispatchQueue(kIOServiceDefaultQueueName, &ivars->queue);
    }
    if (ret == kIOReturnSuccess) {
        ret = IOTimerDispatchSource::Create(ivars->queue, &ivars->retryTimer);
    }
    if (ret == kIOReturnSuccess) {
        ret = CreateActionRetryTimerOccurred(0, &ivars->retryAction);
    }
    if (ret == kIOReturnSuccess) {
        ret = ivars->retryTimer->SetHandler(ivars->retryAction);
    }
    if (ret != kIOReturnSuccess) {
        os_log(OS_LOG_DEFAULT, LOG_PREFIX "setup failed 0x%x", ret);
        ivars->interface->Close(this, 0);
        Stop(provider, SUPERDISPATCH);
        return ret;
    }

    // CDC SET_CONTROL_LINE_STATE (DTR + RTS) on the communication interface, which normally precedes
    // the data interface. u-blox receivers stream without it, so a failure is only logged.
    if (interfaceNumber > 0) {
        uint16_t transferred = 0;
        kern_return_t lineRet = ivars->interface->DeviceRequest(0x21, 0x22, 0x0003, interfaceNumber - 1, 0,
                                                                 nullptr, &transferred, 1000);
        if (ivars->ringHeader != nullptr) {
            ivars->ringHeader->lineStateStatus = static_cast<uint32_t>(lineRet);
        }
        if (lineRet != kIOReturnSuccess) {
            os_log(OS_LOG_DEFAULT, LOG_PREFIX "SET_CONTROL_LINE_STATE not accepted (0x%x); continuing", lineRet);
        }
    }

    // No read yet: the first one starts when the app asks for data (ChangeStreamingClients).

    os_log(OS_LOG_DEFAULT, LOG_PREFIX "started on u-blox PID 0x%04x, IN 0x%02x, OUT 0x%02x",
           ivars->idProduct, inAddress, outAddress);
    RegisterService();
    return kIOReturnSuccess;
}

kern_return_t IMPL(TRISATUbloxDriver, Stop)
{
    ivars->stopping = true;
    if (ivars->retryTimer != nullptr) {
        ivars->retryTimer->Cancel(^{});
    }
    if (ivars->inPipe != nullptr) {
        ivars->inPipe->Abort(0, kIOReturnAborted, this);
    }
    if (ivars->outPipe != nullptr) {
        ivars->outPipe->Abort(0, kIOReturnAborted, this);
    }
    if (ivars->interface != nullptr) {
        ivars->interface->Close(this, 0);
    }
    os_log(OS_LOG_DEFAULT, LOG_PREFIX "stopped");
    return Stop(provider, SUPERDISPATCH);
}

void IMPL(TRISATUbloxDriver, ReadComplete)
{
    ivars->readPending = false;
    TrisatUbloxRingHeader * header = ivars->ringHeader;
    if (header != nullptr) {
        header->lastReadStatus = static_cast<uint32_t>(status);
    }
    if (status == kIOReturnSuccess && actualByteCount > 0 && header != nullptr) {
        uint64_t write = header->writeCount;
        const uint32_t capacity = TRISAT_UBLOX_RING_CAPACITY;
        uint32_t offset = static_cast<uint32_t>(write % capacity);
        uint32_t first = actualByteCount;
        if (first > capacity - offset) {
            first = capacity - offset;
        }
        memcpy(ivars->ringData + offset, ivars->readBytes, first);
        if (first < actualByteCount) {
            memcpy(ivars->ringData, ivars->readBytes + first, actualByteCount - first);
        }
        header->completedReads += 1;
        __atomic_store_n(&header->writeCount, write + actualByteCount, __ATOMIC_RELEASE);
    } else if (status != kIOReturnSuccess && status != kIOReturnAborted && header != nullptr) {
        header->readErrors += 1;
    }

    if (ivars->stopping || status == kIOReturnNotAttached || status == kIOReturnNoDevice || status == kIOReturnOffline) {
        return;
    }
    if (ivars->streamingClients <= 0) {
        return; // paused: the app is closed or in the background
    }
    if (status == kIOReturnSuccess || status == kIOReturnAborted) {
        // Aborted: the app paused and resumed before this completion arrived; read again.
        ivars->consecutiveErrors = 0;
        ArmRead();
        return;
    }
    if (status == kUSBHostReturnPipeStalled) {
        ivars->inPipe->ClearStall(true);
    }
    ScheduleRetry();
}

void TRISATUbloxDriver::ArmRead()
{
    if (ivars->stopping || ivars->readPending || ivars->streamingClients <= 0 || ivars->inPipe == nullptr) {
        return;
    }
    kern_return_t ret = ivars->inPipe->AsyncIO(ivars->readBuffer, kReadBufferSize, ivars->readAction, 0);
    if (ret == kIOReturnSuccess) {
        ivars->readPending = true;
        return;
    }
    os_log(OS_LOG_DEFAULT, LOG_PREFIX "AsyncIO failed 0x%x", ret);
    if (ivars->ringHeader != nullptr) {
        ivars->ringHeader->lastReadStatus = static_cast<uint32_t>(ret);
        ivars->ringHeader->readErrors += 1;
    }
    ScheduleRetry();
}

void TRISATUbloxDriver::ScheduleRetry()
{
    if (ivars->retryTimer == nullptr) {
        return; // never retry in a tight loop
    }
    uint32_t shift = ivars->consecutiveErrors < 7 ? ivars->consecutiveErrors : 7;
    uint64_t delay = kRetryFirstDelayNs << shift;
    if (delay > kRetryMaxDelayNs) {
        delay = kRetryMaxDelayNs;
    }
    ivars->consecutiveErrors += 1;
    uint64_t now = clock_gettime_nsec_np(CLOCK_UPTIME_RAW);
    ivars->retryTimer->WakeAtTime(kIOTimerClockUptimeRaw, now + delay, delay / 4);
}

void IMPL(TRISATUbloxDriver, RetryTimerOccurred)
{
    ArmRead();
}

void TRISATUbloxDriver::ChangeStreamingClients(int32_t delta)
{
    if (ivars->queue == nullptr) {
        return;
    }
    // User-client calls arrive on the user client's queue; reads are scheduled only on the driver's queue.
    ivars->queue->DispatchSync(^{
        ivars->streamingClients += delta;
        if (ivars->streamingClients < 0) {
            ivars->streamingClients = 0;
        }
        bool streaming = ivars->streamingClients > 0;
        if (ivars->ringHeader != nullptr) {
            ivars->ringHeader->streaming = streaming ? 1 : 0;
        }
        if (streaming) {
            ivars->consecutiveErrors = 0;
            ArmRead();
        } else if (ivars->readPending && ivars->inPipe != nullptr && !ivars->stopping) {
            ivars->inPipe->Abort(0, kIOReturnAborted, this);
        }
    });
}

kern_return_t IMPL(TRISATUbloxDriver, NewUserClient)
{
    IOService * client = nullptr;
    kern_return_t ret = Create(this, "UserClientProperties", &client);
    if (ret != kIOReturnSuccess) {
        os_log(OS_LOG_DEFAULT, LOG_PREFIX "user client Create failed 0x%x", ret);
        return ret;
    }
    *userClient = OSDynamicCast(IOUserClient, client);
    if (*userClient == nullptr) {
        client->release();
        return kIOReturnError;
    }
    return kIOReturnSuccess;
}

kern_return_t TRISATUbloxDriver::CopyRingBuffer(IOBufferMemoryDescriptor ** ring)
{
    if (ring == nullptr || ivars->ring == nullptr) {
        return kIOReturnNotReady;
    }
    ivars->ring->retain();
    *ring = ivars->ring;
    return kIOReturnSuccess;
}

kern_return_t TRISATUbloxDriver::WriteBytes(const uint8_t * bytes, uint32_t length)
{
    if (ivars->outPipe == nullptr || ivars->stopping) {
        return kIOReturnNotReady;
    }
    if (bytes == nullptr || length == 0 || length > TRISAT_UBLOX_MAX_WRITE) {
        return kIOReturnBadArgument;
    }
    IOBufferMemoryDescriptor * buffer = nullptr;
    kern_return_t ret = ivars->interface->CreateIOBuffer(kIOMemoryDirectionInOut, length, &buffer); // Out-only buffers are mapped read-only here
    if (ret != kIOReturnSuccess) {
        return ret;
    }
    IOAddressSegment segment = {};
    ret = buffer->GetAddressRange(&segment);
    if (ret == kIOReturnSuccess) {
        memcpy(reinterpret_cast<void *>(segment.address), bytes, length);
        buffer->SetLength(length);
        uint32_t transferred = 0;
        ret = ivars->outPipe->IO(buffer, length, &transferred, kWriteTimeoutMs);
        if (ret == kIOReturnSuccess && transferred != length) {
            ret = kIOReturnUnderrun;
        }
    }
    buffer->release();
    if (ivars->ringHeader != nullptr) {
        ivars->ringHeader->lastWriteStatus = static_cast<uint32_t>(ret);
    }
    if (ret != kIOReturnSuccess) {
        os_log(OS_LOG_DEFAULT, LOG_PREFIX "bulk OUT write of %u bytes failed 0x%x", length, ret);
    }
    return ret;
}

void TRISATUbloxDriver::NoteMethod(uint32_t selector, uint32_t info)
{
    if (ivars->ringHeader != nullptr) {
        ivars->ringHeader->lastMethodSelector = selector;
        ivars->ringHeader->lastMethodInfo = info;
    }
}

void TRISATUbloxDriver::GetStatus(uint64_t * status4)
{
    TrisatUbloxRingHeader * header = ivars->ringHeader;
    status4[0] = header ? __atomic_load_n(&header->writeCount, __ATOMIC_ACQUIRE) : 0;
    status4[1] = header ? header->completedReads : 0;
    status4[2] = header ? header->readErrors : 0;
    status4[3] = ivars->idProduct;
}
