# Realtime channel (WebSocket)

Issue #183, phase 1. The channel tells an open screen **what changed** (topic, id). It never carries the data: the screen reloads it through the
REST API ([api.yaml](api.yaml)), which decides what the user may see. Nothing depends on the channel: when it is off or broken, REST and polling
work as before, so **screens keep a slow polling as a fallback**.

## 1. Endpoint

```text
wss://<backend host>/ws/v1/realtime        local: ws://localhost:8080/ws/v1/realtime
```

Native WebSocket with JSON text messages; no STOMP, no SockJS. The browser's `Origin` must be one of `REALTIME_ALLOWED_ORIGINS` (otherwise 403).
404 = the channel is disabled (`REALTIME_ENABLED=false`, the default).

## 2. Authentication

The token goes into the first message, never into the URL.

```text
client → { "type": "AUTH", "accessToken": "<JWT>" }      within 5 s, before anything else
server → { "type": "READY", "heartbeatSeconds": 25 }
```

- Nothing is sent before `READY`.
- After refreshing its access token the client sends `AUTH` again on the same connection and gets `READY` again. Without it the connection is
  closed with 4401 when the old token expires.
- Permissions are read at every `AUTH`.
- Messages of the client: at most 8 KB. Once authenticated, unknown message types are ignored.

| Close code | Meaning | What the client does |
|---|---|---|
| 4401 | not authenticated, invalid or expired token, or the session was ended (locked account, password changed or reset) | refresh the token **only if it has expired**, then connect again; otherwise go to the login page |
| 4403 | the password has to be changed first | open the change password page; do not reconnect before |
| 4429 | too many connections (10 per user, 10 unauthenticated per address) | stay on polling; try again after minutes |
| 1001 / 1012 | server going away / restarting | reconnect with a back-off |
| anything else | network, client too slow | reconnect with a back-off |

The server pings every 25 s (browsers answer by themselves) and closes a connection that did not answer for two periods.

## 3. Change message

```json
{ "type": "CHANGED", "eventId": "6f0c…", "topic": "ORDER", "id": "0d3e…", "machineId": "91ab…", "at": "2026-12-22T14:30:05.123Z" }
```

| Field | |
|---|---|
| `topic` | see §4; ignore topics you do not know |
| `id` | what changed; **absent = reload everything of this topic** |
| `machineId` | only when the change belongs to one machine |
| `at` | when it changed (UTC) |

Never a status, amount, name, email, phone number or reason. Messages are sent after the commit, so a GET made on receipt shows the change.
Repeats of one change within 300 ms become one message. Order between messages is not guaranteed.

## 4. Topics

| `topic` | `id` | When | Who is told |
|---|---|---|---|
| `ORDER` | order | created, cancelled, expired, paid, dispensing, completed, failed, handed over, refunded | `ORDER_READ` and `WORK_ORDER_READ_ALL` (Staff is not told) |
| `PAYMENT` | payment | attempt created / ready / failed / expired, paid, refunded | `PAYMENT_READ` |
| `REFUND` | **order** | an order enters or leaves the refund list: failed dispense, late or duplicate payment, late success, hand-over, refund recorded | `REFUND_READ` |
| `ALERT` | alert | raised, details updated, acknowledged, resolved (by a person or the system) | `ALERT_READ` |
| `NOTIFICATION` | the notification when one was marked read; absent for new ones and "mark all read" | the user's own notifications changed | exactly those users |

Refund candidates that come from a customer report are not announced yet (CUSTOMER_REPORT, phase 2).

## 5. Duties of the client

1. After **every** `READY` reload what is on the screen: changes missed while disconnected are not sent again.
2. Reload through REST, once per topic at a time; do not build data from messages.
3. Reconnect with an exponential back-off and random jitter (for example 1 s, 2 s, 4 s … at most 60 s), one connection per tab.
4. Never log the `AUTH` message or put the token in a URL.

## 6. Configuration (backend)

| Variable | Default | |
|---|---|---|
| `REALTIME_ENABLED` | `false` | |
| `REALTIME_ALLOWED_ORIGINS` | empty | exact web origins, comma-separated; empty or `*` while enabled stops the backend at startup |

Caddy needs no change (`reverse_proxy` forwards WebSockets). One backend instance: connections are kept in memory.
