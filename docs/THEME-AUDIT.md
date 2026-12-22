# Theme audit: what is measured, what is not, and what the first real run said

Ahmed's requirement: every surface readable in every theme, checked by looking, not assumed. This is where that
stands on 22 Dec 2026.

## What runs in the gate

1. `PageBuildTest.selectionPanelFitsAndReadsInEveryTheme` (commit 5144523): for dark, light, glass, black, sky and
   custom, the selection panel is no wider than the page, every button label fits inside its button, the panel surface
   is dark (luminance below 0.2) with header contrast at least 3:1, and the header names the selected item. Green.
2. `PageBuildTest.wholePageFitsInEveryTheme` (commit 6e504cc): no view on the Downloads page wider than its parent,
   no visible button label wider than its button, per theme. Green.

## What does not run, and why

- **The bitmap renderer.** `VisualRenderTest` (Robolectric native graphics, real pages to PNGs) cannot complete on the
  GitHub runner: the full class at 15 minutes, the full class with the android-all runtime cached, and a single
  existing test at 12 minutes all sat inside `:app:testDebugUnitTest` until killed and wrote no image. `PageBuildTest`,
  which is Robolectric without native graphics, passes in the same job. The step is out of the workflow (commit
  b3660d6). So: **no theme screenshot exists, and none will come from CI.**
- **The palette check is not in the gate yet.** `ThemeContrastTest` (commit 9d5c6d3) compares the app's own colour
  functions against each other per theme, with translucent fills blended over what is behind them, and
  `Ui.pageFill` (commit 9ddd2be) gives each theme's real page colour - the light theme's page is #FAF6EF to #EDE3D3,
  which the first version of the test had been measuring as if it were dark.

## What the first real run of it reported (run 51041028226)

It ran for the first time only after being added to the workflow's fixed class list (commit e27a6dc) - before that its
green was vacuous. Its failures mix two different things, and that is why it is not gating the build yet:

- **Artefacts.** `primaryText` is `R.color.text_primary`, a resource; in a Robolectric test built on a plain context it
  resolves to the default theme's value, not the value the running theme would paint. Every `primaryText` line in the
  report is therefore suspect until the test builds the page under the app theme.
- **A real risk worth chasing.** In the light theme, `strongText` (cream #F1E3CC), `labelText` (#E9DDD0), `bodyText`
  (#D9CDBF), `subText` and `hintText` are all measured against that light page at 1.09-1.37:1. Those colours are the
  same in every non-sky theme, so if any of them is painted straight onto the light page, the light theme is
  unreadable in exactly the way he described. That has to be confirmed by following where each colour is used, not by
  this number alone.

## Next

1. Make the test build the page under the app theme so `R.color.text_primary` resolves as the phone would.
2. Follow the light-theme text colours to their call sites and confirm or dismiss the 1.09-1.37:1 readings.
3. Only then put the palette check in the gate, and fix whatever survives as a real defect.

## The light-theme reading, resolved (22 Dec, 1:58 PM)

Dismissed as an artefact, with the code that settles it:

- `MainActivity.applyTheme()` switches the framework night mode with the app's own theme setting: "light" sets
  `MODE_NIGHT_NO`, and every other theme sets `MODE_NIGHT_YES`.
- `R.color.text_primary` is `#2B221B` in `values/` and `#F6EFE6` in `values-night/`. So in the light theme
  `primaryText` is dark text, which is correct on the light page, and in the dark themes it is cream, which is correct
  there.
- The cream colours that measured 1.09-1.37:1 (`strongText`, `labelText`, `bodyText`, `subText`, `hintText`) are used
  on the dark surfaces - the selection panel, the menu sheets, the dialogs - which stay dark in every theme.

The test measured them against the light page because a plain Robolectric application context never went through
`applyTheme()`, so the night-mode switch never happened and `R.color.text_primary` came back as the default (dark)
value in every theme. That is the same artefact for every theme, not a defect in the app.

So: **no shipped defect, nothing to fix in the palette.** Before ThemeContrastTest can gate, it has to reproduce
`applyTheme()` - set the night mode per theme before reading any colour - and then its numbers mean what they say.

## Resolution: the custom-theme reading was real (1.6.49)

The 2.90:1 the first run of the palette check reported for a custom theme was not a measurement artefact. The gate
printed the pair on the next failing run:

    custom: ink on goldTop is 2.90:1 (ink #FFFFFF on #6A97EB, accent #E0B15A)

So the surface the app fills for a custom theme is a derived #6A97EB, while the accent the user picked is #E0B15A. The
old rule chose the label by a luminance threshold on the surface, and put white on a mid-blue.

Fixed in 1.6.49 by removing the rule: `Ui.ink` now measures #1B1B1B and #FFFFFF against the button colour the app
actually paints and returns whichever contrasts more. On #6A97EB that is #1B1B1B at 5.4:1; on the sky theme's light
blue it is #1B1B1B too; on a dark accent it stays white. The check is unchanged, so it still fails if a future surface
has no readable label in either direction.
