# How it works

DualRDNA opens a second OpenGL context on the other card with AMD's `WGL_AMD_gpu_association` extension, repeats the game's drawing there, and brings the finished pixels back through system memory.

| Setup | How the cards share the work |
| --- | --- |
| Plain Minecraft or Sodium | Both draw part of the same frame: the main card the right side, the helper the left. Each skips chunks it cannot see |
| Iris or Distant Horizons | The cards take turns drawing whole frames, because shader effects need the whole picture |

## Where things are

Client code is in `src/client`, split into Kotlin (`kotlin/rdna/dual/client`) and Java (`java/rdna/dual/client`, mostly mixins).

| Files | Job |
| --- | --- |
| `Helper` | Finds the second card and runs its threads |
| `Mirror`, `Replay` | Record Minecraft's rendering commands and run them on the helper |
| `RawMirror`, `RawReplay` | The same for Sodium's own OpenGL calls |
| `tap` package | The same for every OpenGL call, used with Iris and Distant Horizons |
| `CopyEngine`, `PixelCodec` | Move pictures between the cards, and make them smaller first |
| `LevelFrame`, `Pace`, `Between` | Put the picture together, decide whose turn it is, and space the frames |
| `Auto`, `Workload` | Choose one card or two, and each card's share |
| `Fsr`, `Fsr1`, `CardScale`, `Depth` | FSR upscaling |
| `FrameGen`, `Remote`, `Distances` | Frame generation on the main card and on the helper |
| `AntiLag`, `RayRegen` | Anti-lag and AMD Ray Regeneration |
| `CardScreen`, `menu` package | The F7 menu |
| `Bench`, `Recorder`, `Watch`, `Trace` | Testing and measuring |

`native` holds the small C++ bridge that runs AMD's DirectX 12 denoiser for Ray Regeneration.

## Generated code

`Tap.java`, `TapReplay.java`, `TapNames.java` and `TapMixin.java` are written by a script from the OpenGL calls found in Minecraft, Sodium, Iris and Distant Horizons. To support new versions of those, run `glcalls.py` once for each jar, then `taps.py`, from the repository root in Git Bash:

    python tools/glcalls.py path/to/mod.jar > mod.txt
    python tools/taps.py minecraft.txt sodium.txt iris.txt horizons.txt
