# Aurel Server: the design

The rules of every screen of the app. A file in `design-system/aurel/pages/` adds to them for one screen.
The values live in code and nowhere else: `AppTheme.kt` (colours, looks, corners), `ui/design/Jx.kt` and `Kit.kt`
(Compose), `UiKit.kt` (Views). Change them there, then here.

## The idea

A small cinema at home. The server is a **lit sign**: when it runs, the sign on Home glows in the accent colour with a
row of bulbs; when it is off, the sign is dark. The same sign heads the three setup steps. Around it everything stays
quiet: a plum ground, plain cards, and one fixed colour for each section, so movies are the same blue on Home, in
lists and in Settings.

## Choices of the user

Settings > Appearance & language offers six ready-made looks (`AppTheme.LOOKS`) and the choices they are made of:

| Choice | Values |
|---|---|
| Mode | System, Light, Dark, Black |
| Accent | wallpaper colours (Android 12+) or one of the named accents; gold at first |
| Surface | filled cards, no cards, outlined cards |
| Ground | plum, tinted with the accent, neutral graphite |
| Icons | a colour for each section, or one colour |
| Corners | sharp, soft, round (`AppTheme.radius`, `jxShape`) |
| Bottom bar | floating, line, island (icons only; long press shows the name) |
| Services menu | arc, row, grid, list; each in the shape of the bottom bar, opening from its Menu item on the side the language starts at (`BarShape`). Until one is chosen: floating goes with grid, line with list, island with arc |
| Contrast | normal or high |

A screen must work with every one of them: never write a hex value or a fixed radius in a screen.

## Colour roles

| Role | Dark plum | Light | Use |
|---|---|---|---|
| `bg` | `#17131F` | `#F4F3F8` | page |
| `card` | `#231E2E` | `#FFFFFF` | the one container |
| `inner` | `#2F283D` | `#ECEAF3` | a control or a box inside a card |
| `text` / `text2` / `muted` | `#F5F0FA` / `#D2CADE` / `#ABA3BC` | `#1B1630` / `#433D5A` / `#625C78` | title / body / notes |
| `accent` | the chosen one | its darker twin | links, progress, the selected item |
| `fill` / `onFill` | gold / near black | the accent / white | the lit sign and the **one** main button of a screen |
| `ok` / `warn` / `bad` | green / orange / red | darker twins | states only, always with a word or an icon |
| `section(MOVIES ... APPS)` | blue, pink, orange, mint, violet, sky | darker twins | the icon and tile of that section |

Text has at least 4.5:1 on its ground in every mix of these choices (`AppThemeAppearanceTest`). Selected chips and tabs use the inverse colours
(text colour as the ground), not the accent, so the main button stays the only filled accent.

## Type

One family, Readex Pro (Latin and Arabic drawn together); the system's font for languages it has no letters for
(`AppFonts.ownFace`). Screen title 26, page title 20, section 16, row title 15, body 14, small 13, never below 12.
No letter spacing: it tears Arabic letters apart. No capitals for emphasis.

## Space and size

Steps of 4 and 8. Page side 16, card padding 16, between cards 12, between sections 20. Rows are at least 56 high and
anything that can be pressed at least 48. Two levels of depth: ground and card. No shadows, gradients, glow or
decorative emoji.

## Pieces

- **Compose** (new screens): `JxCard`, `SectionLabel`, `JxRow`, `PillButton` (PRIMARY once per screen, TONAL, OUTLINE,
  DANGER, TEXT), `FilterBar`, `SegmentedTabs`, `SummaryCard`, `EmptyCard`, `ProgressLine`, `RoundIconButton`.
- **Service screens**: build a `Page` of `Block`s (`ui/page/`), never views by hand.
- **Settings**: the lines of `settings/SettingsLines.kt` (`Group`, `SwitchLine`, `OpenLine`, `PickLine`, `ResultLine`...).
- **Dialogs**: `ui/ThemedAlert`, `Widgets.dialog`, `TaskProgressDialog`.

## Order on a screen

What it is and its state, then the one main action, then the rest; details fold away (`FoldLine`). Setup steps fill
the screen and never scroll: when a step does not fit, the sign shrinks (`SetupFrame`).

## Words

- The function is the title in the app's language, the program's name is small under it: Movies, then Radarr.
- Say what happens and what to do, without internal terms. An error says what went wrong in plain words
  (`SetupChecks.explain`, `ArrMessages.plain`) and offers the button that helps.
- Every text goes through `I18n`; see the language rules in `CLAUDE.md` (isolated Latin parts, Latin digits,
  Arabic counts).

## Before a change is done

Look at it (`AUREL_SHOTS=<folder> ./gradlew :app:testDebugUnitTest --tests '*shots*'` draws the screens): dark and
light, Arabic and English, 320 dp wide, and the empty, loading, failed and full states.
