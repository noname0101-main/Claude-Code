# noverd IPC (desktop app ↔ NOVER service)

The Windows app (and the Linux CLI) never touch the network configuration or
the API tokens themselves. Everything privileged happens in **noverd**, the
NOVER service (Windows service running as LocalSystem; systemd service as
root on Linux). The app is an unprivileged view that talks to it over a
local pipe.

## Transport

* Windows: named pipe `\\.\pipe\nover-daemon`. ACL: SYSTEM and
  Administrators full control; Interactive Users (`S-1-5-4`) read/write.
  Remote clients are rejected (`PIPE_REJECT_REMOTE_CLIENTS`).
* Linux: unix socket `/run/nover/daemon.sock`, mode 0660, group `nover`.

Messages are UTF-8 JSON objects, one per line (`\n`-terminated), at most
1 MiB. A connection may carry many requests; responses can arrive out of
order and carry the request's `id`.

```jsonc
// request
{"id": 7, "method": "connect", "params": {"server_id": "dk-cph-1"}}
// success
{"id": 7, "result": {}}
// failure
{"id": 7, "error": {"code": "no_subscription", "message": "Your account has no active subscription."}}
// event (only after "subscribe")
{"event": "state", "data": State}
```

Error codes are the API codes from [API.md](API.md) plus `not_logged_in`,
`busy` (another connect/disconnect is in progress), `unavailable` (the API
cannot be reached), `tunnel_failed`, `verification_failed`.

## Methods

| Method | Params | Result |
|---|---|---|
| `hello` | `{"client":"windows-app","version":"0.1.0"}` | `{"daemon_version","api_base","environment":"production"|"development"}` |
| `subscribe` | | `{}`; the connection then receives `state`, `servers`, `account` and `settings` events |
| `status` | | `State` |
| `register` | `{"email","password"}` | `Account` |
| `login` | `{"email","password"}` | `Account` (also registers this computer as a device if needed) |
| `logout` | | `{}` (disconnects first; deletes the device key and session) |
| `password_reset_request` | `{"email"}` | `{}` |
| `password_reset_confirm` | `{"email","code","new_password"}` | `{}` |
| `account` | | `Account` (refreshed from the API) |
| `servers` | `{"refresh":bool}` | `{"servers":[ServerView],"updated_at"}` |
| `favorite` | `{"server_id","favorite":bool}` | `{}` |
| `connect` | `{"server_id":"…"}` (empty = recommended) | `{}`; progress arrives as `state` events |
| `disconnect` | | `{}` |
| `settings_get` | | `Settings` |
| `settings_set` | any subset of `Settings` | `Settings` |
| `devices` | | `{"devices":[Device]}` (API objects) |
| `device_remove` | `{"id"}` | `{}` |

## Objects

```jsonc
State {
  "state": "disconnected"|"connecting"|"connected"|"reconnecting"|"disconnecting"|"error",
  "protected": bool,            // true only in "connected": handshake done AND the
                                // connection check through the tunnel passed
  "server": ServerView|null,    // the server connected / being connected to
  "since": "…"|null,            // when "connected" began (for the duration timer)
  "exit_ip": "…"|null,          // as reported by the connection check
  "tunnel_ipv4": "…"|null,
  "rx_bytes": 0, "tx_bytes": 0, // tunnel byte counters, sent at least every 2 s while
                                // connected; the apps derive the live speed from the
                                // difference between two state events
  "last_handshake": "…"|null,
  "kill_switch_active": bool,   // firewall currently blocks traffic outside the tunnel
  "split_apps": 0,              // programs/folders bypassing the tunnel in this
                                // connection (Windows split tunnelling; 0 = none)
  "error": {"code","message"}|null,
  "logged_in": bool,
  "environment": "production"|"development"
}
ServerView = API Server + {"latency_ms": int|null}   // measured by noverd while disconnected
Account    = API Account + {"device": Device|null}    // this computer's device
Settings {
  "auto_connect": bool,         // connect when the service starts (at boot)
  "kill_switch": bool,          // block traffic outside the tunnel while connected
                                // and after an unexpected drop, until "disconnect"
  "allow_lan": bool,            // keep local network reachable (printers, NAS)
  "dns": "nover"|"custom",
  "custom_dns": ["…"],          // used when dns = custom; still sent through the tunnel
  "last_server_id": "…"|null,
  "api_base": "https://…",      // read-only unless environment = development
  "split_apps": ["C:\\Games", "D:\\Tools\\fetch.exe"]
                                // Windows only: programs (full path to the .exe) and
                                // folders (every program inside, at any depth) whose
                                // TCP and UDP bypass the tunnel and the kill switch.
                                // At most 64. Paths in or above the Windows folder or
                                // NOVER's folder, whole drives and whole network
                                // shares are refused (error code "split_protected");
                                // other bad paths give "bad_request". Other systems
                                // refuse a non-empty list ("unsupported"). Takes
                                // effect at the next connect.
}
```

Settings that belong to the app alone (start with Windows, start minimised,
notifications, language) are stored by the app, not by noverd.

## State machine

```
disconnected --connect--> connecting --handshake+check ok--> connected
connecting --failure--> error            connected --tunnel lost--> reconnecting
reconnecting --handshake+check ok--> connected
reconnecting --gave up (2 min)--> error  any --disconnect--> disconnecting --> disconnected
```

With the kill switch on, traffic outside the tunnel stays blocked in
`connecting`, `reconnecting` and `error` (after a drop), and is released only
by `disconnect` or `logout`.
