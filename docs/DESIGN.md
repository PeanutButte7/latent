# Rangefinder: design and motion rules

Rangefinder is a personal Android companion app for the Fujifilm X100V. It replaces the official
app for one user. Every screen follows these rules. If a rule here conflicts with what a Material 3
component already does by default, the Material default wins.

## Principles

1. **Native first.** Use Material 3 Expressive components, tokens, shapes, typography and the
   Material motion scheme as they ship. Do not restyle, re-time or wrap a Material component to
   make it "nicer". No custom colours: everything comes from `MaterialTheme.colorScheme`, with
   dynamic colour from the wallpaper. No custom fonts.
2. **Custom only where Material has nothing.** Custom drawing, gestures and motion are allowed
   only for: the live-view surface and its overlays, the shutter button, the settings dial, the
   photo viewer's zoom and swipe-to-dismiss, the last shot's way to its button,
   pinch-to-change-columns in the grid, the grid's masonry layout (the stock one moves photos
   to other columns when a size changes), and the 3D model of the camera on Home with the way it makes
   room for the photos, and the sheen over photos that are still loading.
3. **The remote screen should feel like the phone's own camera app.** Someone who has used the
   Pixel camera should need no instruction. Same layout logic, same gestures, same vocabulary.
4. **Status is always honest and visible.** The user always knows whether the camera is connected,
   over which link, and what the app is waiting for.
5. **Fast beats pretty.** Thumbnails appear immediately and sharpen in place. Nothing blocks on a
   spinner if cached data exists.

## Structure

- **Home** has a navigation bar with three destinations, one of which is always selected:
  - `Home` is the camera alone. A 3D model of it floats over the connection status row, on one surface
    without a line or a band between them. This is where the app opens.
  - `On camera` and `Imported` are the photos. The model leaves, and the grid has everything between the
    status row, now right under the top app bar, and the navigation bar. Back returns to `Home`.

  The top app bar has the camera's name, its battery when known, grid density while there are photos to
  see, and Settings. A medium floating action button above the navigation bar opens Remote.
- The navigation bar is Material's short one (`ShortNavigationBar`), in its own colours. Every item has an
  icon and a label, and the icon is filled while selected. From a width of 600 dp on, the labels stand
  beside the icons. It stays during a selection; going to another destination ends the selection.
- **Remote** is full screen, always in the dark theme, edge to edge, screen kept on.
- **Viewer** is full screen over the library.
- **Pairing** is a short guided flow shown when no camera is paired.
- **Settings** is a plain Material list.

Navigation uses predictive back everywhere.

## Home / library

- Grid density is 1, 2 or 3 columns. A top-bar button cycles it, and pinching the grid changes it.
  The choice persists.
- 3 columns are a regular grid of 1:1 squares, each filled by the centre of its photo. In 1 and 2
  columns photos are shown whole, at their own aspect ratio: a masonry in 2 columns, where the next
  photo goes into the shortest column.
- A change of columns keeps the place in the list, also between squares and whole photos: under a
  pinch, the same spot of the same photo stays under the fingers.
- A cell has its final size before its image arrives. A square never depends on its photo. For the
  other densities, what was learned about a photo is remembered, and one never seen before is
  assumed to be portrait. If that was wrong, photos on screen stay in their column, and nothing
  moves under a finger or during a scroll.
- A photo is never shown on its side, not even briefly. The camera's thumbnails may lie on their side
  without saying so, so a thumbnail stays a plain placeholder until it is known which way up it
  belongs. That placeholder is the photo's average colour as soon as its thumbnail was ever seen: one
  colour looks the same either way up. Nothing more detailed than that.
- A soft sheen passes over every cell on screen that still waits for its picture: one slanted band of light
  for the whole grid, 1.4 s across the screen and then a pause of 0.6 s. Its job is to say that pictures
  are on their way, so there is none while the camera is not connected, over a file that cannot be read, or
  for a picture that is there within 0.2 s. The picture fades in over it. It is drawn by the waiting cells
  alone, and with none on screen nothing runs. With "remove animations" on there is only the placeholder.
- Each cell shows the small thumbnail first. Only if that is too small for the cell does the sharp
  preview replace it (crossfade, no layout change). For a square it never is: there the preview is
  fetched only to find out which way up the photo belongs, or if there is no thumbnail. Both are
  cached on disk, so a second visit is instant.
- Badges on a cell: imported (check), RAW, movie. Nothing else.
- Long-press starts selection; dragging after a long-press extends it. In selection mode the top
  bar shows the count and an Import action.
- `Import new` is a single prominent action when the camera holds photos this phone has not
  imported yet. It shows the count.
- Import progress is a Material progress indicator in the status row and an ongoing notification;
  the grid stays usable during import. What is on screen comes first, and an import carries on where it
  stopped, so its progress never goes back.
- Imports pause while Remote is open, and both the status row and the notification say so. They carry on
  by themselves the moment it is closed.
- The status row says how the link is, and offers one action. If there are no photos to show, a message
  below it, on `Home` and on `On camera`, says what the user can do and has that action instead. It never repeats
  the row.
- The camera is called by its model, "X100V", not by its Bluetooth name. Only the list of cameras to
  pair shows what they advertise.

### The camera on Home

- It is there whether connected or not, and how it looks says how the link is. Angle, distance and
  light all change, so that a glance is enough. **Out of reach**: far off, seen from behind and above,
  dim and cool, with everything dark. **In reach over Bluetooth**: closer, its front turned
  part of the way to the viewer, half lit, the lens still closed. **Connecting**: comes closer, lower and
  round to the front as far as connecting has come. **Connected**: as large as its space allows, a
  three-quarter view at eye level, fully lit, with the lamp and the rear screen on, and **the lens opens**:
  nine metal leaves turn out of the way and a glint runs over the glass. They close as soon as the
  connection goes. **Failed**: shakes its head once.
- It looks like the user's own camera: Settings has a choice of lens hoods, the short round one or the
  square one with slots, and none to begin with. What else may be chosen later belongs in the same place
  (`CameraLook`). A hood is part of the lens: a tap on it opens Remote.
- It shows only what the app knows, and what it does not know stays neutral. The rear screen has the
  newest photo that is already on the phone, the dials and the ISO window have what Remote saw last, the
  lamp blinks as imported data arrives and is red when the battery is low, and a photo taken presses the
  shutter button.
- A sideways drag turns it 1:1, all the way round. Let go it runs on, and a finger catches it. It stays
  where it was left until a double tap or a change of the link takes it back, the short way round. A pinch
  brings it closer. An upright drag does nothing on `Home`.
- Its parts are buttons: lens and shutter button open Remote, the rear screen opens the newest photo, and
  the body does what the status row offers. **Nothing on it ever takes a photo.** Each part gives way under
  the finger at once. All of them are actions for TalkBack as well.
- Turning by itself is slower than other motion, as it is a large thing, and has no bounce. From one state
  to another it is slower still, and a tap does not stop it. With "remove animations" on it is simply in
  its new pose, with the lens open or closed. The finger still turns it.
- Only the navigation bar and back move it out of the way and bring it back, in one movement without bounce:
  it leaves upwards, getting smaller, and the status row and the photos follow. Scrolling the photos never
  brings it back.
- The first frame of `Home` comes first: the 3D engine starts after it, and the model then fades in. If the
  app returns straight to the photos, they come before the model. It is
  drawn only when something about it changes, never while out of sight, and by a thread of its own.
- There is no model where there is no room for it, such as on a phone held sideways, and none
  while pairing. If the phone cannot draw it, its space stays empty and everything else works.
- The model, its light and the scripts that make them are in `tools/camera-model`. It carries no logo.

## Remote

Layout, top to bottom, portrait:

The live view is the screen; everything else floats on it.

- **Top bar**: back, battery, shots remaining, then quick toggles for
  flash, self-timer, live view orientation and grid overlay.
- **Live view**: the camera's 3:2 frame, filling the screen from edge to edge, behind the system bars,
  its middle in the middle of the screen. That crops it, so a small button under the top bar, at the end,
  switches to the whole frame, on black between the top bar and the dial's space. The choice is kept.
  Grid lines and focus ring belong to the picture, not the screen: in a cropped landscape frame most
  grid lines are out of sight. Magnified, a cropped picture can be moved up to its own edges.
  When the camera itself is held upright the picture
  turns with it and becomes a 2:3 portrait frame. This is automatic: the frame follows the camera if it
  says how it is held, and otherwise each photo taken, one photo late. It turns in one short movement
  without bounce. A top-bar button goes on to fixed choices (landscape, portrait with the shutter
  button at the top or at the bottom), which hold until it is back at automatic. Tap to focus shows a focus ring at the tap point.
  Pinch magnifies the preview on the phone only (it does not change the photo).
- **Settings strip**: one row of compact values, in this order: shutter speed, aperture, ISO,
  exposure compensation, white balance, film simulation. Tapping a value opens the dial for that
  setting directly above the strip. A value the camera will not let the app change (a physical
  dial owns it) is shown dimmed with a small lock and is not tappable.
- **Dial**: a horizontal ruler of the options the camera reports. Drag or fling to change; it
  snaps to options and gives a haptic tick per step. The value under the centre mark is sent to
  the camera when the dial settles, not on every tick.
- **Bottom controls**: last-shot thumbnail (left, opens Viewer), shutter button (centre),
  Photo / Video switch (right).

On the picture, contrast must hold even if it is white:

- The top bar and the bottom controls lie on a scrim, as dark as `onSurface` text needs, which fades out
  past them. It is there only while a filling picture is; otherwise the screen is black anyway.
- What floats by itself (the dial, the fill button, the count of waiting imports) has a
  `surfaceContainer` of its own that lets a little of the picture through.
- Touches between the bars' controls do nothing. They do not focus the picture behind.
- The status bar is hidden, as in camera apps. Its icons, when swiped in, and the navigation bar are light
  on a transparent bar. Controls stay clear of both, and of the cut-out.

Other behaviour:

- Volume keys trigger the shutter.
- Photos waiting to be imported are counted, small, in the empty space where the dial opens.
- Half-press is press-and-hold on the shutter button; release shoots. A plain tap focuses and shoots.
- While the Wi-Fi link is coming up, the live-view area shows the current step in words.
- If the link drops, the screen says so and reconnects by itself once, showing each step; if that
  fails it offers Reconnect. It does not silently go black.
- The controls are laid out at once, with the values the camera had last time, dimmed and not
  tappable. They come to life where they are when the camera is there; nothing moves.
- Taking a photo dims the live view for a moment. While the camera then sends no picture, the last
  frame stays, half dimmed so that it does not pass for live, and labelled "Saving photo" if it takes
  long enough to notice.
- The new photo flies from the live view to the last-shot button, once, when its preview is there. The
  button keeps showing the photo before until then.
- One press during a photo is kept and taken right after it. More are not.
- With the self-timer, the seconds left stand large over the live view, with a haptic tick for each.
  The dimming comes when the time is up. It cannot be cancelled from the phone.
- Landscape rotates icons and labels in place, as camera apps do; the layout does not reflow.

## Viewer

- Horizontal pager across the current list. Shows the preview at once and swaps in the full image
  if it is on the phone.
- Double-tap and pinch to zoom, pan when zoomed. Swipe down to dismiss when not zoomed.
- Bottom bar: Import (or Open in Photos once imported), Share (once imported), Info.
- Info is a bottom sheet: file name, date, dimensions, size, and exposure data when known.

## Motion rules

Use `MaterialTheme.motionScheme` for everything Material does not already animate itself. The
rules below apply to the custom pieces only.

**Should it animate at all?**

- Things the user triggers many times a minute do not animate: changing a setting value, focus
  taps registering, column changes from the toolbar button, selection toggles.
- Occasional things animate briefly: opening the dial, entering the viewer, sheets, dialogs.
- Every animation must have a job: show where something came from, confirm a press, or avoid a
  jarring swap. "Looks nice" is not a job.

**Timing and easing**

- Custom UI motion stays under 300 ms. Press feedback 100 to 160 ms.
- Entering and exiting elements ease out. Never ease in. Things moving on screen ease in-out.
- Exit is faster than enter.
- Nothing appears from scale 0. Start at 0.9 to 0.95 scale with alpha 0.
- Pressable custom elements scale to 0.97 while pressed. The shutter button scales to 0.92.
- An element leaves the way it came in.

**Gestures: two phases**

- **Finger down: track 1:1.** No spring, no easing, no duration. Write the offset straight into a
  `graphicsLayer` lambda or an `Animatable.snapTo`. Never recompose per pointer event: read the
  value in the layout or draw phase.
- **Finger up: physics.** Finish with a spring seeded with the release velocity
  (`Animatable.animateTo(target, spring(...), initialVelocity)`), or `animateDecay` for flings.
  Never a fixed-duration tween after a drag.
- **Dismiss on distance or velocity.** Passing about 40% of the travel dismisses, and so does a
  fast flick over a short distance. Snap-back is quick.
- **Rubber-band at edges.** Past a boundary the element moves a fraction of the drag (about 0.2
  to 0.3), it does not stop dead.
- **Everything is interruptible.** A finger landing mid-animation takes over from the current
  position with no jump. Use `Animatable`, not keyframes or one-shot tweens.
- **Linked values derive from one source.** Scrim alpha, background scale and corner radius are
  computed from the drag offset, never animated separately.
- **Bounce only after a drag**, small (damping ratio 0.75 to 0.9). The same element closed by a
  button or back press gets no bounce.
- Ignore extra pointers once a single-finger drag has started.
- Hold gestures fill linearly and snap back fast with ease-out.

**Accessibility**

- When the system "remove animations" setting is on (animator duration scale 0), keep 1:1 tracking
  and opacity changes, and drop flings, bounce, scale and position animation.
- Touch targets are at least 48 dp. Enlarge the hit area, not the visual.
- Every icon button has a content description. The live view has one too.
- Haptics: a tick per dial step, a firm click on shutter, a confirm on focus lock. Use
  `HapticFeedbackType` constants; never raw vibration patterns.

## Writing

- Sentence case everywhere. Short, plain, active: "Import 12 photos", "Camera is off or out of
  range", "Turn on Bluetooth".
- Name the thing and the action. No "Oops", no exclamation marks, no "Please".
- All user-visible strings live in `strings.xml`.
