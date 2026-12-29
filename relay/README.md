# Bloody Vacuum relay

Runs on a home computer (Linux). The phones talk to it over HTTPS; it reads the robot on the local
network and sends orders through Xiaomi's cloud. To install it, follow [the guide](../docs/setup.md).

## Build

Blood 0.0.26 with the NDK's clang (the system clang miscompiles some loops). Needs `socat`,
`openssl`, `setpriv`, `curl` and, for the QR, `qrencode`.

    tools/build_relay.sh          # out/relay

## Demo mode (for developing the app)

Invented robot, rooms and map; nothing leaves the machine. Every action is enabled.

    out/relay demo                              # HTTPS on 0.0.0.0:8788, data in .cache/demo
    out/relay pair --demo --host <address>      # QR with the one-time code; another terminal

`--host` is the address the phone uses (`10.0.2.2` from the Android emulator). `--print-link`
prints the `bloodyvacuum://pair?...` link instead of the QR. `--port` changes the port (both
commands), `--local-port` the internal plain port (8789), `--plain` runs without TLS on 127.0.0.1.

    curl -k https://127.0.0.1:8788/v1/pair -d '{"code":"<code>","name":"me"}'
    curl -k https://127.0.0.1:8788/v1/state -H 'Authorization: Bearer <secret>'

## Real robot

[The guide](../docs/setup.md) has every step. In short: `tools/probe.py login` and `find` write the session and the
robot to `private/`, `relay serve` runs, and `relay pair --host ADDRESS` pairs a phone.

Only `locate` is offered until `private/enabled.json` lists more actions (restart after changing it).

Room sets of the relay's own, besides the plans saved in the robot, go in `private/plans.json`:

    [{"id": 1, "name": "After dinner", "rooms": [10, 11], "suction": 3}]

`times`, `suction`, `water` and `mode` are optional.

## API

`POST /v1/pair`, `GET /v1/health`, and with `Authorization: Bearer <secret>`: `GET /v1/state?after=N&wait=S` (long
poll), `GET /v1/map` (with `ETag`), `GET /v1/news?after=N` and `POST /v1/do`.


- Every answer closes the connection. Errors are `{"error": "<code>"}` with 400, 401, 404, 405,
  408, 413, 429, 431 or 503.
- Pairing body: `{"code","name"}`; name of 1 to 40 characters. Pairing again with a name replaces
  that phone. The secret is 64 hex characters, used as is after `Bearer `.
- `mode`, `suction`, `water`, `times`, `volume` are the robot's numbers; `dnd` and the flags in
  `settings` are booleans. `settings`: `path` (1-3), `child_lock`, `carpet_boost`,
  `resume_after_charge`, `auto_dust`, `auto_dry`, `mop_wash`. `set` takes any of these names.
- `station.task`: `none|drying|emptying|washing`; `clean`: `ok|empty`; `dirty`: `ok|full`; either
  may be null. `supplies[].id`: `main_brush, side_brush, filter, mop, detergent, dust_bag`.
- `schedules[]`: `days` 1 = Monday to 7 = Sunday; `plan` is the saved plan it runs, or null.
- **`schedule_on` is `{id, action, schedule, on}`**: `id` is already the order's uuid.
- `/v1/do`: `id` is a 36-character uuid. Reasons: `not_enabled, busy, robot_unknown,
  nothing_running, id_reused, cannot_record, interrupted, still_running, timeout, connection_lost,
  unreadable_answer, cloud_unreachable, session_expired, session_not_saved, robot_timeout,
  robot_code_N, cloud_code_N, http_N`. The answer can take up to about 30 s: use a 60 s timeout.
- `/v1/map`: all positions (`rooms[].x/y`, `dock`, `robot`, `path`) are **millimetres** in the
  robot's frame; column = `(x - originX) / resolution`, row likewise, row 0 first in `cells` and at
  the bottom of the drawing. `cells`: 0 nothing, 255 wall, 254 floor outside any room, else the
  room id. `dock`, `robot` and `path` may be null. 503 `no_map` when there is none yet.

## Saved plans and schedules in the state
- `plans[]`: `{"id":1785860001,"name":"Quick visit","rooms":[3,4],"own":false,"steps":[STEP,…]}`
  - `rooms` = every room of the plan, `[]` = the whole home. `steps` is `null` when not read yet, or when the plan
    has something this app cannot show (drawn zones): then it can be run and deleted, not edited.
  - `own:true` = a room set from the relay's own plans.json: can only be run.
- STEP = `{"rooms":[3,4],"mode":3,"suction":3,"water":1,"times":1,"path":2,"dust":true,"wash":true}`
  - `rooms` `[]` = the whole home. mode 1 vacuum, 2 mop, 3 both, 4 vacuum then mop. suction 1-4. water 0-3. times 1-3.
    path 1-3. dust = empty the dust after. wash = wash the mop after. Order of `rooms` = cleaning order.
- `schedules[]`: `plan` = the id of the saved plan it runs, or null (an ordinary cleaning: it can be switched and
  deleted, not edited).

## Orders for plans and schedules

Each needs its name in `can`:

- `plan_save` `{"plan":0,"name":"…","steps":[STEP,…]}`: 0 = new, else the id to change. name 1-21 bytes of UTF-8, no control
  characters; 1-5 steps; every key of STEP is required.
- `plan_delete` `{"plan":id}`
- `schedule_save` `{"schedule":0,"plan":id,"days":[1,3],"hour":9,"minute":30,"repeat":true,"on":true}`: 0 = new. days 1 Monday … 7
  Sunday, 1-7 of them, no repeats.
- `schedule_delete` `{"schedule":id}`

While the robot is busy (`activity` cleaning, paused, returning or station, or charging with a cleaning half done, or `station.task` emptying, washing or drying), `start`,
`clean_rooms`, `run_plan`, `empty_dust`, `wash_mop` and `dry_mop` are refused with `robot_busy`: one thing at a time.

Refused with `reason`: `too_many` (5 plans, 10 schedules), `same_time` (another schedule has the same days and time),
`plan_in_use` (a schedule runs that plan), `not_enabled`, `busy`. Unknown id or room: 400.

## News

`GET /v1/news?after=N` answers `{"last","busy","news":[{"id","kind","at","value","minutes","name"}]}` with what happened
after the id `N`. `busy` is whether the robot is working. Kinds: `error` (`value` = the robot's code), `water_empty`,
`water_full`, `dust_bag`, `finished` (`value` = m², `minutes`) and `scheduled` (`value` = the plan, `name`). The last 30 are
kept in memory. With nobody looking, the relay reads the robot every 60 s, or every 15 s while it works.

## The TLS front

`socat` terminates TLS and forwards to the relay on 127.0.0.1: long polls pass, at most 32
connections, a silent handshake is cut after 8 s, an idle connection after 40 s, anything older
than 120 s is killed by the relay, and it dies with the relay. It has **no limit per address**: a
hostile device on the home network can fill the 32 places and keep the phones out while it keeps
reconnecting. That is acceptable on a home LAN only; do not expose the port to the internet. If it
is not enough, use nginx or HAProxy (per-address limits and a real handshake timeout).

## What is a guess

Marked `GUESS` in the code: mostly the meaning of some of the cloud's error codes.

## Tests

    tools/build_relay.sh && python3 tests/run.py

Every test class runs at once: `tests/test_relay_formats.py` compares the Blood formats with the
Python reference (through `out/reltool`, `relay/tool.blood`), `test_relay_e2e.py` runs the relay
against `tools/fake_robot.py` and `tests/fake_cloud.py`, `test_relay_security.py` covers what must
not get in, out or stuck, and `test_probe.py` is the Python tool's own.

Measured on a home server with a real robot: about 10 MB of memory in all, `socat` included.

## Firewall

Keep a firewall that drops what was not asked for (`ufw default deny incoming` is enough) and open only TCP 8788 to the
home network. The relay hears the robot's answers on a UDP port that changes at every start: forged packets are
discarded, but without a firewall a device in the house could keep one core busy by flooding it.

`GET /v1/health` needs no key and says only that the relay is alive: point your monitor at it.
