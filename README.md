# Aurel

The light app for [Aurel Server](https://github.com/MedRAM-RAM/Aurel-Server): discover movies and series, add them
(they download on their own), and follow your library and downloads. Written in Rust with
[Dioxus](https://dioxuslabs.com); about 4 MB.

- **Discover**: popular, new and top rated titles, genre shelves and search (lists from Cinemeta).
- **Add**: a movie in one tap; a series with a choice of what to download (whole series, latest season, future
  episodes, missing episodes, first season, or picked seasons).
- **Movies / Series / Downloads**: what is on the server, and download progress from Transmission.
- **Server**: pair by pasting the link Aurel Server shows. The app only talks to the server's gateway on the home
  network; the services' own keys never leave the server.

## Build

```
cargo install dioxus-cli --version 0.7.11 --locked
rustup target add aarch64-linux-android
dx bundle --platform android --release --target aarch64-linux-android
```

CI (`.github/workflows/apk.yml`) also sets the version code and signs the APK, and publishes every push as a
GitHub release `build-<run>-<version>`.
