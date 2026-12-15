# Look

How Waypoint looks on the PC: a black page, flat panels with a thin rule, white text, and grey for everything
secondary. Red marks only what's due or late. The values live in `src/Waypoint.Core/Theme/ThemePalette.cs`, and
`src/Waypoint.App/App.xaml` turns them into brushes and shared styles. Pages use those resources rather than their own
colours, so a change here reaches every page.

## Colours

| Name | Value | Used for |
|---|---|---|
| Background | `#000000` | The page and every window behind it |
| Surface | `#121212` | Panels: groups of rows, fields, menus, tooltips, cards, figures, the picked row |
| SurfaceHover | `#1E1E1E` | A row, choice or menu line under the mouse |
| Rule | `#2A2A2A` | Panel borders, dividers between rows, empty tracks (1 px) |
| InputBorder | `#444444` | The frame of a box to type in (1 px) |
| PrimaryText | `#FFFFFF` | Main text, figures, button outlines, the focus outline |
| SecondaryText | `#B8B8B8` | Labels, sub-lines, group headings |
| QuietText | `#9A9A9A` | The least important words: hints, empty lists, done rows |
| Accent | `#D0D0D0` | The one filled button, hover fills, checked boxes, the picked page |
| Urgent | `#FF7A70` | Due today, late, or a problem such as a blocked firewall |

The accent follows the theme (gray, blue, amber, teal, mono). Everything else is the same in every theme.
Black text sits on the accent fill.

Money's green (`MoneyMark`) is still used for Budget's own bars. Yellow is no longer used anywhere.

## Marked rows

Only three kinds of row are marked. Each gets a 3 px bar on its left and a SemiBold title:

- **Red bar:** work due today, and anything still open past its date.
- **White bar:** an exam in the next three days.

Every other row has no bar and a Regular title. A done row is quiet grey and struck through, with no bar. Hovering a
bar says what it means. `ItemMarks.StandsOut` decides which rows are marked, and the week's blocks use the same rule.

## Groups

Each group, such as a day on To do, has its heading above it: 15 px, sentence case, in SecondaryText. Its rows sit in
one flat Surface panel (`GroupPanel`) with a 1 px Rule border and a Rule divider between rows. Lists put their entries
in the same kind of panel.

## To do

The page opens with a Light "Up next" title, then a strip of figures (`FigureStrip`): Surface cells with a 1 px Rule
between them, a big Light number with a small unit after it, and a SecondaryText label under it. The figures are:

- how many are **left today**
- the **next** timed thing today, as its time and "next: \<title\>"
- money **left this week**, across the weekly budget categories
- **bedtime** tonight

A figure with nothing behind it, such as money with no weekly category, is left out rather than guessed. The strip is
hidden in the week view, which needs the height.

On the PC, To do keeps one column of groups. The filter column is on its left and Ask, which is also where things are
typed in, is on its right, so the page itself is about 590 px wide in the usual window, and its rows are held to a
readable width.

## Type

One family, Selawik, built into the app (`src/Waypoint.App/Fonts`, SIL Open Font License). Three weights:

- **Light:** page titles (30 px) and figures (30 px)
- **SemiBold:** marked row titles, labels and the picked menu line
- **Regular:** everything else

No capitals for headings, and no italics for emphasis.

## Shapes and controls

- Square corners everywhere. No shadows or gradients.
- Buttons are outlined in 1 px white by default. At most one filled accent button per screen, the one Enter presses,
  such as Add.
- Boxes to type in are Surface with a 1 px InputBorder frame, about 44 px tall.
- Targets are 44 px where there's room. Page actions are 36 px.
- Whatever has keyboard focus gets a 2 px white outline, in every theme.

## Contrast

Every pair of text and background meets WCAG AA (4.5:1). Bars and the focus outline are at least 3:1 against the page
and the panels. `tests/Waypoint.Core.Tests/ThemeTests.cs` checks every pair. Add a check there with any new colour.
