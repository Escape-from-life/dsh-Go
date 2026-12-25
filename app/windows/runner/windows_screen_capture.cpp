#include "windows_screen_capture.h"

#include <windowsx.h>

#include <algorithm>
#include <cstring>
#include <limits>
#include <utility>

#include "windows_clipboard.h"

namespace desktop_capture {

namespace {

constexpr wchar_t kOverlayClass[] = L"DshGoRegionCaptureOverlay";
constexpr int kMinSelectionPixels = 4;
constexpr BYTE kDimAlpha = 116;

int ClampInt(int value, int low, int high) {
  if (value < low) return low;
  if (value > high) return high;
  return value;
}

UINT WindowDpi(HWND window) {
  using GetDpiForWindowFn = UINT(WINAPI*)(HWND);
  HMODULE user32 = ::GetModuleHandleW(L"user32.dll");
  if (user32 != nullptr) {
    auto get_dpi = reinterpret_cast<GetDpiForWindowFn>(
        ::GetProcAddress(user32, "GetDpiForWindow"));
    if (get_dpi != nullptr) {
      const UINT dpi = get_dpi(window);
      if (dpi != 0) return dpi;
    }
  }
  return 96;
}

int WindowScale(HWND window) {
  return std::max(1, static_cast<int>((WindowDpi(window) + 48) / 96));
}

HFONT UiFont(int point_size, UINT dpi, bool semibold) {
  return ::CreateFontW(
      -::MulDiv(point_size, static_cast<int>(dpi), 72), 0, 0, 0,
      semibold ? FW_SEMIBOLD : FW_NORMAL, FALSE, FALSE, FALSE,
      DEFAULT_CHARSET, OUT_DEFAULT_PRECIS, CLIP_DEFAULT_PRECIS,
      CLEARTYPE_QUALITY, DEFAULT_PITCH | FF_DONTCARE, L"Segoe UI");
}

SIZE PillSize(HDC dc, const std::wstring& text, HFONT font, int pad_x,
              int pad_y) {
  HGDIOBJ old_font = ::SelectObject(dc, font);
  SIZE size{};
  ::GetTextExtentPoint32W(dc, text.c_str(), static_cast<int>(text.size()),
                          &size);
  ::SelectObject(dc, old_font);
  size.cx = static_cast<LONG>(size.cx + pad_x * 2);
  size.cy = static_cast<LONG>(size.cy + pad_y * 2);
  return size;
}

void PaintPill(HDC dc, const std::wstring& text, const RECT& pill, HFONT font,
               int radius, COLORREF background) {
  HBRUSH brush = ::CreateSolidBrush(background);
  HGDIOBJ old_brush = ::SelectObject(dc, brush);
  HGDIOBJ old_pen = ::SelectObject(dc, ::GetStockObject(NULL_PEN));
  ::RoundRect(dc, static_cast<int>(pill.left), static_cast<int>(pill.top),
              static_cast<int>(pill.right), static_cast<int>(pill.bottom),
              radius, radius);
  ::SelectObject(dc, old_pen);
  ::SelectObject(dc, old_brush);
  ::DeleteObject(brush);

  HGDIOBJ old_font = ::SelectObject(dc, font);
  const int old_mode = ::SetBkMode(dc, TRANSPARENT);
  const COLORREF old_color = ::SetTextColor(dc, RGB(255, 255, 255));
  RECT text_rect = pill;
  ::DrawTextW(dc, text.c_str(), static_cast<int>(text.size()), &text_rect,
              DT_CENTER | DT_VCENTER | DT_SINGLELINE | DT_NOPREFIX);
  ::SetTextColor(dc, old_color);
  ::SetBkMode(dc, old_mode);
  ::SelectObject(dc, old_font);
}

}  // namespace

ScreenRegionCapture::ScreenRegionCapture(HINSTANCE instance, HWND owner)
    : instance_(instance), owner_(owner) {}

ScreenRegionCapture::~ScreenRegionCapture() {
  Cancel();
}

void ScreenRegionCapture::Start(
    std::wstring hint,
    std::unique_ptr<flutter::MethodResult<flutter::EncodableValue>> result) {
  if (pending_ != nullptr) {
    result->Error("busy", "screen region capture is already active");
    return;
  }
  ReleaseResources();
  hint_ = std::move(hint);
  if (!CaptureDesktop()) {
    ReleaseResources();
    result->Error("capture_failed", "could not read the desktop image");
    return;
  }
  pending_ = std::move(result);

  const int virtual_x = ::GetSystemMetrics(SM_XVIRTUALSCREEN);
  const int virtual_y = ::GetSystemMetrics(SM_YVIRTUALSCREEN);
  hint_area_ = {0, 0, frame_.width, frame_.height};
  POINT cursor{};
  if (::GetCursorPos(&cursor)) {
    HMONITOR monitor = ::MonitorFromPoint(cursor, MONITOR_DEFAULTTONEAREST);
    MONITORINFO info{};
    info.cbSize = sizeof(info);
    if (::GetMonitorInfoW(monitor, &info)) {
      hint_area_ = {info.rcWork.left - virtual_x,
                    info.rcWork.top - virtual_y, info.rcWork.right - virtual_x,
                    info.rcWork.bottom - virtual_y};
    }
  }

  WNDCLASSEXW existing{};
  existing.cbSize = sizeof(existing);
  if (::GetClassInfoExW(instance_, kOverlayClass, &existing) == 0) {
    WNDCLASSEXW window_class{};
    window_class.cbSize = sizeof(window_class);
    window_class.style = CS_HREDRAW | CS_VREDRAW;
    window_class.lpfnWndProc = &ScreenRegionCapture::WindowProc;
    window_class.hInstance = instance_;
    window_class.hCursor = ::LoadCursorW(nullptr, MAKEINTRESOURCEW(32515));
    window_class.lpszClassName = kOverlayClass;
    if (::RegisterClassExW(&window_class) == 0 &&
        ::GetLastError() != ERROR_CLASS_ALREADY_EXISTS) {
      auto failed = std::move(pending_);
      ReleaseResources();
      hint_.clear();
      failed->Error("capture_failed", "could not register the overlay window");
      return;
    }
  }

  previous_foreground_ = ::GetForegroundWindow();
  window_ = ::CreateWindowExW(
      WS_EX_TOPMOST | WS_EX_TOOLWINDOW, kOverlayClass, L"", WS_POPUP, virtual_x,
      virtual_y, frame_.width, frame_.height, nullptr, nullptr, instance_, this);
  if (window_ == nullptr) {
    auto failed = std::move(pending_);
    ReleaseResources();
    hint_.clear();
    previous_foreground_ = nullptr;
    failed->Error("capture_failed", "could not create the overlay window");
    return;
  }
  ::ShowWindow(window_, SW_SHOW);
  ::SetWindowPos(window_, HWND_TOPMOST, virtual_x, virtual_y, frame_.width,
                 frame_.height, SWP_SHOWWINDOW);
  ::BringWindowToTop(window_);
  ::SetForegroundWindow(window_);
  ::SetFocus(window_);
  ::SetCapture(window_);
  ::UpdateWindow(window_);
}

void ScreenRegionCapture::Cancel() {
  auto pending = CloseOverlay();
  if (pending != nullptr) pending->Success(flutter::EncodableValue());
}

void ScreenRegionCapture::ReleaseResources() {
  if (snapshot_dc_ != nullptr) {
    if (snapshot_old_bitmap_ != nullptr) {
      ::SelectObject(snapshot_dc_, snapshot_old_bitmap_);
    }
    ::DeleteDC(snapshot_dc_);
    snapshot_dc_ = nullptr;
    snapshot_old_bitmap_ = nullptr;
  }
  if (snapshot_bitmap_ != nullptr) {
    ::DeleteObject(snapshot_bitmap_);
    snapshot_bitmap_ = nullptr;
  }
  if (dim_dc_ != nullptr) {
    if (dim_old_bitmap_ != nullptr) {
      ::SelectObject(dim_dc_, dim_old_bitmap_);
    }
    ::DeleteDC(dim_dc_);
    dim_dc_ = nullptr;
    dim_old_bitmap_ = nullptr;
  }
  if (dim_bitmap_ != nullptr) {
    ::DeleteObject(dim_bitmap_);
    dim_bitmap_ = nullptr;
  }
  frame_ = CapturedFrame{};
}

bool ScreenRegionCapture::CaptureDesktop() {
  const int virtual_x = ::GetSystemMetrics(SM_XVIRTUALSCREEN);
  const int virtual_y = ::GetSystemMetrics(SM_YVIRTUALSCREEN);
  const int width = ::GetSystemMetrics(SM_CXVIRTUALSCREEN);
  const int height = ::GetSystemMetrics(SM_CYVIRTUALSCREEN);
  if (width <= 0 || height <= 0) return false;

  HDC screen_dc = ::GetDC(nullptr);
  if (screen_dc == nullptr) return false;
  BITMAPINFO bmi{};
  bmi.bmiHeader.biSize = sizeof(BITMAPINFOHEADER);
  bmi.bmiHeader.biWidth = width;
  bmi.bmiHeader.biHeight = -height;
  bmi.bmiHeader.biPlanes = 1;
  bmi.bmiHeader.biBitCount = 32;
  bmi.bmiHeader.biCompression = BI_RGB;
  void* pixels = nullptr;
  HBITMAP snapshot_bitmap =
      ::CreateDIBSection(screen_dc, &bmi, DIB_RGB_COLORS, &pixels, nullptr, 0);
  if (snapshot_bitmap == nullptr || pixels == nullptr) {
    ::ReleaseDC(nullptr, screen_dc);
    if (snapshot_bitmap != nullptr) ::DeleteObject(snapshot_bitmap);
    return false;
  }
  HDC snapshot_dc = ::CreateCompatibleDC(screen_dc);
  if (snapshot_dc == nullptr) {
    ::DeleteObject(snapshot_bitmap);
    ::ReleaseDC(nullptr, screen_dc);
    return false;
  }
  HGDIOBJ old_bitmap = ::SelectObject(snapshot_dc, snapshot_bitmap);
  const BOOL copied =
      ::BitBlt(snapshot_dc, 0, 0, width, height, screen_dc, virtual_x,
               virtual_y, SRCCOPY | CAPTUREBLT);
  ::GdiFlush();
  ::ReleaseDC(nullptr, screen_dc);
  if (!copied) {
    ::SelectObject(snapshot_dc, old_bitmap);
    ::DeleteDC(snapshot_dc);
    ::DeleteObject(snapshot_bitmap);
    return false;
  }

  BITMAPINFO dim_bmi{};
  dim_bmi.bmiHeader.biSize = sizeof(BITMAPINFOHEADER);
  dim_bmi.bmiHeader.biWidth = 1;
  dim_bmi.bmiHeader.biHeight = -1;
  dim_bmi.bmiHeader.biPlanes = 1;
  dim_bmi.bmiHeader.biBitCount = 32;
  dim_bmi.bmiHeader.biCompression = BI_RGB;
  void* dim_pixel = nullptr;
  HBITMAP dim_bitmap = ::CreateDIBSection(snapshot_dc, &dim_bmi,
                                           DIB_RGB_COLORS, &dim_pixel, nullptr,
                                           0);
  HDC dim_dc = ::CreateCompatibleDC(snapshot_dc);
  if (dim_bitmap == nullptr || dim_pixel == nullptr || dim_dc == nullptr) {
    if (dim_dc != nullptr) ::DeleteDC(dim_dc);
    if (dim_bitmap != nullptr) ::DeleteObject(dim_bitmap);
    ::SelectObject(snapshot_dc, old_bitmap);
    ::DeleteDC(snapshot_dc);
    ::DeleteObject(snapshot_bitmap);
    return false;
  }
  std::memset(dim_pixel, 0, 4);
  static_cast<uint8_t*>(dim_pixel)[3] = 255;
  HGDIOBJ old_dim_bitmap = ::SelectObject(dim_dc, dim_bitmap);

  frame_.width = width;
  frame_.height = height;
  frame_.bgra.resize(static_cast<size_t>(width) * static_cast<size_t>(height) *
                     4);
  std::memcpy(frame_.bgra.data(), pixels, frame_.bgra.size());
  // GDI leaves the alpha channel undefined in a screen DIB; captures are opaque.
  for (size_t i = 3; i < frame_.bgra.size(); i += 4) {
    frame_.bgra[i] = 255;
  }

  snapshot_dc_ = snapshot_dc;
  snapshot_bitmap_ = snapshot_bitmap;
  snapshot_old_bitmap_ = old_bitmap;
  dim_dc_ = dim_dc;
  dim_bitmap_ = dim_bitmap;
  dim_old_bitmap_ = old_dim_bitmap;
  return true;
}

LRESULT CALLBACK ScreenRegionCapture::WindowProc(HWND window, UINT message,
                                                 WPARAM wparam, LPARAM lparam) {
  auto* self = reinterpret_cast<ScreenRegionCapture*>(
      ::GetWindowLongPtrW(window, GWLP_USERDATA));
  if (message == WM_NCCREATE) {
    auto* create = reinterpret_cast<CREATESTRUCTW*>(lparam);
    self = static_cast<ScreenRegionCapture*>(create->lpCreateParams);
    ::SetWindowLongPtrW(window, GWLP_USERDATA,
                        reinterpret_cast<LONG_PTR>(self));
    if (self != nullptr) self->window_ = window;
    return TRUE;
  }
  if (self != nullptr) return self->HandleMessage(window, message, wparam, lparam);
  return ::DefWindowProcW(window, message, wparam, lparam);
}

LRESULT ScreenRegionCapture::HandleMessage(HWND window, UINT message,
                                           WPARAM wparam, LPARAM lparam) {
  switch (message) {
    case WM_ERASEBKGND:
      return 1;
    case WM_PAINT: {
      PAINTSTRUCT paint{};
      HDC dc = ::BeginPaint(window, &paint);
      if (dc != nullptr) {
        Paint(dc);
        ::EndPaint(window, &paint);
      }
      return 0;
    }
    case WM_MOUSEACTIVATE:
      return MA_ACTIVATE;
    case WM_GETMINMAXINFO: {
      auto* limits = reinterpret_cast<MINMAXINFO*>(lparam);
      limits->ptMaxSize.x = frame_.width;
      limits->ptMaxSize.y = frame_.height;
      limits->ptMaxTrackSize.x = frame_.width;
      limits->ptMaxTrackSize.y = frame_.height;
      return 0;
    }
    case WM_SETCURSOR:
      if (LOWORD(lparam) == HTCLIENT) {
        ::SetCursor(::LoadCursorW(nullptr, MAKEINTRESOURCEW(32515)));
        return TRUE;
      }
      break;
    case WM_LBUTTONDOWN: {
      const int x = ClampInt(GET_X_LPARAM(lparam), 0, frame_.width);
      const int y = ClampInt(GET_Y_LPARAM(lparam), 0, frame_.height);
      ::SetCapture(window);
      dragging_ = true;
      drag_start_ = {x, y};
      drag_current_ = {x, y};
      ::InvalidateRect(window, nullptr, FALSE);
      return 0;
    }
    case WM_MOUSEMOVE:
      if (dragging_) {
        drag_current_ = {ClampInt(GET_X_LPARAM(lparam), 0, frame_.width),
                         ClampInt(GET_Y_LPARAM(lparam), 0, frame_.height)};
        ::InvalidateRect(window, nullptr, FALSE);
      }
      return 0;
    case WM_LBUTTONUP:
      if (dragging_) {
        drag_current_ = {ClampInt(GET_X_LPARAM(lparam), 0, frame_.width),
                         ClampInt(GET_Y_LPARAM(lparam), 0, frame_.height)};
        const RECT selection = CurrentSelection();
        if (selection.right - selection.left >= kMinSelectionPixels &&
            selection.bottom - selection.top >= kMinSelectionPixels) {
          FinishSelection(selection);
        } else {
          dragging_ = false;
          ::InvalidateRect(window, nullptr, FALSE);
        }
      }
      return 0;
    case WM_RBUTTONDOWN:
      Cancel();
      return 0;
    case WM_KEYDOWN:
      if (wparam == VK_ESCAPE) {
        Cancel();
        return 0;
      }
      break;
    case WM_CLOSE:
      Cancel();
      return 0;
    case WM_NCDESTROY:
      if (window_ == window) window_ = nullptr;
      break;
    default:
      break;
  }
  return ::DefWindowProcW(window, message, wparam, lparam);
}

RECT ScreenRegionCapture::CurrentSelection() const {
  if (!dragging_) return RECT{0, 0, 0, 0};
  const int left =
      static_cast<int>(std::min(drag_start_.x, drag_current_.x));
  const int top = static_cast<int>(std::min(drag_start_.y, drag_current_.y));
  const int right =
      static_cast<int>(std::max(drag_start_.x, drag_current_.x));
  const int bottom =
      static_cast<int>(std::max(drag_start_.y, drag_current_.y));
  return RECT{ClampInt(left, 0, frame_.width), ClampInt(top, 0, frame_.height),
              ClampInt(right, 0, frame_.width),
              ClampInt(bottom, 0, frame_.height)};
}

void ScreenRegionCapture::Paint(HDC dc) {
  if (frame_.width <= 0 || frame_.height <= 0) return;
  if (snapshot_dc_ == nullptr) {
    RECT all{0, 0, frame_.width, frame_.height};
    ::FillRect(dc, &all, static_cast<HBRUSH>(::GetStockObject(BLACK_BRUSH)));
    return;
  }
  ::BitBlt(dc, 0, 0, frame_.width, frame_.height, snapshot_dc_, 0, 0, SRCCOPY);
  if (dim_dc_ != nullptr) {
    BLENDFUNCTION blend{};
    blend.BlendOp = AC_SRC_OVER;
    blend.SourceConstantAlpha = kDimAlpha;
    blend.AlphaFormat = 0;
    ::AlphaBlend(dc, 0, 0, frame_.width, frame_.height, dim_dc_, 0, 0, 1, 1,
                 blend);
  }
  if (dragging_) {
    const RECT selection = CurrentSelection();
    if (selection.right > selection.left &&
        selection.bottom > selection.top) {
      ::BitBlt(dc, static_cast<int>(selection.left),
               static_cast<int>(selection.top),
               static_cast<int>(selection.right - selection.left),
               static_cast<int>(selection.bottom - selection.top),
               snapshot_dc_, static_cast<int>(selection.left),
               static_cast<int>(selection.top), SRCCOPY);
      const RECT outer{selection.left - 1, selection.top - 1,
                       selection.right + 1, selection.bottom + 1};
      HBRUSH white = ::CreateSolidBrush(RGB(255, 255, 255));
      ::FrameRect(dc, &outer, white);
      ::DeleteObject(white);
      HBRUSH accent = ::CreateSolidBrush(RGB(67, 151, 255));
      ::FrameRect(dc, &selection, accent);
      ::DeleteObject(accent);
      DrawSizeLabel(dc, selection);
    }
  } else {
    DrawHint(dc);
  }
}

void ScreenRegionCapture::DrawHint(HDC dc) {
  if (hint_.empty()) return;
  const int scale = WindowScale(window_);
  const UINT dpi = WindowDpi(window_);
  HFONT font = UiFont(10, dpi, true);
  if (font == nullptr) return;
  const int pad_x = 16 * scale;
  const int pad_y = 8 * scale;
  const SIZE size = PillSize(dc, hint_, font, pad_x, pad_y);
  const int width = static_cast<int>(size.cx);
  const int height = static_cast<int>(size.cy);
  const int area_left = static_cast<int>(hint_area_.left);
  const int area_right = static_cast<int>(hint_area_.right);
  int left = area_left + ((area_right - area_left) - width) / 2;
  int top = static_cast<int>(hint_area_.top) + 24 * scale;
  left = ClampInt(left, 0, std::max(0, frame_.width - width));
  top = ClampInt(top, 0, std::max(0, frame_.height - height));
  const RECT pill{left, top, left + width, top + height};
  PaintPill(dc, hint_, pill, font, 10 * scale, RGB(24, 28, 36));
  ::DeleteObject(font);
}

void ScreenRegionCapture::DrawSizeLabel(HDC dc, const RECT& selection) {
  const int scale = WindowScale(window_);
  const UINT dpi = WindowDpi(window_);
  HFONT font = UiFont(9, dpi, true);
  if (font == nullptr) return;
  const std::wstring label =
      std::to_wstring(selection.right - selection.left) + L" \u00D7 " +
      std::to_wstring(selection.bottom - selection.top);
  const int pad_x = 10 * scale;
  const int pad_y = 5 * scale;
  const SIZE size = PillSize(dc, label, font, pad_x, pad_y);
  const int width = static_cast<int>(size.cx);
  const int height = static_cast<int>(size.cy);
  int left = ClampInt(static_cast<int>(selection.left), 0,
                      std::max(0, frame_.width - width));
  int top = static_cast<int>(selection.top) - height - 8 * scale;
  if (top < 0) top = static_cast<int>(selection.bottom) + 8 * scale;
  top = ClampInt(top, 0, std::max(0, frame_.height - height));
  const RECT pill{left, top, left + width, top + height};
  PaintPill(dc, label, pill, font, 6 * scale, RGB(24, 28, 36));
  ::DeleteObject(font);
}

void ScreenRegionCapture::FinishSelection(const RECT& selection) {
  CapturedFrame cropped;
  if (!CropBgra(frame_, selection, &cropped)) {
    auto pending = CloseOverlay();
    if (pending != nullptr) {
      pending->Error("capture_failed", "could not crop the selected region");
    }
    return;
  }
  desktop_clipboard::DecodedImage image;
  image.width = cropped.width;
  image.height = cropped.height;
  image.bgra = std::move(cropped.bgra);
  image.has_alpha = false;
  std::vector<uint8_t> png;
  bool too_large = false;
  if (!desktop_clipboard::EncodeBgraToPng(
          image, std::numeric_limits<size_t>::max(), &png, &too_large)) {
    auto pending = CloseOverlay();
    if (pending != nullptr) {
      pending->Error("encode_failed", "could not encode the capture as PNG");
    }
    return;
  }
  auto pending = CloseOverlay();
  if (pending != nullptr) {
    pending->Success(flutter::EncodableValue(std::move(png)));
  }
}

std::unique_ptr<flutter::MethodResult<flutter::EncodableValue>>
ScreenRegionCapture::CloseOverlay() {
  auto pending = std::move(pending_);
  HWND window = window_;
  window_ = nullptr;
  dragging_ = false;
  if (window != nullptr) {
    if (::GetCapture() == window) ::ReleaseCapture();
    ::DestroyWindow(window);
  }
  ReleaseResources();
  hint_.clear();
  hint_area_ = RECT{0, 0, 0, 0};
  if (previous_foreground_ != nullptr && ::IsWindow(previous_foreground_)) {
    ::SetForegroundWindow(previous_foreground_);
  } else if (owner_ != nullptr && ::IsWindow(owner_)) {
    ::SetForegroundWindow(owner_);
  }
  previous_foreground_ = nullptr;
  return pending;
}

}  // namespace desktop_capture
