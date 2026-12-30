# TV Remote

TV Remote 2.6 (16) is an optional app, `dev.tvworkbench.remote`. Home and the shelf work without it. There are two independent options: **Return Home after 15 minutes in standby** and **Use Apps in Game Boy**. In the X900H field setup, the earlier helper was installed but its Accessibility service was off; that does not verify the public build or either feature.

Build, sign and verify using `VARIANT=remote` in the [companion build guide](../README.md). Building just Remote does not need mGBA. Apps forwarding requires the public [Game Boy shelf](../game/README.md) signed with the same key. Existing private apps do not share permissions or settings with these public packages.

## Choose what to enable

1. Open the TV Remote tile and review the switches **before** enabling its service. Return Home is selected by default but inert while the service is off; turn it off if you only want the Apps key. Apps forwarding starts off.
2. If you want either feature, open **Accessibility settings** from the tile and enable **TV Remote** using Android's confirmation. Don't enable it if you don't want it to filter key events. No other Accessibility service or permission change is needed.
3. For Apps, enable **Use Apps in Game Boy** and try a press in the player and outside it. The helper matches the press and release from the same device, consumes repeats, cancels a press that lost the player window and clears disconnected devices. The player only accepts targeted events from a matching signer with the helper's signature permission. Outside the player, the helper doesn't start forwarding a new press. The shelf also works without Apps forwarding.
4. For standby, compare ordinary wake first. The helper waits for the same eligible TV app and activity to reappear after at least 15 minutes of standby, and a detected key, another destination or an unconfirmed screen cancels the return. It only sends HOME if the current resolver still points at `dev.tvworkbench.home`; it does not change the default launcher, Sony idle settings, Cast or CEC. An emulator run does not establish physical standby behavior.

The service requests window-state events and temporary key filtering. It uses the current app and activity name, not screen text, screenshots or accessibility nodes, and keeps no key log or network connection. The switches stay local to the app.

## Turn it off

Open Android TV **Settings → Accessibility → TV Remote** and disable the service. Reopen the tile to confirm **TV Remote is off in Accessibility**, then try Apps, INPUT and HOME as usual. You can instead turn off only the option you don't want. Disabling the service doesn't change the current launcher, the shelf library or saves. Keep it disabled if the device behaves unexpectedly; don't rerun cleanup to remove it.
