use std::fs;
use std::path::Path;

fn main() {
    let props_path = Path::new("../version.properties");
    println!("cargo:rerun-if-changed=../version.properties");

    let mut version_base = String::from("0.0.0");
    if let Ok(content) = fs::read_to_string(props_path) {
        for line in content.lines() {
            let trimmed = line.trim();
            if trimmed.is_empty() || trimmed.starts_with('#') {
                continue;
            }
            if let Some((k, v)) = trimmed.split_once('=') {
                if k.trim() == "versionBase" {
                    let val = v.trim();
                    if !val.is_empty() {
                        version_base = val.to_string();
                    }
                }
            }
        }
    }

    println!("cargo:rustc-env=LAUNCHER_VERSION_BASE={}", version_base);
}
