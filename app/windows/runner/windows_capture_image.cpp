#include "windows_capture_image.h"

#include <cstring>

namespace desktop_capture {

bool CropBgra(const CapturedFrame& source, const RECT& region,
              CapturedFrame* out) {
  if (out == nullptr || source.width <= 0 || source.height <= 0) {
    return false;
  }
  const size_t expected =
      static_cast<size_t>(source.width) * static_cast<size_t>(source.height) * 4;
  if (source.bgra.size() != expected) return false;
  if (region.left < 0 || region.top < 0 || region.right > source.width ||
      region.bottom > source.height || region.right <= region.left ||
      region.bottom <= region.top) {
    return false;
  }
  const int width = static_cast<int>(region.right - region.left);
  const int height = static_cast<int>(region.bottom - region.top);
  out->width = width;
  out->height = height;
  out->bgra.resize(static_cast<size_t>(width) * static_cast<size_t>(height) * 4);
  const size_t source_stride = static_cast<size_t>(source.width) * 4;
  const size_t copy_bytes = static_cast<size_t>(width) * 4;
  for (int row = 0; row < height; ++row) {
    const uint8_t* src =
        source.bgra.data() +
        static_cast<size_t>(region.top + row) * source_stride +
        static_cast<size_t>(region.left) * 4;
    uint8_t* dst =
        out->bgra.data() + static_cast<size_t>(row) * copy_bytes;
    std::memcpy(dst, src, copy_bytes);
  }
  return true;
}

}  // namespace desktop_capture
