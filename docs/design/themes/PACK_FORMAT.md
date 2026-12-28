# Theme pack format

A theme pack is one JSON file. It sets the colours, the font and the bold flag of the launcher.
Packs are bundled with the app and can be imported from a JSON file; export writes this same
format.

**Wallpaper and text size are not part of a pack.** Those settings stay where they are when a pack
is applied. Nothing in this file may set or override them, and the pack picker must not offer them.

## File location and naming

- Bundled packs live in `docs/design/themes/packs/` as `<name>-<mode>.json` (base) and
  `<name>-bold-<mode>.json` (bold version), all lowercase, for example `thumbline-light.json` and
  `thumbline-bold-light.json`. The app bundles a byte-identical mirror of this folder at
  `app/src/main/assets/packs/` (kept in sync by `ThemePackAssetsTest`).
- Every pack has a **bold version**: a separate pack with the same colours and `"bold": true`, so it
  can be picked from the list in one step (for example "Diwali Bold"). A pack whose base already
  ships bold (Halloween, Diwali, Christmas, New Year) has a Bold version with identical colours.

## Fields

| field | type | format | required | meaning |
|---|---|---|---|---|
| `name` | string | non-empty, unique among bundled packs | yes | Name shown in the picker, for example `Thumbline Bold` |
| `mode` | string | exactly `light` or `dark` | yes | Which variant this file is |
| `background` | string | `#RRGGBB` hex | yes | Home background colour |
| `surface` | string | `#RRGGBB` hex | yes | Cards, sheets, dialogs |
| `ink` | string | `#RRGGBB` hex | yes | Primary text and icons |
| `inkMuted` | string | `#RRGGBB` hex | yes | Secondary text (dates, hints) |
| `accent` | string | `#RRGGBB` hex | yes | Thumbline accent, pills, highlights |
| `accentSecondary` | string | `#RRGGBB` hex | yes | Second accent (weather, charts) |
| `snow` | string | `#RRGGBB` hex | no | Snow colour; only Christmas packs set it |
| `font` | string | one of `Inter`, `IBM Plex Sans`, `Nunito` | yes | Font family; must be a bundled font |
| `bold` | boolean | `true` / `false` | yes | Bold text on or off |

Hex values are uppercase or lowercase `#RRGGBB`, six digits, no alpha, no shorthand. `mode` has no
other values — `system`, `auto` or `Light` are rejected. There are no extra fields: unknown fields
are rejected so a typo cannot silently do nothing.

## Validation (rejection rules)

An import or a bundled file is rejected when any of these is true:

1. **Bad hex** — any colour field that is not `#RRGGBB` (wrong length, non-hex characters, `rgb()`,
   named colours).
2. **Missing required field** — any field in the table marked required, including `bold` (`false`
   must be explicit, not implied by absence).
3. **Unknown mode** — `mode` is not exactly `light` or `dark`.
4. **Failed AA contrast** — the variant does not pass the thresholds in
   [`CONTRAST.md`](CONTRAST.md): 4.5:1 for `ink` and `inkMuted` text against `background` and
   `surface`; and for `accent` and `accentSecondary`, either 3.0:1 against `background` (accent-only
   use) **or** at least 4.5:1 with a text colour on the accent (fill use, dark `#0B0B0C` or white).
   The error names the pair and the measured ratio.

A rejected import changes nothing: the current pack stays active.

## Worked example

`thumbline-light.json` (Thumbline, light variant):

```json
{
  "name": "Thumbline",
  "mode": "light",
  "background": "#FFFFFF",
  "surface": "#F1F1EF",
  "ink": "#0E0E0F",
  "inkMuted": "#5A5A60",
  "accent": "#D9F24B",
  "accentSecondary": "#C2185B",
  "font": "Inter",
  "bold": false
}
```

Every field from the table appears, colours are `#RRGGBB`, `mode` is a bare `light`/`dark`, and
`bold` is written out even though it is `false`. A Christmas pack would add one optional field:

```json
"snow": "#6FB594"
```

The Bold version of the same pack, `thumbline-bold-light.json`, is identical except:

```json
"name": "Thumbline Bold",
"bold": true
```

## Decorative dressing (app-side, derived from the family name)

The seasonal packs show decorative dressing on the home screen — Halloween (spider web, bats,
ghost, jack-o'-lantern), Diwali (diyas, firework bursts, lotus), Christmas (string lights,
Santa hat, tree, gifts, `snow` snowfall, plus the animated sleigh described below) and
New Year (diamond sparkles, a champagne flute, rising bubbles and the Midnight Drop). This is
**not** pack data: the JSON above stays colours + font + bold. Decoration is an app-side
presentation choice, drawn by `HomeDecorView` when the pack id's family prefix (the part
before the first `-`) is `halloween`, `diwali`, `christmas` or `newyear`; non-seasonal
packs (Thumbline, Sage, Midnight, Rose) stay flat, and unknown families simply draw nothing.
The geometry and motion come from the home mock (`mocks/index.html`, `decorHTML`) and, for
the Midnight Drop, from `mocks/newyear-dressing-mock.html`; right-aligned home text mirrors
the layout.
Diwali lays six diyas evenly across the full screen width along the bottom edge, with flame
glows, a soft light strip and rangoli dot accents. While animations are on it also launches
rockets from just above the diya row (diwali-rockets-mock): one bursts into one of five
patterns (chrysanthemum, ring, willow, palm, double-ring), randomised per launch; an auto
salvo every 7s is usually a single rocket and sometimes two or three (the bands skew
bigger after dark — 19:00-23:59 local gives 25% one, 40% two, 35% three), and a double-tap on
the home screen with the gesture unset (and lock mode off — otherwise it locks) fires a
3-5 rocket celebration (or pick
"Rockets" as the double-tap action to fire it with any pack). The sky is capped at five
live bursts; excess rockets are skipped, not queued. Each burst also emits a visible
shockwave ring — a circle expanding from the boom point over about 1.4s — and as its front
passes, the home clock wobbles on a damped spring (rotation hard-clamped and always
returned to exactly zero), the diya flames flare and settle back to their flicker, and the
rangoli dots scatter away from the blast and spring home. Bursts also shed embers that
rain down under gravity and bounce off the bottom light strip until they fade. All of this
runs only while the Diwali dressing is animating: with animations off, on e-ink, or on
non-Diwali packs there are no rings, embers, flares or clock rotation, and a reconfigure
or loop restart clears every trace of it. None of this is pack data, and the
static frame (e-ink, animations off) draws no rockets at all.
Christmas runs on the same loop and clock: while animations are on, a sleigh (Santa,
reindeer and sleigh, from the bundled `christmas_sleigh` vector art, mirrored when flying
right to left) crosses the sky every 11s, or on a double-tap when the gesture is unset (or
"Fireworks" is the double-tap action). Passing the tree flashes the star and springs the
gift lids open with confetti, which falls, bounces off the bottom edge and fades. Passing
the clock sends a gust through the snowfall and kicks the clock on the same damped spring
as the Diwali shockwave, and the tree ornaments chase in sequence. With animations off, on
e-ink, or on non-Christmas packs none of it exists: the static frame keeps closed gifts,
still snow and plain ornaments, and a reconfigure or loop restart clears the sleigh, trail,
confetti, gift pop and gust.
New Year runs on the same loop and clock (`mocks/newyear-dressing-mock.html`): ten four-point
diamond sparkles twinkle in alternating accent colours while a champagne flute stands
bottom-right and eight bubbles rise from its mouth with a sine sway. A double-tap with the
gesture unset, or "Fireworks" as the double-tap action, fires the Midnight Drop: a hairline
shaft pulses, the gold ball accelerates down it, and at touchdown an expanding halo, 12–16
gold sparks, twin 26-piece confetti cannons from the bottom corners and a kick on the same
clock spring as Diwali and Christmas all fire, followed by a two-second afterglow in which
the ball rests and the halo pulses twice more. A quiet automatic small drop happens every
30s with the shaft, ball, halo and four sparks but no cannons or clock kick. With animations
off, on e-ink, or on non-New-Year packs none of the drop exists: the static frame draws
full-opacity sparkles, the flute and fixed staggered bubbles only — no shaft, ball, sparks
or confetti — and a reconfigure or loop restart clears the drop, particles and auto timer
(`clearNewYear`).
The pack background colour itself is a
scrim over the system wallpaper: Settings → Appearance → Background opacity (0–100%, shown
while any pack is active) sets how much of the user's photo shows through — 100% is the
solid pack colour, lower lets more photo through (text contrast over the photo is the
user's trade-off). The setting is never pack data.
The
format rules are unchanged: an importer must never reject a pack over decoration, and a
missing or unknown family is not an error.
