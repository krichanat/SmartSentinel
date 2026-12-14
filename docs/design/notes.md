# Design notes: what Google's Material 3 guidance says

Every design decision in the app should trace back to a line here. Read from m3.material.io in December 2026.

## Motion: the motion physics system
Source: https://m3.material.io/styles/motion/overview/how-it-works

- M3 Expressive replaces easing and duration with **springs** (stiffness, damping, initial velocity).
- **Schemes:** two presets, expressive and standard.
  - Expressive overshoots and bounces. Use it "for most situations, particularly hero moments and key interactions".
  - Standard has minimal bounce and is meant for utilitarian products.
- **Tokens:** spatial and effects, each in fast, default and slow.
  - **Spatial:** position, rotation, size, rounded corners. These overshoot.
  - **Effects:** color and opacity. No overshoot.
  - **Speed:** fast for small components (switches, buttons), default for things that cover part of the screen (sheets, the expanded rail), slow for full-screen animations and full-screen content refresh.
- **Components:** 21 Compose components use these springs already. For anything else, use the tokens (`MaterialTheme.motionScheme.*Spec()`) rather than hand-written springs.
- **Customization levels:**
  1. Use a default scheme.
  2. Use a custom MotionScheme.
  3. Swap the scheme per element through the CompositionLocal.

## Layout
Sources: https://m3.material.io/foundations/layout/canonical-examples/overview, …/feed, https://m3.material.io/foundations/layout/breakpoints/compact

- **Canonical layouts:**
  - **Feed:** cards in a grid, "quick, convenient view of a large amount of content".
  - **List-detail:** list and detail side by side.
  - **Supporting pane:** about two thirds main, one third supporting.
- **Compact width (< 600dp):**
  - Single pane.
  - Navigation bar at the bottom.
  - 16dp side margins.
- **Feed on compact:** "stack vertically, like a list of cards with individual items filling the width". It adds columns at the medium and expanded breakpoints.
  - **Consequence:** our 2-column metric grid on a phone is not what the feed example shows. On a phone, use full-width cards; use more columns only at ≥ 600dp.
- **Feed card sizes:** "Use size and position to establish relationships among content elements." Small and large cards may mix.

## Color roles
Source: https://m3.material.io/styles/color/roles

- **Primary:** the most important action or element. **Secondary:** less urgent elements, such as the selected nav item. **Tertiary:** small elements needing special emphasis, such as badges.
- **Container roles** are fills for foreground elements, never for text. Text uses the matching **on-** role.
- **Error** roles are static, even with dynamic color.
- **Surfaces:**
  - surface for backgrounds;
  - the five surface container levels give hierarchy and nested containers;
  - keep the same role for the same region across breakpoints.
- **Outlines:** outline for important boundaries; outline variant for dividers and decoration. Don't use outline variant to create hierarchy.
- **Pairing:** pair roles only as intended, or contrast breaks when the user changes the contrast level.

## Typography
Source: https://m3.material.io/styles/typography/applying-type

- **Roles:**
  - **Display:** "short, important text or numerals".
  - **Headline:** short, high-emphasis text on small screens.
  - **Title:** medium emphasis, such as section headers.
  - **Body:** long text.
  - **Label:** text inside components and captions.
- **Tabular figures:** use them "where values may change often, such as clocks", to prevent layout shift. This applies to our live readings.
- **Line height:** about 1.2× for large type, about 1.5× for body and label.
- **Contrast:** 4.5:1 for small text, 3:1 for large text. Default text color is onSurface, with onSurfaceVariant as the alternative.

## Shape
Source: https://m3.material.io/styles/shape/overview-principles

- **Library:** 35 shapes with built-in morphing.
- **Corner tokens:** large increased 20dp, extra large increased 32dp, extra extra large 48dp.
- **Morph shapes to communicate:**
  - interaction states, such as selection;
  - actions in progress, such as loading;
  - "changes in the environment, like sound, temperature, or time of day".
- **Restraint:**
  - "Use abstract shapes sparingly … Shapes without clear meaning … add more visual clutter than delight."
  - Decorative, non-interactive spots (avatars, image crops) are where shape can be most creative.
- **Tension:** mixing round and square shapes adds tension and memorability.

## Cards
Source: https://m3.material.io/components/cards/guidelines

- **Purpose:** one subject per card, easy to scan, with a clear hierarchy of text and images.
- **"Don't force content into cards** when spacing, headlines, or dividers would create a simpler visual hierarchy."
- **Variants:** elevated, filled and outlined. The choice is about style only.
- **Entry points:** cards can lead to deeper detail. The whole card can be one touch target that opens a detail screen.
- **Collections** share one resting elevation. Filters and sort controls go outside the collection.
- **Compact screens:** "consider swapping cards for lists". Phones use full-width cards; expanded screens use multiple columns.
- **Expanding:** a card may expand with **container transform**, but "reserve this pattern for hero moments that are meant to be expressive".
  - For common navigation, use **forward and backward**, which is the simpler motion.
  - **Consequence:** don't put container transform on every metric card. Pick one hero, or use forward and backward everywhere.
- **Content:** don't scroll inside a card to reveal content. At most one swipe action per card.

## Lists
Source: https://m3.material.io/components/lists/guidelines

- **Scanning:** keep supporting visuals and primary text in the same position on every row.
- **Icons:**
  - A leading icon relates to the label.
  - A trailing icon shows status and is not interactive. For a trailing action, use an icon button.
- **Selection controls:** switches toggle on and off, checkboxes select several items, radio buttons select one.
- **Separating items:** "Use **gaps** for contained lists (segmented gaps + filled list items)". Limit dividers to uncontained lists.
- **Compact screens:** lists run edge to edge, and tapping a row opens a detail page.
- **Medium and expanded screens:** list and detail side by side. A list can become cards or a carousel.

## Research behind M3 Expressive
Source: https://design.google/library/expressive-material-design-google-research

- **Scale:** 46 studies with more than 18,000 participants.
- **Results:**
  - Key elements were spotted up to 4× faster.
  - Older users found key elements as fast as younger ones.
  - 87% of 18–24-year-olds preferred the expressive designs.
- **Why it works:**
  - color, shape, size, motion and containment draw attention to what matters;
  - key actions are made to stand out;
  - related elements are grouped together.
- **Example:** in an email app, a larger, secondary-colored Send button just above the keyboard was found 4× faster than a small icon in the top bar.
- **Limits:**
  - Breaking familiar patterns (a scattered playlist) or removing text labels lowered usability.
  - "No amount of expressive design will beat basic functionality."
- **How to start:**
  - Start from user needs and critical user journeys before choosing tactics.
  - Put function first.
  - Follow accessibility standards.
  - Iterate.
  - A strong minority of users prefer calmer designs.

## Navigation bar
Source: https://m3.material.io/components/navigation-bar/guidelines

- **Destinations:** 3–5, each with an icon and a label of 1–2 words. Never remove the labels, and never wrap, truncate or shrink them.
  - **Consequence:** check that the Thai labels fit.
- **Icons:** filled for the active destination, outlined for inactive ones.
- **Breakpoints:** use the nav bar at compact and medium widths; use a navigation rail at expanded width.
- **FAB:** right-aligned above the bar, never covering it.

## Button groups
Source: https://m3.material.io/components/button-groups/guidelines

- **Connected button groups** are for selecting options, switching views or sorting. They "should replace the baseline segmented button, **which is no longer recommended**."
  - **Consequence:** the 24 h / 7 d switch and other segmented rows become connected button groups of ToggleButtons.
- **Standard groups:**
  - the pressed button changes width and shape, and its neighbors react;
  - keep the same size and shape for every button in the group;
  - use mixed sizes only for hero moments.
- **Selection:** a selected button changes shape (round ↔ square).
- **Layout:**
  - a connected group spans the width of its surface;
  - a group never wraps to a second line;
  - extra buttons fall into an overflow menu at the trailing end.

## Toolbars
Source: https://m3.material.io/components/toolbars/guidelines

- **Variants:**
  - **Docked:** global actions, full width, square corners.
  - **Floating:** contextual actions for this page.
  - The bottom app bar is no longer recommended.
- **"The toolbar and navigation bar … should not be shown at the same time.** Show the navigation bar on primary pages, and toolbars on subsequent pages with actions."
  - **Consequence:** the Camera tab (a primary page with a nav bar) shouldn't also have a floating toolbar. Either Camera becomes a pushed page, or its controls use another component.
- **Emphasis:** emphasize one action at a time, through a filled or tonal icon button, a wide button, or a FAB beside the toolbar.
- **Buttons:** no square filled icon buttons in floating toolbars.
- **Targets:** at least 48dp; don't overwhelm people with controls.

## Loading indicator
Source: https://m3.material.io/components/loading-indicator/guidelines

- **Pick the indicator by wait time:**
  - under 200 ms: none;
  - 200 ms – 5 s: loading indicator;
  - over 5 s: progress indicator.
- **Container:** show it when the indicator sits over content and for pull-to-refresh; leave it off when the indicator sits on a plain surface.
- **Placement:** center it on the element that is loading, or in the empty space where new content will appear.
- **Size:** 48dp by default; the range is 24–240dp.
- **Pull-to-refresh** uses the loading indicator. It suits frequently updated content, so it could refresh readings.

## Applying transitions
Source: https://m3.material.io/styles/motion/transitions/applying-transitions

- M3 transitions still use easing and duration. They will move to springs later.
- **Good transitions:**
  - **Follow reduced motion:** with reduced motion on, use subtle fades and no shape morph or parallax.
  - **Are consistent** across the app.
  - **Keep layouts stable:** use skeleton loaders instead of content popping in.
  - **Avoid jump cuts.**
  - **Keep a coherent spatial model and one direction of movement.**
  - **Use clean fades:** fade out fully before fading in; avoid long cross-fades.
  - **Keep the style simple:** "Common transitions should not use overt style effects like **bouncy springs**".
- **Container transform:**
  - "The most dramatic pattern … reserved for the right context": hero moments, shallow hierarchies (expand for detail, then collapse).
  - "Don't use [it] in apps with deep hierarchies … motion becomes excessive."
  - It "may feel excessive when used frequently".
- **Forward and backward:** "use **platform defaults**". It is simple and stays current as the platform updates.
- **Lateral:** browsing peers in a set, such as tabs. Slide content without fading it. Never use it for hierarchical screens.
- **Top level (nav bar or rail):** a quick fade. Not lateral, because swiping between top-level destinations conflicts with carousels and swipeable list items.
- **Consequence for this app:**
  - tabs use a fade;
  - pushed pages use the platform default forward and backward;
  - use container transform only for the single hero, if at all;
  - honor reduced motion.

## M3 Expressive tactics
Source: https://m3.material.io/blog/building-with-m3-expressive

1. **Variety of shapes.** Break from the surrounding shape style to draw attention. Caution: smaller shapes make essential actions look less important.
2. **Rich, nuanced color.** Use contrast between primary, secondary and tertiary and between surface tones to emphasize the main takeaway.
3. **Typography.** Emphasized styles for headlines, actions and key information; editorial moments.
4. **Containment.** Put the most important content in containers with ample space and the **brightest surface mapping**; group similar content.
5. **Fluid motion.** Shape morph, surface effects, expressive springs.
6. **Component flexibility.** Adapt controls to the context and the screen size (canonical layouts).
7. **Hero moments.** Combine the tactics in **one or two** places only.
   - Ask whether the interaction is emotionally impactful.
   - Ask whether it is a key interaction.

## Data visualization
Source: https://m2.material.io/design/communication/data-visualization.html (still Google's only Material data-viz guidance; M3 has no page of its own)

- **Line charts** for continuous data over time; the baseline need not be zero.
- **Color:** use it sparingly, with one highlight color and neutral colors for the rest. Never use color alone; add icons and labels.
- **Line texture:** vary it (solid or dashed) to tell data types apart.
- **Axis labels:** a balanced number of them; on mobile, put the legend above the chart.
- **Annotations:** mark the highest and lowest values; threshold lines give context.
- **Touch and hold** shows details (progressive disclosure).
- **Controls:** chips or tabs for the time range.
- **Dashboards** show current information as simple charts, prioritized by hierarchy.

## Performance
Source: https://developer.android.com/develop/ui/compose/performance/bestpractices (and the linked pages on Baseline Profiles and stability)

- **Measure a release build**, built with R8 and a Baseline Profile. Debug Compose builds are much slower and say nothing about real jank.
- **remember expensive work, or move it to the ViewModel.** Don't key remember on large collections for cheap work.
- **Lazy layouts:**
  - Give every item a stable `key`, and a `contentType` when the list mixes item types.
  - Read CompositionLocals and collect flows above the lazy layout.
  - Use a plain Column for small, bounded lists.
- **Fast-changing state:** use `derivedStateOf` or `computedStateOf` so it doesn't recompose every frame.
- **Defer state reads:** read animated or scroll values in lambda modifiers (`graphicsLayer {}`, `offset {}`, `drawBehind {}`), not in composition.

**What the code shows now** (from reading it, not yet measured on the phone):

- **Poll loop:** `HubRepository.pollLoop` replaces the whole `HubState` every 2 s. Its `uptime` and `time` change every poll, so every composable that takes `HubState` recomposes every 2 s, on every screen.
- **No Baseline Profile:** there is no `profileinstaller` and no baseline profile module, so the first scrolls and transitions run interpreted or JIT-compiled.
- **Lazy grids:** the Home, Devices, Alerts and Settings grids have no item keys.
- **Camera:** MJPEG frames are decoded on the IO dispatcher (good), but each one allocates a new Bitmap, so the GC runs often while the camera is shown.
- **Navigation transitions:** the shared-bounds transition and the shared-axis transition run at the same time.
