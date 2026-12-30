# Verify what changed

Start with [the Sony findings](../FINDINGS.md). For a Home switch, compare the same source, app, network and remote before and after. Record installation separately from real behavior: an installed APK or a launcher resolver is not a physical HOME test.

## Read-only checks (optional)

Use the TV menus first. Read model and firmware in **HELP** or **About**, then use the original remote. The examples below are for an already authorized ADB connection **to one confirmed device**. Set `TV` privately to that target; don't publish it or use an unqualified `adb`.

```sh
adb -s "${TV:?select the authorized TV}" shell am get-current-user
adb -s "${TV:?select the authorized TV}" shell getprop ro.build.version.sdk
adb -s "${TV:?select the authorized TV}" shell getprop ro.product.cpu.abilist
adb -s "${TV:?select the authorized TV}" shell cmd package resolve-activity --brief --user current -a android.intent.action.MAIN -c android.intent.category.HOME
```

- **User** tells you which profile is active. A Home or package state from another user doesn't establish the current one.
- **SDK and ABI** scope the checks and native builds. Read the ABI list; a 64-bit SoC doesn’t mean a 64-bit app environment.
- **HOME resolver** predicts a destination from Android's intent rules. A chooser is not a default and an empty result is unknown. Ask someone holding the remote what actually appeared after HOME and whether the next arrow worked.
- Return to the same input/source when finished. No package changes or reboot are needed for these initial checks.

## Build and guest checks

Use the commands in [Home](../home/README.md) and [companions](../tv/README.md). Keep unsigned build outputs local. Use a disposable, unaccounted Android TV guest and generated local fixtures; do not aim Gradle connected tests or install scripts at every attached device. Record the Android image and ABI. Test these flows:

| Area | Check |
| --- | --- |
| Home | Try as a TV tile, switch Home in the guest and return to the previous Home. Check clock position, separate OK taps, 4 → 5 → 6 grid updates in the Library, width lock at a common multiple, and removal fade without losing focus. |
| Shelf | Open empty and exit cleanly. With a generated local test cartridge, check held speed, focus loss, numbered save slots and cancellation/deletion preserving another slot. |
| Remote | Default off for app-key forwarding. Check paired press/release and cancellation on focus change or disconnect; verify the signature restriction and leave the service off for unrelated tests. |
| Release | Check ABI, paths and permissions in the APK. Compare signer and increasing version for updates. Audit actual inputs and APK entries for media and private data. |

## Evidence before a physical claim

| Scope | Evidence | Limit |
| --- | --- | --- |
| XBR-85X900H, US, Android TV 12 `626491` | Manual handoff and computer-assisted recovery on an earlier Home build. Physical HOME from Gear and INPUT observed. | Independent remote-only recovery not proven. |
| Same X900H, Home 3.8.8-local (52) | Installed payload verified. Clock and Library control appeared in the running hierarchy. | Not this public APK. On-panel motion, overnight wake and optical 4K open. |
| CleanMyTV v0.15.8 | Source inspected for third-party launcher and switch-back flow. | No desktop handoff trial on the X900H. |
| Public Home, Android TV 12 / API 31 guest, ARM64 | 251 JVM tests; eight focused guest cases and both demo captures passed. Signed release opened as a TV tile. Stock won HOME even after changing the role; the scoped guest switch and restore were verified with key events and the foreground activity. | Manual guest switch, not the desktop tool or a physical Sony test. |
| Public Game Boy 2.17 / Remote 2.6, same guest | 87 shelf JVM tests, 14 Remote JVM tests, 16 packer and eight release-verifier cases passed. Four shelf guest cases exercised the empty library, actual core frames, save-slot cancellation/deletion and art limits. Both signed tiles opened; Android denied direct player entry from a caller without the signature permission. The signed shelf packaged both ARM ABIs. | Runtime was ARM64. Remote’s service stayed off; Apps forwarding and wake still need real hardware checks. |

A short report is enough: model/region, firmware and Android SDK; Home/tool version and current app or input; first visible and first responsive screens; what changed; undo and result; next unknown. Omit serials, IPs, raw dumps, account data and private screenshots.
