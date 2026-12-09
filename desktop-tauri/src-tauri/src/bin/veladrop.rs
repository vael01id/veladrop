//! Pure-Rust headless Vela daemon (`/usr/bin/veladrop`).
//! Zero GTK / WebKitGTK / Mesa / Vulkan in this process: idles at ~12-20 MB RSS.

#[cfg(not(target_os = "linux"))]
fn main() {}

#[cfg(target_os = "linux")]
use std::io::{BufRead, BufReader, Write};
use std::os::unix::net::UnixStream;
use std::time::Duration;
use vela_desktop_lib::core::VelaCore;
use vela_desktop_lib::linux_ipc::{ipc_socket_path, ClientHello, CliReply};

const VERSION: &str = env!("CARGO_PKG_VERSION");

fn print_help() {
    println!(
        "Vela {VERSION} — Celestial P2P file & clipboard bridge for Linux\n\
         \n\
         USAGE:\n\
           veladrop [OPTIONS]\n\
         \n\
         OPTIONS:\n\
           --background, --minimized   Start quietly in the system tray\n\
           --show                      Show the Vela popover on a running instance\n\
           --toggle-popover            Toggle the Vela popover on a running instance\n\
           --toggle-portal             Toggle the Top-Edge Celestial Portal on a running instance\n\
           --quit                      Quit the running Vela daemon\n\
           -V, --version               Print version and exit\n\
           -h, --help                  Print this help message and exit\n\
         \n\
         HYPRLAND KEYBIND TIP:\n\
           bind = CTRL SHIFT, B, exec, veladrop --toggle-portal"
    );
}

fn try_send_cli_action(action: &str) -> Result<CliReply, std::io::Error> {
    let sock = ipc_socket_path();
    let mut stream = UnixStream::connect(&sock)?;
    stream.set_read_timeout(Some(Duration::from_secs(3)))?;
    let hello = ClientHello::Cli {
        action: action.to_string(),
    };
    let line = serde_json::to_string(&hello).unwrap_or_default() + "\n";
    stream.write_all(line.as_bytes())?;
    stream.flush()?;

    let mut reader = BufReader::new(stream);
    let mut reply_line = String::new();
    reader.read_line(&mut reply_line)?;
    Ok(
        serde_json::from_str::<CliReply>(reply_line.trim()).unwrap_or(CliReply {
            ok: true,
            message: None,
        }),
    )
}

#[cfg(target_os = "linux")]
fn main() {
    #[cfg(target_env = "gnu")]
    unsafe {
        // Restrict glibc malloc to 1 arena so helper threads don't reserve extra 64MB virtual arenas / heap pages.
        libc::mallopt(-8, 1);
    }

    let args: Vec<String> = std::env::args().collect();
    if args.iter().any(|a| a == "--version" || a == "-V") {
        println!("veladrop {VERSION}");
        return;
    }
    if args.iter().any(|a| a == "--help" || a == "-h") {
        print_help();
        return;
    }

    let start_background = args
        .iter()
        .any(|a| a == "--background" || a == "--minimized");
    let toggle_portal = args.iter().any(|a| a == "--toggle-portal");
    let toggle_popover = args.iter().any(|a| a == "--toggle-popover");
    let show_only = args.iter().any(|a| a == "--show");
    let quit_cmd = args.iter().any(|a| a == "--quit");

    let cli_action = if quit_cmd {
        "quit"
    } else if toggle_portal {
        "toggle_portal"
    } else if toggle_popover {
        "toggle_popover"
    } else if start_background {
        "background"
    } else if show_only {
        "show_popover"
    } else {
        "show_popover"
    };

    match try_send_cli_action(cli_action) {
        Ok(reply) => {
            if let Some(msg) = reply.message {
                println!("{msg}");
            }
            if !reply.ok {
                std::process::exit(1);
            }
            return;
        }
        Err(e) => {
            if quit_cmd {
                println!("Vela is not running.");
                return;
            }
            if toggle_portal {
                eprintln!("Vela is not running yet; start veladrop first.");
                std::process::exit(1);
            }
            if e.kind() == std::io::ErrorKind::ConnectionRefused {
                let _ = std::fs::remove_file(ipc_socket_path());
            }
        }
    }

    let rt = tokio::runtime::Builder::new_current_thread()
        .max_blocking_threads(2)
        .enable_all()
        .build()
        .expect("Failed to build Vela Tokio runtime");

    rt.block_on(async move {
        vela_desktop_lib::tls::init_crypto_provider();
        let (core, event_rx) = VelaCore::initialize();
        core.start_daemon(event_rx, start_background);

        let quit_notify = core.ui_bridge.quit_notify.clone();
        tokio::select! {
            _ = quit_notify.notified() => {}
            _ = wait_for_termination_signal() => {}
        }

        core.ui_bridge.force_shutdown_ui().await;
        core.shutdown();
        let _ = std::fs::remove_file(ipc_socket_path());
    });
}

async fn wait_for_termination_signal() {
    #[cfg(unix)]
    {
        use tokio::signal::unix::{signal, SignalKind};
        let mut sigterm = signal(SignalKind::terminate()).ok();
        let mut sigint = signal(SignalKind::interrupt()).ok();
        tokio::select! {
            _ = async {
                if let Some(ref mut s) = sigterm {
                    let _ = s.recv().await;
                } else {
                    std::future::pending::<()>().await;
                }
            } => {}
            _ = async {
                if let Some(ref mut s) = sigint {
                    let _ = s.recv().await;
                } else {
                    std::future::pending::<()>().await;
                }
            } => {}
        }
    }
}
