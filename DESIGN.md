---
# Generated from tokens/lawallet.tokens.json by scripts/build_tokens.py. Do not edit. Edit the prose below this block by hand.
version: "alpha"
name: "LaWallet"
description: "Near-black canvas, one network colour of light at a time, heavy tight Geist headlines, glass controls."
colors:
  primary: "#4C8DFF"
  secondary: "#F7931A"
  tertiary: "#009393"
  neutral: "#0A0A0A"
  night: "#0A0A0A"
  paper: "#F4F4F4"
  white: "#FFFFFF"
  lightning: "#4C8DFF"
  lightning-light: "#82AFFF"
  lightning-dark: "#3660AC"
  bitcoin: "#F7931A"
  bitcoin-light: "#FFB547"
  bitcoin-dark: "#A66415"
  tether: "#009393"
  tether-light: "#4CB3B3"
  tether-dark: "#036464"
  bank: "#94A3B8"
  bank-light: "#CBD5E1"
  neutral-900: "#171717"
  neutral-800: "#262626"
  neutral-700: "#404040"
  neutral-500: "#737373"
  neutral-400: "#A3A3A3"
  neutral-200: "#E5E5E5"
  neutral-100: "#F5F5F5"
  text: "#FFFFFF"
  text-2: "rgb(255 255 255 / 0.6)"
  text-3: "rgb(255 255 255 / 0.5)"
  success: "#4ADE80"
  danger: "#F87171"
  danger-strong: "#EF4444"
  danger-light: "#FCA5A5"
  warning: "#FBBF24"
  glass: "rgb(255 255 255 / 0.05)"
  glass-strong: "rgb(255 255 255 / 0.14)"
  rim: "rgb(255 255 255 / 0.09)"
  rim-strong: "rgb(255 255 255 / 0.14)"
typography:
  display:
    fontFamily: "Geist"
    fontSize: "96px"
    fontWeight: 800
    lineHeight: 0.93
    letterSpacing: "-0.04em"
  headline:
    fontFamily: "Geist"
    fontSize: "44px"
    fontWeight: 800
    lineHeight: 1.05
    letterSpacing: "-0.03em"
  body:
    fontFamily: "Geist"
    fontSize: "20px"
    fontWeight: 400
    lineHeight: 1.5
    letterSpacing: "0em"
  ui:
    fontFamily: "Geist"
    fontSize: "16px"
    fontWeight: 400
    lineHeight: 1.5
    letterSpacing: "0em"
  label:
    fontFamily: "Geist Mono"
    fontSize: "14px"
    fontWeight: 500
    lineHeight: 1
    letterSpacing: "0.14em"
  data:
    fontFamily: "Geist Mono"
    fontSize: "18px"
    fontWeight: 400
    lineHeight: 1.4
    letterSpacing: "0em"
  balance:
    fontFamily: "Geist"
    fontSize: "72px"
    fontWeight: 600
    lineHeight: 1.05
    letterSpacing: "-0.03em"
  amount:
    fontFamily: "Geist"
    fontSize: "18px"
    fontWeight: 600
    lineHeight: 1.2
    letterSpacing: "0em"
rounded:
  small: "10px"
  tile: "14px"
  control: "16px"
  panel: "24px"
  card: "28px"
  sheet: "30px"
  pill: "999px"
spacing:
  1: "4px"
  2: "8px"
  3: "12px"
  4: "16px"
  5: "24px"
  6: "32px"
  7: "48px"
  8: "64px"
  9: "96px"
  10: "128px"
motion:
  press:
    duration: "80ms"
    timingFunction: "ease-out"
  control:
    duration: "140ms"
    timingFunction: "cubic-bezier(0.2, 0.7, 0.3, 1)"
  enter:
    duration: "200ms"
    timingFunction: "cubic-bezier(0.33, 1, 0.68, 1)"
  exit:
    duration: "200ms"
    timingFunction: "cubic-bezier(0.4, 0, 1, 1)"
  screen:
    duration: "300ms"
    timingFunction: "cubic-bezier(0.33, 1, 0.68, 1)"
  overlay:
    duration: "300ms"
    timingFunction: "cubic-bezier(0.3, 1.3, 0.5, 1)"
  reveal:
    duration: "1000ms"
    timingFunction: "cubic-bezier(0.33, 1, 0.68, 1)"
---

# LaWallet design system

This file follows the [DESIGN.md format](https://github.com/google-labs-code/design.md). Drop it into any project to make an AI agent or a designer produce LaWallet-looking interfaces. The full brand kit (logo files, symbols, components, social templates, the manual) is at https://github.com/lawalletio/branding.

## Overview

LaWallet is a Lightning wallet built for communities. It holds three kinds of money and gives each a colour: blue for Lightning, orange for Bitcoin onchain, teal for dollars.

The interface is a near-black canvas (`#0A0A0A`) with **one colour of light at a time**. The colour is not decoration: it tells you which money you are looking at. On top of the light sit heavy, tight white headlines, quiet grey sentences, glass controls and mono labels. It should feel fast, calm and finished: closer to a well-made instrument than to a crypto dashboard. No neon, no coins, no rockets, no gradients across many hues.

The audience ranges from people paying with their phone for the first time to developers running their own server, so the surface is plain and the protocol names appear only where they help.

## Colors

- **Night (`#0A0A0A`)** is the canvas for every screen, page and post. There is no light theme for interfaces. **Paper (`#F4F4F4`)** exists for print and documents only.
- **Lightning (`#4C8DFF`, `primary`)** is the default tone, used when the subject is LaWallet itself or the Lightning network.
- **Bitcoin (`#F7931A`, `secondary`)** is the tone of onchain pages, self-custody and keys.
- **Tether (`#009393`, `tertiary`)** is the tone of dollar (USDT) pages and swaps.
- **Bank (`#94A3B8`)** is a neutral tone for bank and fiat topics. It is not a network.
- Each tone has a **light** step for text in that colour (labels, links, focus rings) and a **dark** step for pressed fills.
- **Text** is white. Sentences are white at 60% (`text-2`), captions at 50% (`text-3`), never lower.
- **Success (`#4ADE80`)** confirms and marks money coming in. **Danger (`#F87171`)** blocks. Both always come with an icon, a sign or a word.

**One tone per page.** Pick it from the subject, set it once on the root (`data-tone="ln | btc | usdt | bank"`) and build every coloured element from `--lw-tone`, `--lw-tone-light` and `--lw-tone-rgb`. A second network colour appears only where an element names that network (a Bitcoin icon, the network switch, the logo's isotype).

The tone arrives as light, not as a flat fill: a soft dome from the top of the surface (about 32% of the tone at its centre) and a fainter pool low on one side. The recipe is in `guidelines/colour.md`.

## Typography

Two open-source families: **Geist** for everything people read, **Geist Mono** for labels, addresses, amounts in data and code.

- **Display** and **headline** are weight 800 with negative tracking and a line height under 1.1. They are the same weight as the logo.
- **Body** is weight 400 at 60% white. **UI** text is 16 px.
- **Label** is Geist Mono, uppercase, +14% tracking, in the light step of the tone, prefixed with `//` at 45% opacity: `// LIGHTNING`.
- **Balance** and **amount** are weight 600 with tabular figures so digits do not move.
- Sentence case everywhere except labels. Headlines made of sentences end in full stops.
- Amounts are led by the sat symbol; the dollar value goes on the line below, smaller.

## Layout

A 4-point spacing scale (`spacing.1` = 4 px to `spacing.10` = 128 px). Screen and card padding is 16; groups are 24 or more apart; related items 8 or 12.

- Web: container 1152 px, breakpoints 640 / 768 / 1024 / 1280, text measure 672 px for leads.
- App: 16 dp screen padding, touch targets 48 dp (44 px on web).
- Artboards and posts: margin = short side ÷ 12; logo top left on the margin; at least 40% of the area left empty.
- Text is left aligned. Only a hero is centred.

## Elevation & Depth

Depth comes from light on glass, not from drop shadows.

- **Cards** are a diagonal gradient lit from the top left (`#222224` → `#141415` → `#070707`) with a 1 px inner rim in white 9%.
- **Glass** controls are white at 5% with a 1 px rim in white 14%; the top edge carries a brighter 1 px highlight.
- **Primary fills** are lit from above: tone + 14% white at the top, tone in the middle, tone − 38% black at the bottom, with a 1 px light rim.
- Only floating things (toasts, dialogs, the app bar) cast a shadow, and it is black, soft and short.
- No coloured glows.

## Shapes

Round and soft. Buttons, chips, badges and the app bar are full pills. Cards and dialogs are 28 px, inner panels 24, fields and toasts 16, small tiles 14. Icons are line icons (Lucide: 24 grid, 2 px stroke, round caps); symbols for the networks are solid shapes.

## Motion & Micro-interaction

Fast in, faster out. Controls respond in 140 ms; pressing scales a control to 96% in 80 ms; overlays arrive in 300 ms with a small overshoot and leave in 200. Only opacity and transform are animated. Only payments earn a long animation. Honour `prefers-reduced-motion` by replacing movement with a 200 ms fade.

## Voice & Content Strategy

Plain, sovereign, direct, warm. Lines are two short beats, each ending in a full stop, under six words: "Your keys. Your sats.", "Tap. Paid.", "Sats in a second."

- Buttons are a verb, one or two words: Continue, Copy address, Send.
- Errors say what happened and one thing to try: "Couldn't send your payment. Check your connection and try again."
- Write LaWallet (never La Wallet, Lawallet, LW), Lightning, Bitcoin the network and bitcoin the money, sats, onchain, Nostr.
- Never promise returns or price, never say "anonymous", "instant" for onchain, "free" for network fees, "best" or "#1". No exclamation marks, no emoji in the interface.
- Use demo data: `ana@lawallet.io`, 21,000 sats.

## Components

Reference implementations live in this kit: `@components/index.html` (every component, live, with all states) and `@components/components.css` (the styles, built on the tokens). The catalogue is `@components/README.md`.

```yaml
components:
  button-primary:
    backgroundColor: "{colors.primary}"
    textColor: "{colors.white}"
    rounded: "{rounded.pill}"
    height: 46px
    padding: 0 22px
  button-primary-large:
    backgroundColor: "{colors.primary}"
    textColor: "{colors.white}"
    rounded: "{rounded.pill}"
    height: 56px
    padding: 0 27px
  button-secondary:
    backgroundColor: "{colors.glass-strong}"
    textColor: "{colors.paper}"
    rounded: "{rounded.pill}"
    height: 46px
    padding: 0 22px
  button-destructive:
    backgroundColor: "{colors.danger-strong}"
    textColor: "{colors.white}"
    rounded: "{rounded.pill}"
    height: 46px
  scan-button:
    backgroundColor: "{colors.primary}"
    textColor: "{colors.white}"
    rounded: "{rounded.pill}"
    size: 87px
  input-field:
    backgroundColor: "{colors.glass}"
    textColor: "{colors.text}"
    rounded: "{rounded.control}"
    height: 50px
    padding: 0 16px
  card:
    backgroundColor: "{colors.neutral-900}"
    textColor: "{colors.text}"
    rounded: "{rounded.card}"
    padding: 28px
  badge:
    backgroundColor: "{colors.glass-strong}"
    textColor: "{colors.neutral-200}"
    rounded: "{rounded.pill}"
    height: 24px
    padding: 0 10px
  toast:
    backgroundColor: "{colors.neutral-900}"
    textColor: "{colors.text}"
    rounded: "{rounded.control}"
    padding: 11px 18px
```

In every component, "primary" means the page tone: on a Bitcoin page the primary button is orange, on a dollar page teal.

- **Buttons**: primary (tone fill), secondary (glass), outline, text, destructive, icon. Heights 56 (main action), 46 (default), 34 (inline). Label weight 600. In a button the icon comes first with an 8 px gap. Disabled is 36% opacity. Loading replaces the icon with a spinner.
- **Scan button**: a round button in the page tone, 87 px in the app bar, 56 on web, 40 inline, with the `scan-qr-code` icon at 41% of its size. No glow.
- **Fields**: 50 px tall glass. Focus is a 1.5 px line in the light tone plus a 4 px halo. Valid shows a green check, error a red message with an icon.
- **Network switch**: a segmented pill; the active segment takes the tone and slides.
- **Wallet home**: address pill at the top, the balance as the largest element, three dots for the network pages, a glass bar at the bottom with Receive · scan · Send.

## Do's and Don'ts

- Do use one tone per page, chosen by the subject.
- Do keep the canvas `#0A0A0A` and let at least 40% of it stay empty.
- Do set headlines in Geist 800 with tight tracking, and labels in Geist Mono uppercase.
- Do use the logo files from the kit; the isotype keeps its three colours or becomes one flat colour.
- Do pair every state colour with an icon, a sign or a word.
- Don't mix two network colours as decoration, and don't blend orange into a gradient.
- Don't use a light background for an interface, a drop shadow under a card, or a coloured glow.
- Don't retype the logo, recolour the isotype, or use the retired green palette (Mint, Guita, Prism) and fonts (Inter, DM Mono) from the v2 kit.
- Don't use stock "crypto" imagery, mascots, 3D renders or generated pictures; show the real product.
- Don't put text below 50% white on Night, or long white labels on an orange fill.
