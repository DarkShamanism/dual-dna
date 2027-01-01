# Benchmarks

All results come from one PC: an RX 9060 XT showing the picture and an RX 7700 helping from a slow PCIe x1 slot, on Windows 11. They were measured in December 2026 on development versions 1.3 to 1.10, at 2560x1440 or slightly less. Most are hidden test runs with a moving camera. Your results will differ.

## Frame rate

| Scene | One card | Two cards |
| --- | --- | --- |
| Complementary, multiplayer server | 43–46 FPS | 72–78 FPS |
| Shaders, 24 chunks | 79–80 FPS | +57% to +60% |
| Shaders, 12 chunks | 108–110 FPS | +53% |
| No shaders, 24 chunks | 566–638 FPS | +2% to +17% |
| No shaders, 12 chunks | 934–994 FPS | −1% to +2% |
| No shaders, multiplayer server | 613–691 FPS | −4% to +5% |
| Distant Horizons, 12 chunks, no shaders (1.3.0) | 207–217 FPS | 287–297 FPS |

The gain shrinks or disappears when something else uses the second card. A monitor plugged into it, or a browser running on it, is enough. In one test with constant movement on a 240 Hz screen attached to the helper, two cards fell from 74–85 to 58–63 FPS.

## Delay

Age of a typical picture when it is finished, with shaders on:

| Setup | FPS | Age |
| --- | --- | --- |
| One card | 78–79 | 37–38 ms |
| Two cards, 5 frames held back | 122–126 | 56–57 ms |
| Two cards, 3 frames held back | 114–118 | 42 ms |

Two cards also space their frames less evenly than one. One card, with no FSR or frame generation, was the steadiest setup measured.

## Anti-lag

One card with shaders, from reading the mouse to the finished picture. It does not include the mouse, Windows or the monitor.

| | FPS | Typical | 98th percentile |
| --- | --- | --- | --- |
| Off | 91–92 | 32.6 ms | 33.6 ms |
| On | 89–90 | 17.5 ms | 26.7 ms |

Without shaders at about 600 FPS it changes nothing.

## Ray Regeneration

Needs an RX 9000 main card and Complementary shaders with block reflections. Only the main card can draw while it is on.

- One card: 109 to 92 FPS.
- Where two cards gave 160–165 FPS, turning it on gave 93 FPS.
- Rough reflections are steadier in motion. In the finished picture the difference is subtle.

Error against the average of 160 unsmoothed frames, on a scale of 0 to 255, in one scene:

| | AMD | Shader pack |
| --- | --- | --- |
| Camera moving | 4.2 | 5.6 |
| Camera still | 3.4 | 3.5 |

## Known limits

- FSR and frame generation only know how the camera moves, so mobs and other moving things may smear or leave faint trails.
- FSR 4.1 takes about 1.7 ms on the RX 9060 XT, so it lowers the frame rate when drawing is already light.
- Not tested: other card pairs, the Nether and the End with Ray Regeneration, and long play sessions.
