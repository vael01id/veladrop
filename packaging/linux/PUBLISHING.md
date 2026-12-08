# Vela Linux Packaging & Repository Publishing Guide

Vela ships for Linux (`x86_64` and `arm64`) with **native Wayland + X11 auto-detection** (`--ozone-platform-hint=auto`), system tray (`AppIndicator/SNI`), XDG autostart, two-way text/image/file clipboard sync, and native notifications.

CLI overrides if needed:
- Force X11/XWayland (enables full top-edge overlay & global shortcut on Wayland): `veladrop --x11` or `VELA_FORCE_X11=1 veladrop`
- Force Wayland: `veladrop --wayland`
- Start quietly in background/tray: `veladrop --background`

---

## 1. One-Time Setup: Self-Hosted APT & DNF Repositories (GitHub Pages)

GitHub Actions automatically builds and signs the APT (`apt/`) and DNF (`rpm/`) repositories on the `gh-pages` branch whenever you push a `v*` tag.

1. **Generate a dedicated GPG signing key** (no expiration or long expiration):
   ```bash
   gpg --full-generate-key
   # Choose RSA and RSA (4096 bits)
   gpg --list-secret-keys --keyid-format LONG
   # Export private key (replace <KEY_ID>):
   gpg --armor --export-secret-keys <KEY_ID>
   ```
2. **Add GitHub Repository Secrets** (`Settings → Secrets and variables → Actions`):
   - `GPG_PRIVATE_KEY`: full ASCII-armored private key output above.
   - `GPG_PASSPHRASE`: passphrase for that GPG key (leave empty if none).
3. **Enable GitHub Pages**:
   - Go to `Settings → Pages` → Source: **Deploy from a branch** → Branch: `gh-pages` (`/ (root)`).
   - Once a `v*` tag runs, your repos will be live at `https://vael01id.github.io/veladrop/`.

---

## 2. One-Time Setup: AUR (`veladrop-bin`)

1. Generate an SSH keypair for AUR:
   ```bash
   ssh-keygen -t ed25519 -f ~/.ssh/aur_veladrop -C "veladrop-aur"
   ```
2. Register the public key (`~/.ssh/aur_veladrop.pub`) in your [AUR Account Settings](https://aur.archlinux.org/account).
3. Initialize the AUR repo once:
   ```bash
   git clone ssh://aur@aur.archlinux.org/veladrop-bin.git
   cp packaging/linux/arch/PKGBUILD packaging/linux/arch/.SRCINFO veladrop-bin/
   cd veladrop-bin && git add PKGBUILD .SRCINFO && git commit -m "Initial import: veladrop-bin 1.0.1" && git push
   ```
4. Add GitHub Secret `AUR_SSH_PRIVATE_KEY` with the contents of `~/.ssh/aur_veladrop`.
   - From then on, every `v*` tag release automatically updates `PKGBUILD` + `.SRCINFO` and pushes to AUR.

---

## 3. Submitting to Flathub (`io.github.vael01id.veladrop`)

1. Publish a GitHub Release tag (e.g. `v1.0.1`) so `veladrop-<ver>-linux-x64.tar.gz` and `veladrop-<ver>-linux-arm64.tar.gz` exist on GitHub Releases.
2. Stamp the real tar.gz SHA256 checksums into the Flatpak manifest:
   ```bash
   ./packaging/linux/flatpak/update-manifest.sh 1.0.1 <SHA256_X64> <SHA256_ARM64>
   ```
3. Fork `https://github.com/flathub/flathub`, create a branch `io.github.vael01id.veladrop`, copy the files from `packaging/linux/flatpak/` (plus the icon PNGs referenced), and open a PR to `flathub/flathub` (`new-pr` branch).

---

## 4. End-User Install Commands

### Arch Linux (AUR or `.pkg.tar.zst`)
```bash
yay -S veladrop-bin
# Or manual pacman install from GitHub Releases:
sudo pacman -U veladrop-bin-1.0.1-1-x86_64.pkg.tar.zst
```

### Debian / Ubuntu (APT)
```bash
curl -fsSL https://vael01id.github.io/veladrop/apt/veladrop.gpg | sudo tee /usr/share/keyrings/veladrop.gpg >/dev/null
echo "deb [signed-by=/usr/share/keyrings/veladrop.gpg] https://vael01id.github.io/veladrop/apt stable main" | sudo tee /etc/apt/sources.list.d/veladrop.list
sudo apt update && sudo apt install veladrop
```

### Fedora / RHEL (DNF)
```bash
sudo curl -fsSL https://vael01id.github.io/veladrop/rpm/veladrop.repo -o /etc/yum.repos.d/veladrop.repo
sudo dnf install veladrop
```

### AppImage
```bash
chmod +x Vela-1.0.1-linux-x86_64.AppImage
./Vela-1.0.1-linux-x86_64.AppImage
```
