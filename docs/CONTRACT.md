# What Lifelog sends

Four routes, each the route of the app Lifelog replaces, so a server built
for those apps takes Lifelog unchanged. Every request goes to the paired
server's `url`, over HTTPS, with that module's token in the path. Examples of
each payload are written by the unit tests to `app/build/contract/`.

## Pairing code

`lifelog://pair?c=<base64url(JSON)>`, or the JSON itself:

```json
{"v": 1, "url": "https://server.example:8443", "tz": "Europe/Prague",
 "tokens": {"health": "…", "location": "…", "usage": "…", "photos": "…"},
 "location": {"tid": "XX", "topic": "owntracks/user/phone",
              "regions": [{"desc": "Home", "lat": 50.0, "lon": 14.4, "rad": 100, "tst": 0}]},
 "video_apps": ["com.google.android.youtube"]}
```

A module whose token is missing cannot be switched on. `tz` decides where a
day of phone use begins and ends.

## Health: `POST {url}/hc/{tokens.health}`

HC Webhook's JSON: `{"timestamp", "app_version", "timezone": "UTC", "sender": "lifelog", <kind>: [records]}`,
kinds `steps`, `distance`, `heart_rate`, `heart_rate_variability`,
`resting_heart_rate`, `respiratory_rate`, `sleep`, `exercise`,
`total_calories`, `active_calories`, `weight`, `oxygen_saturation`,
`skin_temperature`, `mindfulness`, each record with HC Webhook's field names
and a `metadata` object (`data_origin`, `recording_method`, `id`, `device`, …).
Sent every 12 hours by default, from Health Connect's change feed: every
record written or rewritten since the last accepted send, whatever moment it
describes, one request per page of the feed. A time window would miss what
the watch writes late (Health Connect filters a window by a record's start, and
a night's sleep is written hours after it began). On the first send, and
whenever the feed has to start again (the allowed kinds changed, or Health
Connect let it expire), the records are read by time instead: from three days
back on the first send, else from two days before the last good one, at most
one day per request. Deletions are not sent.

A night's sleep does not wait for that schedule (since 0.1.4). Health Connect
tells no app that a record arrived, so Lifelog looks at every unlock, and then
every 3 minutes for half an hour, in a second change feed that holds sleep
records only. A look is one local read. When a sleep record was written or
rewritten, the ordinary send above runs at once, so the payload is the same
one, only sooner.

Every health send says what started it (since 0.1.6), in the header
`X-Trigger`: `schedule` for the periodic send, `button` for "Send now", and
`sleep-look-N` when the Nth look after an unlock found the night (`1` is the
unlock's own look, each later one 3 minutes on). It is for the receiver's log
only; the payload does not change with it.

The receiver must treat a record
sent twice, or sent by HC Webhook as well, as one.

## Location: `POST {url}/owntracks/{tokens.location}`

One OwnTracks message per request (owntracks.org/booklet/tech/json):
`location` every 15 minutes (`lat`, `lon`, `acc`, `alt`, `vac`, `vel`, `cog`,
`batt`, `bs`, `conn`, `tst`, `tid`, `topic`, `m`, `inregions`), and
`transition` on entering or leaving a region. Queued on the phone until the
server answers 2xx. Header `X-Sender: lifelog` (since 0.1.2), so the receiver
can tell this app from the OwnTracks app on the same route; an older Lifelog
is told apart by the `qos` field, which the OwnTracks app always sends and
Lifelog never does.

### What the motion sensor adds (since 0.1.7)

With Android's "Physical activity" permission, three more things go to the
same route. Without it the module sends what it always did. A server must
keep a message type it does not know, as OwnTracks' own recorder does.

- **`motion`**: the phone's motion sensor said something began or ended.
  `{"_type": "motion", "tst", "tid", "topic": "<topic>/motion", "activity",
  "event": "enter" | "leave"}`, `activity` in OwnTracks' iPhone words:
  `stationary`, `walking`, `running`, `cycling`, `automotive`. A leave and
  the enter that follows usually carry the same second, so a server that
  drops repeats must count `activity` and `event` into what makes one.
  It is the phone's claim and no more: it cannot tell a tram from a car.
  Each change is sent once (since 0.1.8; 0.1.7 sent the newest one again and
  again, in a loop, which a server that drops repeats did not store).
- **Satellite readings**: `location` messages with `"m": 2` and
  `"source": "gps"` (OwnTracks' own marks for its frequent mode and for the
  satellite receiver; every other reading is `"m": 1`, `"source": "fused"`).
  A reading every 5 seconds for at most 5 minutes when a ride begins, and at
  most 6 readings when it is over. Both happen once a ride: a ride is asked
  about only after the phone was carried on foot or by bicycle since the last
  one, and its end when the phone is next carried so. A train standing in
  fifteen stations is one ride. The asking stops early when 90 seconds bring
  no reading (underground), or when a reading is faster than 72 km/h (a
  train, a motorway). They come from the phone's satellite receiver alone, and
  are sent together when the burst ends. Android 12 or newer.
- **`burst`**: what came of one asking. `{"_type": "burst", "tst": <when it
  began>, "why": "ride" | "stop", "fixes": <readings that came>, "first":
  <seconds until the first; absent when none came>, "end"}`. `fixes: 0` is
  the statement that matters: the phone was moving and there was no sky.

Every `location` also carries `motionactivities`, a one-item list with what
the sensor last said began, in the field OwnTracks fills on an iPhone; it is
absent while nothing is known. One ordinary reading is taken at each asking
as well, so that underground there is at least the network's idea of where
the phone is.

## Phone use: `POST {url}/activitywatch/{tokens.usage}`

Header `X-Sender: lifelog`. Newline-delimited day snapshots,
`{"day": "YYYY-MM-DD", "events": [...]}`, today and yesterday on every run and
any older changed day of the last 14 (the phone builds the last week).
Events:

| `src` | fields |
|---|---|
| `app` | `ts`, `dur` (seconds), `app` (label), `package` |
| `unlock` | `ts` |
| `web` | `ts`, `dur`, `site` (host only), `title`, `browser` (package), `video` (YouTube id, if any) |
| `media` | `ts`, `dur`, `package`, `title`, `artist`, `state` |
| `call` | `ts` (local, with offset), `dur`, `dir`, `who` |
| `sms` | `ts` (local, with offset), `dir`, `who`, `party` (`person`/`service`), `len`, `text` (a person's only) |

A day is sent whole and the server is expected to file it as a delta, and to
keep each sender's days apart (by `X-Sender`), so that Lifelog and the
ActivityWatch script it replaces can push side by side without one's view of a
day undoing the other's.

## Photos: `POST {url}/photos/{tokens.photos}`

The original image (EXIF intact) as the body, `X-Filename` and `X-Modified`
(milliseconds) as headers. New camera photos only, on an unmetered network.
The answer names the server's copy: `{"stored", "duplicate", "file": "lifelog/<name>"}`.

## Photo deletions: `POST {url}/photos/{tokens.photos}/deleted`

`{"files": ["lifelog/<name>", …]}`, the `file` names the server gave, for the
photos that have left the phone's camera folder (deleted, in the trash, or
moved out), so the server does not keep a photo the phone no longer has. The
answer is `{"deleted": n, "missing": m}`; both mean done. A photo taken back
out of the trash is sent again as a new one.
