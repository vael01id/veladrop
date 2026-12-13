fn main() {
    #[cfg(target_os = "windows")]
    compile_vcam_dll();

    #[cfg(feature = "tauri-ui")]
    tauri_build::build();
}

#[cfg(target_os = "windows")]
fn compile_vcam_dll() {
    use std::path::PathBuf;

    println!("cargo:rerun-if-changed=vcam/vela_vcam.cpp");
    println!("cargo:rerun-if-changed=vcam/vela_vcam.def");

    let out_dir = PathBuf::from(std::env::var("OUT_DIR").expect("OUT_DIR missing"));
    let manifest_dir = PathBuf::from(std::env::var("CARGO_MANIFEST_DIR").expect("CARGO_MANIFEST_DIR missing"));
    let src_cpp = manifest_dir.join("vcam").join("vela_vcam.cpp");
    let def_file = manifest_dir.join("vcam").join("vela_vcam.def");
    let obj_file = out_dir.join("vela_vcam.obj");
    let dll_file = out_dir.join("vela-vcam.dll");

    let target = std::env::var("TARGET").unwrap_or_else(|_| "x86_64-pc-windows-msvc".to_string());
    let cl = cc::windows_registry::find_tool(&target, "cl.exe")
        .expect("MSVC cl.exe not found; required to compile vela-vcam.dll");

    let mut cmd = cl.to_command();
    cmd.args([
        "/nologo",
        "/std:c++17",
        "/O1",
        "/Os",
        "/MT",
        "/LD",
        "/W3",
        "/EHsc",
        "/DNDEBUG",
        "/DUNICODE",
        "/D_UNICODE",
    ])
    .arg(format!("/Fo{}", obj_file.display()))
    .arg(format!("/Fe{}", dll_file.display()))
    .arg(&src_cpp)
    .arg("/link")
    .arg("/NOLOGO")
    .arg("/OPT:REF")
    .arg("/OPT:ICF")
    .arg(format!("/DEF:{}", def_file.display()))
    .args([
        "ole32.lib",
        "oleaut32.lib",
        "advapi32.lib",
        "mfplat.lib",
        "mfuuid.lib",
        "strmiids.lib",
        "uuid.lib",
        "user32.lib",
    ]);

    let output = cmd.output().expect("Failed to invoke MSVC cl.exe for vela-vcam.dll");
    if !output.status.success() {
        let stdout = String::from_utf8_lossy(&output.stdout);
        let stderr = String::from_utf8_lossy(&output.stderr);
        panic!("Failed to compile vela-vcam.dll:\nSTDOUT:\n{stdout}\nSTDERR:\n{stderr}");
    }
    assert!(
        dll_file.exists(),
        "vela-vcam.dll was not produced at {}",
        dll_file.display()
    );
}
