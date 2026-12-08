# Waypoint icon

`waypoint.svg` is the single source for the icon: a white map pin on a black square. Its comment gives the geometry.

To change the icon, edit the SVG, then from the repo root run:

```powershell
dotnet run --project tools/IconGen
```

That rewrites, from the SVG alone:

- `src/Waypoint.App/Assets/waypoint.png` (256 x 256) and `waypoint.ico` (16, 20, 24, 32, 40, 48, 64 and 256) for the PC app
- `assets/icon/waypoint-512.png`, for Discord or a store listing
- the Android icons in `android/app/src/main/res/drawable`: `ic_launcher_background.xml`, `ic_launcher_foreground.xml` and `ic_launcher_monochrome.xml`, with the 256 square mapped onto the 72dp an adaptive icon shows, and `ic_notification.xml`, the pin 20dp tall in 24dp

The pin path must be one `<path id="pin">` with `fill-rule="evenodd"`, written with absolute `M`, `L`, `A` and `Z` commands. The Android drawables use the same path, only scaled and moved, so don't edit them by hand.
