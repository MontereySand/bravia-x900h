# Sony X900H: after CleanMyTV

I wanted a clock I could read from the couch and a grid of apps I could get to with the Sony remote. On my X900H, Android said I’d changed the default Home, but pressing HOME still took me to the old one. That’s why the first test here is a button press.

Already ran CleanMyTV? Keep your setup. You don’t need to run cleanup again. Check what works, then try my Home as an ordinary app before you decide whether to switch.

**[Try Home after CleanMyTV](docs/after-cleanmytv.md)** · **[Keep my current Home](FINDINGS.md)** · **[Switch back](docs/after-cleanmytv.md#switch-back)**

![Home demo: a large clock, an App Library button and four flat tiles on a black background](docs/images/home.png)

![App Library demo: eight fictional tiles, with four marked On home](docs/images/library.png)

*Android TV emulator, using fictional apps. These aren’t photos of a Sony panel.*

## What changes

**[Home](home/README.md)** is a standalone Android TV launcher with a plain clock, a four/five-column app grid, flat tiles and a Library you can use with repeated OK taps. Sony still handles system settings, picture, sound and power.

**[Handheld shelf](tv/game/README.md)** and **[TV Remote](tv/remote/README.md)** are optional. The shelf can start empty and uses your own GB/GBC/GBA files. The Remote helper can forward the Apps key while playing or return to this Home after eligible standby. Neither is required. No games, firmware or cleanup preset are included.

| Where | What we learned |
| --- | --- |
| US XBR-85X900H, Android TV 12 / `626491` | Manual Home selection alone didn't override the original remote’s HOME destination. See [what worked and what didn’t](FINDINGS.md). |
| Other BRAVIAs | Check the exact set and firmware. A matching brand, menu or board family isn't enough to call it tested. |

[CleanMyTV](https://github.com/wingedpanther/cleanmytv) is the desktop tool this guide picks up from. This Home is a separate app based on [Gathin’s CleanYourTV launcher](https://github.com/Gathin23/cleanyourtv/tree/e48b61303a96f5b1af30b9b879355d3d8863c72a). It doesn’t replace CleanMyTV’s cleanup or restore its app locks and remaps. Start with Sony’s controls if you haven’t done any cleanup and don’t need it.

## If you’re using an agent

> Read AGENTS.md and FINDINGS.md. I already ran CleanMyTV. Tell me what applies to my Sony model and firmware, what’s still unknown, and how I’d undo the first change you recommend. Stop before connecting or changing anything.

[Verification and reporting](docs/verification.md)

Original project work is [MIT](LICENSE) unless otherwise noted. The Slot-derived shelf frontend is GPLv3 and the mGBA core is MPL-2.0. See [third-party licenses and credits](THIRD_PARTY.md).
