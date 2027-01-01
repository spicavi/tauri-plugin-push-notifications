#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    tauri::Builder::default()
        .plugin(tauri_plugin_push_notifications::init())
        .run(tauri::generate_context!())
        .expect("error while running the example app");
}
