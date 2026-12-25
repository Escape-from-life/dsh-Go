#ifndef RUNNER_WINDOWS_CAPTURE_IMAGE_H_
#define RUNNER_WINDOWS_CAPTURE_IMAGE_H_

#include <windows.h>

#include <cstdint>
#include <vector>

namespace desktop_capture {

struct CapturedFrame {
  int width = 0;
  int height = 0;
  // Top-down, opaque 32-bit BGRA pixels.
  std::vector<uint8_t> bgra;
};

// Cuts [region] (half-open, in pixels relative to the frame) out of [source].
bool CropBgra(const CapturedFrame& source, const RECT& region,
              CapturedFrame* out);

}  // namespace desktop_capture

#endif  // RUNNER_WINDOWS_CAPTURE_IMAGE_H_
