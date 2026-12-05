ifeq ($(TARGET_IS_OSX),y)

TARGET_LDLIBS += -framework AppKit -framework CoreServices

# WORKAROUND: Apple's "AssertMacros.h" header (at least in SDK 10.12) declares a
# check() method, which conflicts with our code (and boost).
# Defining __ASSERT_MACROS_DEFINE_VERSIONS_WITHOUT_UNDERSCORES=0 avoids this
# problem.
TARGET_CPPFLAGS += -D__ASSERT_MACROS_DEFINE_VERSIONS_WITHOUT_UNDERSCORES=0

# The macOS app bundle (XCSoar.app, .dmg) is gone: Buteo builds only the
# core (DECISIONS D51).

endif
