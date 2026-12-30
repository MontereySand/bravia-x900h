# Game Boy shelf

The shelf opens as its own TV tile on public package `dev.tvworkbench.game`. A new install opens to **No games yet** and can exit with Back. You don't need Home, TV Remote, Accessibility, BIOS files or a cartridge to build or open it. To build, sign and verify 2.17 (32), follow the [companion build guide](../README.md) with `VARIANT=game`.

## Add a private library

Use only cartridges and optional artwork you have the right to use. Outside the checkout, organize raw files by system under `GB/`, `GBC/` and `GBA/`. With `--labels`, mirror those subdirectories and basenames with `.png` label files. With `--boxes`, use matching `.png`, `.jpg` or `.jpeg` files for covers. Both are optional; the shelf draws neutral cartridges with title labels when art is absent. The packer reads up to 512 cartridges and writes a new ZIP; it won't overwrite one.

From `tv/`, set `ROMS` to an absolute source path and `OUTPUT` to a new private directory outside the project, with no symlink components. If supplying artwork, add `--labels "$LABELS"` and/or `--boxes "$BOXES"` with private absolute paths.

```sh
mkdir -m 700 "${OUTPUT:?new private output directory}"
python3 game/pack_library.py "${ROMS:?cartridge directory}" "$OUTPUT/library.zip"
shasum -a 256 "$OUTPUT/library.zip"
```

Keep the archive out of source control and APK assets. Open the empty shelf once, then exit. On an explicitly authorized TV and only for a first copy, check the destination is accessible and empty before pushing. Stop if a library is already present, access is denied or the archive fails verification; don't overwrite a working library or clear app data.

```sh
: "${TV:?select the authorized TV}"
DEST=/sdcard/Android/data/dev.tvworkbench.game/files/library.zip
adb -s "$TV" shell "test -d '${DEST%/*}' && test -w '${DEST%/*}' && test ! -e '$DEST' && test ! -L '$DEST'" &&
  adb -s "$TV" push "$OUTPUT/library.zip" "$DEST" &&
  adb -s "$TV" shell sha256sum "$DEST"
```

Compare the two digests before reopening. If Android restricts access to app storage, stop instead of changing permissions. Keep your original ZIP elsewhere; it does not back up app-private saves.

## Play, save and leave

- Use Left/Right to browse, Up/Down to change systems, Red to toggle a favorite and OK to insert. Holding OK loads manual slot 1 instead of resuming; a missing or unusable slot doesn't silently overwrite progress.
- During play use the D-pad and OK for movement and A, Back or Red for B, Green for Start, Yellow for Select, and Blue or Pause for the menu. The controls panel shows bindings. Hold the assigned 2× key (Fast Forward by default) to speed up; release, normal speed, pause, focus loss or disconnect ends the hold. Apps forwarding is optional; see [TV Remote](../remote/README.md).
- **Save states** shows numbered slots 1–3 with previews, **Empty** and **Unavailable**. Overwriting, loading or deleting an occupied slot asks first, with **Cancel** focused. Delete removes only the selected manual point, not in-game battery data, automatic resume or another slot. **In-game → Title screen** starts from the battery save instead of a state. Eject normally to flush progress.
- To stop using the shelf, exit it and leave the other launcher and app settings alone. Uninstalling the shelf or clearing its data deletes its local saves; don't do that to resolve a failed update. Disable the optional Remote helper separately if it was enabled.

For Home integration, only signed `dev.tvworkbench.home` can use the signature permission with protocol 1. Its imported cartridges and saves are separate from the standalone shelf; the public IDs aren't a migration path for private builds.
