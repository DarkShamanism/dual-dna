# Building from source

You need Windows and JDK 25 for Gradle. The mod itself targets Java 21.

## 1. Get AMD's libraries

Five AMD FidelityFX libraries are left out of the repository because two of them are too large for GitHub's web upload. They are inside every release jar. Download one from [Releases](../../../releases), then run this from the repository root in PowerShell:

    powershell -ExecutionPolicy Bypass -File tools\get-amd-libraries.ps1 -Jar "path\to\dualrdna-1.11.0-experimental.jar"

It copies them to `src/client/resources/fsr` and checks that they are the expected files.

## 2. Build

    .\gradlew build

The finished mod is in `build/libs`. Sodium, Iris and Distant Horizons are downloaded from Modrinth to compile against, and are not included in the jar.

## Running a test game

    .\gradlew runClient

| Option | Adds |
| --- | --- |
| `-Psodium=1` | Sodium |
| `-Piris=1` | Sodium and Iris. Put shader packs in `run/shaderpacks` |
| `-Pdh=1` | Distant Horizons |

`.\gradlew prodClient` takes the same options and runs the built jar in a normal game.

## Ray Regeneration bridge

`dualrdna_raygen.dll` is this mod's own code and is included ready to use. To rebuild it, install the Visual Studio 2022 Build Tools with C++ support and run `native\build.bat`.
