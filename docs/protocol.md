# Xiaomi Robot Vacuum H50 Pro (`xiaomi.vacuum.ov42gl`): how to control it

Written on 2026-12-29 from public sources, then corrected with one real robot. Every claim carries its origin:

- **[spec]** Xiaomi's public MIoT spec of the model (`urn:miot-spec-v2:device:vacuum:0000A006:xiaomi-ov42gl:2`,
  reduced copy in `tools/model_ov42gl.json`).
- **[code: X]** read in a public project (table at the end). "their report" means the author says it was
  checked on real hardware; we could not verify that.
- **[verified]** seen by us on a real H50 Pro. Without this mark we have not checked it.
- **[guess]** our inference.

## Verdict

| What | Where it works | Origin |
|---|---|---|
| Reading state, battery, settings, supplies, rooms, plans and schedules | Home network (UDP, token) | [verified] |
| Finding the robot (a 6.1) | Home network or cloud | [verified] |
| Start, rooms, plans, base, settings and schedules | **Cloud**, with bare values as input | [verified] |
| Sign-in, token and device id | Cloud only | [verified] |
| Map | Cloud only: the robot uploads it | [verified] |

So reading stays at home, and orders and the map go through Xiaomi's servers.

## Sign-in by QR code

No password is typed. [code: PiotrMachowski tokens extractor, tomasloksa, paulocesarr]

1. `GET https://account.xiaomi.com/pass/serviceLogin?sid=xiaomiio&_json=true` with cookies `deviceId`
   (random), `sdkVersion`. JSON after `&&&START&&&`: `qs`, `callback`, `_sign`, `location` (holds `serviceParam`).
2. `GET https://account.xiaomi.com/longPolling/loginUrl` with those, `sid=xiaomiio`, `_qrsize=480`, `_dc`.
   Returns `qr` (picture URL), `loginUrl`, `lp` (long-poll URL), `timeout` (seconds).
   [code: tomasloksa] says that skipping step 1 gives a code that Mi Home rejects (error 70036).
3. The user scans the picture with Xiaomi Home and confirms.
4. `GET <lp>` (held open) returns `userId`, `ssecurity`, `passToken`, `cUserId`, `location`.
5. `GET <location>` sets the `serviceToken` cookie.

The `lp` URL gives the session to whoever polls it: it must never be logged.

**Regions** [code]: the account is global; devices live in one region. API host
`https://{de,us,sg,ru,tw,in,i2}.api.io.mi.com/app`, China `https://api.io.mi.com/app`. `find` asks
all of them.

**API calls** [code: paulocesarr, tomasloksa]: `POST`, every field RC4-encrypted (first 1024 bytes of
key stream dropped), key = `SHA256(ssecurity ‖ nonce)`, nonce = 8 random bytes + minutes since 1970,
two SHA-1 signatures (`rc4_hash__`, `signature`), answer RC4 + base64.

**Stored** (`private/session.json`): `userId`, `ssecurity`, `serviceToken`, `passToken`, our random
`deviceId`. No password.

**How long it lasts**: `serviceToken` expires; `passToken` renews it without a new code (step 1 with cookies
`userId` + `passToken`, then step 5) [code: tomasloksa]. **The lifetime of the `passToken` is not documented
in anything we read.** A password change or "sign out everywhere" probably kills it [guess].

## Token and device id

[code: tomasloksa, tokens extractor]
- `/home/device_list` `{"getVirtualModel":false,"getHuamiDevices":0}` → `did`, `model`, `localip`, `token`
  (32 hex characters), `uid` (owner), `isOnline`.
- Shared homes: `/v2/homeroom/gethome` `{"fg":true,"fetch_share":true,"fetch_share_dev":true,"limit":300,"app_ver":7}`,
  then `/v2/home/home_device_list` `{"home_id":…,"home_owner":…,"limit":200,"get_split_device":true,"support_smart_home":true}`.

## Local protocol (miio, UDP 54321)

[code: python-miio, paulocesarr; OpenMiHome/mihome-binary-protocol]

```
0  2131 | 2 length | 4 zero | 4 device id | 4 stamp | 16 MD5 | body
MD5  = md5(bytes 0..15 ‖ token ‖ body)
body = AES-128-CBC(PKCS#7), key = md5(token), iv = md5(key ‖ token)
hello = 21310020 + ff × 28   → reply: device id and stamp (send stamp + 1 next)
```

JSON inside (zero terminated):

```json
{"id":1,"method":"miIO.info","params":[]}
{"id":2,"method":"get_properties","params":[{"did":"2.2","siid":2,"piid":2}]}
{"id":3,"method":"set_properties","params":[{"did":"x","siid":2,"piid":9,"value":2}]}
{"id":4,"method":"action","params":{"did":"x","siid":2,"aiid":1,"in":[]}}
```

`did` in these is a free label. Replies: `result` with a `code` per item (0 = done). Ask in small batches.
The cloud takes the same bodies at `/miotspec/prop/get|set` and `/miotspec/action` [code: flecmen].
**A `code: 0` to an action proves nothing**: [code: flecmen] saw a sibling accept garbage and do nothing.
Check the state afterwards. No local push exists in what we read, so the app must poll [guess].

The probe uses only `hello`, `miIO.info` and `get_properties`.

## Controls of this model

Notation: `s.p` property, `a s.a` action, `in [n]` = takes property n of the same service.

### Run

| Function | Id | Values / format | Origin |
|---|---|---|---|
| State | 2.2 | 1 Idle, 2 Charging, 3 BreakCharging, 4 Sweeping, 5 Paused, 6 GoCharging, 7 GoWash, 8 Remote, 9 Charged, 10 BuildingMap, 11 Updating, 12 MultiTaskStationWorking, 13 MultiTaskRecharge, 14 StationWorking, 15 Error, 16 Sweeping+Mopping, 17 Mopping, 18 MappingPause, 19 GoChargeBreak, 20 WashBreak, 21 GoChargeBuildingMap, 22–24 station assisting | [spec] |
| Start | a 2.1 (also 2.4 vacuum only, 2.5 mop, 2.6 both, 2.50 vacuum then mop) | no input | [spec] |
| Pause / resume | a 2.7 / a 2.8 | | [spec] |
| Stop | a 2.2; a 2.51 stop-working | | [spec] |
| Dock | a 2.3 stop-and-gocharge, or a 3.1 start-charge | tomasloksa uses 3.1 | [spec] + [code] |
| Locate | a 6.1 | | [spec] |
| Spot | a 2.59 | may be inert on siblings | [spec], [code: flecmen] |
| Manual drive | a 2.28 enter, a 2.26 in [39], a 2.29 exit | 1 press up, 2 lift up, 3 press left, 4 lift left, 5 press right, 6 lift right | [spec] |
| Progress | 2.6 area, 2.7 time (s), 2.89 %, 2.40 current config (JSON) | 2.6 is hundredths of m² [verified on the robot] | [spec], [code: flecmen] |

### Settings

| Function | Id | Values | Origin |
|---|---|---|---|
| Mode | 2.4 | 1 vacuum, 2 mop, 3 both, 4 vacuum then mop | [spec] |
| Suction | 2.9 | 1 Silent, 2 Basic, 3 Strong, 4 Full | [spec] |
| Water | 2.10 (2.60 without tank: 0 daily, 1 deep) | 0 off, 1–3 | [spec] |
| Passes | 2.8 | 1–3 | [spec] |
| Path | 2.74 | 1 Quick, 2 Daily, 3 Careful | [spec]. a 2.47 get-vacuum-route (in/out 24): format unknown |
| Edge / mop swing | 2.55, 2.68 (1 every 7, 2 always), 2.79, 2.80, 2.91 | | [spec] |
| Carpets | 2.20 boost, 2.21 avoid, 2.73 (0 adapt, 1 avoid, 2 ignore, 3 cross), 2.76, 2.77, 2.78 | | [spec] |
| Resume after charge | 2.23 | bool | [spec] |
| Obstacles | 2.75 (0 fewer bumps, 1 coverage), 2.37, 2.45–2.52, 2.69, 2.83 | | [spec] |
| Do not disturb | 11.1 on, 11.2 period, 11.3 active now | 11.2 = `startH<<24 \| startM<<16 \| endH<<8 \| endM` (21:00–07:00 = 352323328) | [spec]; format [code: al-one, their report on this model] |
| Volume / sound | 4.2 (0–100), 4.1 | 4.2 is the voice; locate (a 6.1) always sounds loud (seen on 2026-12-29) | [spec] |
| Child lock | 5.1 (5.2 current) | bool | [spec] |
| Voice pack | 15.x, a 15.1 | | [spec] |

### Rooms, zones, maps

| Function | Id | Format | Origin |
|---|---|---|---|
| Room list | 2.16 | `{"rooms":[{"id":3,"name":"…"}]}` | [code: al-one, this model] |
| Clean rooms | a 2.16 in [15] | string of ids `"3,4"`; through the cloud `"in":["3,4"]`, the bare value (`{piid,value}` got no answer on 2026-12-29) | [code: al-one, tomasloksa] |
| Rename room | a 2.13 in [16] | `{"room_attrs":[{"id":3,"room_name":"…"}]}` | [code: al-one] |
| Per-room suction/water/order | 2.16 / a 2.13 probably | **unknown** for this model | [guess] |
| Split / merge | a 2.14 (in 24), a 2.15 (in 15) | **unknown** | [spec] |
| Clean zones | a 2.37 in [12] | `[{"blocks_region":[x1,y2,x1,y1,x2,y1,x2,y2],"blocks_attr":0}]` (mm; x1<x2, y1<y2), max 5 | [code: al-one, this model; flecmen, siblings] |
| No-go / no-mop | 2.13 | `{"forbidden_regions":[{"id":0,"fb_point":[8 ints],"fb_attr":0}]}`; 0 no entry, 1 no mop. The whole list is rewritten; max 10 with walls | [code: al-one, their report] |
| Virtual walls | 2.14 | `{"restricted_walls":[{"id":0,"wall_points":[x1,y1,x2,y2]}]}` | [code: al-one] |
| Map list | 10.5 | `{"index":…,"map_array":[{"map_id":1,"map_name":"","obj_name":"<uid>/<did>/2","temp":0,"is_current":true}]}` | [code: al-one, live snapshot] |
| Backups | 10.13 | `{"backup_map_arr":[{"map_id":-2,"backup_id":1,"obj_name":…}]}` | [code: al-one] |
| Build / manage map | a 2.17, 2.33–2.35; a 10.2 delete, 10.3 use, 10.4 save, 10.5 auto rooms, 10.6 name, 10.8 restore, 10.1 clear | 10.6 in: `{"map_id":1,"map_name":"…"}` | [spec], [code: al-one] |

The spec marks 2.13 and 2.14 writable and 2.12, 2.16 read-only; 2.15 and 2.24 have no access (action inputs only).

### Schedules (Order Clean)

Property 2.19, one JSON string [code: al-one, checked by its author against the Xiaomi Home app on this model]:

```json
{"id":[1785851231],"on":[1],"week":[170],"time":[2350],"clean_conf":[{"mode":1,"mop":1}]}
```

- `time` = hour × 256 + minute (2350 = 09:46).
- `week` bits: Sunday 64, Monday 32, Tuesday 16, Wednesday 8, Thursday 4, Friday 2, Saturday 1, plus 128
  whenever a day is set (meaning unconfirmed). 170 = Monday, Wednesday, Friday. No day = 0.
- `id` looks like the creation time. `clean_conf.mode` = the values of 2.4; `mop` unknown.
- Parallel arrays suggest several schedules, one index each [guess]. al-one handles one only.

**Orders** (input and output are always one value; a text is JSON without spaces) [verified on the robot, 2026-12-29, except where noted]:

| What | Action | Input |
|---|---|---|
| Read one | 20.5 | the id; answers `{"id":…,"mode":7,"on":1,"week":129,"time":2816,"cid":<plan id>}`, or `NULL` |
| Switch one | 20.6 | `{"id":…,"on":0}` as text, although the spec says uint32 |
| Add | 2.23 | the same object as "read one"; `id` = the time in seconds, chosen by us |
| Change | 2.24 | the same object; the robot moves it to the end of the lists |
| Delete | 2.25 | `[id,…]` |

- `mode` 7 = run the saved plan `cid`. The ordinary mode has `mop`, `fan`, `water`, `cp` (route) and `clean_count` instead [not tried].
- Xiaomi's app allows 10 schedules, and no two with the same days and time.
- A code 0 with `out ["0"]` also comes back when nothing was done: always read 2.19 again.
- Writing 2.19 is refused (-704030023).

### Saved plans

Property 2.42: `{"user_labels":[{"id":…,"name":"…","v":1,"source":0,"en":1,"mop":[1],"room_ids":[3,4],"user_cfg":[]}]}`.
Read it alone; it can come back empty for a moment, which does not mean that there are no plans.

| What | Action | Input |
|---|---|---|
| Read the steps | 20.2 | the id; answers `[["mode","mop","fan","water","clean_count","more","ai","clean_path","mode_data"],[3,1,2,2,1,1,0,1,[5,6]]]` [verified] |
| Run | 2.42 | the id, in property 43 [verified] |
| Add | 2.38 | `{"id":-1,"source":0,"name":"…","user_cfg":[step,…]}` as text; the robot gives it its own id [verified] |
| Change | 2.40 | the same with the real id [verified] |
| Delete | 2.39 | the id [verified] |

- A step to write: `{"mode":3,"mop":1,"fan_level":2,"water_level":2,"more":0,"clean_path":2,"clean_count":1,"room_ids":[3,4]}`.
  `mode` 1 = everywhere (no `room_ids`), 2 = zones (`parts`), 3 = rooms. The names are not those of the answer of 20.2.
- Limits in Xiaomi's app: 5 plans, 5 steps each, names of up to 21 bytes.

### Base station

| Function | Id | Origin |
|---|---|---|
| Empty dust | a 2.18; 2.32 auto, 2.33 frequency (1–3), 2.82 power (0 silent, 1 normal, 2 strong) | [spec] |
| Wash mop | a 2.19, stop 2.31, go back to wash 2.36; 2.28 on, 2.29 by (0 room, 1 area, 2 time), 2.81, 2.30 water (0 deep, 1 daily, 2 save), 2.84 temperature (0 cold, 1 warm, 2 hot, 3 smart), 2.41, 2.92 | [spec] |
| Dry | a 2.20, stop 2.32; 2.34 auto, 2.31 time (1=2 h, 2=3 h, 3=4 h), 2.88 %, 2.90 minutes left | [spec] |
| Self-clean, water | a 2.49, 2.63/2.64, 2.57/2.58 empty tanks; 2.35 auto water, 2.62 installed, 2.97 dirty tank full, 2.98 clean tank empty | [spec] |
| What it is doing | 2.18 `{"mode":1,"progress":69}`; 1 drying, 2 emptying dust, 3 washing | [code: al-one, their report] |
| Brush hair cutting | a 2.43/2.44, 2.63, 2.64 | [spec] |

Tried: empty the dust, wash and dry the mop, stop, and the state [verified].

### Consumables (all [spec]; this set also in [code: tomasloksa, this model])

| Part | Life % | Time left (h) | Reset |
|---|---|---|---|
| Main brush | 12.1 | 12.2 | a 12.1 |
| Side brush | 13.1 | 13.2 | a 13.1 |
| Filter | 14.1 | 14.2 | a 14.1 |
| Mop | 9.1 | 9.2 | a 9.1 |
| Detergent | 18.1 | 18.4 | a 18.1 |
| Dust bag | 19.1 | 19.2 | a 19.1 |

Resets cannot be undone: ask for confirmation in the app.

### Faults, history

- 2.3 code [spec, no list]. Known on this model [code: al-one, their report]: 0 none, 210002 wheels in the air,
  210005 path blocked, 210009 cannot reach dock, 210013 dust box missing, 210031 clean water empty,
  210032 dirty water full, 320004 wheel error.
- 2.66 live list `{"ts":…,"fault":[…]}`, `[0]` = none [code: flecmen, sibling]. 2.3 may keep the last code.
- Localised texts: cloud `/v2/message/v2/list` `{"did":…,"type":6,"timestamp":0,"limit":50}` [code: flecmen]. Not in the probe.
- History: 2.17 last clean, 2.85 total area, 2.86 count, 2.87 minutes [spec]. Per run: 10.3 clean-record,
  10.15 cloud-clean-record, a 20.1 get-history-obj, cloud `/user/get_user_device_data`. **Formats unknown.**

## Map

**Where**: not on the LAN. The robot uploads objects to Xiaomi's file storage, named `<owner uid>/<did>/<n>`;
their names are in 10.5 (`obj_name`, saved map) and 10.1 (live map: also `position` and `paths`; same name always, `index` changes) [verified on the robot]. [code: tomasloksa] uses `/0` and `/1`.

**Fetch**: cloud `/v2/home/get_interim_file_url_pro` or `/v2/home/get_interim_file_url` with
`{"obj_name":"<uid>/<did>/2"}` → short-lived signed URL → plain GET, no cookies. **The sources disagree**:
al-one says only `_pro` works for this model (the other answers "invalid config for fds"); tomasloksa says
it wants the plain one (error -6 with the other). The probe tries both.

**Format** [code: al-one (from Xiaomi's own app plugin), tomasloksa (says it decoded a real ov42gl blob)]:

```
file     = {"version":2,"data":"<base64>"}
modelKey = last 16 characters of the model          ("mi.vacuum.ov42gl")
iv       = "ABCDEF1234123412"
key      = md5( AES-128-CBC(modelKey ‖ did, key=modelKey, iv, PKCS#7) )
JSON     = zlib_inflate( AES-128-CBC-decrypt(base64(data), key, iv) )
```

No account secret is in the key.

**Content** [code: al-one, aronkahrs-us parser]: `map_id`, `width`, `height`, `resolution` (mm per cell),
`origin_x`, `origin_y` (mm), `map_data` (base64 + zlib, one byte per cell: 0 outside, 1–2 floor, 3–63 room
`grid_id`, above = wall), `map_room_info` (`grid_id`, `room_id`, `color`), `room_attrs` (names),
`have_pile`, `pile_x`, `pile_y`, `pile_yaw`, `position` {x,y,yaw}, `paths.points` (list, sometimes a JSON
string; a 0,0 point splits runs), `fb_regions`, `fb_walls`, `carpets`. World to cell: `(x - origin_x) / resolution`;
rows grow with y, so flip to draw.

## Sources and licences

Facts only were taken; the code in `tools/` is our own.

| Project | Commit | Licence | Used for |
|---|---|---|---|
| [al-one/hass-xiaomi-miot](https://github.com/al-one/hass-xiaomi-miot) | aab0a99 | Apache-2.0 | this model: map key, schedule, DND, zones, rooms, faults |
| [tomasloksa/xiaomi-vac](https://github.com/tomasloksa/xiaomi-vac) | 0533d32 | MIT | QR sign-in, map for this model, endpoints |
| [paulocesarr/xiaomi-local-vacuum](https://github.com/paulocesarr/xiaomi-local-vacuum) | 0702ca6 | MIT | request signing, miio |
| [PiotrMachowski/Xiaomi-cloud-tokens-extractor](https://github.com/PiotrMachowski/Xiaomi-cloud-tokens-extractor) | c4db715 | MIT | QR sign-in, device lists |
| [flecmen/ha-xiaomi-vacuum](https://github.com/flecmen/ha-xiaomi-vacuum) | 64ce1a5 | MIT | cloud calls, sibling behaviour |
| [aronkahrs-us/…vacuum-map-parser-xiaomi](https://github.com/aronkahrs-us/Python-package-vacuum-map-parser-xiaomi) | fbb7131 | Apache-2.0 | map JSON fields |
| [matteocelani/xiaomi-vacuum](https://github.com/matteocelani/xiaomi-vacuum), [Tasshack/dreame-vacuum](https://github.com/Tasshack/dreame-vacuum) | 8c292cb, fb5d375 | MIT | looked at; no map support for this model |
| [PiotrMachowski map extractor](https://github.com/PiotrMachowski/Home-Assistant-custom-components-Xiaomi-Cloud-Map-Extractor), [dreame parser](https://github.com/PiotrMachowski/Python-package-vacuum-map-parser-dreame) | 62285a7, 721ad72 | MIT, Apache-2.0 | looked at; other formats |
| [rytilahti/python-miio](https://github.com/rytilahti/python-miio) | 9a00e08 | **GPL-3.0** | protocol cross-check only, nothing copied |

`XiaoMi/ha_xiaomi_home` was not downloaded or used. Xiaomi's API used this way is unofficial: it may change
or be refused at any time, and their terms may not allow it.
