#pragma once

namespace xa::zygisk {
// Exported and marked used so stripping / LTO / section GC cannot remove the marker read by installers.
__attribute__((used, visibility("default"))) extern const char injector_identity[];
}
