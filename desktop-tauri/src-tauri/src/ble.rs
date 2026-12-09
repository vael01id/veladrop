//! Native WinRT BLE Proximity service & EMA-RSSI FSM (owned by @rust-win32-worker).
//! Company ID 0xFB01, 18-byte Vela payload, 100% native Windows.Devices.Bluetooth.Advertisement.

use std::collections::{HashMap, VecDeque};
use std::sync::{Arc, Mutex};

use crate::protocol::{now_ms, BleProximityStatus};

pub const BLE_COMPANY_ID: u16 = 0xFB01;
pub const BLE_PAYLOAD_LEN: usize = 18;
pub const BLE_MAGIC_0: u8 = 0x56;
pub const BLE_MAGIC_1: u8 = 0x4C;
pub const BLE_FLAG_IS_PC: u8 = 0x01;
pub const BLE_FLAG_HAS_PAIRED: u8 = 0x02;
pub const BLE_FLAG_HAS_LAN_IPV4: u8 = 0x04;
pub const BLE_DEFAULT_TX_POWER: i8 = -59;

const EMA_ALPHA: f64 = 0.35;
const WINDOW_MS: u64 = 1800;
const SILENCE_TIMEOUT_MS: u64 = 6000;
const APPROACH_DELTA_DBM: f64 = 8.0;
const APPROACH_MIN_RSSI_DBM: f64 = -62.0;
const LOCK_RSSI_DBM: f64 = -58.0;
const LOCK_HOLD_MS: u64 = 450;
const DIRECT_CLOSE_RSSI_DBM: f64 = -56.0;
const DIRECT_CLOSE_HOLD_MS: u64 = 800;
const COOLDOWN_MS: u64 = 60_000;

#[derive(Debug, Clone)]
pub struct EncodeBleBeaconOptions {
    pub device_id: String,
    pub is_pc: bool,
    pub has_paired_peers: bool,
    pub lan_ip: Option<String>,
    pub http_port: u16,
    pub tx_power: Option<i8>,
    pub nonce: Option<u16>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DecodedBleBeacon {
    pub kind: String,
    pub has_paired_peers: bool,
    pub has_valid_lan_ipv4: bool,
    pub device_id_hash: String,
    pub tx_power: i8,
    pub lan_ip: String,
    pub http_port: u16,
    pub nonce: u16,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ProximityState {
    Idle,
    Detected,
    Approaching,
    ProximityLocked,
    Cooldown,
}

#[derive(Debug, Clone)]
pub struct ProximityIngestResult {
    pub device_id_hash: String,
    pub state: ProximityState,
    pub triggered: bool,
    pub ema_rssi: f64,
    pub window_min_ema: f64,
    pub delta_dbm: f64,
    pub beacon: DecodedBleBeacon,
}

#[derive(Debug, Clone)]
pub enum BleEvent {
    Status {
        status: BleProximityStatus,
        detail: String,
    },
    ProximityLocked {
        device_id_hash: String,
        beacon: DecodedBleBeacon,
        ema_rssi: f64,
    },
    Seen {
        rssi: i16,
        beacon: DecodedBleBeacon,
    },
}

pub fn compute_device_id_hash_bytes(device_id: &str) -> [u8; 6] {
    use sha2::{Digest, Sha256};
    let digest = Sha256::digest(device_id.as_bytes());
    let mut out = [0u8; 6];
    out.copy_from_slice(&digest[..6]);
    out
}

pub fn compute_device_id_hash_hex(device_id: &str) -> String {
    hex::encode(compute_device_id_hash_bytes(device_id))
}

fn parse_ipv4_octets(ip: Option<&str>) -> Option<[u8; 4]> {
    let raw = ip?.trim();
    if raw.is_empty() {
        return None;
    }
    let mut parts = raw.split('.');
    let mut octets = [0u8; 4];
    for slot in &mut octets {
        let p = parts.next()?;
        if p.is_empty() || p.len() > 3 || !p.bytes().all(|b| b.is_ascii_digit()) {
            return None;
        }
        *slot = p.parse::<u8>().ok()?;
    }
    if parts.next().is_some() {
        return None;
    }
    if octets == [0, 0, 0, 0] {
        return None;
    }
    Some(octets)
}

pub fn encode_ble_beacon(opts: &EncodeBleBeaconOptions) -> [u8; BLE_PAYLOAD_LEN] {
    let mut buf = [0u8; BLE_PAYLOAD_LEN];
    let ipv4 = parse_ipv4_octets(opts.lan_ip.as_deref());

    let mut flags: u8 = 0;
    if opts.is_pc {
        flags |= BLE_FLAG_IS_PC;
    }
    if opts.has_paired_peers {
        flags |= BLE_FLAG_HAS_PAIRED;
    }
    if ipv4.is_some() {
        flags |= BLE_FLAG_HAS_LAN_IPV4;
    }

    buf[0] = BLE_MAGIC_0;
    buf[1] = BLE_MAGIC_1;
    buf[2] = flags;

    let hash = compute_device_id_hash_bytes(&opts.device_id);
    buf[3..9].copy_from_slice(&hash);

    let tx_power = opts.tx_power.unwrap_or(BLE_DEFAULT_TX_POWER);
    buf[9] = tx_power as u8;

    if let Some(ip) = ipv4 {
        buf[10..14].copy_from_slice(&ip);
    }

    buf[14..16].copy_from_slice(&opts.http_port.to_be_bytes());
    let nonce = opts.nonce.unwrap_or_else(rand::random::<u16>);
    buf[16..18].copy_from_slice(&nonce.to_be_bytes());
    buf
}

pub fn decode_ble_beacon(bytes: &[u8]) -> Option<DecodedBleBeacon> {
    if bytes.len() != BLE_PAYLOAD_LEN {
        return None;
    }
    if bytes[0] != BLE_MAGIC_0 || bytes[1] != BLE_MAGIC_1 {
        return None;
    }

    let flags = bytes[2];
    let is_pc = (flags & BLE_FLAG_IS_PC) != 0;
    let has_paired_peers = (flags & BLE_FLAG_HAS_PAIRED) != 0;
    let has_ip_flag = (flags & BLE_FLAG_HAS_LAN_IPV4) != 0;

    let device_id_hash = hex::encode(&bytes[3..9]);
    let tx_power = bytes[9] as i8;

    let ip_non_zero = bytes[10] != 0 || bytes[11] != 0 || bytes[12] != 0 || bytes[13] != 0;
    let has_valid_lan_ipv4 = has_ip_flag && ip_non_zero;
    let lan_ip = if has_valid_lan_ipv4 {
        format!("{}.{}.{}.{}", bytes[10], bytes[11], bytes[12], bytes[13])
    } else {
        String::new()
    };

    let http_port = u16::from_be_bytes([bytes[14], bytes[15]]);
    let nonce = u16::from_be_bytes([bytes[16], bytes[17]]);

    Some(DecodedBleBeacon {
        kind: if is_pc { "pc" } else { "android" }.to_string(),
        has_paired_peers,
        has_valid_lan_ipv4,
        device_id_hash,
        tx_power,
        lan_ip,
        http_port,
        nonce,
    })
}

struct RssiSample {
    ts: u64,
    ema: f64,
}

struct PeerTrack {
    state: ProximityState,
    ema_rssi: Option<f64>,
    samples: VecDeque<RssiSample>,
    last_seen_ms: u64,
    lock_hold_start_ms: Option<u64>,
    close_hold_start_ms: Option<u64>,
    cooldown_until_ms: u64,
}

impl PeerTrack {
    fn new(now: u64) -> Self {
        Self {
            state: ProximityState::Idle,
            ema_rssi: None,
            samples: VecDeque::new(),
            last_seen_ms: now,
            lock_hold_start_ms: None,
            close_hold_start_ms: None,
            cooldown_until_ms: 0,
        }
    }
}

pub struct BleProximityEngine {
    self_hash: Option<String>,
    tracks: HashMap<String, PeerTrack>,
}

impl BleProximityEngine {
    pub fn new(self_device_id: Option<String>) -> Self {
        let self_hash = self_device_id
            .filter(|s| !s.is_empty())
            .map(|id| compute_device_id_hash_hex(&id));
        Self {
            self_hash,
            tracks: HashMap::new(),
        }
    }

    pub fn ingest(
        &mut self,
        beacon: DecodedBleBeacon,
        rssi: f64,
        now: u64,
    ) -> Option<ProximityIngestResult> {
        let key = beacon.device_id_hash.to_ascii_lowercase();
        if self.self_hash.as_deref() == Some(key.as_str()) {
            return None;
        }
        if !rssi.is_finite() || rssi >= 0.0 || rssi < -120.0 {
            return None;
        }

        let track = self
            .tracks
            .entry(key.clone())
            .or_insert_with(|| PeerTrack::new(now));

        if track.state == ProximityState::Cooldown {
            if now < track.cooldown_until_ms {
                let ema = match track.ema_rssi {
                    None => rssi,
                    Some(prev) => EMA_ALPHA * rssi + (1.0 - EMA_ALPHA) * prev,
                };
                track.ema_rssi = Some(ema);
                track.last_seen_ms = now;
                return Some(ProximityIngestResult {
                    device_id_hash: key,
                    state: ProximityState::Cooldown,
                    triggered: false,
                    ema_rssi: ema,
                    window_min_ema: ema,
                    delta_dbm: 0.0,
                    beacon,
                });
            }
            track.state = ProximityState::Idle;
            track.ema_rssi = None;
            track.samples.clear();
            track.lock_hold_start_ms = None;
            track.close_hold_start_ms = None;
            track.cooldown_until_ms = 0;
        } else if track.state != ProximityState::Idle
            && now.saturating_sub(track.last_seen_ms) > SILENCE_TIMEOUT_MS
        {
            track.state = ProximityState::Idle;
            track.ema_rssi = None;
            track.samples.clear();
            track.lock_hold_start_ms = None;
            track.close_hold_start_ms = None;
        }

        let ema = match track.ema_rssi {
            None => rssi,
            Some(prev) => EMA_ALPHA * rssi + (1.0 - EMA_ALPHA) * prev,
        };
        track.ema_rssi = Some(ema);
        track.last_seen_ms = now;

        if ema >= DIRECT_CLOSE_RSSI_DBM {
            track.close_hold_start_ms.get_or_insert(now);
        } else {
            track.close_hold_start_ms = None;
        }

        track.samples.push_back(RssiSample { ts: now, ema });
        let min_ts = now.saturating_sub(WINDOW_MS);
        while track.samples.len() > 1 {
            if let Some(front) = track.samples.front() {
                if front.ts < min_ts {
                    track.samples.pop_front();
                    continue;
                }
            }
            break;
        }

        let mut window_min_ema = ema;
        for s in &track.samples {
            if s.ema < window_min_ema {
                window_min_ema = s.ema;
            }
        }
        let delta_dbm = ema - window_min_ema;

        if track.state == ProximityState::Idle {
            track.state = ProximityState::Detected;
            return Some(ProximityIngestResult {
                device_id_hash: key,
                state: ProximityState::Detected,
                triggered: false,
                ema_rssi: ema,
                window_min_ema,
                delta_dbm,
                beacon,
            });
        }

        let direct_close_ready = track
            .close_hold_start_ms
            .is_some_and(|start| now.saturating_sub(start) >= DIRECT_CLOSE_HOLD_MS);

        if direct_close_ready {
            track.state = ProximityState::Cooldown;
            track.cooldown_until_ms = now.saturating_add(COOLDOWN_MS);
            track.lock_hold_start_ms = None;
            track.close_hold_start_ms = None;
            track.samples.clear();
            return Some(ProximityIngestResult {
                device_id_hash: key,
                state: ProximityState::ProximityLocked,
                triggered: true,
                ema_rssi: ema,
                window_min_ema,
                delta_dbm,
                beacon,
            });
        }

        if track.state == ProximityState::Detected {
            if delta_dbm >= APPROACH_DELTA_DBM && ema >= APPROACH_MIN_RSSI_DBM {
                track.state = ProximityState::Approaching;
                track.lock_hold_start_ms = if ema >= LOCK_RSSI_DBM {
                    Some(now)
                } else {
                    None
                };
            }
            return Some(ProximityIngestResult {
                device_id_hash: key,
                state: track.state,
                triggered: false,
                ema_rssi: ema,
                window_min_ema,
                delta_dbm,
                beacon,
            });
        }

        if track.state == ProximityState::Approaching {
            if ema < APPROACH_MIN_RSSI_DBM - 6.0 {
                track.state = ProximityState::Detected;
                track.lock_hold_start_ms = None;
            } else if ema >= LOCK_RSSI_DBM {
                let start = *track.lock_hold_start_ms.get_or_insert(now);
                if now.saturating_sub(start) >= LOCK_HOLD_MS {
                    track.state = ProximityState::Cooldown;
                    track.cooldown_until_ms = now.saturating_add(COOLDOWN_MS);
                    track.lock_hold_start_ms = None;
                    track.close_hold_start_ms = None;
                    track.samples.clear();
                    return Some(ProximityIngestResult {
                        device_id_hash: key,
                        state: ProximityState::ProximityLocked,
                        triggered: true,
                        ema_rssi: ema,
                        window_min_ema,
                        delta_dbm,
                        beacon,
                    });
                }
            } else {
                track.lock_hold_start_ms = None;
            }
        }

        Some(ProximityIngestResult {
            device_id_hash: key,
            state: track.state,
            triggered: false,
            ema_rssi: ema,
            window_min_ema,
            delta_dbm,
            beacon,
        })
    }

    pub fn trigger_cooldown(&mut self, device_id_hash: &str, now: u64) {
        let key = device_id_hash.to_ascii_lowercase();
        let track = self
            .tracks
            .entry(key)
            .or_insert_with(|| PeerTrack::new(now));
        track.state = ProximityState::Cooldown;
        track.cooldown_until_ms = now.saturating_add(COOLDOWN_MS);
        track.lock_hold_start_ms = None;
        track.close_hold_start_ms = None;
        track.samples.clear();
        track.last_seen_ms = now;
    }

    pub fn clear_cooldown(&mut self, device_id_hash: &str) {
        let key = device_id_hash.to_ascii_lowercase();
        if let Some(t) = self.tracks.get(&key) {
            if t.state == ProximityState::Cooldown {
                self.tracks.remove(&key);
            }
        }
    }

    pub fn prune(&mut self, now: u64) {
        self.tracks.retain(|_, t| {
            if t.state == ProximityState::Cooldown {
                now < t.cooldown_until_ms
            } else {
                now.saturating_sub(t.last_seen_ms) <= SILENCE_TIMEOUT_MS
            }
        });
    }
}

type EventCallback = Arc<dyn Fn(BleEvent) + Send + Sync + 'static>;

#[cfg(windows)]
mod winrt_ble {
    use super::*;
    use windows::Devices::Bluetooth::Advertisement::{
        BluetoothLEAdvertisementPublisher, BluetoothLEAdvertisementPublisherStatus,
        BluetoothLEAdvertisementPublisherStatusChangedEventArgs,
        BluetoothLEAdvertisementReceivedEventArgs, BluetoothLEAdvertisementWatcher,
        BluetoothLEAdvertisementWatcherStatus, BluetoothLEAdvertisementWatcherStoppedEventArgs,
        BluetoothLEManufacturerData, BluetoothLEScanningMode,
    };
    use windows::Devices::Bluetooth::BluetoothError;
    use windows::Foundation::{EventRegistrationToken, TypedEventHandler};
    use windows::Storage::Streams::{DataReader, DataWriter};

    fn classify_bluetooth_error(err: BluetoothError) -> BleProximityStatus {
        if err == BluetoothError::RadioNotAvailable
            || err == BluetoothError::DisabledByUser
            || err == BluetoothError::DisabledByPolicy
        {
            BleProximityStatus::Disabled
        } else {
            BleProximityStatus::Unavailable
        }
    }

    struct ActivePublisher {
        publisher: BluetoothLEAdvertisementPublisher,
        status_token: EventRegistrationToken,
    }

    struct ActiveWatcher {
        watcher: BluetoothLEAdvertisementWatcher,
        received_token: EventRegistrationToken,
        stopped_token: EventRegistrationToken,
    }

    struct BleShared {
        status: Mutex<(BleProximityStatus, String)>,
        engine: Mutex<BleProximityEngine>,
        on_event: EventCallback,
    }

    impl BleShared {
        fn emit_status(&self, status: BleProximityStatus, detail: impl Into<String>) {
            let detail = detail.into();
            if let Ok(mut guard) = self.status.lock() {
                *guard = (status, detail.clone());
            }
            (self.on_event)(BleEvent::Status { status, detail });
        }
    }

    struct BleRuntime {
        publisher: Option<ActivePublisher>,
        watcher: Option<ActiveWatcher>,
    }

    pub struct BleService {
        shared: Arc<BleShared>,
        runtime: Mutex<BleRuntime>,
    }

    impl BleService {
        pub fn new(
            self_device_id: String,
            on_event: impl Fn(BleEvent) + Send + Sync + 'static,
        ) -> Self {
            Self {
                shared: Arc::new(BleShared {
                    status: Mutex::new((BleProximityStatus::Disabled, "idle".to_string())),
                    engine: Mutex::new(BleProximityEngine::new(Some(self_device_id))),
                    on_event: Arc::new(on_event),
                }),
                runtime: Mutex::new(BleRuntime {
                    publisher: None,
                    watcher: None,
                }),
            }
        }

        fn teardown_publisher(rt: &mut BleRuntime) {
            if let Some(active) = rt.publisher.take() {
                let _ = active.publisher.RemoveStatusChanged(active.status_token);
                let _ = active.publisher.Stop();
            }
        }

        fn teardown_watcher(rt: &mut BleRuntime) {
            if let Some(active) = rt.watcher.take() {
                let _ = active.watcher.RemoveReceived(active.received_token);
                let _ = active.watcher.RemoveStopped(active.stopped_token);
                let _ = active.watcher.Stop();
            }
        }

        fn create_and_start_watcher(shared: &Arc<BleShared>) -> windows::core::Result<ActiveWatcher> {
            let watcher = BluetoothLEAdvertisementWatcher::new()?;
            watcher.SetScanningMode(BluetoothLEScanningMode::Active)?;

            let filter_mfg = BluetoothLEManufacturerData::new()?;
            filter_mfg.SetCompanyId(BLE_COMPANY_ID)?;
            let empty_writer = DataWriter::new()?;
            let empty_buf = empty_writer.DetachBuffer()?;
            filter_mfg.SetData(&empty_buf)?;
            watcher
                .AdvertisementFilter()?
                .Advertisement()?
                .ManufacturerData()?
                .Append(&filter_mfg)?;

            let shared_rx = Arc::clone(shared);
            let received_handler = TypedEventHandler::<
                BluetoothLEAdvertisementWatcher,
                BluetoothLEAdvertisementReceivedEventArgs,
            >::new(move |_sender, args| {
                let Some(args) = args.as_ref() else {
                    return Ok(());
                };
                let rssi = match args.RawSignalStrengthInDBm() {
                    Ok(v) => v,
                    Err(_) => return Ok(()),
                };
                let Ok(adv) = args.Advertisement() else {
                    return Ok(());
                };
                let Ok(mfg_list) = adv.ManufacturerData() else {
                    return Ok(());
                };
                let count = mfg_list.Size().unwrap_or(0);
                for i in 0..count {
                    let Ok(md) = mfg_list.GetAt(i) else {
                        continue;
                    };
                    if md.CompanyId().unwrap_or(0) != BLE_COMPANY_ID {
                        continue;
                    }
                    let Ok(data) = md.Data() else {
                        continue;
                    };
                    if data.Length().unwrap_or(0) as usize != BLE_PAYLOAD_LEN {
                        continue;
                    }
                    let Ok(reader) = DataReader::FromBuffer(&data) else {
                        continue;
                    };
                    let mut bytes = [0u8; BLE_PAYLOAD_LEN];
                    if reader.ReadBytes(&mut bytes).is_err() {
                        continue;
                    }
                    let Some(beacon) = decode_ble_beacon(&bytes) else {
                        continue;
                    };

                    (shared_rx.on_event)(BleEvent::Seen {
                        rssi,
                        beacon: beacon.clone(),
                    });

                    let locked = {
                        let ts = now_ms();
                        let Ok(mut eng) = shared_rx.engine.lock() else {
                            continue;
                        };
                        eng.prune(ts);
                        eng.ingest(beacon, rssi as f64, ts)
                            .filter(|r| r.triggered)
                    };

                    if let Some(res) = locked {
                        (shared_rx.on_event)(BleEvent::ProximityLocked {
                            device_id_hash: res.device_id_hash,
                            beacon: res.beacon,
                            ema_rssi: res.ema_rssi,
                        });
                    }
                }
                Ok(())
            });
            let received_token = watcher.Received(&received_handler)?;

            let shared_stop = Arc::clone(shared);
            let stopped_handler = TypedEventHandler::<
                BluetoothLEAdvertisementWatcher,
                BluetoothLEAdvertisementWatcherStoppedEventArgs,
            >::new(move |_sender, args| {
                if let Some(args) = args.as_ref() {
                    if let Ok(err) = args.Error() {
                        if err != BluetoothError::Success {
                            let status = classify_bluetooth_error(err);
                            shared_stop.emit_status(status, format!("watcher_{:?}", err));
                        }
                    }
                }
                Ok(())
            });
            let stopped_token = watcher.Stopped(&stopped_handler)?;

            watcher.Start()?;
            Ok(ActiveWatcher {
                watcher,
                received_token,
                stopped_token,
            })
        }

        fn create_and_start_publisher(
            shared: &Arc<BleShared>,
            payload: &[u8; BLE_PAYLOAD_LEN],
        ) -> windows::core::Result<ActivePublisher> {
            let publisher = BluetoothLEAdvertisementPublisher::new()?;
            let mfg = BluetoothLEManufacturerData::new()?;
            mfg.SetCompanyId(BLE_COMPANY_ID)?;

            let writer = DataWriter::new()?;
            writer.WriteBytes(payload)?;
            let buf = writer.DetachBuffer()?;
            mfg.SetData(&buf)?;

            publisher.Advertisement()?.ManufacturerData()?.Append(&mfg)?;

            let shared_st = Arc::clone(shared);
            let status_handler = TypedEventHandler::<
                BluetoothLEAdvertisementPublisher,
                BluetoothLEAdvertisementPublisherStatusChangedEventArgs,
            >::new(move |_sender, args| {
                let Some(args) = args.as_ref() else {
                    return Ok(());
                };
                if let Ok(st) = args.Status() {
                    if st == BluetoothLEAdvertisementPublisherStatus::Started {
                        shared_st.emit_status(BleProximityStatus::Available, "publisher_started");
                    } else if st == BluetoothLEAdvertisementPublisherStatus::Aborted {
                        let err = args.Error().unwrap_or(BluetoothError::OtherError);
                        let status = classify_bluetooth_error(err);
                        shared_st.emit_status(status, format!("publisher_{:?}", err));
                    }
                }
                Ok(())
            });
            let status_token = publisher.StatusChanged(&status_handler)?;

            publisher.Start()?;
            Ok(ActivePublisher {
                publisher,
                status_token,
            })
        }

        pub fn start(&self, opts: EncodeBleBeaconOptions) {
            let payload = encode_ble_beacon(&opts);
            let outcome = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
                let Ok(mut rt) = self.runtime.lock() else {
                    return (
                        BleProximityStatus::Unavailable,
                        "ble_lock_poisoned".to_string(),
                        true,
                    );
                };

                // Restart publisher cleanly with updated 18-byte beacon payload.
                Self::teardown_publisher(&mut rt);

                let mut watcher_ok = false;
                let mut watcher_err = String::new();
                let need_new_watcher = match rt.watcher.as_ref() {
                    None => true,
                    Some(w) => match w.watcher.Status() {
                        Ok(BluetoothLEAdvertisementWatcherStatus::Started) => {
                            watcher_ok = true;
                            false
                        }
                        Ok(BluetoothLEAdvertisementWatcherStatus::Created) => {
                            match w.watcher.Start() {
                                Ok(()) => {
                                    watcher_ok = true;
                                    false
                                }
                                Err(e) => {
                                    watcher_err = format!("watcher_0x{:08X}", e.code().0 as u32);
                                    true
                                }
                            }
                        }
                        _ => true,
                    },
                };

                if need_new_watcher {
                    Self::teardown_watcher(&mut rt);
                    match Self::create_and_start_watcher(&self.shared) {
                        Ok(active_w) => {
                            rt.watcher = Some(active_w);
                            watcher_ok = true;
                        }
                        Err(e) => {
                            watcher_err = format!("watcher_0x{:08X}", e.code().0 as u32);
                        }
                    }
                }

                let mut publisher_ok = false;
                let mut publisher_err = String::new();
                match Self::create_and_start_publisher(&self.shared, &payload) {
                    Ok(active_p) => {
                        rt.publisher = Some(active_p);
                        publisher_ok = true;
                    }
                    Err(e) => {
                        publisher_err = format!("publisher_0x{:08X}", e.code().0 as u32);
                    }
                }

                if watcher_ok && publisher_ok {
                    (
                        BleProximityStatus::Available,
                        "advertising_and_scanning".to_string(),
                        true,
                    )
                } else if watcher_ok {
                    (
                        BleProximityStatus::Available,
                        "scanning_only".to_string(),
                        true,
                    )
                } else if !publisher_ok {
                    let detail = if !publisher_err.is_empty() {
                        publisher_err
                    } else if !watcher_err.is_empty() {
                        watcher_err
                    } else {
                        "start_failed".to_string()
                    };
                    (BleProximityStatus::Unavailable, detail, true)
                } else {
                    // Publisher started; StatusChanged callback will emit Started or Aborted
                    (
                        BleProximityStatus::Available,
                        "publisher_starting".to_string(),
                        false,
                    )
                }
            }));

            match outcome {
                Ok((status, detail, should_emit)) => {
                    if should_emit {
                        self.shared.emit_status(status, detail);
                    } else if let Ok(mut guard) = self.shared.status.lock() {
                        *guard = (status, detail);
                    }
                }
                Err(_) => {
                    self.shared
                        .emit_status(BleProximityStatus::Unavailable, "winrt_init_panic");
                }
            }
        }

        pub fn update_beacon(&self, opts: EncodeBleBeaconOptions) {
            self.start(opts);
        }

        pub fn stop(&self) {
            let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
                if let Ok(mut rt) = self.runtime.lock() {
                    Self::teardown_publisher(&mut rt);
                    Self::teardown_watcher(&mut rt);
                }
            }));
            self.shared
                .emit_status(BleProximityStatus::Disabled, "stopped");
        }

        pub fn status(&self) -> (BleProximityStatus, String) {
            self.shared
                .status
                .lock()
                .map(|g| g.clone())
                .unwrap_or_else(|_| (BleProximityStatus::Unavailable, "lock_error".to_string()))
        }
    }

    impl Drop for BleService {
        fn drop(&mut self) {
            let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
                if let Ok(mut rt) = self.runtime.lock() {
                    Self::teardown_publisher(&mut rt);
                    Self::teardown_watcher(&mut rt);
                }
            }));
        }
    }
}

#[cfg(not(windows))]
mod winrt_ble {
    use super::*;

    pub struct BleService {
        on_event: EventCallback,
    }

    impl BleService {
        pub fn new(
            _self_device_id: String,
            on_event: impl Fn(BleEvent) + Send + Sync + 'static,
        ) -> Self {
            Self {
                on_event: Arc::new(on_event),
            }
        }

        pub fn start(&self, _opts: EncodeBleBeaconOptions) {
            (self.on_event)(BleEvent::Status {
                status: BleProximityStatus::Unavailable,
                detail: "windows_only".to_string(),
            });
        }

        pub fn update_beacon(&self, opts: EncodeBleBeaconOptions) {
            self.start(opts);
        }

        pub fn stop(&self) {
            (self.on_event)(BleEvent::Status {
                status: BleProximityStatus::Disabled,
                detail: "stopped".to_string(),
            });
        }

        pub fn status(&self) -> (BleProximityStatus, String) {
            (BleProximityStatus::Unavailable, "windows_only".to_string())
        }
    }
}

pub use winrt_ble::BleService;

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn beacon_encode_decode_roundtrip_matches_protocol() {
        let payload = encode_ble_beacon(&EncodeBleBeaconOptions {
            device_id: "pc-test-device-123".to_string(),
            is_pc: true,
            has_paired_peers: true,
            lan_ip: Some("192.168.1.42".to_string()),
            http_port: 3102,
            tx_power: Some(-59),
            nonce: Some(0xABCD),
        });
        assert_eq!(payload.len(), 18);
        assert_eq!(payload[0], 0x56);
        assert_eq!(payload[1], 0x4C);
        assert_eq!(payload[2], 0x07); // PC | HAS_PAIRED | HAS_LAN_IPV4

        let decoded = decode_ble_beacon(&payload).expect("valid beacon");
        assert_eq!(decoded.kind, "pc");
        assert!(decoded.has_paired_peers);
        assert!(decoded.has_valid_lan_ipv4);
        assert_eq!(decoded.device_id_hash, compute_device_id_hash_hex("pc-test-device-123"));
        assert_eq!(decoded.tx_power, -59);
        assert_eq!(decoded.lan_ip, "192.168.1.42");
        assert_eq!(decoded.http_port, 3102);
        assert_eq!(decoded.nonce, 0xABCD);
    }

    #[test]
    fn decode_rejects_bad_magic_or_length() {
        assert!(decode_ble_beacon(&[0u8; 17]).is_none());
        let mut bad = [0u8; 18];
        bad[0] = 0x56;
        bad[1] = 0x00;
        assert!(decode_ble_beacon(&bad).is_none());
    }

    #[test]
    fn fsm_approach_locks_at_minus58_and_enters_cooldown() {
        let mut eng = BleProximityEngine::new(Some("self-pc".to_string()));
        let phone = decode_ble_beacon(&encode_ble_beacon(&EncodeBleBeaconOptions {
            device_id: "garnet-phone".to_string(),
            is_pc: false,
            has_paired_peers: true,
            lan_ip: Some("192.168.1.88".to_string()),
            http_port: 3103,
            tx_power: Some(-59),
            nonce: Some(1),
        }))
        .unwrap();

        // First sighting -> Detected (-74 dBm)
        let r1 = eng.ingest(phone.clone(), -74.0, 1000).unwrap();
        assert_eq!(r1.state, ProximityState::Detected);
        assert!(!r1.triggered);

        // Rapid approach rising >= +8 dBm and crossing -62 dBm -> Approaching
        let _ = eng.ingest(phone.clone(), -58.0, 1200).unwrap();
        let r3 = eng.ingest(phone.clone(), -48.0, 1400).unwrap();
        assert_eq!(r3.state, ProximityState::Approaching);

        // Cross & hold EMA >= -58 dBm (below direct-close -56 dBm!) for >= 450ms -> ProximityLocked
        let r_cross = eng.ingest(phone.clone(), -50.0, 1600).unwrap();
        assert_eq!(r_cross.state, ProximityState::Approaching);
        assert!(r_cross.ema_rssi >= -58.0 && r_cross.ema_rssi < -56.0);
        let r_hold = eng.ingest(phone.clone(), -57.0, 1900).unwrap();
        assert_eq!(r_hold.state, ProximityState::Approaching);
        assert!(!r_hold.triggered);
        let r_lock = eng.ingest(phone.clone(), -57.0, 2100).unwrap();
        assert_eq!(r_lock.state, ProximityState::ProximityLocked);
        assert!(r_lock.triggered);

        // Immediately after lock -> Cooldown suppresses re-trigger
        let r_cool = eng.ingest(phone.clone(), -52.0, 2400).unwrap();
        assert_eq!(r_cool.state, ProximityState::Cooldown);
        assert!(!r_cool.triggered);
    }

    #[test]
    fn fsm_sustained_ultra_close_minus54_zero_delta_locks_after_800ms() {
        let mut eng = BleProximityEngine::new(Some("self-pc".to_string()));
        let phone = decode_ble_beacon(&encode_ble_beacon(&EncodeBleBeaconOptions {
            device_id: "desk-phone".to_string(),
            is_pc: false,
            has_paired_peers: false,
            lan_ip: Some("192.168.1.99".to_string()),
            http_port: 3103,
            tx_power: Some(-59),
            nonce: Some(2),
        }))
        .unwrap();

        // Constant -54 dBm sitting on desk (delta == 0.0!)
        let r1 = eng.ingest(phone.clone(), -54.0, 1000).unwrap();
        assert_eq!(r1.state, ProximityState::Detected);
        assert!(!r1.triggered);
        assert_eq!(r1.delta_dbm, 0.0);

        let r2 = eng.ingest(phone.clone(), -54.0, 1500).unwrap();
        assert_eq!(r2.state, ProximityState::Detected);
        assert!(!r2.triggered);

        // Still < 800ms -> not locked yet
        let r3 = eng.ingest(phone.clone(), -54.0, 1750).unwrap();
        assert_eq!(r3.state, ProximityState::Detected);
        assert!(!r3.triggered);

        // >= 800ms sustained -> ProximityLocked + Cooldown
        let r_lock = eng.ingest(phone.clone(), -54.0, 1800).unwrap();
        assert_eq!(r_lock.state, ProximityState::ProximityLocked);
        assert!(r_lock.triggered);

        let r_cool = eng.ingest(phone.clone(), -54.0, 2200).unwrap();
        assert_eq!(r_cool.state, ProximityState::Cooldown);
        assert!(!r_cool.triggered);
    }

    #[test]
    fn fsm_ignores_self_device_beacon() {
        let mut eng = BleProximityEngine::new(Some("self-pc".to_string()));
        let self_b = decode_ble_beacon(&encode_ble_beacon(&EncodeBleBeaconOptions {
            device_id: "self-pc".to_string(),
            is_pc: true,
            has_paired_peers: true,
            lan_ip: None,
            http_port: 3102,
            tx_power: None,
            nonce: Some(42),
        }))
        .unwrap();
        assert!(eng.ingest(self_b, -40.0, 1000).is_none());
    }

    #[test]
    fn ble_service_start_stop_is_crash_safe() {
        let svc = BleService::new("self-pc-test".to_string(), |_evt| {});
        svc.start(EncodeBleBeaconOptions {
            device_id: "self-pc-test".to_string(),
            is_pc: true,
            has_paired_peers: false,
            lan_ip: Some("127.0.0.1".to_string()),
            http_port: 3102,
            tx_power: Some(-59),
            nonce: Some(7),
        });
        let (_st, detail) = svc.status();
        assert!(!detail.is_empty());
        svc.stop();
        let (st_after, detail_after) = svc.status();
        #[cfg(windows)]
        {
            assert_eq!(st_after, BleProximityStatus::Disabled);
            assert_eq!(detail_after, "stopped");
        }
        #[cfg(not(windows))]
        {
            assert_eq!(st_after, BleProximityStatus::Unavailable);
            assert_eq!(detail_after, "windows_only");
        }
    }
}
