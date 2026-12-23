# Prism mods

Run `gradlew :sample-mods:assembleDebug :sample-mods:gentleJar :sample-mods:quietJar` from the repository root. The Android APKs are in `sample-mods/build/outputs/apk`. Desktop JARs are in `sample-mods/build/mods`.

Install the APK on a phone or headset, or use **Prism Settings → Mods → Install JAR** on desktop. Select a red row and confirm to activate it. Select a green row to turn the mod off. Restart a game or reopen an existing page to replace objects it already created. An Android package update or changed JAR requires approval again. On desktop, use Refresh after manually changing files in the displayed mods directory.

- **Gentle Pong** changes the horizontal speed of each serve from 5.2 to 3.0. Use local games for gameplay changes. Peers with different game rules can fall out of sync.
- **Quiet Arcade** silences newly generated music bars and leaves sound effects alone. An already buffered bar may finish playing.

## Trust and lifetime

An enabled mod runs inside Prism with its permissions and access to its data. Only enable code you trust. Disabling removes its callbacks and calls its cleanup method. Prism cannot undo arbitrary file changes or force third-party code to release references or stop its own threads. If an enabled mod prevents startup, uninstall the mod app or remove the JAR before reopening Prism.

## Registration

Android and VR use the exported registration activity in each sample's AndroidManifest.xml. Declare an intent filter with action `com.prism.launcher.action.MOD` and activity metadata named `com.prism.launcher.MOD_CLASS` containing the fully qualified entry class. Put it in the base APK and preserve its name when shrinking.

Desktop uses a self-contained JAR containing a Java XML properties document at `META-INF/prism-mod.xml`. Supply unique `id`, `name` and `class` entries. The optional icon key accepts games, silent or extension. See the two sample files. Discovery reads metadata without constructing the entry class.

## Callback API

Implement `java.util.function.BiFunction<String,Object,Object>` with a public no-argument constructor. The first argument is the event name and the second is its current value. Return null to keep the current value. Active mods run in ID order. Keep callbacks short and thread safe. A mod can also implement AutoCloseable. Prism calls close when unloading it.

| Event | Value and effect |
| --- | --- |
| enable | Android Application or desktop PlatformHost. Register any additional integrations here. |
| settings | Return a Set of exact PrismSettings preference keys to receive. No subscriptions by default. |
| setting.KEY | Replace a subscribed non-null setting with the same type. Stored preferences stay intact. The chat tool permission bypasses this hook. |
| activity.create, activity.resume | Android Activity notification. Avoid retaining destroyed activities. |
| page.android.TAG | The page View. Return a detached View to substitute it, or customize the supplied view. Includes mirrored pages. |
| page.desktop | Return an existing PageId name to reroute a page. Settings remains reachable. |
| game.android, game.desktop | Return another game ID supported on the platform when a game is opened. |
| game.open.ID | Android game container before game creation. |
| arcade.ID | Return an ArcadeGame with the same ID before reset. |
| game.pong.serveSpeed | Return a Double from 1 to 17. |
| game.music.ID, game.sound.NAME | Return a short array with the same length as the original audio. |
| disable | Mod ID. Unregister listeners and release resources. |

The hooks cover the listed boundaries. Arbitrary internal functions, native code, and separate service processes do not automatically emit callbacks. A new hook can be added at a feature boundary with PrismMods.change and a validator or PrismMods.notify for observation.
