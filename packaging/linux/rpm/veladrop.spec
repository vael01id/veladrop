%global debug_package %{nil}
%define __strip /bin/true

Name:           veladrop
Version:        %{_vela_version}
Release:        1%{?dist}
Summary:        Celestial P2P file & clipboard bridge for Linux and Android

License:        GPL-3.0-or-later
URL:            https://github.com/vael01id/veladrop
Requires:       gtk3
Requires:       webkit2gtk4.1
Requires:       gtk-layer-shell

%description
Vela is a universal, zero-cloud P2P file and clipboard bridge between your Linux
desktop (Wayland & X11) and Android/Windows devices over local Wi-Fi or Tailscale.

%install
rm -rf %{buildroot}
mkdir -p %{buildroot}/usr/bin \
         %{buildroot}/usr/share/applications \
         %{buildroot}/usr/share/metainfo \
         %{buildroot}/usr/share/licenses/veladrop

install -m755 %{_vela_bin} %{buildroot}/usr/bin/veladrop
if [ -n "%{_vela_ui_bin}" ] && [ -f "%{_vela_ui_bin}" ]; then
  mkdir -p %{buildroot}/usr/lib/veladrop
  install -m755 %{_vela_ui_bin} %{buildroot}/usr/lib/veladrop/veladrop-ui
fi
install -m644 %{_vela_root}/packaging/linux/com.veladrop.desktop.desktop %{buildroot}/usr/share/applications/com.veladrop.desktop.desktop
install -m644 %{_vela_root}/packaging/linux/com.veladrop.desktop.metainfo.xml %{buildroot}/usr/share/metainfo/com.veladrop.desktop.metainfo.xml
install -m644 %{_vela_root}/LICENSE %{buildroot}/usr/share/licenses/veladrop/LICENSE

for sz in 16 24 32 48 64 128 256 512; do
  ICON_SRC="%{_vela_root}/assets/png/vela-icon-${sz}.png"
  if [ -f "$ICON_SRC" ]; then
    install -Dm644 "$ICON_SRC" "%{buildroot}/usr/share/icons/hicolor/${sz}x${sz}/apps/com.veladrop.desktop.png"
  fi
done

%files
/usr/bin/veladrop
/usr/lib/veladrop/veladrop-ui
/usr/share/applications/com.veladrop.desktop.desktop
/usr/share/metainfo/com.veladrop.desktop.metainfo.xml
/usr/share/icons/hicolor/*/apps/com.veladrop.desktop.png
%license /usr/share/licenses/veladrop/LICENSE
