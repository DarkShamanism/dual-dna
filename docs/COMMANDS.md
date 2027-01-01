# Commands

Most of this can also be set from the F7 menu. Settings are kept in `config/dualrdna.properties`; `enabled=0` there never touches the second card.

![The Cards page of the menu](images/menu-cards.png)

"Main" is the card that shows the picture, "helper" is the second card.

## Sharing the work

| Command | Effect |
| --- | --- |
| `/dualrdna` | Shows what each card is doing |
| `/dualrdna cards auto\|one\|two` | Automatic, main card only, or always both |
| `/dualrdna share auto` | Each card gets as much as it can finish in time |
| `/dualrdna share 0..60` | Sets the helper's share of the frames, in percent |
| `/dualrdna delay 0..6` | Frames held back to hide the transfer. Fewer feels quicker, more keeps both cards busy |
| `/dualrdna pixels compact\|exact` | How pictures travel between the cards. Compact shares some colour between neighbouring pixels |
| `/dualrdna scale 0.5..4` | World resolution per axis |

`share` applies to whole-frame rendering with Iris or Distant Horizons, while FSR and frame generation are off.

## FSR and frame generation for each card

These need Iris or Distant Horizons.

| Command | Effect |
| --- | --- |
| `/dualrdna percard on\|off` | Uses the separate choices below, or the global ones further down |
| `/dualrdna percard main\|helper fsr 0..4` | 0 off, 1 is FSR 1, 2 is 2.3.4, 3 is 3.1.6, 4 is 4.1.2 |
| `/dualrdna percard quality native\|quality\|balanced\|performance` | The size the world is drawn at, shared by both cards |
| `/dualrdna percard main\|helper framegen on\|off` | Which card makes extra frames |

## Global FSR and frame generation

Used while per-card mode is off.

| Command | Effect |
| --- | --- |
| `/dualrdna fsr off\|native\|quality\|balanced\|performance` | FSR 4.1, or FSR 1 with Iris or Distant Horizons. Replaces `scale` while on |
| `/dualrdna sharpness 0..1` | Extra sharpening after FSR |
| `/dualrdna framegen on\|off` | AMD frame generation, with Iris or Distant Horizons only |

## Measuring

| Command | Effect |
| --- | --- |
| `/dualrdna record` | Records the timing of every frame for 20 seconds |
