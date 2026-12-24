# Build KaiTerm for desktop

The build uses the [shared library](https://github.com/kaiterm-dev/app-shared-library), which must be checked out next to this repository:

```sh
git clone https://github.com/kaiterm-dev/app-desktop.git
git clone https://github.com/kaiterm-dev/app-shared-library.git shared-library
cd app-desktop
```

## Requirements

- A [JetBrains Runtime 25](https://github.com/JetBrains/JetBrainsRuntime/releases) SDK (a `jbrsdk` download). Gradle cannot download it, so point `JAVA_HOME` at it.
- macOS: the Xcode command line tools.
- Linux: `g++`.
- Windows: MinGW-w64 `g++` from an MSYS2 UCRT64 shell, or set `MINGW_CXX` to its path.

Build libssh2 and OpenSSL once before the first build, as described in the Desktop section of the shared library's [BUILD.md](https://github.com/kaiterm-dev/app-shared-library/blob/master/BUILD.md#desktop).

## Run

```sh
./gradlew :desktopApp:run
```

## Package

Build each package on its own operating system:

```sh
./gradlew :desktopApp:createReleaseDistributable  # app folder, on any system
./gradlew :desktopApp:packageReleaseDmg           # macOS
./gradlew :desktopApp:packageReleaseDeb           # Linux
./gradlew :desktopApp:packageReleaseRpm           # Linux
./gradlew :desktopApp:packageReleaseExe           # Windows, needs the WiX Toolset 3
```

The results are in `desktopApp/build/compose/binaries/main-release`. Add `-PappVersion=1.2.3` to set the version. Packages are built for the processor of the machine that builds them.

## Test

```sh
./gradlew :desktopApp:test
```
