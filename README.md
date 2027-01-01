# DualRDNA

A client-side Fabric mod for **Minecraft 1.21.11** that draws the world on two AMD Radeon cards at once. The second card does not need a monitor: it draws its share and sends the finished pictures to the main card.

*Developed by DarkShamanism for the Farglade Project.*

![The DualRDNA menu, showing how the two cards share the frames](docs/images/menu-overview.png)

> [!WARNING]
> **Possible flicker.** The two cards can produce slightly different pictures on alternating frames, most noticeably when each uses a different FSR version. If you are sensitive to flashing images, do not use the two-card modes. **F8** switches the second card off at any time.

This is an experimental release, developed and tested on one PC (RX 9060 XT with an RX 7700, Windows 11).

## Features

- **Two cards, one game.** Works with plain Minecraft, Sodium, Iris shaders and Distant Horizons.
- **Automatic mode** uses the second card only while it measures faster.
- **AMD FSR**, with a separate version for each card.
- **AMD frame generation**, on either card (with Iris or Distant Horizons).
- **Anti-lag** made for this mod, and **AMD Ray Regeneration** for Complementary shaders (RX 9000 main card only).

## Requirements

- Windows, and two **different** Radeon models (two of the same model are not detected)
- Minecraft 1.21.11 with Java 21 or newer
- Fabric Loader 0.19.3 or newer, [Fabric API](https://modrinth.com/mod/fabric-api) and [Fabric Language Kotlin](https://modrinth.com/mod/fabric-language-kotlin)

Tested with Sodium 0.8.12, Iris 1.10.7 and Distant Horizons 3.3.3. With VulkanMod or Nvidium the mod stays on one card.

## Installation

1. Download the jar from [Releases](../../releases).
2. Put it in your `mods` folder with Fabric API and Fabric Language Kotlin.
3. Plug your monitors into the faster card, and leave the second card without any.
4. Start the game and press **F7** for the settings.

| Key or command | What it does |
| --- | --- |
| **F7** or `/dualrdna settings` | Opens the menu |
| **F8** | Switches the second card off and back on |
| `/dualrdna` | Shows what each card is doing |

All commands are in the [command list](docs/COMMANDS.md).

## What to expect

The second card helps most when drawing is heavy. Examples from the test PC at about 1440p:

| Scene | One card | Two cards |
| --- | --- | --- |
| Complementary shaders, multiplayer server | 43–46 FPS | 72–78 FPS |
| No shaders, multiplayer server | 613–691 FPS | 656–671 FPS (about even) |

Two cards also add delay: with shaders, a typical picture was 56–57 ms old instead of 37–38 ms. Holding back fewer frames shortens this. More results, including the cases where two cards are slower, are in the [benchmarks](docs/BENCHMARKS.md).

## Building

AMD's libraries are not stored in this repository, so one extra step is needed before `gradlew build`. See [building from source](docs/BUILDING.md), and [how it works](docs/HOW-IT-WORKS.md) for a tour of the code.

## License

DualRDNA's own code is released under [CC0 1.0](LICENSE). The AMD FidelityFX libraries inside the release jar and the headers in `native/ffx` belong to AMD and keep [their own licence](src/client/resources/fsr/LICENSE-AMD-FidelityFX.md) and notices.

Not affiliated with or endorsed by AMD, Mojang or Microsoft.
