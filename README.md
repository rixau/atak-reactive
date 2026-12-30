# atak-reactive

Build **ATAK (Android Team Awareness Kit)** plugin UIs with React and TypeScript. Add React screens to any existing plugin — one screen at a time, alongside your native Android UI — with instant hot-reload during development.

## Why this exists

Native ATAK plugin UIs are written in Android XML and Java. That works, but iteration is slow: every UI change is a Gradle build and APK reinstall. atak-reactive lets you keep your existing plugin and convert just the UI layer — or one tab, or one panel — to React, with browser-style hot reload during development and bundled assets for release builds.

## How It Works

Your plugin's React UI runs in a WebView panel. A typed JavaScript bridge connects it to ATAK's map engine — markers, shapes, routes, map items, GPS, CoT messaging, intents, coordinates, preferences, and navigation. During development, Vite serves the UI with hot module replacement. For release, assets are bundled into the APK.

## Prerequisites

- **Node.js 22+** — includes `npm` and `npx` (used to run the CLI and build the web UI)
- **Java 17** — required by ATAK's Gradle build
- **Android SDK** — with ATAK SDK extracted (`main.jar`, `atak-gradle-takdev.jar`)
- **An existing ATAK plugin project** — with `settings.gradle` at the root

## Quick Start

Run from your ATAK plugin project root (where `settings.gradle` is). No global install needed.

**1. Add React to your plugin**

```bash
npx @atak-reactive/cli init
```

This adds the bridge AAR, patches `build.gradle`, creates a `web/` folder with React + Vite, and registers a `ReactiveDropDown` in your MapComponent. Use `--embedded` to skip the dropdown and wire up `ReactiveWebView` yourself. Use `--dry-run` to preview changes without writing anything.

It also drops an `ic_reactive_tool` drawable into `res/drawable-*`, which you can hand to your `AbstractPluginTool` to brand the plugin's entry in ATAK's side menu:

```java
context.getResources().getDrawable(R.drawable.ic_reactive_tool, null)
```

Using it is optional and nothing else references it — your plugin's own launcher icon and manifest are left exactly as they are.

If you started from the ATAK plugin template, also see [Rename the template's Java package](#rename-the-templates-java-package) — `init` warns about it, and the failure it prevents is silent.

**2. Develop with hot reload**

```bash
npx @atak-reactive/cli dev
```

Builds the debug APK, installs it, sets up `adb reverse`, and starts Vite. Edit `web/src/App.tsx` — changes appear instantly in ATAK.

`dev` is two halves, and each can be run on its own:

```bash
npx @atak-reactive/cli dev install   # build + install, leave the server alone
npx @atak-reactive/cli dev serve     # tunnel + dev server, don't touch the APK
```

| | builds + installs | opens tunnel | serves |
|---|---|---|---|
| `dev` | yes | yes | yes |
| `dev install` | yes | no | no |
| `dev serve` | no | yes | yes |
| `vite` directly (in `web/`) | no | **no** | yes |

Use `dev serve` to restart the dev server: `dev` removes the `adb reverse` tunnel when it exits, and running Vite by hand does not re-open it, so the device would have no route to the server. In a debug build, an open panel shows "Dev server not running" while the server is down and loads the app by itself once it is back; release builds never contact the server.

Use `dev install` when native code changed but a server is already running. Worth avoiding otherwise — **reinstalling a plugin APK resets ATAK's per-plugin "load" setting**, so you may need to re-enable the plugin in ATAK's Plugins manager afterwards.

(In a scaffolded project `npm run dev` is wired to `atak-reactive dev`, so it does the full cycle.)

**3. Running two plugins at once**

The dev server port is compiled into the debug APK, so each plugin needs its own. Set it once per plugin:

```properties
# local.properties
devServerPort=5174
```

`dev` and `serve` both read it, and use it for the Gradle build, the `adb reverse` tunnel, and Vite. Pass `--port <n>` to override for a single run. Changing the port requires `dev`, since it rebuilds the APK.

Running `vite` directly uses the same port only if your Vite config has `strictPort` and `devServerPort` support. Running `init` again upgrades an older `web/vite.config.ts` template you haven't edited, saving it as `vite.config.ts.bak` unless that file already exists. It never replaces a config you've edited; if either setting is missing, it prints what to add.

If the port is busy, the CLI stops before building and tells you — it will not silently move to another port or disturb another plugin's session.

**4. Wireless debugging (no USB)**

Set your dev machine's IP in `local.properties`:

```properties
# local.properties
devServerHost=192.168.1.50
```

`init` adds the matching `resValue` entries to your debug build type. If you are wiring an existing project by hand, they look like this:

```groovy
// app/build.gradle → buildTypes → debug
resValue "string", "atak_reactive_dev_host", { /* reads devServerHost from local.properties */ }()
resValue "string", "atak_reactive_dev_port", { /* reads devServerPort from local.properties */ }()
```

**5. Build for release**

```bash
npx @atak-reactive/cli build
```

Builds web assets into the APK.

Signing is your project's `signingConfig`, not something the CLI does. The ATAK plugin template ships a release config using the ATAK **development** keystore — that produces a signed APK suitable for sideloading and testing, but it is a keystore every ATAK developer has, not yours. If your project has no release `signingConfig`, Gradle emits an `-unsigned.apk`, which ATAK will not load.

Substitute your own signing config before distributing through TAK.gov or an organization's plugin store.

## Building without Node

`init` adds a `buildWebAssets` task to `app/build.gradle`, so a plain `./gradlew assembleCivRelease` builds `web/` with npm first. A build server that can't run Node, such as TAK's third-party signing pipeline, fails at that step, and you can't add `-x buildWebAssets` to a pipeline's command. Ship a prebuilt bundle instead:

1. Turn the Gradle web build off in `gradle.properties`, which is committed with the project:

   ```properties
   atakReactive.buildWeb=false
   ```

2. Build the bundle and commit it. `init` adds `dist-assets/` to `.gitignore`; remove that line. Once the switch is set, `init` no longer adds it back.

   ```bash
   npx @atak-reactive/cli build
   git add web/dist-assets
   ```

Rebuild and commit `web/dist-assets` whenever the React code changes; with the switch off, Gradle packages whatever is committed. A release build fails if `web/dist-assets/web/index.html` is missing, so a forgotten bundle can't ship as a blank panel.

The task declares its inputs and outputs, so with the switch on, Gradle skips the npm step when nothing in `web/` changed. Projects set up by an older `init` get this version of the task by running `init` again. A `buildWebAssets` task you've edited is left alone; add `onlyIf` on `atakReactive.buildWeb` to it yourself.

The TAK pipeline also takes the plugin's `versionCode` from git through takdev. A source zip has no `.git`, so set `takStaticVersion` in `gradle.properties` or the build gets versionCode 1.

## Rename the template's Java package

If your plugin started from the ATAK plugin template, rename its Java package before you publish. `init` warns when it sees the template's package, because the failure it causes is silent and easy to misread.

ATAK identifies a plugin by the implementation class named in `app/src/main/assets/plugin.xml`, and de-duplicates by that class name across every plugin installed on the device. Two plugins that both still declare the template's `com.atakmap.android.plugintemplate.plugin.PluginTemplateLifecycle` collide: one of them is silently skipped, shows as "Not loaded" in ATAK's plugin manager, and will not enable. Nothing is logged as an error — the only trace is `Already loaded, skipping plugin extension` at debug level. Which of the two loses is arbitrary and can change between installs, so testing once and seeing your plugin win does not mean you are safe.

ATAK requests each extension type separately and de-dupes each one, so check every `<extension>` in the file, not just the first.

Intent actions have the same problem. `init` derives the action for your React screen from the package declared in your MapComponent, and ATAK's broadcast bus is shared by every loaded plugin, so two unrenamed plugins trigger each other's screens.

On a re-run, when `ReactiveDropDown` is already registered, `init` reads the action back out of your MapComponent rather than re-deriving it, so a hand-edited action is judged as written. It recognises the literal shape it wrote — `reactFilter.addAction("…")` — and nothing else: if you renamed the filter variable or moved the action into a constant, the intent check is skipped rather than guessed at. The `plugin.xml` check is unaffected.

Renaming the Java package fixes both. Changing only `applicationId` does not — ATAK keys on the class name, not the package id.

## React Hooks

| Hook | Returns | Description |
|------|---------|-------------|
| `useMapItems(filter?)` | `MapItemData[]` | Live array of map items (markers, shapes, routes). Filters by `type`, `group`, `visible`, `meta`. Updates on add/remove/change. Shape fields (`points`, `strokeColor`, `radius`, etc.) included when present. |
| `useMapItem(uid)` | `MapItemData \| null` | Single item by UID with live updates. |
| `useMapGroups()` | `MapGroupData[]` | Map group tree. Refreshes on structural changes only. |
| `usePluginMarkers()` | `MapItemData[]` | Items created by this plugin via `addMarker()`. |
| `useSelfLocation()` | `SelfLocation \| null` | GPS position, bearing, speed. Subscribes to updates. |
| `useMapEvent(event)` | `EventPayload \| null` | Last received map event (`mapClick`, `mapLongPress`, `itemSelected`). |
| `useAtakEvent(event, cb)` | `void` | Callback on each map event. |
| `useCotStream(filter?)` | `CotEventData[]` | Live inbound CoT messages. Filter by type with wildcard. |
| `useCotEvent(cb)` | `void` | Raw callback for every inbound CoT. No state, no dedup. |
| `useIntent(action)` | `IntentData \| null` | Last received ATAK broadcast matching action. |
| `useIntentCallback(action, cb)` | `void` | Callback on each matching broadcast. |
| `useCoordinateFormat()` | `string` | User's preferred coordinate format (`dd`, `dm`, `dms`, `mgrs`, `utm`). |
| `usePreference(key)` | `[string \| null, setter]` | Read/write a single ATAK preference. Reactive to changes from any source. |
| `useDropdownVisible()` | `boolean` | Whether the dropdown panel is currently visible. Use to pause work when backgrounded. |
| `useDropdownSize()` | `{ width, height }` | Current dropdown dimensions as screen fractions. Updates on resize. |
| `useNavVisible()` | `[boolean, setter]` | ATAK nav button visibility + setter. Reactive to changes from any source. |
| `useBackHandler(cb, enabled?)` | `void` | Take the Android back button while mounted (e.g. to close a modal). The innermost, most recently opened handler wins (a modal over its page). See [The back button](#the-back-button). |
| `useRadialMenu()` | `MapItemData \| null` | The item whose radial menu last opened, or `null` after it closes. Observes only — never suppresses ATAK's menu. Map-point menus (long-press on empty map) are invisible to ATAK's listener, so treat this as "last item menu", not proof one is open. |
| `useNavigationState()` | `NavigationState` | Route navigation state: `active`, `routeUid`, `currentWaypointIndex`, `gpsLost`. Updates reactively as navigation progresses. |
| `useContacts(filter?)` | `ContactData[]` | Live contact list. Filter by `team`, `role`, `status`, `type`. Updates on contact online/offline/change. |
| `useContact(uid)` | `ContactData \| null` | Single contact by UID with live updates. Stable reference when unchanged. |
| `useChat(conversationId)` | `ChatMessageData[]` | Live message stream for a conversation. Loads history on mount, appends new messages. |
| `useGeofenceAlerts(fenceUid?)` | `GeofenceAlertData[]` | Accumulates geofence entry/exit alerts. Optional filter by fence UID. |

## Functions

| Function | Description |
|----------|-------------|
| `addMarker(opts)` | Create a marker. Returns UID. Options: `lat`, `lng`, `title`, `type?`, `uid?`, `iconUri?`, `iconColor?`, `group?`. |
| `updateMarker(uid, opts)` | Update marker title, type, position, or icon. |
| `removeMarker(uid)` | Remove a marker from the map. |
| `setMarkerIcon(uid, opts)` | Set or change a marker's icon. Options: `iconUri`, `iconColor?`. |
| `panTo(lat, lng, zoom?)` | Pan the map camera to a location. |
| `getSelfLocation()` | One-shot GPS position. |
| `getMapCenter()` | Current map center point. |
| `getPreference(key)` | Read an ATAK preference. |
| `setPreference(key, value)` | Write an ATAK preference. |
| `removePreference(key)` | Remove an ATAK preference. |
| `setDropdownSize(width, height)` | Resize the dropdown panel. Width/height: `'third'`, `'half'`, or `'full'`. No-op in a `ReactiveWebView`. |
| `getDropdownSize()` | Current dropdown dimensions as `{ width, height }` fractions. Always 0.5 x 1.0 in a `ReactiveWebView`. |
| `setNavVisible(visible)` | Show or hide ATAK's nav buttons. |
| `getNavVisible()` | Whether ATAK's nav buttons are visible. |
| `closeDropdown()` | Close the dropdown panel. No-op in a `ReactiveWebView`. |
| `setItemMeta(uid, key, value)` | Write string metadata on any map item. Triggers reactive update. Queued: see [Writes are queued](#writes-are-queued). |
| `setItemMetaDouble(uid, key, value)` | Write double metadata. Queued. |
| `setItemMetaBool(uid, key, value)` | Write boolean metadata. Queued. |
| `getItemMeta(uid, key)` | Read string metadata from any map item. The Java side throws for a value stored as a double or boolean ([#130](https://github.com/rixau/atak-reactive/issues/130)). |
| `sendCot(event, dispatch)` | Send a CoT message. Dispatch: `'external'`, `'internal'`, or `'both'`. |
| `sendCotToContacts(event, uids)` | Unicast CoT to specific contacts. |
| `sendBroadcast(action, extras?)` | Send an ATAK internal broadcast. |
| `registerAction(action)` | Register to receive an ATAK broadcast action. |
| `unregisterAction(action)` | Unregister a broadcast action. |
| `toMGRS(lat, lng)` | Convert to MGRS string. |
| `toUTM(lat, lng)` | Convert to UTM string. |
| `fromMGRS(mgrs)` | Parse MGRS to `{ lat, lng }`. |
| `fromUTM(utm)` | Parse UTM to `{ lat, lng }`. |
| `formatCoordinate(lat, lng)` | Format in user's preferred coordinate system. |
| `distanceTo(p1, p2)` | Distance (meters) and bearing (degrees) between two points. |
| `isNative()` | `true` when running inside ATAK, `false` in browser dev mode. |
| `createMapGroup(name, parent?)` | Create a map group. Registers overlay in Overlay Manager. |
| `removeMapGroup(name)` | Remove a map group and unregister its overlay. |
| `setGroupVisible(name, visible)` | Show/hide a group and all its children. |
| `addShape(opts)` | Create a polygon/polyline. Returns UID. Options: `points`, `closed?`, `title?`, `strokeColor?`, `fillColor?`, `strokeWeight?`, `editable?`, `archive?`. |
| `addCircle(opts)` | Create a circle. Returns UID. Options: `center`, `radius`, `title?`, `strokeColor?`, `fillColor?`, `rings?`, `editable?`, `archive?`. |
| `addEllipse(opts)` | Create an ellipse. Returns UID. Options: `center`, `width`, `length`, `angle?`, `title?`, colors, `editable?`, `archive?`. |
| `addRectangle(opts)` | Create a rectangle. Returns UID. Options: `points` (4 corners), `title?`, colors, `editable?`, `archive?`. |
| `updateShape(uid, opts)` | Update shape geometry, style, or title. Type-dispatched — wrong-type fields are silently ignored. |
| `removeShape(uid)` | Remove any shape from the map. Handles child cleanup per shape type. |
| `getPluginShapes()` | Get all shapes created by this plugin. |
| `getManagedShapeUids()` | Get the Set of shape UIDs created by this plugin. |
| `addRoute(opts)` | Create a route with waypoints. Returns UID. Options: `waypoints`, `title?`, `color?`, `prefix?`, `method?`, `direction?`. |
| `updateRoute(uid, opts)` | Update route title, color, method, or direction. |
| `addWaypoint(routeUid, opts)` | Add a waypoint to a route. Options: `lat`, `lng`, `alt?`, `index?`, `title?`. |
| `removeWaypoint(routeUid, waypointUid)` | Remove a waypoint from a route. |
| `removeRoute(uid)` | Remove a route and all its waypoints. |
| `startNavigation(routeUid, opts?)` | Start navigating a route. Options: `startIndex?`. |
| `stopNavigation()` | Stop active navigation. |
| `getNavigationState()` | One-shot navigation state. |
| `getPluginRoutes()` | Get all routes created by this plugin. |
| `getManagedRouteUids()` | Get the Set of route UIDs created by this plugin. |
| `onNavigationStateChanged(cb)` | Subscribe to navigation state changes. Returns unsubscribe function. |
| `sendMessage(conversationId, text)` | Send a chat message to a contact or group. |
| `openConversation(contactUid)` | Open ATAK's native GeoChat UI for a contact. |
| `getChatHistory(conversationId, limit?)` | Load chat message history. Default limit: 100. |
| `getConversations()` | List all conversations with IDs, names, and unread counts. |
| `createGeofence(opts)` | Attach a geofence to an existing shape. Options: `shapeUid`, `trigger` (`entry`/`exit`/`both`), `monitoredTypes` (`all`/`friendly`/`hostile`/`tak_users`), `rangeKm?`, `minElevation?`, `maxElevation?`. |
| `removeGeofence(shapeUid)` | Remove a geofence from a shape. |
| `dismissGeofenceAlert(fenceUid, itemUid)` | Dismiss a geofence alert. |
| `on(event, fn)` / `off(event, fn)` | Low-level event subscribe/unsubscribe. |

### Writes are queued

Functions that change the map or ATAK's UI hand the work to ATAK's UI thread and return
before it is done. A returned `true` means **accepted**: the item was found and the change
was queued. It does not mean the change was applied. Reads don't wait for the queue, so
reading straight after a write can return the old value:

```ts
setItemMeta(uid, 'status', 'complete'); // true: accepted
getItemMeta(uid, 'status');             // may still be the old value
```

This is expected, not a bug in your plugin; [#13](https://github.com/rixau/atak-reactive/issues/13) tracks changing it. To see the applied
value, read it again when the map item stream reports a change:

```tsx
import { useEffect, useState } from 'react';
import { getItemMeta, useMapItems } from '@atak-reactive/sdk';

function ItemStatus({ uid }: { uid: string }) {
  const items = useMapItems(); // a new array after every map item change
  const [status, setStatus] = useState<string | null>(null);
  useEffect(() => setStatus(getItemMeta(uid, 'status')), [items, uid]);
  return <span>{status}</span>;
}
```

Use `useMapItems()` for this, not `useMapItem(uid)`, which doesn't re-render when only
metadata changed. An update can come from some other change, so check the value rather
than assuming the first update is yours.

| After | Read straight away | Applied value |
|-------|--------------------|---------------|
| Marker, shape and route changes | Can be the old state | `useMapItems()` |
| `setNavVisible()` | `getNavVisible()` can be the old value | `useNavVisible()` |
| `setDropdownSize()` | `getDropdownSize()` is the requested size (not in a `ReactiveWebView`, where the call does nothing) | `useDropdownSize()` |
| `startNavigation()`, `stopNavigation()` | `getNavigationState()` can be the old state | `useNavigationState()` |
| `panTo()` | `getMapCenter()` can be the old center | No event reports it |
| `setPreference()`, `removePreference()` | `getPreference()` is the new value: these are not queued | |

A new item is not on the map until its own add has run. `updateMarker()`, `updateShape()`,
`updateRoute()` and the matching removes work straight after the add, but calls that look
the item up on the map can fail until `useMapItems()` includes it: `setItemMeta()` returns
`false`, and `createGeofence()` does nothing without reporting it.

### Reacting to radial menu buttons

There is no `useMenuAction` hook, because ATAK cannot tell you *which* radial button was
clicked. A click is observable — the buttons are enumerable widgets and their click
handlers can be wrapped — but the action a button maps to lives in a private field of a
package-private class, with a setter and no getter. Any hook that filtered by action id
would have to reflect into ATAK internals to know what it was filtering on.

You don't need it. Radial buttons dispatch through `AtakBroadcast`, and the action string
is one *you* choose when you add the button, so you already know it. Declare the button in
your plugin's menu XML:

```xml
<!-- assets/menus/my_menu.xml -->
<menu>
  <button ... >
    <broadcast action="com.myplugin.FLAG_ITEM">
      <extra key="uid" value="{uid}"/>
    </broadcast>
  </button>
</menu>
```

ATAK phrase-expands each extra's value against the clicked item's metadata, so `{uid}`
arrives as that item's UID. Then react to it like any other broadcast:

```tsx
import { useState } from 'react';
import { useIntentCallback, useMapItem } from '@atak-reactive/sdk';

function FlaggedItem() {
  const [uid, setUid] = useState('');
  useIntentCallback('com.myplugin.FLAG_ITEM', (intent) => {
    // extras values are unknown — they arrive as strings from the Intent bundle
    setUid(String(intent.extras.uid ?? ''));
  });

  const item = useMapItem(uid);
  return item ? <div>Flagged: {item.title}</div> : null;
}
```

Use `useRadialMenu()` when you only need to know *which item* the user opened the menu on,
without adding a button of your own.

### The back button

The Android back button goes back inside the React app before it closes the panel, like a
native plugin. With no setup, back follows the WebView's history, so router navigation
(e.g. `HashRouter`) steps back a page; on the first page, back closes the panel.

For anything that isn't a history entry — a modal, a multi-step form — use
`useBackHandler`. While it is mounted, back calls it instead, and the panel stays open:

```tsx
import { useBackHandler, closeDropdown } from '@atak-reactive/sdk';

function EditDialog({ open, onClose }: { open: boolean; onClose: () => void }) {
  // Only while the dialog is open; otherwise back falls through to the router.
  useBackHandler(onClose, open);
  if (!open) return null;
  return (
    <div className="dialog">
      ...
      <button onClick={closeDropdown}>Done</button>
    </div>
  );
}
```

ATAK needs the answer to a back press immediately, so the bridge cannot ask the page
whether it handled it. Mounting a handler is the answer given ahead of time: keep it
mounted (or `enabled`) only while there is something to go back from.

**Quick presses.** Each press is one step back, however close together they are. State your
handler sets is rendered before the next press is looked at (it runs inside React's
`flushSync`, which is why `react-dom` is a peer dependency), and a press that arrives after
the last handler has gone goes on to router history or closes the panel. In a
`ReactiveWebView`, closing the panel is up to the host: see
[`setOnBackPressUnused`](#embedded-views-reactivewebview). Two limits:

- Anything the handler starts and leaves to finish later (`history.back()`, a router's
  `navigate()`, `startTransition`) is not covered. The handler stays mounted until it lands,
  and a second quick press runs it again. A view that is its own route needs no handler:
  back already leaves it.
- If the handler throws while it is still mounted, the press counts as not handled and takes
  the next step back.

**A page that hangs.** If a press gets no answer from the page for 3 seconds, the next press
closes the panel. A page that was only slow still gets the presses made while it was busy.
Reopening the panel after a real hang (an endless loop, say) may show a blank or frozen page
until ATAK is restarted: the new page can share its WebView renderer process with the hung one,
and the bridge does not kill that process because ATAK and other plugins may be using it too.

## Events

| Event | Payload | Description |
|-------|---------|-------------|
| `selfLocationChanged` | `{ lat, lng, alt, bearing, speed }` | GPS position updated |
| `mapClick` | `{ lat, lng }` | User tapped the map |
| `mapLongPress` | `{ lat, lng }` | User long-pressed the map |
| `itemSelected` | `{ uid, type, title, lat, lng }` | User tapped a map item |
| `mapItemsChanged` | `{ added, removed, updated }` | Map items changed |
| `cotReceived` | `CotEventData[]` | Inbound CoT messages |
| `intentReceived` | `{ action, extras }` | ATAK broadcast received |
| `dropDownVisible` | `boolean` | Dropdown panel shown/hidden |
| `dropDownClose` | `{}` | Dropdown panel closed |
| `dropDownSizeChanged` | `{ width, height }` | Dropdown panel resized |
| `backPressed` | `{ id }` | Android back pressed while a `useBackHandler` is mounted |
| `navVisible` | `boolean` | ATAK nav buttons shown/hidden |
| `preferenceChanged` | `{ key, value }` | Any ATAK preference changed. `value` is always a string (`"true"`, `"42"`, …) or `null` once removed |
| `radialMenuChanged` | `{ open, item }` | Radial menu opened or closed on an item |
| `navigationStateChanged` | `{ active, routeUid, currentWaypointIndex, gpsLost }` | Route navigation state changed |
| `contactsChanged` | `ContactData[]` | Contact list updated (online/offline/changed) |
| `chatMessage` | `ChatMessageData` | New chat message received |
| `geofenceAlert` | `GeofenceAlertData` | Geofence entry/exit detected |
| `bridgeResumed` | `{}` | The panel's view is back on screen after being detached; re-fetch any state you keep yourself |

### While a panel is closed or detached

Closing a panel does not unmount the page: its hooks stay mounted and their subscriptions stay registered. What stops is the native side. Whenever the panel's WebView leaves the window — the dropdown is closed, a retained dropdown is covered by another one, or ATAK parks an embedded `ReactiveWebView` — the bridge:

- **drops every event** instead of queueing it. Nothing is held for the page and nothing is replayed when it comes back.
- **pauses its producers**: the ATAK listeners behind map items, CoT, contacts, chat, intents, navigation state and geofence alerts are unregistered, so a closed panel does no work.

When the view is attached again, the producers the page still has subscribed restart and the page receives `bridgeResumed`. The built-in stores re-sync from current ATAK state rather than catching up on missed events:

| Data | On reattach |
|------|-------------|
| `useMapItems()`, `useMapItem()` | Re-fetched from a fresh snapshot. Items added, moved or removed while detached are correct. |
| `useContacts()` | The full contact list is sent again. |
| `useNavigationState()` | The current navigation state is sent again. |
| `useChat()` | History is re-read for every loaded conversation. |
| `usePreference()`, `useNavVisible()`, `useSelfLocation()` | The current value is re-read. |
| `useDropdownVisible()`, `useDropdownSize()` | The panel's current visibility and size are sent again. |
| `useCotStream()`, `useCotEvent()` | Not re-synced: CoT received while detached is lost. Markers it created or moved still arrive through `useMapItems()`. |
| `useIntent()`, `useIntentCallback()` | Not re-synced: broadcasts received while detached are lost, as they would be for a native panel whose receivers are unregistered on close. |
| `useGeofenceAlerts()` | Not re-synced: alerts raised while detached are lost to the page. The ones it already collected are kept only while the page stays loaded: opening a `ReactiveDropDown` through its broadcast reloads the page, and the list starts empty again. ATAK still shows its own alert for each. |

Other events (`mapClick`, `itemSelected`, `radialMenuChanged`, …) are also dropped while detached; re-read anything you cache from them on `bridgeResumed`. `useRadialMenu()` has no getter to re-read, so it keeps its last value until the next show/hide. Events a custom bridge sends with `view.emitToJs(...)` (see [Custom Bridges](#custom-bridges)) are dropped the same way; such a bridge can pause its own listeners with `addHostStateListener(...)` on the view's current emitter (`getEventEmitter()` / `getEmitter()`), registering again after a renderer-crash rebuild, which replaces the emitter. Receiving events while a panel is closed is not supported.

## Custom Bridges

Every plugin has domain-specific data beyond markers and CoT. Custom bridges expose your Java managers to React with the same reactive pattern as the built-in hooks.

**Example: Platform Simulator** — a plugin that spawns simulated aircraft tracks with configurable orbits.

Java side — expose your domain logic. A quick read is an ordinary `@JavascriptInterface` method; anything that can take a while is an `@AsyncBridgeMethod` (see [Slow methods](#slow-methods)):

```java
public class PlatformSimBridge {
    private final PlatformSimulator simulator;
    private final JsEventTarget view;  // a ReactiveDropDown or a ReactiveWebView

    public PlatformSimBridge(PlatformSimulator simulator, JsEventTarget view) {
        this.simulator = simulator;
        this.view = view;
    }

    @JavascriptInterface
    public String getActivePlatforms() {
        return simulator.getAllAsJson();
    }

    // Downloads terrain for the orbit first. Returns the new platform's UID.
    @AsyncBridgeMethod(timeoutMillis = 60_000)
    public String startSimulation(String configJson) throws IOException, JSONException {
        return simulator.start(new JSONObject(configJson));
    }

    @JavascriptInterface
    public void stopSimulation(String platformId) {
        simulator.stop(platformId);
    }

    // Called by simulator when platform state changes. Safe from any thread.
    public void onPlatformUpdated(Platform p) {
        view.emitToJs("platformUpdated", serializePlatform(p));
    }
}
```

Register it alongside the built-in bridge, under an explicit name (works with both `ReactiveDropDown` and `ReactiveWebView`):

```java
ReactiveDropDown view = new ReactiveDropDown(mapView, ctx, "web/index.html");
view.addBridge("platformSim", new PlatformSimBridge(simulator, view));
```

JS reaches it as `window._platformSim`: the name you pass, with a leading underscore.

- **The name is explicit.** The old `addBridge(bridge)` named a bridge after its class, which ignores the package (`com.a.Bridge` and `com.b.Bridge` both became `_bridge`) and changes in release builds, where ProGuard renames the class and `_myBridge` turns into something like `_ck`. It still works but is deprecated.
- **Names must be unique per view.** A generic name like `bridge` is easy to collide on, so pick something specific. Registering a name that another bridge on the same view already has throws `IllegalArgumentException`, as does `atak`, which is the built-in bridge. Names are letters, digits and underscores, starting with a letter.
- **Add bridges before the page loads**, i.e. before the panel is first shown (or before the first `onResume()` of a `ReactiveWebView`). WebView only exposes a bridge to pages loaded after it was added, so a later `addBridge` takes effect on the next page load, not the current one. That goes for its async methods too.
- **Emit through the view.** Hold the view as a `JsEventTarget` (both `ReactiveDropDown` and `ReactiveWebView` are one) and call `view.emitToJs(event, json)` rather than keeping a `BridgeEventEmitter`: the emitter is replaced when the WebView is rebuilt after a renderer crash, and events sent to the old one are lost.

React side — write one typed file per bridge. It declares `window._platformSim`, does the JSON parsing, and exports plain typed functions:

```ts
// web/src/bridges/platformSim.ts
import { on, off, type AsyncBridgeMethod, type AtakEventName } from '@atak-reactive/sdk';

export interface SimPlatform {
  uid: string;
  callsign: string;
  altitude: number;
  speed: number;
}

export interface SimConfig {
  lat: number;
  lng: number;
  altitude: number;
  orbit: 'racetrack' | 'circle';
  speed: number;
}

declare global {
  interface Window {
    _platformSim?: {
      getActivePlatforms(): string;
      startSimulation: AsyncBridgeMethod<[configJson: string]>;
      stopSimulation(uid: string): void;
    };
  }
}

export function getPlatforms(): SimPlatform[] {
  return JSON.parse(window._platformSim!.getActivePlatforms()) as SimPlatform[];
}

/** Resolves with the new platform's UID. */
export function startSimulation(config: SimConfig): Promise<string> {
  return window._platformSim!.startSimulation(JSON.stringify(config));
}

export function stopSimulation(uid: string): void {
  window._platformSim!.stopSimulation(uid);
}

/** Returns the unsubscribe function. */
export function onPlatformUpdated(fn: (p: SimPlatform) => void): () => void {
  // on() is typed for the built-in events, so your own need a cast.
  const event = 'platformUpdated' as AtakEventName;
  on(event, fn as never);
  return () => off(event, fn as never);
}
```

Components import those functions, and never touch `window._platformSim` or JSON:

```tsx
import { useEffect, useState } from 'react';
import { getPlatforms, onPlatformUpdated, startSimulation, type SimPlatform } from './bridges/platformSim';

function usePlatforms() {
  const [platforms, setPlatforms] = useState<SimPlatform[]>([]);

  useEffect(() => {
    setPlatforms(getPlatforms());
    return onPlatformUpdated(p =>
      setPlatforms(prev => [...prev.filter(x => x.uid !== p.uid), p]));
  }, []);

  return platforms;
}

export function PlatformSimulator() {
  const platforms = usePlatforms();
  const [error, setError] = useState('');

  const launch = () => {
    setError('');
    startSimulation({ lat: 38.89, lng: -77.03, altitude: 5000, orbit: 'racetrack', speed: 120 })
      .catch((e: Error) => setError(e.message));
  };

  return (
    <div>
      <button onClick={launch}>Launch Platform</button>
      {error && <p>{error}</p>}
      {platforms.map(p => (
        <div key={p.uid}>{p.callsign} — {p.altitude}ft — {p.speed}kts</div>
      ))}
    </div>
  );
}
```

The simulation engine stays in Java. The config form and live status list are React. Simulated tracks also appear on the ATAK map as CoT items, visible via `useMapItems()`.

### Slow methods

A `@JavascriptInterface` method **blocks the page until it returns**: it can't draw, scroll, take taps or handle back, and `await` doesn't change that. Other panels stop too, because WebViews in one app share a renderer. So use one only for work that returns straight away, and mark anything that waits on the network, a large file or a lock with `@AsyncBridgeMethod` **instead**. The page's call returns a promise at once and the method runs on a background thread:

```java
@AsyncBridgeMethod(timeoutMillis = 60_000)  // default 30 s, at most 10 min
public String load(String id) throws IOException {
    HttpURLConnection c = (HttpURLConnection) new URL(BASE + id).openConnection();
    c.setConnectTimeout(5_000);
    c.setReadTimeout(20_000);
    try (InputStream in = c.getInputStream()) {
        return readText(in);
    }
}
```

- **Set the network's own timeouts**, as above. When `timeoutMillis` runs out the promise rejects and the thread is interrupted, but an interrupt doesn't stop a blocking socket read, so the thread stays busy until the read ends.
- **Four calls run at a time**, across all of your plugin's panels. The rest wait, and the wait counts towards their timeout, so four stuck calls block every other one. A page can have 64 calls pending; past that, or once 256 are waiting for a thread, a call rejects at once.
- **Calls can overlap.** They run on different threads and finish in any order, so guard state they share. ATAK's UI still has to be changed on the main thread.
- **Arguments** are `String`, `boolean`, numbers and their boxes; **results** are those, `char` (a one-character string) or `void`. Pass anything else as JSON. `null` and `undefined` arrive as `null` for a `String` or a box. Fractions are cut off for integer types. The wrong number of arguments, an object, `NaN`, a missing number or one that doesn't fit rejects. Return a `long` that can exceed 2^53 as a `String`, or JavaScript rounds it.
- **If the method throws**, the promise rejects with an `Error` whose message is the exception's `toString()`. The bridge logs the method and the exception's class, not its message. If the page doesn't catch the rejection, though, the message still reaches logcat through the page's console output.
- **Results arrive while the panel is closed or covered**, unlike events. But a reload cancels the calls of the page before it, and so does opening a `ReactiveDropDown` through its broadcast, which reloads the page. Destroying the view cancels them too.
- **The page needs the SDK**, which adds the promise functions when it is imported. If your bridge file imports only its types, add `import '@atak-reactive/sdk';`. In a browser there is no `window._platformSim` at all.
- `addBridge` throws `IllegalArgumentException` if an async method also has `@JavascriptInterface` or shares its name with one that does, is overloaded, static or not public, is named `then` or `__proto__`, or uses other types. The mark isn't inherited: an override needs its own.
- **Release builds** need a keep rule, because the page calls the method by name. The AAR brings it, so most plugins need nothing. If you compile the bridge source into your plugin instead, copy the `AsyncBridgeMethod` rules from [consumer-rules.pro](lib/consumer-rules.pro) into your `proguard-gradle.txt`. Don't run `init` for this: it replaces a source copy with the AAR, and deletes any edits you made to it.

The example app's Home tab has a 5-second call to try: [ReportsBridge.java](example/app/src/main/java/dev/atakreactive/example/ReportsBridge.java), [reports.ts](example/web/src/bridges/reports.ts) and [SlowCallDemo.tsx](example/web/src/SlowCallDemo.tsx).

## Embedded Views (ReactiveWebView)

`ReactiveDropDown` takes over the entire dropdown panel. For incremental migration — converting one tab or section of an existing native UI to React while keeping the rest native — use `ReactiveWebView`.

Same bridge, same SDK, same hooks. Different container.

**Replace one tab in an existing tabbed dropdown:**

```java
public class MyPluginReceiver extends DropDownReceiver {
    private ReactiveWebView reactTab;

    @Override
    public void onReceive(Context ctx, Intent intent) {
        LinearLayout root = new LinearLayout(ctx);
        TabHost tabs = new TabHost(ctx);

        // Native tabs stay native
        tabs.addTab("Dashboard", createNativeDashboard());
        tabs.addTab("Settings", createNativeSettings());

        // One tab is React
        reactTab = new ReactiveWebView(getMapView(), ctx, "web/index.html");
        tabs.addTab("Detections", reactTab);

        showDropDown(root, HALF_WIDTH, FULL_HEIGHT, FULL_WIDTH, HALF_HEIGHT, false, this);
        reactTab.onResume();
    }

    @Override
    public void onDropDownClose() {
        if (reactTab != null) reactTab.destroy();
    }
}
```

**Embed React in a split layout:**

```java
LinearLayout split = new LinearLayout(ctx);
split.setOrientation(LinearLayout.VERTICAL);
split.addView(nativeMapControls, new LayoutParams(MATCH_PARENT, 0, 1));

ReactiveWebView reactList = new ReactiveWebView(mapView, ctx, "web/list.html");
split.addView(reactList, new LayoutParams(MATCH_PARENT, 0, 1));
reactList.onResume();
```

**Multiple React views with different routes:**

```java
ReactiveWebView tab1 = new ReactiveWebView(mapView, ctx, "web/index.html#/detections");
ReactiveWebView tab2 = new ReactiveWebView(mapView, ctx, "web/index.html#/sensors");
// Each has its own WebView, own bridge instance, own React tree
```

Custom bridges work the same way, with an explicit name, added before the first `onResume()`. The same `PlatformSimBridge` works, since it takes a `JsEventTarget`:

```java
ReactiveWebView view = new ReactiveWebView(mapView, ctx, "web/index.html");
view.addBridge("platformSim", new PlatformSimBridge(simulator, view));
```

**Back button:** ATAK delivers back presses to your receiver, not the view. Hand them to the view so it can go back in router history or run a `useBackHandler`. It returns `false` when it has nowhere to go back to, when the page has stopped responding, or when it isn't on screen (a React tab that isn't selected), and ATAK then closes the panel:

```java
@Override
protected boolean onBackButtonPressed() {
    return reactTab != null && reactTab.handleBack();
}
```

`handleBack()` has to answer before the page has seen the press, so it can return `true` for one the page then has no use for: the second of two quick presses, when the first closed the last `useBackHandler`. Say what to do with those when you create the view, or they are lost. It is usually what happens when `handleBack()` returns `false`:

```java
reactTab.setOnBackPressUnused(this::closeDropDown);
```

**Lifecycle:** Call `onResume()` when the view becomes visible, `onPause()` when hidden, and `destroy()` once you are done with the view — from `onDropDownClose()` if you rebuild it on each open (as above), otherwise from `disposeImpl()`. Teardown is yours to drive: detaching the view only pauses it and unhooks its listeners, because ATAK detaches and re-attaches a retained panel's view on its own, and the view restores itself when it comes back — events are dropped while it is detached and the stores re-sync on reattach (see [While a panel is closed or detached](#while-a-panel-is-closed-or-detached)). `useDropdownSize()` and `useDropdownVisible()` return defaults in embedded views — they only update inside `ReactiveDropDown`.

## Links and Other Sites

Every page and iframe in a panel's WebView can call the bridge (`window._atak` and your custom bridges), whatever site it came from. So in a release build a panel only loads your plugin's own pages, in both `ReactiveDropDown` and `ReactiveWebView`:

- **Links to other sites:** when the user taps an `http`, `https`, `mailto` or `tel` link, it opens in another app and the panel stays as it was. Without a recent tap (the last few seconds), or for any other scheme, nothing happens and logcat has a warning.
- **Iframes and forms:** an iframe from another site, or a form that submits to one, is blocked. A plain link inside an iframe is blocked too; give it `target="_blank"` to open it in another app.
- **Requests are not restricted:** `fetch`, images, scripts, styles, map tiles and WebSockets to other sites work as before.

On Android 5 and 6, WebView doesn't say whether the user tapped, so links to other sites are blocked there rather than opened.

To load another site in the panel, allow its origin right after creating the view:

```java
ReactiveDropDown screen = new ReactiveDropDown(mapView, ctx, "web/index.html")
        .setAllowedOrigins("https://maps.example.com");
```

**Every page and iframe from an allowed origin can call the bridge**, just as your own pages can: it can read positions, send CoT and use your custom bridges, async methods included. It can also redirect an iframe or a form to a further site, which the panel can't always stop. Only allow sites you trust with that. `setAllowedOrigins("*")` turns the lock off and gives the bridge to anything that loads.

An origin is `http` or `https`, a host and an optional port, with nothing after it. Anything else throws `IllegalArgumentException`, as do wildcards, IPv6 addresses and hosts with an underscore. Call it before the dropdown is first shown, or before the first `onResume()` of a `ReactiveWebView`; once the page has loaded it throws `IllegalStateException`.

**Your own iframes:** `srcdoc`, `data:` and `blob:` iframes still load, because your page wrote what's in them. They can call the bridge too, and `sandbox` doesn't change that. Don't put HTML you didn't write in one unless it's sandboxed without `allow-scripts`.

**Debug builds** block nothing, but log a warning for whatever a release build would block or open elsewhere. Look for `A release build would` in logcat. One case gives no warning: `<form action="javascript:...">` works in a debug build but is blocked in a release build, so handle the form's `submit` event instead.

**Upgrading to 0.7.0:** if a panel shows iframes from other sites, or navigates to one, add their origins with `setAllowedOrigins`, or they stop loading in release builds. If your page sets its own `Content-Security-Policy`, both apply: an origin in its `frame-src` or `form-action` needs `setAllowedOrigins` as well.

## Page Background

Until your page's CSS paints, a panel shows its page background: from the moment the view is created, through the blank and loading phases, and behind any transparent part of the page. It defaults to `#1a1a2e`. If your page uses a different background, set the same one here, or the panel flashes `#1a1a2e` every time it loads. Both `ReactiveDropDown` and `ReactiveWebView` take a colour or a `Drawable`:

```java
ReactiveDropDown screen = new ReactiveDropDown(mapView, ctx, "web/index.html")
        .setPageBackgroundColor(0xFF000000);

// A gradient that matches the page's root CSS
ReactiveWebView tab = new ReactiveWebView(mapView, ctx, "web/index.html");
tab.setPageBackground(new GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        new int[] {0xFF000000, 0xFF272D33}));
```

Call either on the UI thread, straight after construction or later. The setting survives the WebView being rebuilt after a renderer crash, and the dev-server loading and error screens use it too.

## Architecture

```
React hooks (useMapItems, useCotStream, ...)
    ↕ subscribe/notify
MapItemStore / CotStore / ContactStore / ChatStore (in-memory cache, fan-out)
    ↕ on/off events
WebView bridge (window._atak ↔ window.__atakBridge)
    ↕ @JavascriptInterface + evaluateJavascript
Java relay (MapItemEventRelay, CotBridge, IntentBridge, ContactBridge, ChatBridge, GeofenceBridge)
    ↕ ATAK listeners
ATAK runtime (MapView, CotService, AtakBroadcast)
```

One Java relay per domain, one JS store, N hooks. Debouncing on the Java side, filtering on the JS side. The TypeScript SDK is version-independent — all ATAK API coupling is in the Java templates.

## Testing

```bash
# Unit tests (headless, no emulator needed)
cd sdk && npm test          # vitest

# Scaffold a new project from this checkout and build it (after npm ci in cli/ and sdk/)
./scripts/check-scaffold-build.sh

# Integration smoke test (emulator)
# Open plugin in ATAK → tap Test tab
cd example && ./scripts/integration-test.sh

# Memory / CPU profile per scenario phase (device or emulator)
# Open plugin in ATAK → Perf tab → Run, when prompted
cd example && ./scripts/perf-profile.sh
```

The profile isolates what the library adds on a busy map from what ATAK spends anyway; see [example/PERF.md](example/PERF.md) for the phases and how to read the result.

## Compatibility

- ATAK 5.4.0 – 5.6.x
- Android 5.0+ (API 21+)
- Java 17, Node.js 22+, React 18+

## License

This repository is split by component:

- **Bridge library (`lib/`, published as the `dev.atakreactive:bridge-*` AAR)** — **GPLv3** (see [LICENSE](LICENSE)). It links the ATAK SDK, which is itself GPLv3, so a plugin built with the bridge is a GPLv3 work: if you distribute that plugin, its Corresponding Source must be available under GPLv3.
- **CLI (`@atak-reactive/cli`) and TypeScript SDK (`@atak-reactive/sdk`)** — **MIT** (see [cli/LICENSE](cli/LICENSE), [sdk/LICENSE](sdk/LICENSE)). These do not link ATAK and can be reused freely.

*Not affiliated with or endorsed by the TAK Product Center or the U.S. Government. "ATAK" and "TAK" are used only to describe compatibility.*
