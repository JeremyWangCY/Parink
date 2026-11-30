fn main() {
    tauri_build::build();
    // tauri-build 只通过 rustc-link-arg-bins 注入 Windows Common Controls v6 清单；
    // 仅暴露搜索路径给 lib 单元测试按需链接，避免重复注入 bin 导致 MSVC CVT1100 / LNK1123。
    #[cfg(windows)]
    if let Ok(out_dir) = std::env::var("OUT_DIR") {
        let dir = std::path::Path::new(&out_dir);
        if dir.join("resource.lib").exists() || dir.join("libresource.a").exists() {
            println!("cargo:rustc-link-search=native={}", dir.display());
        }
    }
}
