# Look

How Waypoint looks on the PC: a solid page, flat panels with a thin rule, the page's text colour for what matters, and
a quieter one for everything secondary. Red marks only what's due or late. Black is the default page. The values live
in `src/Waypoint.Core/Theme/ThemePalette.cs` (the same as `shared/look/themes.json`, which the phones read too), and
`src/Waypoint.App/App.xaml` turns them into brushes and shared styles. Pages use those resources rather than their own
colours, so a change here reaches every page.

## Backgrounds and accents

The look has two parts, both picked under Settings, Look, or typed to Ask ("use the light theme", "sepia", "amber"):

- **Background:** Black (the default), Graphite, Midnight, Light or Sepia. It sets every surface and text colour
  below, and Windows' own title bar and frame are drawn dark only on the three dark ones. It's kept in the
  `theme_background` preference.
- **Accent:** gray (the default), blue, amber, teal or mono. Each background has its own shade of each accent, so it
  reads on that page. It's kept in the `theme` preference, as it always was, so a saved accent stays the same on Black.
  Mono keeps every mark in the page's text colour, with money in the page's gray.

A change shows at once in every window, menu and corner card, with no restart.

## Text size

Small, Normal, Large or Extra large (0.9, 1, 1.15 and 1.3), also under Settings, Look. Each device keeps its own in
`text_size` (the PC's `preferences`, never synced; the phones' own settings), and one it doesn't know shows as Normal.

- **PC:** `TextScaling` swaps the `TextScale` transform in `App.xaml`, which the shared window, menu and tooltip templates
  lay their content out with, so pages keep writing sizes as if at Normal. Only code that compares a window's size on
  screen with what's in it multiplies or divides by `TextScaling.Scale`. A dialog taller than the screen scrolls.
- **Phones:** the theme multiplies `LocalDensity`'s text scale (`TextSizing.kt`). On Android a dialog or menu is a window
  of its own that starts again from the phone's size, so use the ones in `ui/common/Windows.kt`, never Compose's.

| Background | Page | Surface | Text | Secondary | Urgent | Gray accent |
|---|---|---|---|---|---|---|
| Black | `#000000` | `#121212` | `#FFFFFF` | `#B8B8B8` | `#FF7A70` | `#D0D0D0` |
| Graphite | `#1C1C1E` | `#2A2A2D` | `#F2F2F2` | `#C2C2C7` | `#FF8A80` | `#D0D0D0` |
| Midnight | `#0B1220` | `#152033` | `#EAF0FA` | `#B4C0D4` | `#FF8A80` | `#C8D0DC` |
| Light | `#FFFFFF` | `#F2F2F2` | `#111111` | `#4A4A4A` | `#C62828` | `#555555` |
| Sepia | `#F5EEDC` | `#EDE3CC` | `#2B2118` | `#54453A` | `#A8231B` | `#5A4E42` |

`shared/look/themes.json` has every value, and the tests hold each background to its contrast rules: text and the red
at 4.5:1 or better on the page, a panel and a hovered row; accents, field frames, the soon bar and money at 3:1 on the
page and a panel; and the text on an accent fill at 4.5:1.

## Colours

Black's values, the default. Every background has the same set, under the same names.

| Name | Value | Used for |
|---|---|---|
| Background | `#000000` | The page and every window behind it |
| Surface | `#121212` | Panels: groups of rows, fields, menus, tooltips, cards, figures, the picked row |
| SurfaceHover | `#1E1E1E` | A row, choice or menu line under the mouse |
| Rule | `#2A2A2A` | Panel borders, dividers between rows, empty tracks (1 px) |
| InputBorder | `#7A7A7A` | The frame of a box to type in (1 px); 4.9:1 on black, past the 3:1 WCAG asks of a control edge |
| PrimaryText | `#FFFFFF` | Main text, figures, button outlines, the focus outline |
| SecondaryText | `#B8B8B8` | Labels, sub-lines, group headings |
| QuietText | `#9A9A9A` | The least important words: hints, empty lists, done rows |
| Accent | `#D0D0D0` | The one filled button, hover fills, checked boxes, the picked page |
| Urgent | `#FF7A70` | Due today, late, or a problem such as a blocked firewall |

The accent follows the theme (gray, blue, amber, teal, mono) and the background. The text on an accent fill is
`OnAccent`: black on the dark backgrounds, white on Light and Sepia.

Money's green (`MoneyMark`) is still used for Budget's own bars. Yellow is no longer used anywhere.

## Marked rows

Only two kinds of row are marked. Each gets a 3 px bar on its left and a SemiBold title:

- **Red bar:** work due today, and anything still open past its date.
- **Soon bar:** an exam in the next three days, in the page's text colour (white on Black).

Every other row has no bar and a Regular title. A done row is quiet grey and struck through, with no bar. Hovering a
bar says what it means. `ItemMarks.StandsOut` decides which rows are marked, and the week's blocks use the same rule.

## Groups

Each group, such as a day on To do, has its heading above it: 15 px, sentence case, in SecondaryText. Its rows sit in
one flat Surface panel (`GroupPanel`) with a 1 px Rule border and a Rule divider between rows. Lists put their entries
in the same kind of panel.

## Home

Home is the page that opens first, and the first in the PC's side list. The PC's tray opens on it too (a click on the
icon, Open Waypoint, and a balloon, unless the balloon is about something on To do, such as a dose or a wait). Home has
no search of its own, so Ctrl+F there finds anywhere, the same as Ctrl+K. It has a Light greeting, one line on the day
("2 left today · nothing overdue · $57.37 safe to spend today"), the strip of figures (`FigureStrip`), then short panels,
each a heading with a link to its own page and a `GroupPanel` under it: Up next and Waiting on, Tonight and the latest
note, Money and Shopping. On the PC they sit in three columns in a normal window, and two or one in a narrow one. The
figures are:

- how many are **left today**
- the **next** timed thing today, as its time and "next: \<title\>"
- money **left this week**, across the weekly budget categories
- **bedtime** tonight

Home counts and lists the same things To do shows, so a wait whose follow-up day hasn't come is left out of the day's
line, the figures and Up next. A figure or panel with nothing behind it, such as money with no budget, is left out
rather than guessed. During the wind-down, Tonight holds tonight's steps and the bedtime buttons. The words come from `HomeSummary` in Waypoint.Core.

## To do

To do is only tasks: a Light "To do" title, what to start next, and the days' groups. The figures, the money line and
tonight's card are on Home.

On the PC, To do keeps one column of groups. The filter column is on its left and Ask, which is also where things are
typed in, is on its right, so the page itself is about 590 px wide in the usual window, and its rows are held to a
readable width.

## Side list

The PC keeps its side list: Home, To do, Notes, Budget, History and Settings, then Find. Each has a line icon (the
phones' drawings: 1.5 px strokes with square ends on a 24 px square, `Icon*` in App.xaml) in the text colour. The
picked page is in the text colour and SemiBold on a Surface fill, with a 3 px accent bar that slides from page to page. Budget gets
a small round red (`Urgent`) dot just after its name while a payment waits for an answer.

## Phones

Both phones wear the same look. Instead of a side list they have a bottom bar with Home, To do, Week, Budget and More,
using the same line icons. The page showing is white and raised a little, with a short line under it. More lifts a
sheet with Waiting on, Bedtime, Lists, Notes, History, Settings and Find. Budget's red dot works as on the PC. Android
reads its colours from `ui/theme/WaypointColors.kt`, and the iPhone from its `theme/` in `android/composeApp`.

## Type

One family, Selawik, built into the app (`src/Waypoint.App/Fonts`, SIL Open Font License). Three weights:

- **Light:** page titles (30 px) and figures (30 px)
- **SemiBold:** marked row titles, labels and the picked menu line
- **Regular:** everything else

No capitals for headings, and no italics for emphasis.

## Shapes and controls

- Square corners everywhere. No shadows or gradients.
- Buttons are outlined in 1 px of the page's text colour by default. At most one filled accent button per screen, the one Enter presses,
  such as Add.
- Boxes to type in are Surface with a 1 px InputBorder frame, about 44 px tall.
- Targets are 44 px where there's room. Page actions are 36 px.
- On the phones targets are 48dp. A Week block or "+N" chip smaller than that is drawn at its real size but takes
  taps over 48dp, sharing the gap at its middle with a near neighbour.
- Whatever has keyboard focus gets a 2 px outline in the background's `FocusOutline` (white on the dark ones).

## Motion

The same rules hold on the PC and both phones.

- **Calm and short.** Everything moves in 120 to 250 ms and eases out (quintic, or cubic where that's what's to hand):
  fast at the start and settling gently. Nothing bounces, overshoots, or loops.
- **Hover and press:** fills fade in over 120 ms and out over 200 ms. A press darkens the fill a touch. A picked
  row's fill and bar, a checked box's fill and tick, and a focused box's frame fade the same way.
- **Pages:** a page coming in fades up and slides about 10 px in from the right, over 240 ms. So do a page's own
  sections and views (Budget's, Settings', a note opened, the list or week, Ask opening). An earlier week or month
  comes in from the left. The side list's bar slides to the picked page over 180 ms.
- **Rows:** a new row fades in and settles 6 px into place, and a row done (with Hide done on) or deleted fades and
  folds up over 180 ms before the rows under it close the gap. A big change, such as a new filter, just redraws.
- **Cards, bars and sections:** they fade and lift a few pixels in as they appear. A section's chevron turns as it
  opens. Windows and menus fade up from 98% size over 180 ms, each time they're shown. A red dot fades in. The
  undo bar fades out as it goes.
- **Changes in place:** a figure, title or status line that changes crossfades its new value in, and a progress bar
  glides to its new length. A tick or a pick fades over 150 to 200 ms. A dragged row let go of eases into its place.
- **The whole look:** a new background or accent fades over the old one (200 to 240 ms) rather than snapping.
- **Reduce motion:** when the system asks for less motion (Windows' "Animation effects" off, Android's "Remove
  animations", iOS's "Reduce Motion"), nothing moves and every change lands at once. On the PC that's
  `SystemParameters.ClientAreaAnimation`, read each time, and `Motion.Off` (or `WAYPOINT_REDUCE_MOTION=1`), which the
  UI tests set. Each movement ends exactly where the page would be without it.

The PC's values and helpers are in `src/Waypoint.App/Motion.cs`. The iPhone's are in
`android/composeApp/.../ui/Motion.kt`, with the numbers in `android/shared/.../look/CalmMotion.kt`; its menus slide up
from the bottom as an action sheet does.

The Android app's are in `android/app/.../ui/common/Motion.kt`, on the same numbers; its menus are Material's own.

## Contrast

Every pair of text and background meets WCAG AA (4.5:1). Bars and the focus outline are at least 3:1 against the page
and the panels. `tests/Waypoint.Core.Tests/ThemeTests.cs` checks every pair. Add a check there with any new colour.
