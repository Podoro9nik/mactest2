/// Keep the integrated titlebar reachable on small laptop displays and scaled desktops.
pub fn fit_initial_window(window: &tauri::WebviewWindow) {
    #[cfg(target_os = "macos")]
    {
        let Ok(Some(monitor)) = window.current_monitor() else {
            return;
        };
        let Ok(size) = window.inner_size() else {
            return;
        };
        let work = monitor.work_area();
        let scale = monitor.scale_factor();
        let margin = (12.0 * scale).round() as u32;
        let width = size
            .width
            .min(work.size.width.saturating_sub(2 * margin))
            .max(1);
        let height = size
            .height
            .min(work.size.height.saturating_sub(2 * margin))
            .max(1);
        let minimum = tauri::PhysicalSize::new(
            ((940.0 * scale) as u32).min(width),
            ((680.0 * scale) as u32).min(height),
        );
        let _ = window.set_min_size(Some(minimum));
        let _ = window.set_size(tauri::PhysicalSize::new(width, height));
        let _ = window.set_position(tauri::PhysicalPosition::new(
            work.position.x + (work.size.width.saturating_sub(width) / 2) as i32,
            work.position.y + (work.size.height.saturating_sub(height) / 2) as i32,
        ));
    }
    #[cfg(not(target_os = "macos"))]
    let _ = window;
}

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
