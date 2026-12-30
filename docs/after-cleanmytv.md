# Try Home after CleanMyTV

**Read [Switch back](#switch-back) first.** This is an optional Home change, not another cleanup pass. Leave your existing apps and launcher installed. If you only want less clutter or are fixing something that broke after cleanup, start with the [Sony findings](../FINDINGS.md).

These desktop menu labels come from [CleanMyTV v0.15.8](https://github.com/wingedpanther/cleanmytv/blob/v0.15.8/src/renderer/src/screens/HomeLauncher.tsx#L530-L610). The earlier switch on the X900H was manual. See [verification](verification.md) for what has and hasn’t been tested.

## Before you start

- On the TV, use **HELP** or **Settings → About** to record the exact model, firmware and Android version. Keep the original CleanMyTV change record private. Note your current Home and whether the original launcher is still enabled.
- From a familiar app and an HDMI input, check what **HOME**, **INPUT**, Quick Settings and **HELP** actually open. Check playback and sound. Make sure you can reach Settings and know how to reselect the previous Home. If any of that is already broken, fix it before switching.
- CleanMyTV Home's app lock and button mappings stop when another Home takes over. Your CleanMyTV layout, hidden apps, PINs and themes do not carry over. CleanMyTV [can disable a stock Google launcher during handoff](https://github.com/wingedpanther/cleanmytv/blob/v0.15.8/src/main/launcher.ts#L111-L123); the HDMI and Settings checks matter. Keep your current Home if you rely on those controls or are unsure about getting back.

## Try the tile first

[Build and sign Home](../home/README.md). Use CleanMyTV’s **Install an app** action to install your APK. Open the new Home from the TV’s app list; don’t change the default yet. Try an arrow, open an app, press Back and check Settings and inputs. The basic grid doesn’t need the Remote helper or extra Accessibility, location or secure-settings grants.

Use the grid control to open App Library. Separate OK presses pin apps, moving to the next unpinned app to the right and then back to the left; a held key doesn’t keep pinning. As you cross four and five apps the grid behind the Library adjusts without waiting for you to close it. Counts divisible by four or five lock that width; when a count fits both, the current width stays locked. Other counts allow a manual choice.

## Make it Home, if you want

In CleanMyTV, choose **Home screen → Overview → Use another launcher… → Use dev.tvworkbench.home**. **Install and use** and **Update and use** are for CleanMyTV Home, not this app. If the expected package is missing, a signature doesn't match or the tool can't identify stock Home, stop. Don’t guess, uninstall or run cleanup again.

Repeat the same checks with the physical remote. A resolver result is not enough. Check first usable focus, launch, playback, audio and return. If you use Cast, HDMI-CEC or an AVR/soundbar, check those separately. Test standby wake separately from your next planned restart. Keep a working recovery path until the checks are done, then turn off debugging you enabled for setup. Don’t leave a debugging port open on a shared network.

## Switch back

| Previous Home | What to select in **Home screen → Overview** |
| --- | --- |
| CleanMyTV Home | **Use CleanMyTV Home**. Let its own controls handle return; verify the remaps and lock you rely on. |
| Factory Home | **Give Home back to the stock launcher**. This is not a full cleanup restore. |
| Another installed launcher | **Use another launcher…**, then the exact package you recorded. |

Confirm the previous screen wins when you press **HOME**, and retest Settings, inputs and the opening checks. Leave the new tile installed until that works. If the helper was enabled, disable only its service when undoing its use. If you can't identify the previous launcher or get back to Settings, stop. Don’t clear storage, factory-reset, uninstall the active Home or restore every package to fix a launcher switch. The [X900H recovery finding](../FINDINGS.md#android-selected-a-home-that-the-remote-didnt-open) explains the limit of the observed remote-only recovery path.
