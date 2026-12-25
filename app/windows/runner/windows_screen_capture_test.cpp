// Standalone unit test for region cropping and the crop -> opaque PNG path.
// Never opens the selection overlay or reads the host desktop.
//
// Compile & run (x64 Native Tools / vcvars64.bat):
//   cl /std:c++17 /W4 /WX /wd4100 /EHsc /utf-8 /DUNICODE /D_UNICODE /DNOMINMAX
//      /D_HAS_EXCEPTIONS=0 windows_capture_image.cpp windows_clipboard.cpp
//      windows_screen_capture_test.cpp shell32.lib ole32.lib user32.lib
//      gdi32.lib windowscodecs.lib /Fe:windows_screen_capture_test.exe
//   .\windows_screen_capture_test.exe

#include "windows_capture_image.h"
#include "windows_clipboard.h"

#include <objbase.h>

#include <cstdio>
#include <string>
#include <utility>
#include <vector>

// Minimal Utf8FromUtf16 stub matching utils.cpp so the clipboard encoder links
// standalone without flutter_windows.h.
std::string Utf8FromUtf16(const wchar_t* utf16_string) {
  if (utf16_string == nullptr) return std::string();
  const int len = static_cast<int>(wcsnlen(utf16_string, 32767));
  const int needed = ::WideCharToMultiByte(CP_UTF8, WC_ERR_INVALID_CHARS,
                                           utf16_string, len, nullptr, 0,
                                           nullptr, nullptr);
  if (needed <= 0) return std::string();
  std::string out(static_cast<size_t>(needed), '\0');
  if (::WideCharToMultiByte(CP_UTF8, WC_ERR_INVALID_CHARS, utf16_string, len,
                            out.data(), needed, nullptr, nullptr) <= 0) {
    return std::string();
  }
  return out;
}

namespace {

using desktop_capture::CapturedFrame;
using desktop_capture::CropBgra;

CapturedFrame SampleFrame() {
  CapturedFrame frame;
  frame.width = 4;
  frame.height = 3;
  frame.bgra.resize(4 * 3 * 4);
  for (int y = 0; y < frame.height; ++y) {
    for (int x = 0; x < frame.width; ++x) {
      const size_t offset = (static_cast<size_t>(y) * frame.width + x) * 4;
      frame.bgra[offset + 0] = static_cast<uint8_t>(y * 16 + x);
      frame.bgra[offset + 1] = static_cast<uint8_t>(x * 16 + y);
      frame.bgra[offset + 2] = 200;
      frame.bgra[offset + 3] = 255;
    }
  }
  return frame;
}

bool TestCropKeepsRowsAndColumns() {
  const CapturedFrame source = SampleFrame();
  CapturedFrame cropped;
  if (!CropBgra(source, RECT{1, 1, 3, 3}, &cropped)) return false;
  if (cropped.width != 2 || cropped.height != 2 || cropped.bgra.size() != 16) {
    return false;
  }
  // Top-left of the crop is (1,1), top-right is (2,1), bottom-left is (1,2).
  if (cropped.bgra[0] != 17 || cropped.bgra[1] != 17) return false;
  if (cropped.bgra[4] != 18 || cropped.bgra[5] != 33) return false;
  if (cropped.bgra[8] != 33 || cropped.bgra[9] != 18) return false;
  if (cropped.bgra[12] != 34 || cropped.bgra[13] != 34) return false;
  return cropped.bgra[3] == 255;
}

bool TestCropRejectsInvalidRegions() {
  const CapturedFrame source = SampleFrame();
  CapturedFrame cropped;
  if (CropBgra(source, RECT{0, 0, 0, 2}, &cropped)) return false;
  if (CropBgra(source, RECT{0, 0, 5, 2}, &cropped)) return false;
  if (CropBgra(source, RECT{-1, 0, 2, 2}, &cropped)) return false;
  CapturedFrame broken;
  broken.width = 4;
  broken.height = 3;
  broken.bgra.resize(8);
  if (CropBgra(broken, RECT{0, 0, 1, 1}, &cropped)) return false;
  return !CropBgra(source, RECT{0, 0, 1, 1}, nullptr);
}

bool TestCropEncodesToPng() {
  const CapturedFrame source = SampleFrame();
  CapturedFrame cropped;
  if (!CropBgra(source, RECT{1, 1, 4, 3}, &cropped)) return false;
  desktop_clipboard::DecodedImage image;
  image.width = cropped.width;
  image.height = cropped.height;
  image.bgra = std::move(cropped.bgra);
  image.has_alpha = false;
  std::vector<uint8_t> png;
  bool too_large = false;
  if (!desktop_clipboard::EncodeBgraToPng(
          image, 20ULL * 1024ULL * 1024ULL, &png, &too_large)) {
    return false;
  }
  const uint8_t signature[8] = {0x89, 0x50, 0x4E, 0x47,
                                0x0D, 0x0A, 0x1A, 0x0A};
  if (too_large || png.size() < sizeof(signature)) return false;
  for (size_t i = 0; i < sizeof(signature); ++i) {
    if (png[i] != signature[i]) return false;
  }
  return true;
}

}  // namespace

int main() {
  const HRESULT ole = ::OleInitialize(nullptr);
  if (FAILED(ole)) {
    std::fprintf(stderr, "OleInitialize failed\n");
    return 1;
  }
  const bool crop = TestCropKeepsRowsAndColumns();
  const bool invalid = TestCropRejectsInvalidRegions();
  const bool png = TestCropEncodesToPng();
  ::OleUninitialize();
  if (!crop) std::fprintf(stderr, "FAIL: crop rows/columns\n");
  if (!invalid) std::fprintf(stderr, "FAIL: invalid crop regions\n");
  if (!png) std::fprintf(stderr, "FAIL: crop -> PNG\n");
  if (!crop || !invalid || !png) return 1;
  std::printf("PASS: windows_screen_capture_test\n");
  return 0;
}
