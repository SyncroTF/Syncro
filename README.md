# Syncro

**Feel every beat.**

Syncro is an Android music player developed by **TF Studios**, focused on music playback, synchronized word-by-word lyrics, and a customizable listening experience.

> **Current version:** `1.0.0-beta.1`  
> **Status:** Public Beta  
> **Platform:** Android

---

## Features

- **Word-by-word lyrics** — Follow lyrics in real time.
- **YouTube Music integration** — Music discovery and playback powered by KuroMusic's underlying engine.
- **Audio experience** — Built-in equalizer and crossfade playback.
- **Performance modes** — Adjustable settings to suit different devices.
- **Automatic updates** — Check for new versions through GitHub Releases.
- **Spicy Lyrics integration** — Alternative lyric styling and synchronization.

*Features may change during beta development.*

## Download

Get the latest version from the official GitHub Releases page.

**[Download Syncro](https://github.com/SyncroTF/Syncro/releases/latest)**

Available APK builds:

- `arm64-v8a` — Most modern Android devices.
- `armeabi-v7a` — Compatible with supported 32-bit ARM devices.
- `x86_64` — Compatible x86-64 Android devices.
- Universal APK — General compatibility build.

## Installation

1. Download the APK compatible with your device.
2. Open the downloaded file.
3. Allow installation when Android requests permission.
4. Complete the installation and open Syncro.

> Syncro is currently in beta. Bugs, unexpected behavior, and incomplete features may occur.

## Building from source

### Requirements

- Android Studio
- JDK compatible with the project's Gradle configuration
- Android SDK
- Git

### Build

Clone the repository:

```bash
git clone https://github.com/SyncroTF/Syncro.git
cd Syncro
```

Build the production release:

**Windows:**
```powershell
.\gradlew.bat assembleProdRelease
```

**Linux / macOS:**
```bash
./gradlew assembleProdRelease
```

Configure any required local properties and signing credentials separately. Never commit private signing keys or passwords.

## Credits & Acknowledgements

Syncro builds upon existing open-source projects:

- **[KuroMusic](https://github.com/KiritoAPT2/KuroMusic)** — Music playback foundation and YouTube Music integration.
- **Spicy Lyrics Mobile** — Word-by-word lyrics rendering and styling.

We appreciate the developers and contributors behind these projects.

## Contributing

Contributions, bug reports, and suggestions are welcome.

If you find a bug or have an idea to improve Syncro, please open an issue in this repository.

## License

Syncro incorporates code from projects distributed under GPLv3 and AGPLv3.

See the included license files and third-party notices for the applicable terms.

---

**Developed by TF Studios**

[GitHub Repository](https://github.com/SyncroTF/Syncro) · [Releases](https://github.com/SyncroTF/Syncro/releases) · [Issues](https://github.com/SyncroTF/Syncro/issues)
