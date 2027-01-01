# Latent: design and motion rules

Latent is an Android companion app for Fujifilm cameras. It is made for, and tested on, the X100V only;
others that speak the same protocol may work, and the app says so honestly. It replaces the official app. Every screen follows these rules. If a rule here conflicts with what a Material 3
component already does by default, the Material default wins.

## Principles

1. **Native first.** Use Material 3 Expressive components, tokens, shapes, typography and the
   Material motion scheme as they ship. Do not restyle, re-time or wrap a Material component to
   make it "nicer". Everything takes its colours from `MaterialTheme.colorScheme`. No custom fonts.
2. **Custom only where Material has nothing.** Custom drawing, gestures and motion are allowed
   only for: the live-view surface and its overlays, the shutter button, the settings dial, the
   photo viewer's zoom and swipe-to-dismiss, the last shot's way to its button,
   pinch-to-change-columns in the grid, the grid's masonry layout (the stock one moves photos
   to other columns when a size changes), the 3D model of the camera on Home and while pairing, the row of cameras on the first page of pairing, the battery
   next to its status (Material has none that shows a level), and the sheen over photos that are still loading.
3. **The remote screen should feel like the phone's own camera app.** Someone who has used the
   Pixel camera should need no instruction. Same layout logic, same gestures, same vocabulary.
4. **Status is always honest and visible.** The user always knows whether the camera is connected,
   over which link, and what the app is waiting for.
5. **Only what works is offered.** What needs a connection that is not there is not on the screen, rather than
   disabled or greyed out. In its place there is one primary button that leads to where it works.
6. **Fast beats pretty.** Thumbnails appear immediately and sharpen in place. Nothing blocks on a
   spinner if cached data exists.

## Structure

- **Home** is one page and where the app opens. Everything else is one tap from it, and back returns to it.
  There is no navigation bar: besides the camera there is only the list of its photos, and that is
  no place of its own next to the camera.
- **On camera** is that list, with all of the screen: a top app bar with a back arrow, the name and the grid
  density. It slides in a short way over Home while that fades (Material's shared axis), and back out the same way.
- **What was imported** is in the phone's own gallery, in the album "Latent". The app has no list of it, and
  asks for no access to photos: it only knows the files it saved itself.
- **Remote** is full screen, edge to edge, screen kept on while it shows live view or is connecting.
- **Viewer** is full screen over the library.
- **Pairing** is a short guided flow shown when no camera is paired, with the camera itself on every page; see "Pairing".
- **Settings** is a plain Material list.

Navigation uses predictive back everywhere.

## Colour

- The app is always dark, whatever the system says, and has one scheme: `LatentTheme`. No light theme and
  no colours from the wallpaper. The page is `surface`, a neutral near-black (#0F1012), for the photos and the
  camera to stand out, and what lies on it is a step or two lighter: `surfaceContainer` for cards and
  list items. `window_background` in `themes.xml` is the same colour, so nothing flashes at the start.
- One accent, `primary`, warm like light on metal. It is for what can be pressed first, and for progress.
- `colorScheme.connected` is green and means that the camera is connected: the status and battery on
  Home, progress over the connection, and the lamp on the model. Nothing else is green, and
  the state is always there in words as well.
- Text has at least 4.5:1 against what it lies on. No other colours in screens; the pictures behind the controls
  of Remote and the viewer are the exception, see there.

## Home

From top to bottom, on one surface without lines or bands. The page scrolls if it has to; its top bar stays.

- **The camera's name**, large, and Settings at the other end.
- **Status**: a battery as full as the camera's, its level, and the link in a word or two: "Connected",
  "Connecting…", "Nearby", "Off or out of range", or "Not connected" if something is wrong. A quieter line below
  says more: the step of connecting, what went wrong, or how many shots are left on the card once Remote has seen
  that. Then a thin progress indicator while connecting. All three lines keep their space when
  they are empty, so that the camera never moves.
- **The model of the camera**, as wide as the screen; see below.
- **What to do about the connection.** While connected these are two buttons, a Material button group: Remote,
  filled, and Disconnect, tonal; with large text they stand below each other. Otherwise it is one button as wide
  as the page: "Connect" if the camera is nearby, "Try again" if it is off, out of range or did not connect, what
  removes the obstacle (such as "Turn on Bluetooth") if there is one, and Cancel, tonal, while connecting or
  looking. "Try again" looks for the camera at once, and says so while it does. Remote is not offered with
  Bluetooth alone, though its shutter would work: opening it starts Wi-Fi anyway. Nor is it for a camera that turns out to
  have no remote control: then there is only Disconnect, and the parts of the model that would open Remote do nothing.
- **A card about one thing**, the most pressing: what the user has to do for the camera to connect; the
  import under way, with Stop; or what could not be imported. With nothing to say there is no card, which is the
  usual case. Without a connection it only ever says what the user has to do, and the button above does it.
- **On camera**, as a Material list item with how many photos there are. It is there only while connected; without a
  connection the page ends with the button, or with the card.
- What comes and goes with the connection fades and makes its room with Material's own motion. All of it is below
  the model, which therefore never moves on the page.
- The state is announced once per change, with its detail. After it TalkBack goes to the buttons, then to the model
  and to the rest.

## Photos

- Grid density is 1, 2 or 3 columns. A top-bar button cycles it, and pinching the grid changes it.
  The choice persists.
- 3 columns are a regular grid of 1:1 squares, each filled by the centre of its photo. In 1 and 2
  columns photos are shown whole, at their own aspect ratio: a masonry in 2 columns, where the next
  photo goes into the shortest column.
- A change of columns keeps the place in the list, also between squares and whole photos: under a
  pinch, the same spot of the same photo stays under the fingers.
- A cell has its final size before its image arrives. A square never depends on its photo. For the
  other densities, what was learned about a photo is remembered, and one never seen before is
  assumed to be landscape. If that was wrong, photos on screen stay in their column, and nothing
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
- "Imported" goes by the app's own record, and by the photo still being in its album. What was deleted from the phone can
  be imported again. Photos that other apps brought to the phone are not recognised, and nothing is ever called new or counted as such.
- Long-press starts selection; dragging after a long-press extends it. In selection mode the top
  bar shows the count and an Import action.
- Only what the user chooses is imported: the open photo, or a selection in the grid, without those already imported.
- Import progress is a Material progress indicator on Home and over the photos on the camera, and an ongoing notification;
  the grid stays usable during import. What is on screen comes first, and an import carries on where it
  stopped, so its progress never goes back.
- Imports pause while Remote is open, and the card on Home, the status row and the notification say so. They carry on
  by themselves the moment it is closed.
- `On camera` has a status row that says how the link is and offers one action. If there are no photos to show, a message
  below it says what the user can do and has that action instead. It never repeats
  the row.
- When the connection goes while `On camera` is open, that message takes the place of the photos, of the density
  button and of a selection. It does not go back to Home: the connection often returns by itself, and
  the list is then where it was.
- The camera is called by its model, such as "X100V", not by its Bluetooth name. Only the list of cameras to
  pair shows what they advertise. No text assumes a model, except where it is about the X100V.

### The camera on Home

- It is there whether connected or not, and how it looks says how the link is. Angle, distance and
  light all change, so that a glance is enough. **Out of reach**: far off, seen from behind and above,
  dim and cool, with everything dark. **In reach over Bluetooth**: closer, its front turned
  part of the way to the viewer, half lit, the lens still closed. **Connecting**: comes closer, lower and
  round to the front as far as connecting has come, and its lamp pulses slowly in green. **Connected**: as large
  as its space allows, a three-quarter view at eye level, fully lit, with the lamp steadily green and the rear screen on, and **the
  lens opens**: nine metal leaves turn out of the way and a glint runs over the glass. They close as soon
  as the connection goes. **Failed**: shakes its head once.
- The camera's own lamps say this too, and glow like an LED: the one next to the flash at the front, the small one at the
  right end of the back. They are green and steady while
  connected, pulsing while connecting (a steady half with "remove animations" on), off otherwise. They
  blink amber as imported data arrives, and are red when the battery is low.
- It stands on the page itself. No edge of its view ever shows: its light leaves a soft rim on the dark body, and its
  shadow has faded to nothing before the view ends, in every pose. That limits its size (`HeroFraming`). Brought
  so close by the fingers that the shadow would reach the lower end, the shadow fades as a whole.
- It is the user's own camera, if there is a model of it: `RosterCamera` lists them, and `hero/<id>.glb` is the model. Without
  a model of its own a camera is shown as the one that looks most like it: the nearest of its family, or else the X100V.
  It still has its own name. On Home every camera fills the same space, whatever its size in life.
- It looks like the user's own camera also in detail: Settings has a choice of lens hoods: the short round one by SmallRig, Fujifilm's own
  LH-X100, the square one with slots, and none to begin with. It is only there for an X100V or X100VI, which they fit. What else may be chosen later belongs in the same place
  (`CameraLook`). A hood is part of the lens: a tap on it opens Remote.
- It shows only what the app knows, and what it does not know stays neutral. The rear screen has the
  newest photo that is already on the phone, the dials and the ISO window have what Remote saw last,
  and a photo taken presses the shutter button.
- A sideways drag turns it 1:1, all the way round. Let go it runs on, and a finger catches it. It stays
  where it was left until a double tap or a change of the link takes it back, the short way round. A pinch
  brings it closer. An upright drag scrolls the page.
- Its parts are buttons: lens and shutter button open Remote, the rear screen opens the newest photo, and
  the body opens Remote. Without a connection the whole model is one button, for the same thing as the one below it. **Nothing on it ever takes a photo.** Each part gives way under
  the finger at once. All of them are actions for TalkBack as well.
- Turning by itself is slower than other motion, as it is a large thing, and has no bounce. From one state
  to another it is slower still, and a tap does not stop it. With "remove animations" on it is simply in
  its new pose, with the lens open or closed. The finger still turns it.
- The first frame of `Home` comes first: the 3D engine starts after it, and the model then fades in. It is
  drawn only when something about it changes, never while out of sight, and by a thread of its own.
- There is no model where there is no room for it, such as on a phone held sideways. If the phone cannot draw it, its space stays empty and everything else works.
- The model is measured, not drawn by feel: the outline and nearly every part of the X100V and X100VI are within about a millimetre of the maker's own
  photographs, and their dials turn by the same stops as the real ones. What is known and what is guessed is in
  `tools/camera-model/README.md`, with the scripts that make the model and its light. It carries no logo and no maker's name.

## Pairing

- Every page shows the same camera as Home, in the same size and on the bare page: a back arrow, the camera, the title,
  the text, and the buttons pinned at the bottom. The page scrolls if it has to, and the camera with it.
- There is one model for the whole flow. The pages slide a short way over it (Material's shared axis) while it turns
  and comes closer or goes away, with the motion it has on Home between two states. Back goes back the same way.
- It shows what the step talks about. The numbers are in `SetupStage`, next to those for Home.

| Step | The camera | Lamp |
|---|---|---|
| Intro | A row of all cameras, the one in the middle a little far away, three-quarters from the front. With one camera only, that one; it drifts 12 degrees to the side and back in 16 s | off |
| Permission missing, Bluetooth off, search or pairing failed | As out of reach on Home: far off, from behind, dim | off |
| Put the camera in pairing mode | Close, its back almost straight on: the screen and the buttons next to it | off |
| Searching | As connecting on Home | pulsing green |
| A camera to pair is found, pairing | Closer, almost face to face | pulsing green |
| Paired | Exactly as connected on Home, the lens open, and where on the screen Home has it | steady green |

- If there are models of more than one camera, the intro has all of them in a row, in the order of the roster. The row is a ring: after the
  last comes the first. One stands in the middle where a single camera would. Its neighbours are smaller only because they stand further back,
  reach past the edges of the screen, turn a little towards the middle, and fade into the page with distance: a haze in the scene itself, in
  exactly the colour of the page, so there is no edge anywhere. Above the one in front stands its name, small and quiet; the others have none, and
  TalkBack skips it. The numbers are in `RowLayout` and `HeroRenderer`.
- In the row cameras are as large to each other as in life, on the same ground. On every other page each fills its space as on Home.
- The row moves by itself: one camera on every one and a half seconds, half a second of it on the way. It starts softly and stops
  firmly, at most 2 % of the way too far, and then stands still. The next camera is always loaded before the row moves; on a slow phone the row waits.
- It can be spun. A sideways drag moves it 1:1. Let go slowly it falls to the closest camera, a flick runs on past up to seven and
  friction slows it, and it always stops on a camera, like a heavy wheel in its notch. A finger catches it at any time. There is a haptic tick for each
  camera that comes to the middle under a hand, and none when it moves by itself. After a touch it stands for four seconds. No durations: `RowPhysics` has a
  position and a speed, and whatever interrupts it goes on from there.
- Of two cameras the other one stands on both sides. Of up to six, all stay loaded. Of more, five are: the one in the middle and two to each side.
  In a flick so fast that a camera is not loaded in time, another one takes its place until it is out of sight. If there is none either, the
  camera comes out of the haze when it is ready.
- When the user goes on, the camera in the middle stays, or the closest one if the row still spins, and the others leave to the sides and into the haze.
  Coming back the row grows around it again. As soon as a camera is picked to be paired, the one that is there turns away for the model of that
  one, as on a turntable: until it is edge-on, a little further away and fading, and the other comes round from the other side in the same direction.
- With "remove animations" on, the row stands still. A swipe moves it on by one, and it does not swing past.
- The intro offers a demo camera, as a quiet second button, to whoever has no camera at hand. It opens on Home, with nothing to pair.
  If the demo camera is forgotten there, that button turns it off again.
- The intro says in one sentence that the app is tested on the X100V only. The menu names in the steps are the X100V's.
- Home takes over from the last step without a jump: it shows the picture of the model that pairing left until its own
  model is drawn, and only then does the camera go to where the link has it.
- A camera that is alone can be turned and pinched as on Home, but a tap does nothing. Its rear screen stays dark. It says nothing that the
  page does not, so TalkBack skips it.
- The text and the button are there at once, and do not move when the model fades in. With "remove animations" on the camera
  does not drift and is simply in its next pose.
- Without the model (no room, or the phone cannot draw it) the pages have a large title at the top and no gap.
- Never two 3D engines at once: a screen waits with its own until the one before is gone (`HeroRenderer.running`).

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
- Until Wi-Fi is up there are only the message about the connection with its one button, back, and the
  shutter button while it works over Bluetooth, which it does for photos. The rest keeps its space, unseen,
  and fades in where it belongs once Wi-Fi is up: for the second until live view starts with the values
  the camera had last time, dimmed. Nothing moves. It fades out again if the link drops.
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
- While a photo on the camera is open and the connection goes, the photo stays. The primary button for the
  connection takes the place of Import, and there is no paging to photos that may not be on the phone.
- Info is a bottom sheet: file name, date, dimensions, size, and exposure data when known.

## Geotagging

- What the location is used for, also in the background, is explained in a dialog before Android's first question about it.
  Google Play requires that.
- Settings says in one line how it is: when the last location went to the camera, what it waits for, or what is
  wrong. If the user can do something about it, the row below leads there.
- Android asks for a notification while it runs. It may be hidden as far as Android allows, and
  the setting says plainly how far that is.
- A warning, off by default, is only for what the user would want to know while shooting: the camera is there and
  gets no location. Never for a camera that is off, away or in Wi-Fi mode. It comes once, and leaves by itself.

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
  button or back press gets no bounce. The row of cameras in the intro is the exception: it stands for something heavy that falls into a notch.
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
