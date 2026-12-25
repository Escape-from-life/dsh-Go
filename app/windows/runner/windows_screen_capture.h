#ifndef RUNNER_WINDOWS_SCREEN_CAPTURE_H_
#define RUNNER_WINDOWS_SCREEN_CAPTURE_H_

#include <windows.h>

#include <flutter/encodable_value.h>
#include <flutter/method_result.h>

#include <memory>
#include <string>

#include "windows_capture_image.h"

namespace desktop_capture {

// A one-shot frozen-desktop overlay spanning every monitor. Dragging a region
// returns its PNG bytes through the pending method result; Esc, right-click, or
// Cancel returns null.
class ScreenRegionCapture {
 public:
  ScreenRegionCapture(HINSTANCE instance, HWND owner);
  ~ScreenRegionCapture();

  ScreenRegionCapture(const ScreenRegionCapture&) = delete;
  ScreenRegionCapture& operator=(const ScreenRegionCapture&) = delete;

  void Start(
      std::wstring hint,
      std::unique_ptr<flutter::MethodResult<flutter::EncodableValue>> result);
  void Cancel();

 private:
  static LRESULT CALLBACK WindowProc(HWND window, UINT message,
                                     WPARAM wparam, LPARAM lparam);
  LRESULT HandleMessage(HWND window, UINT message, WPARAM wparam,
                        LPARAM lparam);
  bool CaptureDesktop();
  RECT CurrentSelection() const;
  void Paint(HDC dc);
  void DrawHint(HDC dc);
  void DrawSizeLabel(HDC dc, const RECT& selection);
  void FinishSelection(const RECT& selection);
  std::unique_ptr<flutter::MethodResult<flutter::EncodableValue>>
  CloseOverlay();
  void ReleaseResources();

  HINSTANCE instance_;
  HWND owner_;
  HWND window_ = nullptr;
  HDC snapshot_dc_ = nullptr;
  HBITMAP snapshot_bitmap_ = nullptr;
  HGDIOBJ snapshot_old_bitmap_ = nullptr;
  HDC dim_dc_ = nullptr;
  HBITMAP dim_bitmap_ = nullptr;
  HGDIOBJ dim_old_bitmap_ = nullptr;
  std::unique_ptr<flutter::MethodResult<flutter::EncodableValue>> pending_;
  CapturedFrame frame_;
  std::wstring hint_;
  RECT hint_area_{};
  HWND previous_foreground_ = nullptr;
  POINT drag_start_{};
  POINT drag_current_{};
  bool dragging_ = false;
};

}  // namespace desktop_capture

#endif  // RUNNER_WINDOWS_SCREEN_CAPTURE_H_
