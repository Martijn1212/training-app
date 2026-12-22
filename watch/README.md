# HR Broadcast (Galaxy Watch)

Tiny Wear OS app: reads the watch's heart-rate sensor and advertises it as a standard Bluetooth heart-rate strap (service 0x180D, characteristic 0x2A37). The training app connects to it with **Connect HR** just like the Wahoo strap.

Built by `.github/workflows/watch-app.yml`; the APK is published as the `watch-latest` release. Debug-signed: if an update refuses to install, uninstall the old version first.
