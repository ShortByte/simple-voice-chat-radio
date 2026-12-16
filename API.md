# Voice Chat Music Bot – API

Everything the web panel can do is also available to other programs:

- **[REST API](#rest-api)** – JSON over HTTP, for apps, scripts, Discord bots, home automation and so on, plus a live
  [event stream](#event-stream).
- **[Java API](#java-api-for-mods)** – for other Fabric mods running on the bot's client.

Both have owner rights.

## REST API

The REST API runs on the web panel's server, so the web panel has to be enabled (`webPanel: true`, then restart the
game). All endpoints are under `http://<bot-pc>:8095/api/v1` (`webPanelPort` sets the port).

### Authentication

Send the web panel password (`webPanelPassword`, shown with `/musicbot web` on the bot) as a bearer token:

```
Authorization: Bearer <password>
```

Wrong passwords are answered with `401` after a delay. Anyone with the password has owner rights, and the connection
is plain HTTP: use it in your home network only. If an app runs on another PC, set `webPanelBind` to `0.0.0.0`
(the default).

### Requests and responses

- `GET` endpoints read, `POST` endpoints act. `POST` bodies are JSON objects (`Content-Type: application/json`);
  endpoints without parameters accept an empty body.
- Every successful `POST` answers `{"ok": true, "state": {…}}` with the new [state](#state), plus extra fields
  listed below.
- Errors answer `{"error": "message", "reason": "…"}`. The message is meant for users. `reason` is present for
  errors of the bot itself:

| Status | `reason` | Meaning |
|---|---|---|
| `400` | `INVALID` | Missing or invalid parameter (the message says which) |
| `401` | | Wrong or missing password |
| `404` | `NOT_FOUND` | Nothing found for a search, or no queue/library entry at that position |
| `409` | `NOTHING_PLAYING` / `QUEUE_FULL` | Nothing is playing, or the queue is full |
| `502` | `FAILED` | yt-dlp or ffmpeg failed |
| `503` | `NOT_READY` | yt-dlp, ffmpeg and Deno are not installed yet (see `status` in the state) |

Queue and library positions start at 1, like in the chat commands. `duration` values are seconds, `-1` means
unknown (livestreams). Times (`time`, `addedAt`) are milliseconds since 1970 (Unix time).

### Example

```sh
TOKEN=your-web-panel-password
BOT=http://192.168.1.50:8095/api/v1

curl -H "Authorization: Bearer $TOKEN" $BOT/state
curl -H "Authorization: Bearer $TOKEN" -X POST $BOT/play -d '{"query": "never gonna give you up"}'
curl -H "Authorization: Bearer $TOKEN" -X POST $BOT/volume -d '{"volume": 40}'
curl -H "Authorization: Bearer $TOKEN" -X POST $BOT/skip
```

### Reading

| Endpoint | Returns |
|---|---|
| `GET /api/v1` | `{"name", "apiVersion": 1, "modVersion", "bot"}` – useful as connection test |
| `GET /api/v1/state` | The [state](#state) |
| `GET /api/v1/queue` | `{"current": track or null, "queue": [track, …]}` |
| `GET /api/v1/library` | `{"library": [entry, …]}`; `?search=words` returns only entries whose title contains all words |
| `GET /api/v1/log` | `{"log": [{"id", "time", "text"}, …]}` – the last 200 replies of the bot and commands from the panel and the API; `?since=<id>` returns only newer lines |
| `GET /api/v1/events` | The [event stream](#event-stream) |

#### State

```json
{
  "bot": "MusicBot",
  "ready": true,
  "status": "yt-dlp: mod folder | ffmpeg: mod folder | Deno: mod folder",
  "current": {
    "title": "Song title",
    "url": "https://www.youtube.com/watch?v=…",
    "duration": 213,
    "local": false,
    "requestedBy": "Steve",
    "position": 42
  },
  "position": 42,
  "paused": false,
  "volume": 60,
  "repeat": "OFF",
  "headBob": true,
  "headBobStrength": 12.0,
  "queue": [ { "title": "…", "url": "…", "duration": 180, "local": false, "requestedBy": "Alex" } ],
  "queueSize": 1,
  "queueDuration": 180,
  "time": 1765900000000
}
```

- `current` is `null` when nothing is playing. `position` keeps counting while playing; `time` is when the state was
  taken, so an app can update a progress bar by itself between requests.
- Tracks: `local` is `true` for local files and songs played from the library; their `url` is `null`.
- `repeat` is `OFF`, `ONE` or `ALL`.

A library entry looks like this:

```json
{ "position": 3, "title": "…", "url": "https://…", "duration": 200, "addedBy": "Steve", "addedAt": 1765900000000 }
```

### Playback

| Endpoint | Body | Notes |
|---|---|---|
| `POST /api/v1/play` | `{"query": "…", "mode": "queue", "playlist": false, "requestedBy": "MyApp"}` | See below |
| `POST /api/v1/skip` | `{"count": 1}` | Answer includes `"skipped": track`. `409` if nothing is playing |
| `POST /api/v1/stop` | | Stops and clears the queue |
| `POST /api/v1/pause` | | `409` if nothing is playing |
| `POST /api/v1/resume` | | `409` if nothing is playing |
| `POST /api/v1/seek` | `{"position": 90}` or `{"position": "1:30"}` | Seconds, `mm:ss` or `hh:mm:ss` |
| `POST /api/v1/volume` | `{"volume": 60}` | 0-200, saved in the config |
| `POST /api/v1/repeat` | `{"mode": "off"}` | `off`, `one` or `all` |
| `POST /api/v1/headbob` | `{"enabled": true, "strength": 12}` | Both optional; `strength` (1-45 degrees) also turns it on |

`play` searches or loads a link, like the `play` command:

- `query` (required): a URL (YouTube, SoundCloud, … – everything yt-dlp supports), search text (optionally with
  `yt:` or `sc:` in front) or an absolute file path on the bot's PC.
- `mode`: `queue` (default, end of the queue), `next` (up next) or `now` (replaces the current track).
- `playlist`: `true` loads the whole playlist for a link to a video inside a playlist (`watch?v=…&list=…`), like the
  `playlist` command.
- `requestedBy`: name shown as requester (default `API`, at most 32 characters).

The answer waits until the search is done (usually a few seconds) and contains:

```json
{
  "ok": true,
  "result": {
    "added": [ track, … ],
    "found": 25,
    "playlistTitle": "My playlist",
    "wasPlaying": true,
    "queueFull": false
  },
  "state": { … }
}
```

If loading takes longer than 2 minutes, the answer is `202` with `"pending": true`; the tracks are still added
when ready.

### Queue

| Endpoint | Body | Answer |
|---|---|---|
| `POST /api/v1/shuffle` | | |
| `POST /api/v1/queue/clear` | | `"removed": <count>` |
| `POST /api/v1/queue/remove` | `{"position": 2}` | `"removed": track` |
| `POST /api/v1/queue/move` | `{"from": 5, "to": 1}` | `"moved": track` |

### Library

| Endpoint | Body | Notes |
|---|---|---|
| `POST /api/v1/library/play` | `{"positions": [1, 4, 7]}`, `{"search": "words"}` or `{"all": true}` | Also `mode` and `requestedBy` like `play` |
| `POST /api/v1/library/download` | `{"query": "…", "wait": false}` | See below |
| `POST /api/v1/library/remove` | `{"position": 3}` | Deletes the entry and its file; `"removed": entry` |

`library/download` saves songs into the library, like the `download` command. Without `query` it saves the current
track. By default it answers right away with `"pending": true`; the `library` event and `GET /api/v1/library` show
the new entries. With `"wait": true` it answers when all downloads are done:
`{"saved": [entry, …], "alreadySaved": [entry, …], "errors": ["Title: reason", …]}`.

### Voice chat groups and commands

| Endpoint | Body | Notes |
|---|---|---|
| `POST /api/v1/group/join` | `{"name": "Music", "password": "secret"}` | `password` only for groups with a password |
| `POST /api/v1/group/leave` | | |
| `POST /api/v1/command` | `{"command": "queue"}` | Runs any [bot command](README.md#commands) with owner rights; the replies go to the log |

### Event stream

`GET /api/v1/events` keeps the connection open and sends
[Server-Sent Events](https://developer.mozilla.org/en-US/docs/Web/API/Server-sent_events) as things happen, so an
app does not have to poll. The first event is the current `state`.

| Event | Data |
|---|---|
| `state` | The [state](#state). Sent on every change of track, queue, pause, volume, repeat, seek and head bob (not every second for the position) |
| `trackStart` | track |
| `trackEnd` | `{"track": track, "reason": "FINISHED"}` – reason `FINISHED`, `SKIPPED`, `STOPPED` or `ERROR` |
| `library` | `{"library": [entry, …]}` |
| `log` | `{"id", "time", "text"}` |

A comment line (`: ping`) is sent every 15 seconds to keep the connection alive. Browsers cannot send the
`Authorization` header with `EventSource`, so this endpoint also accepts the password as `?token=<password>`:

```js
const events = new EventSource('http://192.168.1.50:8095/api/v1/events?token=' + encodeURIComponent(password));
events.addEventListener('state', e => render(JSON.parse(e.data)));
events.addEventListener('trackStart', e => console.log('Now playing', JSON.parse(e.data).title));
```

With curl: `curl -N -H "Authorization: Bearer $TOKEN" $BOT/events`

At most 16 streams can be open at once.

### Web apps on other addresses (CORS)

Apps on the same PC or in the network can call the API directly. A **web page** served from another address (e.g. a
dashboard on `http://localhost:3000`) is blocked by the browser unless its address is allowed: add it to
`webApiCorsOrigins` in the config, e.g. `["http://localhost:3000"]`. `["*"]` allows every page. The page still needs
the password.

## Java API (for mods)

Other client mods can control the bot directly. The API is in the package `de.musicbot.api`; everything outside of
it is internal and may change in any version.

### Dependency

The jars are on Modrinth's Maven repository. Use the version for your Minecraft version, e.g. `1.2.0+26.4`:

```groovy
repositories {
    exclusiveContent {
        forRepository { maven { url = 'https://api.modrinth.com/maven' } }
        filter { includeGroup 'maven.modrinth' }
    }
}

dependencies {
    // Minecraft 26.1 and newer; on 1.21.x use modCompileOnly
    compileOnly 'maven.modrinth:simple-voice-chat-radio-musicbot:1.2.0+26.4'
}
```

Add `"musicbot": "*"` to `suggests` (optional integration) or `depends` in your `fabric.mod.json`.

### Getting the API

Mods are initialized in no fixed order, so use the `musicbot` entrypoint. It is only called if the music bot is
installed, so the music bot can stay an optional dependency:

```json
"entrypoints": {
  "musicbot": ["com.example.MusicBotIntegration"]
}
```

```java
public class MusicBotIntegration implements MusicBotEntrypoint {
    @Override
    public void onMusicBotReady(MusicBotApi api) {
        api.addListener(new MusicBotListener() {
            @Override
            public void onTrackStart(TrackInfo track) {
                // called on the "musicbot-events" thread
                Minecraft.getInstance().execute(() -> showToast("Now playing: " + track.title()));
            }
        });
    }
}
```

Later, `MusicBot.api()` returns the same object (`MusicBot.find()` returns an `Optional`).

### Using it

```java
MusicBotApi api = MusicBot.api();

PlayerState state = api.state();
if (state.current() != null) {
    System.out.println(state.current().title() + " at " + state.positionSec() + "s");
}

api.play("https://www.youtube.com/watch?v=…", PlayMode.NEXT, false, "MyMod")
        .thenAccept(result -> System.out.println("Added " + result.added().size() + " tracks"))
        .exceptionally(error -> {
            // MusicBotException (in a CompletionException), e.g. "No results for …"
            System.out.println(error.getCause().getMessage());
            return null;
        });

api.setVolume(40);
api.setRepeat(RepeatMode.ALL);
api.skip(1);
api.playLibrary(List.of(1, 2, 3), PlayMode.QUEUE, "MyMod");
api.runCommand("shuffle");
```

All methods are thread-safe. Methods that load something (`play`, `download`) return a `CompletableFuture` that fails
with a `MusicBotException`; its `reason()` is one of the reasons in the [error table](#requests-and-responses).
See the Javadoc of `MusicBotApi` for every method.

| `MusicBotApi` | |
|---|---|
| `state()`, `library()`, `searchLibrary(text)`, `log(sinceId)` | Read the player, library and log |
| `botName()`, `isReady()`, `dependencyStatus()` | Bot account and tool status |
| `play(…)`, `playLibrary(…)`, `skip(n)`, `stop()`, `pause()`, `resume()`, `seek(sec)` | Playback |
| `setVolume(v)`, `setRepeat(mode)`, `setHeadBob(on)`, `setHeadBobStrength(deg)` | Settings |
| `shuffle()`, `clearQueue()`, `removeFromQueue(pos)`, `moveInQueue(from, to)` | Queue |
| `download(query, by)`, `removeFromLibrary(pos)` | Library |
| `joinGroup(name, password)`, `leaveGroup()` | Voice chat groups |
| `runCommand(command)` | Any bot command, replies go to the log |
| `addListener(l)`, `removeListener(l)` | Events: `onTrackStart`, `onTrackEnd`, `onStateChange`, `onLibraryChange`, `onLog` |

`MusicBotApi.API_VERSION` is raised when methods are added.
