//
//  TRISAT-Bridging-Header.h
//  IOKit has no Swift module in the iOS SDK, so IpadUsbGnssManager.swift reaches IOKitLib through
//  this header, together with the constants shared with the TRISATUbloxDriver DriverKit extension.
//

#include <IOKit/IOKitLib.h>
#include "../TRISATUbloxDriver/TrisatUbloxShared.h"
