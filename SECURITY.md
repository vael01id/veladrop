# Security Policy

## Supported Versions

Security fixes are released on the latest `2.1.x` version of Vela.

| Version | Supported |
| --- | --- |
| `2.1.x` (latest) | Yes |
| `< 2.1.0` | No |

## Security Model

Vela is designed as a local-only, zero-cloud peer-to-peer application:

- **Zero Cloud & Zero Telemetry**: Discovery, pairing, file transfers, and clipboard sync happen directly over your local network (LAN) or private Tailscale mesh without external relays or accounts.
- **Encrypted Paired Transfers**: Paired devices exchange per-device self-signed ECDSA P-256 certificate fingerprints and shared secrets during pairing, then transfer files and clipboard payloads over HTTPS (TLS) with strict certificate pinning.
- **Scoped Guest Access**: Unpaired access is disabled by default. `Everyone (10m)` guest mode uses ephemeral single-use tokens, expires automatically after 10 minutes, and requires explicit confirmation on the receiving screen.
- **Offline Web Drop**: Local browser drop sessions run entirely on-device with no external scripts or CDNs and require a per-session PIN.

## Reporting a Vulnerability

Do not open public GitHub issues for security vulnerabilities.

Report vulnerabilities privately through GitHub Security Advisories:

https://github.com/vael01id/veladrop/security/advisories/new

Include:

- Affected platform(s) and Vela version (Windows, Linux, Android)
- Clear reproduction steps or proof of concept
- Potential security impact and any suggested mitigation

We aim to acknowledge reports within 72 hours and coordinate a fix before public disclosure.
