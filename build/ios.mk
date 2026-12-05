ifeq ($(TARGET_IS_IOS),y)

TARGET_LDLIBS += -framework UIKit

# the task QR code scanner in Apple/QRScanner.cpp reads camera frames:
# CMSampleBuffer* lives in CoreMedia, CVPixelBuffer* in CoreVideo
TARGET_LDLIBS += -framework CoreMedia
TARGET_LDLIBS += -framework CoreVideo

# The iOS app bundle (XCSoar.app, .ipa) is gone: Buteo builds only the
# core for iOS (mobile/docs/PLAN.md M8).

endif
