fn main() {
    tauri_build::build();
    // tauri-build 只通过 rustc-link-arg-bins 注入 Windows Common Controls v6 清单；
    // lib 单元测试二进制同样依赖 rfd / TaskDialogIndirect，因此同步透传给 tests。
    #[cfg(windows)]
    if let Ok(out_dir) = std::env::var("OUT_DIR") {
        let dir = std::path::Path::new(&out_dir);
        for name in ["libresource.a", "resource.lib"] {
            let candidate = dir.join(name);
            if candidate.exists() {
                println!("cargo:rustc-link-arg={}", candidate.display());
            }
        }
    }
}
