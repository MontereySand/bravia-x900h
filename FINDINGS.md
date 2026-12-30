# What I found on the X900H

These checks work with stock Home, CleanMyTV Home or another launcher. No app install required. If you just unboxed the TV, start in Sony’s menus. [CleanMyTV](https://github.com/wingedpanther/cleanmytv) is optional. If you already ran it, keep the original change record and check one thing at a time. Don’t apply someone else’s package list to your TV.

The TV in these notes was a **US Sony XBR-85X900H, Android TV 12 / API 31, build `626491`**. Android reported 32-bit ARM app ABIs. These aren't instructions for every TV with X900H in the name, much less another BRAVIA family.

## Android selected a Home that the remote didn't open

**17 Dec 2026 · observed on the X900H.** Android’s picker and the shell command both changed the selected Home. The stock activity still won: priority 2 versus 0 for the replacement. Opening the new Home from its app tile worked, as did Sony Settings from within it. The actual HOME key only reached it after the owner separately approved disabling the stock launcher for the active user.

**Check:** From a familiar app and an HDMI input, press physical **HOME** and move focus with an arrow. Check the same from Quick Settings. If the old screen wins, stop: a changed preference is not evidence that the handoff worked. Don’t solve it by guessing a launcher package or disabling other Sony apps.

**Undo:** In this test, restoring the stock app to its previous default state and reselecting it from the computer put stock in front again. That was an earlier Home build, not a CleanMyTV desktop test. The TV showed **Enable** under **Settings → Apps → See all apps → Show system apps → Android TV Home** after disabling stock. That’s a useful clue, not a verified remote-only rescue. Keep the old app installed. See [Switch back](docs/after-cleanmytv.md#switch-back).

## You can quiet stock Home without replacing it

**17 Dec 2026 · observed on the X900H.** Turning off video and audio previews and switching off individual recommendation channels made stock Home quieter. Play Next stayed on. The major tabs stayed visible.

**Check and undo:** In stock Home’s settings, find **Enable video/audio previews** and **Customize channels**. Change one item after recording its previous state. Re-enable it in the same place if needed. If those menus aren’t present, don't improvise a package disable. Less clutter is not evidence of faster launch, no ads or no telemetry; review Sony viewing-data consent and individual app privacy separately.

## A matching preset isn't proof that a feature is unused

**16–17 Dec 2026 · project-source review plus X900H handoff observation.** A list for a related board can include packages for Sony HELP, HomeKit, Apple TV or Remote Start. Sony’s Apple TV package can differ from the general Android TV app. An *enabled override* isn’t the same as a package following its manifest default.

**Check and undo:** If a feature disappeared after cleanup, check the exact model/build and the change record for that device. Try HELP and INPUT both in an app and on HDMI, then only the casting, Apple TV, HomeKit and remote/wake features you actually use. Restore only the known prior state of the affected package, with approval. A package switch-off is different from removal; turning it back on can't restore deleted data. Don't restore an old preset wholesale or turn unknown packages on.

## The picture and sound depend on the source

**19–20 Dec 2026 · X900H menus observed.** Apps (Home) and Apps (Video) had separate SDR brightness settings. Record the active input and picture mode before comparing. Matching brightness between those two contexts was an owner choice, not a brightness recommendation or a motion fix. To undo, return only the changed mode’s slider to its prior value.

A 2160p output mode can carry a 1080p interface. A screenshot or emulator pass can’t prove native resolution on the panel; an optical 1:1 check remains open. Leave resolution and HDMI settings alone for this check. For sound, compare whether the same clip is audible through the receiver before and after ordinary standby. A volume indicator, by itself, does not prove eARC or the audio route. No overnight receiver, Cast or CEC pass is claimed.

## Slow focus, standby and a restart are different things

**17–29 Dec 2026 · field protocol and app checks.** Time the first responsive arrow separately from the first visible launcher frame, the first usable app screen and the first picture/sound. Run once cold and again warm from the same source and app; don’t include bandwidth or a running update in the launcher result.

The launcher clock isn’t Sony’s idle/power policy. Read the present options in Sony’s power/energy menus before proposing any change. There is no verified idle timeout or overnight result here. TV Remote 2.6 was installed with its Accessibility service **off** on the observed X900H. Its optional return-to-Home behavior waits for a qualifying long standby and gives input selection priority after wake. It doesn’t set the TV’s timeout, guarantee wake or replace power/volume controls. Leave it off unless you specifically need and test it.

## Scope and evidence

Later Home 3.8.8-local (52) was verified installed on the X900H, and its screen hierarchy exposed the clock and Library control. Guest checks covered Home layout and focus. They do not prove optical 4K, panel motion or every physical key. This public source build has a new app ID and isn’t the household APK. See [verification](docs/verification.md) for public-build results and a format for adding your own model.
