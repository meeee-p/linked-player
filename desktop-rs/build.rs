// Compiles the Slint UI, writes the build info (version, build number, Last.fm keys from the
// GitHub secrets, never from the repository) and, on Windows, the app icon.
use std::{env, fs, path::Path};

fn secret(name: &str) -> String {
    if let Ok(v) = env::var(name) {
        if !v.trim().is_empty() {
            return v.trim().replace('"', "");
        }
    }
    // local.properties, like the Kotlin apps
    let props = Path::new(env!("CARGO_MANIFEST_DIR")).join("../local.properties");
    if let Ok(text) = fs::read_to_string(props) {
        for line in text.lines() {
            if let Some((k, v)) = line.split_once('=') {
                if k.trim() == name {
                    return v.trim().replace('"', "");
                }
            }
        }
    }
    String::new()
}

fn main() {
    let style = slint_build::CompilerConfiguration::new().with_style("fluent".into());
    slint_build::compile_with_config("ui/app.slint", style).expect("Slint UI");

    let out = env::var("OUT_DIR").unwrap();
    let build = env::var("GITHUB_RUN_NUMBER").unwrap_or_else(|_| "0".into());
    let info = format!(
        "pub const VERSION: &str = {:?};\npub const BUILD: &str = {:?};\npub const LASTFM_API_KEY: &str = {:?};\npub const LASTFM_API_SECRET: &str = {:?};\n",
        env::var("CARGO_PKG_VERSION").unwrap(),
        build,
        secret("LASTFM_API_KEY"),
        secret("LASTFM_API_SECRET"),
    );
    fs::write(Path::new(&out).join("build_info.rs"), info).unwrap();
    println!("cargo:rerun-if-env-changed=GITHUB_RUN_NUMBER");
    println!("cargo:rerun-if-env-changed=LASTFM_API_KEY");
    println!("cargo:rerun-if-env-changed=LASTFM_API_SECRET");

    #[cfg(windows)]
    {
        let mut res = winresource::WindowsResource::new();
        res.set_icon("icon.ico");
        res.set("ProductName", "Linked Player");
        res.set("FileDescription", "Linked Player");
        let _ = res.compile();
    }
}
