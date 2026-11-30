#[path = "../../../rune-app/src/backend/mod.rs"]
mod backend;
#[path = "../../../rune-app/src/credentials.rs"]
mod credentials;
mod window_frame;

use backend::{AppResult, Engine, GenerateRequest, Job, Quote};
use base64::{engine::general_purpose::STANDARD, Engine as _};
use serde::Serialize;
use serde_json::{json, Value};
use std::{
    collections::HashSet,
    path::PathBuf,
    sync::{Arc, Mutex},
};
use tauri::{Emitter, Manager};

#[derive(Clone)]
struct AppState {
    engine: Engine,
    root: PathBuf,
    offline: bool,
    allowed_inputs: Arc<Mutex<HashSet<PathBuf>>>,
    smoke_report: Option<PathBuf>,
}
async fn blocking<T: Send + 'static>(
    work: impl FnOnce() -> AppResult<T> + Send + 'static,
) -> AppResult<T> {
    tauri::async_runtime::spawn_blocking(work)
        .await
        .map_err(|_| "internal_error".to_string())?
}
fn online(state: &AppState) -> AppResult<()> {
    if state.offline {
        Err("offline_mode".into())
    } else {
        Ok(())
    }
}
fn approved_inputs(state: &AppState, request: &GenerateRequest) -> AppResult<()> {
    let allowed = state.allowed_inputs.lock().map_err(|_| "internal_error")?;
    for path in request.photos.iter().chain(request.custom_reference.iter()) {
        if !allowed.contains(path) {
            return Err("image_not_selected".into());
        }
    }
    Ok(())
}
#[tauri::command]
fn app_info(state: tauri::State<'_, AppState>) -> Value {
    json!({"version":env!("CARGO_PKG_VERSION"),"outputDir":state.root.join("outputs"),
        "hasConfiguredKey":credentials::has_configured_key(),"offline":state.offline,
        "testLanguage":if state.offline && state.smoke_report.is_some() { std::env::var("CHIIKAWIZATOR_TEST_LANGUAGE").ok() } else {None},
        "modelName":"Nano Banana 2.1","model":"google/gemini-nano-banana-2.1"})
}
#[tauri::command]
async fn account(state: tauri::State<'_, AppState>) -> AppResult<Value> {
    online(&state)?;
    let engine = state.engine.clone();
    blocking(move || Ok(json!({"balance":engine.balance()?,"currency":"RUB"}))).await
}
#[tauri::command]
async fn quote(request: GenerateRequest, state: tauri::State<'_, AppState>) -> AppResult<Quote> {
    online(&state)?;
    approved_inputs(&state, &request)?;
    let engine = state.engine.clone();
    blocking(move || engine.quote(&request)).await
}
#[tauri::command]
async fn list_jobs(state: tauri::State<'_, AppState>) -> AppResult<Vec<Job>> {
    let engine = state.engine.clone();
    blocking(move || engine.list()).await
}
#[tauri::command]
async fn generate(
    request: GenerateRequest,
    app: tauri::AppHandle,
    state: tauri::State<'_, AppState>,
) -> AppResult<Job> {
    online(&state)?;
    approved_inputs(&state, &request)?;
    let engine = state.engine.clone();
    blocking(move || {
        engine.generate(&request, |job| {
            let _ = app.emit("job-progress", job);
        })
    })
    .await
}
#[tauri::command]
async fn resume_job(
    job_id: String,
    app: tauri::AppHandle,
    state: tauri::State<'_, AppState>,
) -> AppResult<Job> {
    online(&state)?;
    let engine = state.engine.clone();
    blocking(move || {
        engine.resume(&job_id, |job| {
            let _ = app.emit("job-progress", job);
        })
    })
    .await
}
#[tauri::command]
async fn restore_job(
    job_id: String,
    app: tauri::AppHandle,
    state: tauri::State<'_, AppState>,
) -> AppResult<Job> {
    online(&state)?;
    let engine = state.engine.clone();
    blocking(move || {
        engine.restore(&job_id, |job| {
            let _ = app.emit("job-progress", job);
        })
    })
    .await
}
#[tauri::command]
async fn image_data(job_id: String, state: tauri::State<'_, AppState>) -> AppResult<String> {
    let engine = state.engine.clone();
    blocking(move || {
        Ok(format!(
            "data:image/png;base64,{}",
            STANDARD.encode(engine.load_image(&job_id)?)
        ))
    })
    .await
}
#[derive(Serialize)]
struct PickedImage {
    path: PathBuf,
    thumbnail: String,
}
#[tauri::command]
async fn pick_images(
    multiple: bool,
    state: tauri::State<'_, AppState>,
) -> AppResult<Vec<PickedImage>> {
    let allowed = state.allowed_inputs.clone();
    blocking(move || {
        let dialog = rfd::FileDialog::new().add_filter("Images", &["png", "jpg", "jpeg", "webp"]);
        let paths = if multiple {
            dialog.pick_files().unwrap_or_default()
        } else {
            dialog.pick_file().into_iter().collect()
        };
        if paths.len() > 8 {
            return Err("too_many_photos".into());
        }
        let picked: Vec<PickedImage> = paths
            .into_iter()
            .map(|path| {
                let path = path.canonicalize().map_err(|_| "invalid_image")?;
                Ok(PickedImage {
                    thumbnail: format!(
                        "data:image/png;base64,{}",
                        STANDARD.encode(backend::thumbnail(&path)?)
                    ),
                    path,
                })
            })
            .collect::<AppResult<_>>()?;
        let mut set = allowed.lock().map_err(|_| "internal_error")?;
        for entry in &picked {
            set.insert(entry.path.clone());
        }
        Ok(picked)
    })
    .await
}
#[tauri::command]
async fn save_image(job_id: String, state: tauri::State<'_, AppState>) -> AppResult<bool> {
    let engine = state.engine.clone();
    blocking(move || {
        let Some(path) = rfd::FileDialog::new()
            .add_filter("PNG image", &["png"])
            .set_file_name(format!(
                "chiikawizator_{}.png",
                chrono::Local::now().format("%Y%m%d_%H%M%S")
            ))
            .save_file()
        else {
            return Ok(false);
        };
        engine.export(&job_id, &path)?;
        Ok(true)
    })
    .await
}
#[tauri::command]
fn window_action(action: String, window: tauri::WebviewWindow) -> AppResult<Value> {
    match action.as_str() {
        "minimize" => window.minimize(),
        "toggleMaximize" => {
            if window.is_maximized().unwrap_or(false) {
                window.unmaximize()
            } else {
                window.maximize()
            }
        }
        "close" => window.close(),
        "drag" => window.start_dragging(),
        _ => return Err("invalid_window_action".into()),
    }
    .map_err(|_| "window_action_failed".to_string())?;
    Ok(json!({"maximized":window.is_maximized().unwrap_or(false)}))
}
#[tauri::command]
fn ui_ready(
    mut report: Value,
    window: tauri::WebviewWindow,
    state: tauri::State<'_, AppState>,
) -> AppResult<()> {
    if let Some(path) = &state.smoke_report {
        // This private local test hook is enabled only by --smoke-report in offline mode.
        if let (Ok(Some(monitor)), Ok(position), Ok(size)) = (
            window.current_monitor(),
            window.outer_position(),
            window.outer_size(),
        ) {
            let work = monitor.work_area();
            report["nativeWindowFitsWorkArea"] = json!(
                position.x >= work.position.x
                    && position.y >= work.position.y
                    && i64::from(position.x) + i64::from(size.width)
                        <= i64::from(work.position.x) + i64::from(work.size.width)
                    && i64::from(position.y) + i64::from(size.height)
                        <= i64::from(work.position.y) + i64::from(work.size.height)
            );
            report["nativeSize"] = json!({"width":size.width,"height":size.height});
        }
        let bytes = serde_json::to_vec_pretty(&report).map_err(|_| "save_failed")?;
        if bytes.len() > 128 * 1024 {
            return Err("invalid_report".into());
        }
        std::fs::write(path, bytes).map_err(|_| "save_failed")?;
    }
    Ok(())
}
fn data_root() -> AppResult<PathBuf> {
    if std::env::var_os("CHIIKAWIZATOR_OFFLINE").is_some() {
        if let Some(path) = std::env::var_os("CHIIKAWIZATOR_TEST_DATA") {
            return Ok(PathBuf::from(path));
        }
    }
    Ok(directories::BaseDirs::new()
        .ok_or("storage_error")?
        .data_dir()
        .join("app.chiikawizator.studio"))
}
pub fn self_test() {
    let characters = &backend::CHARACTER_IDS[2..];
    let ok = characters
        .iter()
        .all(|id| backend::reference_bytes(id).is_some_and(|b| image::load_from_memory(b).is_ok()));
    println!(
        "{}",
        json!({"ok":ok,"version":env!("CARGO_PKG_VERSION"),"renderer":if cfg!(target_os="macos") {"WebKit + Anime.js"} else {"WebView2 + Anime.js"},
        "hasConfiguredKey":credentials::has_configured_key(),"model":"google/gemini-nano-banana-2.1",
        "characters":characters,"languages":["ru","en","ja"],"customTitlebar":true})
    );
    if !ok {
        std::process::exit(1);
    }
}
pub fn check_connection() {
    let result = tempfile::tempdir()
        .map_err(|_| "storage_error".to_owned())
        .and_then(|tmp| {
            let engine = Engine::new(tmp.path().to_path_buf())?;
            Ok((
                engine.quote(&GenerateRequest::default())?,
                engine.balance()?,
            ))
        });
    match result {
        Ok((quote, balance)) => println!(
            "{}",
            json!({"ok":true,"quote":quote,"available":balance,"currency":"RUB"})
        ),
        Err(code) => {
            println!("{}", json!({"ok":false,"error":code}));
            std::process::exit(1);
        }
    }
}
pub fn run() {
    let args: Vec<String> = std::env::args().collect();
    let offline = std::env::var_os("CHIIKAWIZATOR_OFFLINE").is_some();
    let smoke_report = if offline {
        args.windows(2)
            .find(|v| v[0] == "--smoke-report")
            .map(|v| PathBuf::from(&v[1]))
    } else {
        None
    };
    let builder = tauri::Builder::default()
        .plugin(tauri_plugin_single_instance::init(|app, _, _| {
            if let Some(window) = app.get_webview_window("main") {
                let _ = window.unminimize();
                let _ = window.set_focus();
            }
        }))
        .setup(move |app| {
            let root = data_root().map_err(std::io::Error::other)?;
            let engine = Engine::new(root.clone()).map_err(std::io::Error::other)?;
            app.manage(AppState {
                engine,
                root,
                offline,
                smoke_report,
                allowed_inputs: Arc::new(Mutex::new(HashSet::new())),
            });
            if let Some(window) = app.get_webview_window("main") {
                window_frame::fit_initial_window(&window);
                window_frame::apply(&window);
                let window_copy = window.clone();
                window.on_window_event(move |event| {
                    if matches!(
                        event,
                        tauri::WindowEvent::Resized(_)
                            | tauri::WindowEvent::ScaleFactorChanged { .. }
                    ) {
                        window_frame::apply(&window_copy);
                        let _ = window_copy.emit(
                            "window-state",
                            json!({"maximized":window_copy.is_maximized().unwrap_or(false)}),
                        );
                    }
                });
            }
            Ok(())
        })
        .invoke_handler(tauri::generate_handler![
            app_info,
            account,
            quote,
            list_jobs,
            generate,
            resume_job,
            restore_job,
            image_data,
            pick_images,
            save_image,
            window_action,
            ui_ready
        ]);
    builder
        .run(tauri::generate_context!())
        .expect("Unable to start Chiikawizator");
}
