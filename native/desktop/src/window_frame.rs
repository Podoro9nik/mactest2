/// Apply real native corner clipping, in addition to the interface's rounded surface.
/// Maximized windows intentionally fill the work area without clipping.
pub fn apply(window: &tauri::WebviewWindow) {
    #[cfg(windows)]
    {
        use windows_sys::Win32::{
            Foundation::RECT,
            Graphics::{
                Dwm::DwmSetWindowAttribute,
                Gdi::{CreateRoundRectRgn, DeleteObject, SetWindowRgn},
            },
            UI::WindowsAndMessaging::GetWindowRect,
        };
        let Ok(handle) = window.hwnd() else { return };
        let hwnd = handle.0 as windows_sys::Win32::Foundation::HWND;
        let maximized = window.is_maximized().unwrap_or(false);
        let corner: u32 = if maximized { 1 } else { 2 };
        unsafe {
            // DWMWA_WINDOW_CORNER_PREFERENCE=33 (supported by Windows 11).
            let result = DwmSetWindowAttribute(hwnd, 33, (&corner as *const u32).cast(), 4);
            if result >= 0 {
                return;
            }
            if maximized {
                SetWindowRgn(hwnd, std::ptr::null_mut(), 1);
                return;
            }
            // Windows 10 fallback: native window region, updated whenever the window resizes.
            let mut rect = RECT::default();
            if GetWindowRect(hwnd, &mut rect) == 0 {
                return;
            }
            let radius = (24.0 * window.scale_factor().unwrap_or(1.0)).round() as i32;
            let region = CreateRoundRectRgn(
                0,
                0,
                rect.right - rect.left + 1,
                rect.bottom - rect.top + 1,
                radius,
                radius,
            );
            if !region.is_null() && SetWindowRgn(hwnd, region, 1) == 0 {
                DeleteObject(region);
            }
        }
    }
    #[cfg(target_os = "macos")]
    {
        use objc2_app_kit::{NSColor, NSWindow};
        let Ok(handle) = window.ns_window() else {
            return;
        };
        // Called from setup/window events on AppKit's main thread. The window owns this pointer.
        let native = unsafe { &*handle.cast::<NSWindow>() };
        native.setOpaque(false);
        native.setBackgroundColor(Some(&NSColor::clearColor()));
        if let Some(content) = native.contentView() {
            content.setWantsLayer(true);
            if let Some(layer) = content.layer() {
                let square = window.is_maximized().unwrap_or(false)
                    || window.is_fullscreen().unwrap_or(false);
                layer.setCornerRadius(if square { 0.0 } else { 22.0 });
                layer.setMasksToBounds(true);
            }
        }
    }
    #[cfg(not(any(windows, target_os = "macos")))]
    let _ = window;
}
