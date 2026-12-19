---
version: alpha
name: Butter Hatch
description: "A hand-kept journal on butter-cream paper: every title in a fat friendly serif, asides in its italic, tiny tracked caps for labels, pen-line doodles shaded with hatching and printed over an off-register butter spot, small 3:4 picture plates on muted grounds, and near-white sticker cards tilted a few degrees with one soft warm shadow. Bottle green appears only as a small live signal."
colors:
  paper: "#F0EAD8"
  sheet: "#F7F5EC"
  sticker: "#FDFCF7"
  ink: "#222322"
  warm-ink: "#38332C"
  secondary: "#696457"
  faint: "#ABA38C"
  hairline: "#D9D2BD"
  butter: "#F8E098"
  green: "#218871"
  plate-sage: "#97A59A"
  plate-clay: "#D3A48C"
  plate-dusk: "#9DAAB4"
  plate-plum: "#B7A0AB"
  plate-straw: "#E9D08A"
  plate-olive: "#AEAA82"
  plate-dark: "#38332C"
---

## Project overrides (错题本 · Android / Jetpack Compose)

- 平台：Android（Kotlin + Compose，Material3 组件穿本卡的 token）。pt 换算为 dp，1:1；参考宽 430pt，主流 Android 宽 393–412dp，按 §8 的 0.9 系数缩放显示级字号、版面与插图。
- 字体：Georgia 不在 Android 上 → 拉丁衬线用系统 `FontFamily.Serif`（Noto Serif）Bold / Italic，数字一律衬线粗体；中文标题用系统 CJK 无衬线 SemiBold（对应卡里的 PingFang SC Semibold），中文旁白用 Regular、不伪斜体；标签中文用 Medium + 0.5sp 字距代替大写。手写体仅用于用户自己写的笔记，可后续内置 OFL 手写字体，暂以衬线斜体兜底。
- 内容映射：「图版 plate」= 一道错题（按学科轮换 6 种底色，学科固定配色）；「英雄贴纸」= 当前正在复习的那一组；「绿色」只表示「今日到期 / 进行中」；书签丝带标记正在复习的题。
- 底部五栏：错题 / 助手 / 复习 / 统计 / 我的（0.3.1 加「助手」；卡里允许 3–5 栏）。
- 深色模式按 §2 Semantic 的深色值提供，默认浅色。
- 用户可见文案不出现「Gemini」字样（待用户确认后可放开）。
- 0.3.1：错题页是「书架」——一本错题本 = 一块科目底色的 3:4 图版加一条压暗的书脊，封面上贴一张微歪的贴纸写在学题数；两列排。科目底色在这里是「一科一色」的分类色（卡里允许产品给类别指定颜色）。要复习的本子右上角一个黄油圆点（不用绿色，绿色留给首页的「今天要复习」）。
- 0.5.0：设置里的分组列表（同步位置、AI 渠道）用一张 sheet 色的 HatchSheet 装一组行、行间细线，不嵌套卡片；渠道行首是纸色底 + 细墨线的首字母圆标（不上彩色），右边绿/灰状态点（绿 = 可用）。分段切换（沿用上次 / 固定默认）是纸色胶囊里一颗贴纸白的选中胶囊。删除对话、清空对话也改成「做完给 5 秒撤销」，不弹确认框。
- 0.5.0 图标：奶油纸底 #F0EAD8 + 墨线小本子（斜 16°），黄油色块上一笔把错叉改成对勾，瓶绿书签丝带；自适应图标前景矢量在 66dp 安全圆内，另有单色主题图标；商店图标 store/icon-512.png。
- 0.3.0：首页主操作用浮动的墨色胶囊「拍错题」（相机线图 + 衬线粗体字，贴纸阴影，右下角），比卡里只有加号的圆形浮动键多一个字，为了让第一次用的人一眼知道怎么录题。


# Design System: Butter Hatch (iOS)

All dimensions are iOS points (front-matter `px` = pt), measured on a 430–440pt-wide phone; on a 390–402pt phone multiply display type (30pt and up), plates and sheet zones by about 0.9 and keep everything else. This file describes a *style*. The reference screens it was measured from happen to show one product; their subject, copy and numbers are examples only. Carry the treatment to whatever the product is.

## 1. Visual Theme & Atmosphere

Butter Hatch looks like a journal somebody keeps by hand and is quietly proud of. The whole screen is one flat sheet of butter-cream paper (`#F0EAD8`), edge to edge, behind the status bar and behind the tab bar, with no gradient and no texture. On that paper sits near-black ink (`#222322`), and ink does almost everything: it sets every title in a fat, soft, low-contrast serif; it draws every picture as a round-capped pen line; it fills the one big button; it underlines the active tab with a little squiggle.

Three things make the style recognisable at a glance. **First, the serif.** Screen titles, card titles, row titles, item names, big numbers and even the label inside the primary button are bold serif; supporting sentences are the same serif in italic; only the tiny labels (dates, units, column heads) switch to a grotesk in tracked capitals. **Second, the pen.** Pictures are line drawings with 1.5–2pt round strokes, shaded with parallel hatch lines or solid black, never grey; and a pale butter yellow (`#F8E098`) is printed *under* the line a few points off register, like a cheap two-colour press. Wherever that butter sits is the thing that matters now. **Third, the stickers.** Most of the page is flat ink on paper with 1pt hairlines, but a few things — the item in progress, a small win, a note — are near-white cards (`#FDFCF7`) with a soft warm shadow, tilted 1–7 degrees as if stuck on by hand, overlapping each other and the edge of whatever is behind them.

Colour beyond that is rationed. Picture plates (small 3:4 tiles that stand for items) take one flat muted ground each from six dusty tones plus one warm black. Bottle green (`#218871`) is the single "live" signal: a status dot, one pill, the filled part of one gauge. The mood is warm, unhurried and a little funny; the page is mostly paper, with colour arriving in small rectangles.

**Key Characteristics:**
- One flat butter-cream paper (`#F0EAD8`) under everything; light appearance by default
- Fat bold serif for every title and number; serif italic for asides; 9–10pt tracked grotesk caps for labels
- Ink pen-line pictures with hatch shading and an off-register butter (`#F8E098`) spot
- 3:4 picture plates on flat muted grounds — a minority of small coloured rectangles on a quiet page
- Sticker cards: `#FDFCF7`, 14–20pt corners, tilted, one soft warm shadow, overlapping allowed
- Selection shown by a squiggle; green (`#218871`) only as a small live signal

## 2. Color Palette & Roles

### Paper & Surfaces
- **Paper** (`#F0EAD8`): the screen; also the tab-bar background and the fill of "not yet" markers.
- **Sheet** (`#F7F5EC`): one step lighter; the large panel holding a calendar, chart or summary. Edge 1pt `#D9D2BD`. No shadow, never tilted.
- **Sticker White** (`#FDFCF7`): sticker cards and round icon keys. Edge 0.7pt ink at 7% opacity.
- **Hairline** (`#D9D2BD`): 1pt rules, dividers between figures, progress and gauge tracks, list separators.

### Ink & Text
- **Ink** (`#222322`): titles, numbers, line art, the primary button, selected states, progress fill.
- **Warm Ink** (`#38332C`): secondary links, the dark plate ground, the tint of every shadow.
- **Secondary** (`#696457`): caps labels, italic asides, timestamps, inactive tabs, steps not reached yet.
- **Faint** (`#ABA38C`): days still to come, disabled text, outlines of future step markers.

### Spot Colours
- **Butter** (`#F8E098`): printed under line drawings, shifted 2–4pt right and 1.5–3pt down so it peeks out one side and leaves a sliver of paper on the other. Also the fill of the "current" marker. A spot, not a surface: never a card background, a button fill or text.
- **Bottle Green** (`#218871`): the live signal — a 7pt status dot with a caps label in the same green; a capsule pill with white text; the value arc of a gauge; a 38pt round badge with a white glyph. One green signal per card, two or three small green things per screen at most.

### Plate Grounds (content colour, not UI colour)
Sage `#97A59A`, clay `#D3A48C`, dusk `#9DAAB4`, plum `#B7A0AB`, straw `#E9D08A`, olive `#AEAA82`, all drawn on in ink; and warm black `#38332C`, drawn on in butter line, for about one plate in six. Rotate through them so neighbours differ; they carry no meaning unless the product assigns one colour per category. On a plate the drawn subject is filled `#F7F5EC` (`#554E43` on the dark plate), not butter. Plate grounds never become backgrounds for cards, buttons, chips or chart bars.

### Semantic
- **Success / live / on track**: Bottle Green. **Error / destructive** (derived; not in the reference): brick `#B4533C` as text and 1.5pt outline only, no red fills.
- **Dark appearance**, only if the product demands it: paper `#1E1C19`, sheet `#262320`, sticker `#2E2A26`, ink `#EFE8D6`, secondary `#A69F8E`; butter and green unchanged.

## 3. Typography Rules

### Font Family
- **Display serif**: `Georgia` Bold — the fat, friendly, low-contrast serif for every title and number. Fallback: New York Bold / system serif bold, then `serif`. Titles are always Bold.
- **Italic**: `Georgia` Italic, regular weight — asides, subtitles, inactive text tabs, the serial on a plate.
- **Labels**: system grotesk (`SF Pro` / system sans) Semibold, ALL CAPS, tracked 13% of the size.
- **Handwriting**: `Bradley Hand` Bold (fallback: a casual marker script, then the serif italic) — personal notes and sticker captions only.
- **Chinese**: Georgia and the handwriting face have no Chinese glyphs. Set Chinese in `PingFang SC` — Semibold for titles, Regular for asides (no faked italic), Medium for labels with 0.5pt tracking instead of caps. Latin digits stay in the serif.

### Hierarchy

| Role | Font | Size | Notes |
|------|------|------|-------|
| Cover headline | Georgia Bold | 57pt | Line height 1.0, tracking -1.2pt; left-aligned, 2–3 words a line, 4–5 ragged lines on bare paper |
| Sheet title | Georgia Bold | 52pt | Tracking -1pt; the period name, centred on the sheet (see Sheet for long names) |
| Detail title | Georgia Bold | 31pt | Tracking -0.5pt, line height 1.05; two lines, beside a plate |
| Screen title | Georgia Bold | 22pt | Header title; also the title in a hero sticker |
| Section head | Georgia Bold | 20–21pt | |
| Figure | Georgia Bold | 21–23pt | In a strip of three; 26pt inside a gauge |
| Button label | Georgia Bold | 18pt | Paper-coloured on the ink capsule |
| Row title | Georgia Bold | 16pt | List rows, steps, small sticker titles |
| Text tab | Georgia Bold / Italic | 15pt | Active bold ink + squiggle; rest italic `#696457` |
| Item title | Georgia Bold | 14.5pt | Under a plate in a grid, one line |
| Aside | Georgia Italic | 12.5–15pt | `#696457`; subtitles, descriptions |
| Small figure | Georgia Bold | 13–14pt | Percentages, calendar day numbers |
| Caps label | System Semibold | 8.5–10.5pt | Tracking 13%, `#696457`; dates, units, counts |
| Time / meta | System Medium | 12pt | Tabular digits, right-aligned, `#696457` |
| Pill / tab-bar label | System Bold | 12.5 / 10.5pt | White on green / ink when active |
| Hand note | Bradley Hand Bold | 16–20pt | Ink; notes and sticker captions |

### Principles
- **Three voices, fixed jobs.** Bold serif states (names, titles, numbers). Italic serif murmurs (what is happening, a description). Tiny caps file things (dates, units, counts). Handwriting is the rare fourth voice, for the user's own words.
- **Big jumps, few sizes.** A typical screen uses 22 / 16 / 14 / 9.5, plus at most one display size (31, 52 or 57).
- **Numbers are serif and bold**, the unit attached ("500 g", "76%") or underneath as a caps label. No thin or monospaced display numerals.
- **Left-aligned by default.** Centre only on the sheet (title, figure strip) and inside small stickers.

## 4. Component Stylings

### Buttons

**Primary capsule** — full width inside 24pt margins, 56pt tall, ink fill, fully round ends, label Georgia Bold 18pt in paper `#F0EAD8`, no icon, no shadow. *Good for* the single committing action of a screen (start, save, finish). *Not for* secondary choices or rows of equal actions.

**Text link** — Georgia Italic 15pt in `#38332C` with a 1.1pt squiggle underline 4pt below, centred 14pt under the capsule. *Good for* the alternative to the primary action. *Not for* navigation inside lists.

**Round key** — 38pt circle, `#FDFCF7` fill, 1.5pt ink outline, a 15–16pt ink line glyph, no shadow. *Good for* header actions (add, share, back, more) and a row of 2–4 quick actions with a caps label under each. *Not for* anything needing a text label inside.

**Status pill** — 30pt capsule, green fill, 12pt side padding, 12pt glyph + system Bold 12.5pt label in `#FDFCF7`. *Good for* the one live fact of a screen (time left, "on track"). *Not for* categories, filters or counts — those are caps labels or text tabs.

**Floating add button** — the reference puts "add" in a round key at the top right; prefer that. When the product needs a floating one: a 56pt ink circle, paper-coloured 22pt plus glyph, the sticker shadow, 20pt from the right edge and 16pt above the tab bar. Not green, not butter.

### Core Atoms

**Picture plate** — the unit of content. A rectangle about 3:4 (width ÷ height ≈ 0.76), one flat plate ground, a 0.7pt ink edge at 14% opacity, a small shadow. At 80pt wide and up it carries a keyline frame inset 6pt (0.9pt, ink at 55%), a serial such as "No. 30" in Georgia Italic 10.5pt centred near the top, and one line drawing filling the lower two thirds; smaller plates carry only the drawing. Sizes and corners: 37×47 (5pt) in a calendar cell; 40×52 (6pt) leading a list row; about 107×140 (8pt) in a three-column grid; 92×122 (8pt) in a hero sticker; 136×180 (10pt) as a detail hero. Hero plates tilt -3°. *Good for* anything collected or logged one at a time — an entry, a book, a session, a habit, a plant. If the item has no picture, draw its line icon (ink, about 45% of the plate width) over a `#F7F5EC` disc. *Not for* photos, avatars, or decoration with no item behind it.

**Bookmark ribbon** — a 20×38pt ribbon with a V notch at the bottom, 1.6pt ink outline, butter fill shifted 2pt right and 1.5pt down, hanging over the top edge of a card or plate, 22pt in from the right corner and sticking 6–11pt above the edge. *Good for* marking the one item that is open or in progress; one per screen. *Not for* favourites on every row.

**Squiggle** — a small sine line, 1.5pt ink, round caps, amplitude about 2pt, wavelength 9pt: under the active text tab (7pt below, as wide as the word), 22pt wide under the active tab-bar label, and 76pt wide as a flourish under a handwritten note. It is the style's only "selected" indicator. Without a path API, chain small clipped arcs; keep it wavy — never a straight bar or a filled pill.

**Thin bar** — a 4pt-tall capsule: track `#D9D2BD`, fill ink, with a caps label above left and a bold serif 13pt percentage above right. *Good for* progress of one thing toward its end. *Not for* comparing many values. Never thicker, never green.

**Step marker / check** — a circle with a 1.5pt outline, 18pt in a timeline, 22–24pt as a checkbox. Done: ink fill, paper-coloured heavy check. Current or due now: butter fill, ink outline. Not done: paper fill, ink outline (`#ABA38C` outline for steps that cannot be acted on yet). No green ticks.

### Navigation

**Screen header** — 20pt side margins, 6pt above, 12pt below. Left: a 40pt round line-drawn avatar (1.4pt ink circle, butter disc off register behind it); 12pt gap; a caps label 9.5pt (the date or context) over the screen title, Georgia Bold 22pt. Right: one round key. No bar background, no divider.

**Detail header** — round key with a back chevron left, round key with "more" right, a centred caps label 10.5pt in ink between them (the item's serial or category). The real title sits below in the content.

**Text tabs** — plain words in a row, 20pt apart, from the 20pt margin. Active: Georgia Bold 15pt ink + squiggle. Others: Georgia Italic 15pt `#696457`. Optional 13pt sort glyph at the far right. *Good for* 2–5 filters or a period switch (Week / Month / Year). *Not for* more options than fit the row — never let the row be covered or clipped; no chip outlines, no filled segments.

**Tab bar** — the reference has a four-item bar and it is part of the look; keep it whenever the product has top-level sections. Paper background, no blur, no shadow. Across its top edge runs one 1.4pt ink line with a very slow, shallow wave (a straight 1.4pt ink line is an acceptable fallback). Equal-width items: a 20pt line glyph, 4pt gap, system 10.5pt label, then a 22pt squiggle under the active item only. Active: ink, bold label. Inactive: `#696457`, medium label. Three to five items.

### Cards & Surfaces

**Hero sticker** (the "now" card) — full width inside 20pt margins, about 154pt tall, `#FDFCF7`, 18pt corners, 16pt padding, sticker shadow, itself not tilted. Left: a 92×122 plate tilted -3°; 16pt gap. Right, top to bottom: a 7pt green dot + green caps label 9.5pt (status); the title, Georgia Bold 22pt; one italic aside 14pt `#696457`; pinned to the bottom, a caps label and bold 13pt percentage over a thin bar. A bookmark ribbon hangs over the top-right edge. *Good for* the one thing in progress or due now — the current session, today's target, the active plan. *Not for* a stack of several: a second hero becomes a plain list row.

**Sheet** — `#F7F5EC`, 20pt corners, 1pt `#D9D2BD` edge, no shadow, 16pt from the screen edges, 10pt inner side padding. Its top 128pt is a title zone: the period name centred in Georgia Bold 52pt, the year in bold serif 16pt just under it, and one pen doodle either side (each 60–70pt wide, vertically centred on the title, one tilted about -28°, butter off register, a sparkle or two). The doodles matter as much as the name: if the name is long, shrink it (down to 34pt) or abbreviate it until each doodle keeps at least 56pt of clear width. Then a hairline, a strip of three figures, a hairline, and the body — a calendar or a chart. *Good for* month and period summaries. *Not for* lists of rows (those sit on bare paper) or small widgets.

**Small stickers** — near-white cards for small wins, each tilted and overlapping. The reference places three below the sheet, rotated -7°, +5° and +3°, overlapping one another and biting 12pt into the sheet's bottom edge.
- *Sketch sticker*: 14pt corners, 12pt padding, about 120×110pt; a 96×66pt pen drawing with butter off register and one sparkle; beneath it a handwritten caption 16pt on one line (two or three words).
- *Gauge sticker*: 20pt corners, about 160pt wide. A half-circle gauge 124×62pt, 7pt round-ended stroke, track `#D9D2BD`, value arc green; a bold serif 26pt number in the mouth of the arc; a Georgia Bold 13.5pt title 10pt below; a one-line caps label 8.5pt ("31 of 52 done").
- *Badge pill*: a capsule about 56pt tall, padding 8 left / 18 right: a 38pt green circle with a 17pt white filled glyph, 10pt gap, Georgia Bold 16pt over Georgia Italic 12.5pt. Good for a streak or a count with a unit ("12 weeks / in a row").

Placement rules for all stickers: they overlap edges and empty paper, never text, numbers or controls; they stay at least 8pt inside the screen and clear of the tab bar; if the free band is under 150pt tall use two stickers, not three; more than three reads as clutter. Each holds one fact — never a table, a form or a list.

**Note card** — a sticker with 14pt corners, tilted -1.4°, padding 16–18pt: caps label 9.5pt, the note in handwriting 20pt ink, then a 76pt squiggle. A drawn pencil (about 84×96pt, rotated 38°, butter off register) hangs off its top-right corner. *Good for* user-written text, a tip, an empty-state message. *Not for* system or legal copy.

### Lists

**Step list (timeline)** — rows on bare paper at 20pt margins, no card. Left: the step marker, joined to the next by a 1.5pt vertical line (ink between done steps, `#D9D2BD` after). 14pt gap. Then the row title, Georgia Bold 16pt (`#696457` for steps to come), and at the far right the time in system Medium 12pt `#696457`. Rows 18pt apart. The current row opens: a thin bar 10pt under the title, then an italic 13pt aside left and a bold 13pt percentage right. *Good for* ordered stages, a day's schedule.

**Plain list row** (derived, for ordinary lists) — 60–64pt tall on bare paper, separated by 1pt hairlines starting at the text edge. Leading: a 40×52 plate. Then a Georgia Bold 16pt title over an italic 13pt aside. Trailing: a check marker, a small bold serif figure or a time. Done rows keep the ink title; no strike-through, no chevrons unless the row navigates, no card behind each row.

**Section head** — Georgia Bold 20–21pt left; on the same baseline at the right, a caps label 9.5pt summarising the section ("9 items · 4,250 g", "Step 3 of 5"). 26pt above, 14pt below.

**Shelf grid** — three columns at 20pt margins, 16pt column gap, 20pt row gap. Each cell: a plate, 10pt, the item title Georgia Bold 14.5pt on one line, 4pt, a caps label 8.5pt (date · one fact). *Good for* collections and history.

### Data

**Figure strip** — a hairline, three equal columns, a hairline; 13–14pt padding above and below. Each column centred: the number in bold serif 21–23pt, 5pt gap, a caps label 9pt. Columns split by 1×36pt hairlines. *Good for* the two to four headline numbers of a screen or item. *Not for* one lonely number (use a gauge sticker) or more than four.

**Calendar** — inside a sheet. A row of weekday caps labels 9pt, then rows 56pt tall, seven equal columns. An ordinary day is its number in bold serif 14pt (`#696457` if past, `#ABA38C` if to come). A day that holds an entry shows a 37×47 plate instead of the number, with a small line drawing and no number. Today gets a 1.5pt ink rounded outline (8pt corners) 4pt outside its plate or number. **Keep the calendar mostly paper:** in the reference about a third of the days carry plates. If nearly every day would qualify (a daily habit, a daily log), reserve plates for the standout days — a perfect day, a record, a milestone — and mark ordinary completed days with the number in ink and a 4pt ink dot under it; missed days stay `#696457` with no dot. Never green dots, never a full grid of coloured cells.

**Half gauge** — as in the gauge sticker; the only place a thick green stroke appears.

**Charts** (derived; the reference has none). Draw them as the pen would. *Bars:* 8pt-wide ink bars with round tops on a 1pt hairline baseline, 6–10pt apart; empty days are 3pt `#D9D2BD` stubs; the highlighted bar (today or the best) gets a butter copy of itself shifted 3pt right and 2pt down behind it. Caps labels 9pt beneath; at most two hairline gridlines; one handwritten remark with a sparkle may point at the peak. *Lines:* a 1.8pt ink polyline with round joins, 6pt paper-filled ink-ringed points, the last one butter-filled. No gradient fills, no green or multi-coloured series. Charts sit on a sheet or bare paper, never in a shadowed card.

### Input Fields (derived)
A field is a line, not a box: a caps label 9.5pt, the value in Georgia Bold 18pt, a 1.5pt ink rule beneath (hairline when empty, placeholder in italic `#ABA38C`).

### Drawing Rules
- Line: ink, 1.5–2pt, round caps and joins. Main outlines may be gone over twice (a second half-width line at 45% opacity, shifted 1pt) for a hand-drawn wobble.
- Shade: hatch lines 0.9–1pt wide, 3–5pt apart, at about -57° or vertical, on the shadow side only. Or solid ink. Never grey fills or gradients.
- Spot: butter in the subject's own outline, shifted 3–4% of its width right and down.
- Garnish: an eight-point pen asterisk (radius 4–7pt) and loose clusters of 3–5 ink dots beside a drawing; two or three per drawing.
- Subjects are everyday objects of the product's world, drawn plainly and a little wonkily; a solid-black animal or figure adds humour to a cover.
- If the stack cannot draw paths, compose: a line icon (ink, 1.75pt stroke) over a butter copy of itself or a butter disc shifted 3–4pt right and down, with a sparkle and a few dots; hatch as 5–8 thin ink lines rotated -57° clipped inside a rounded shape. Never substitute photos, 3D renders, emoji or multi-colour filled icons.

## 5. Layout Principles

### Spacing System
- Base unit 2pt; common steps 4, 7, 10, 12, 14, 16, 18, 20, 24, 26.
- Side margin 20pt (cover 24pt; sheet 16pt). Sections 26pt apart; a section head sits 14pt above its content.
- Hairlines run margin to margin; inside a sheet, its inner width.

### How a Typical Home Screen Is Assembled
For a first screen that needs summary numbers, a small chart, quick actions, a recent list and a tab bar, top to bottom:
1. **Screen header** — avatar, caps date, serif title, one round key (add).
2. **Hero sticker** — the item in progress or due now: tilted plate left; green dot + caps status, serif title, italic aside, thin bar with percentage right; bookmark ribbon on its top edge.
3. **Figure strip** — the day's or period's three headline numbers between two hairlines, 20–24pt below the hero. Hero and strip do different jobs (one item vs. the totals); keep both when there is room, the strip alone when nothing is in progress.
4. **Small chart** — if needed, a week of pen bars about 90pt tall on bare paper under a section head.
5. **Quick actions** — the text-tab row when they filter the list below, or a row of 3–4 round keys with caps labels when they are actions.
6. **Section head + items** — a shelf grid of plates when items are things; plain list rows or a step list when they are tasks; 3–6 visible, the rest scrolls.
7. **One small sticker** (optional) — a badge pill or sketch sticker tilted 3–5°, parked on empty paper: at the right end of the figure strip's lower hairline, or beside the section head. It stops the screen looking like a form, but skip it rather than cover text.
8. **Tab bar.**

Other screens: a summary/statistics screen is header → one sheet (title zone, figure strip, calendar or chart) → a cluster of two or three tilted stickers biting into the sheet's bottom edge → tab bar. A detail screen is detail header → tilted hero plate with the title block beside it (caps date, 31pt title, italic aside, status pill) → figure strip → section head + step list → note card. A cover is a small serif wordmark left and a caps label right; the 57pt headline in short lines; a large pen drawing across the lower half running off both edges; the ink capsule; the italic link.

### Whitespace Philosophy
- **Paper is the frame.** Most content sits directly on the paper; containers are the exception (one hero sticker, one sheet, a few small stickers).
- **Straight things stay straight.** Lists, grids, the sheet, the header and the tab bar are never rotated. Only stickers, hero plates and note cards tilt.
- **Colour comes in small rectangles.** Plates are scattered accents; a screen that is more than about a fifth plate colour has lost the paper.

### Border Radius Scale
- 5–6pt: day plates, row plates
- 8–10pt: plates, today's outline
- 14pt: note card, sketch sticker
- 18–20pt: hero sticker, gauge sticker, sheet
- Full: capsule button, pills, badge pill, round keys, progress bars

## 6. Depth & Elevation

| Level | Treatment | Use |
|-------|-----------|-----|
| Paper (0) | none | Screen, lists, grids, figure strips, header, tab bar |
| Sheet (0) | 1pt `#D9D2BD` edge, no shadow | Calendar / summary panel |
| Plate (1) | `rgba(56,51,44,0.16)` y 3 blur 5; y 1.5 blur 2.5 at calendar size; `0.20` y 6 blur 9 at detail-hero size | Picture plates |
| Sticker (2) | `rgba(56,51,44,0.16)` y 7 blur 12, plus `rgba(56,51,44,0.06)` y 1 blur 1.5, plus a 0.7pt edge of ink at 7% | Hero sticker, small stickers, note card, floating add button |

**Shadow philosophy:** a shadow means "this was stuck on top". Shadows are warm (tinted `#38332C`), soft and short — never black, never a glow. Buttons, round keys, pills, the sheet and the tab bar cast none. Overlap is real: stickers may cover each other and the sheet's edge, and the bookmark and the note's pencil hang past their card's outline.


## 7. Do's and Don'ts

### Do
- Set every title, name and number in the bold serif; asides in its italic; labels in tiny tracked caps
- Print butter under line drawings, off register; use it to say "this one, now"
- Give collected items a 3:4 plate with a flat muted ground and a pen drawing
- Tilt stickers, hero plates and notes a few degrees and let them overlap edges; keep everything else square
- Mark "selected" with a squiggle and "in progress" with a bookmark ribbon, a butter marker or a thin ink bar

### Don't
- Don't use sans-serif for titles or numbers, or light serif weights
- Don't use pure white `#FFFFFF` or pure black `#000000`
- Don't shade with grey or gradients, or register the butter fill perfectly
- Don't add a third spot colour, or use plate grounds for cards, buttons, chips or whole grids
- Don't use green for decoration, progress bars or rows of "done" marks
- Don't put every section in a white card — only the hero, small wins and notes are stickers
- Don't let a sticker cover text or controls, or tilt lists, the sheet, the header or the tab bar
- Don't use photos, emoji, 3D or multi-colour filled icons where a pen drawing belongs

## 8. Responsive Behavior

- **Widths:** values here are for 430–440pt. At 390–402pt: cover headline 52pt, sheet title up to 46pt, calendar rows 50pt with 33×42 day plates, hero plate 84×112. On tablets cap the content column at 560pt.
- **Safe areas:** paper runs under the status bar and home indicator; the primary capsule and its italic link sit just above the bottom safe area.
- **Overflow:** when a screen is too tall, drop the optional sticker first, then shorten lists. Never shrink titles below the table sizes, and never clip a sticker at the screen edge.

## 9. Agent Prompt Guide

### Quick Color Reference
- Paper `#F0EAD8` · Sheet `#F7F5EC` · Sticker `#FDFCF7` · Hairline `#D9D2BD`
- Ink `#222322` · Warm ink / shadow tint `#38332C` · Secondary `#696457` · Faint `#ABA38C`
- Butter spot `#F8E098` · Live green `#218871`
- Plate grounds: `#97A59A` `#D3A48C` `#9DAAB4` `#B7A0AB` `#E9D08A` `#AEAA82`, dark `#38332C` with butter line

### Example Component Prompts
- "Build a tick-off row: 62pt tall on bare paper, a `#D9D2BD` hairline below from the text edge. Leading 40×52pt plate with a line icon; Georgia Bold 16pt title; Georgia Italic 13pt aside in `#696457`; trailing 24pt check marker — ink fill with a paper check when done, butter fill with ink outline when due now, paper fill with a 1.5pt ink outline otherwise."

### Iteration Guide
1. Paper is `#F0EAD8` everywhere; white `#FDFCF7` appears only on stickers and round keys.
2. If a title or number is not bold serif, fix that first — it is the biggest single tell.
3. Count the green (two or three small things) and the butter (under drawings, on the "current" marker).
4. Something should be tilted and overlapping an edge — a sticker, a hero plate, a note; everything else is square, and no sticker covers text.
5. Squint: the screen should read as paper with a few small coloured rectangles, not a colour grid.
6. If the screen looks like a settings form — rows of identical white cards — remove the cards, put the rows on paper, and add one sticker.
