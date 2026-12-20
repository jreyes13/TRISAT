//
//  TRISATUbloxUserClient.cpp
//  Connection between the TRISAT app and TRISATUbloxDriver: maps the receive ring read-only and
//  forwards UBX configuration writes to the receiver.
//

#include <os/log.h>

#include <DriverKit/IOLib.h>
#include <DriverKit/IOBufferMemoryDescriptor.h>
#include <DriverKit/OSData.h>

#include "TRISATUbloxUserClient.h"
#include "TRISATUbloxDriver.h"
#include "TrisatUbloxShared.h"

struct TRISATUbloxUserClient_IVars {
    TRISATUbloxDriver * driver;
    bool streaming;
};

bool TRISATUbloxUserClient::init()
{
    if (!super::init()) {
        return false;
    }
    ivars = IONewZero(TRISATUbloxUserClient_IVars, 1);
    return ivars != nullptr;
}

void TRISATUbloxUserClient::free()
{
    if (ivars != nullptr) {
        OSSafeReleaseNULL(ivars->driver);
    }
    IOSafeDeleteNULL(ivars, TRISATUbloxUserClient_IVars, 1);
    super::free();
}

kern_return_t IMPL(TRISATUbloxUserClient, Start)
{
    kern_return_t ret = Start(provider, SUPERDISPATCH);
    if (ret != kIOReturnSuccess) {
        return ret;
    }
    ivars->driver = OSDynamicCast(TRISATUbloxDriver, provider);
    if (ivars->driver == nullptr) {
        Stop(provider, SUPERDISPATCH);
        return kIOReturnNoDevice;
    }
    ivars->driver->retain();
    return kIOReturnSuccess;
}

kern_return_t IMPL(TRISATUbloxUserClient, Stop)
{
    // The app closed the connection (or was terminated): stop reading on its behalf.
    if (ivars->streaming && ivars->driver != nullptr) {
        ivars->streaming = false;
        ivars->driver->ChangeStreamingClients(-1);
    }
    return Stop(provider, SUPERDISPATCH);
}

kern_return_t TRISATUbloxUserClient::ExternalMethod(uint64_t selector,
                                                    IOUserClientMethodArguments * arguments,
                                                    const IOUserClientMethodDispatch * dispatch,
                                                    OSObject * target,
                                                    void * reference)
{
    if (ivars->driver == nullptr || arguments == nullptr) {
        return kIOReturnNotReady;
    }
    ivars->driver->NoteMethod(static_cast<uint32_t>(selector),
                              (arguments->scalarOutput != nullptr ? 0x10000u : 0u) |
                              (arguments->scalarOutputCount & 0xFFFFu));
    switch (selector) {
        case kTrisatUbloxMethodWrite: {
            // Only small inline structures (<= 4096 bytes); large descriptors are refused.
            OSData * input = arguments->structureInput;
            if (input == nullptr || input->getLength() == 0 || input->getLength() > TRISAT_UBLOX_MAX_WRITE) {
                return kIOReturnBadArgument;
            }
            return ivars->driver->WriteBytes(static_cast<const uint8_t *>(input->getBytesNoCopy()),
                                             static_cast<uint32_t>(input->getLength()));
        }
        case kTrisatUbloxMethodStatus: {
            if (arguments->scalarOutput == nullptr || arguments->scalarOutputCount < 4) {
                return kIOReturnBadArgument;
            }
            ivars->driver->GetStatus(arguments->scalarOutput);
            arguments->scalarOutputCount = 4;
            return kIOReturnSuccess;
        }
        case kTrisatUbloxMethodSetStreaming: {
            if (arguments->scalarInput == nullptr || arguments->scalarInputCount < 1) {
                return kIOReturnBadArgument;
            }
            bool want = arguments->scalarInput[0] != 0;
            if (want != ivars->streaming) {
                ivars->streaming = want;
                ivars->driver->ChangeStreamingClients(want ? 1 : -1);
            }
            return kIOReturnSuccess;
        }
        default:
            return kIOReturnUnsupported;
    }
}

kern_return_t IMPL(TRISATUbloxUserClient, CopyClientMemoryForType)
{
    if (type != kTrisatUbloxMemoryRing || ivars->driver == nullptr) {
        return kIOReturnBadArgument;
    }
    IOBufferMemoryDescriptor * ring = nullptr;
    kern_return_t ret = ivars->driver->CopyRingBuffer(&ring);
    if (ret != kIOReturnSuccess) {
        return ret;
    }
    *options = kIOUserClientMemoryReadOnly;
    *memory = ring; // the caller takes this retain
    return kIOReturnSuccess;
}
