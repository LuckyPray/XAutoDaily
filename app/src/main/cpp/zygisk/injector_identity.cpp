#include "zygisk/injector_identity.h"

#ifndef XA_INJECTOR_COMPAT_ID
#error "Build the injector through CMake to generate its implementation identity"
#endif

namespace xa::zygisk {
__attribute__((used, visibility("default")))
const char injector_identity[] = "XA_INJECTOR_ID_V1=" XA_INJECTOR_COMPAT_ID;
}
