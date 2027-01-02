# Battery Monitor Plus for Hubitat

A Hubitat Elevation app that watches battery levels on your devices and alerts you when they run low, through Hubitat notification devices and/or Twilio SMS.

**Current version:** 1.6.0 (2027-01-01)

## Features

- **Low and critical thresholds**: alerts the moment a device reports a low battery
- **Scheduled checks**: every 1–12 hours or daily at a set time, with optional polling (`refresh`) before each check
- **Recovery and offline notices**: tells you when a battery is replaced, and flags devices with no activity in N hours (checked hourly even when scheduled checks are off)
- **Alert Timing**
  - *When*: days of the week plus a From/Until window (overnight windows work, and count toward the day they open); hold or skip alerts outside it
  - *How often*: repeat every N minutes, hours or days while a device stays low
  - *How long*: stop after N alerts per device or after a set time
  - *How many*: overall cap per hour/day/week, for all messages or Twilio SMS only
- **Custom messages**: every message is editable, including single-device alerts, multi-device lists, reminders, recovered/offline lists, summaries, limit notices and the test label. Placeholders: `%device%`, `%level%`, `%threshold%`, `%hub%`, `%time%`, `%app%`, plus `%count%`, `%hours%`, `%ago%`, `%max%`, `%period%`, `%until%`, `%list%` where they apply. `\n` gives a line break. You can also add extra text to every alert or send a one-off message
- **Device Status list** on the main page: every device with battery level and bar, status (OK, Low, Critical, Offline), alert history and next reminder, last report and last activity; plus Refresh and Poll now buttons
- **Twilio SMS**: From number or Messaging Service SID, multiple recipients, long messages split automatically

## Installation

**With Hubitat Package Manager:** choose **Install > From a URL** and paste:
`https://raw.githubusercontent.com/rdrivas43/Hubitat-Battery-Monitor-Plus/main/packageManifest.json`

**By hand:**

1. In Hubitat, go to **Apps Code**, click **+ New App**, then **Import** and paste:
   ```
   https://raw.githubusercontent.com/rdrivas43/Hubitat-Battery-Monitor-Plus/main/Battery_Monitor_Plus.groovy
   ```
   (or paste the contents of `Battery_Monitor_Plus.groovy`), then **Save**.
2. Go to **Apps**, click **+ Add User App**, and choose **Battery Monitor Plus**.
3. Pick your devices, set thresholds and timing, add notification devices and/or Twilio details, and click **Done**.
4. Use **Send test notification** to confirm delivery.

To update later, open the app code and click **Import** again. The URL is saved in the code.

## Twilio notes

- Use a Twilio **API Key** (SID starting with `SK`, plus its secret) rather than your Auth Token: you can delete a key without affecting anything else. The Auth Token still works if you leave the API Key SID blank.
- The app checks whether each text was delivered. If one fails for good, your notification devices are told.
- Phone numbers must be in E.164 format, e.g. `+16175551234`.
- Trial accounts can only text numbers you've verified in Twilio.
- US numbers may need A2P 10DLC registration, or carriers may block messages.

## Polling note

Battery-powered Zigbee/Z-Wave sensors sleep and usually won't answer a refresh until they next wake up. Polling mainly helps locks and other always-listening or cloud-connected devices.

## Version history

| Version | Date | Changes |
|---|---|---|
| 1.6.0 | 2027-01-01 | Twilio API Key support; delivery check, with failures sent to your notification devices; phone numbers masked in logs and on the app page; tapping Done no longer cancels text retries; device names escaped; less work per battery report; Hubitat Package Manager support |
| 1.5.2 | 2026-12-27 | Failed texts are retried after 1 and 5 minutes when the problem is temporary; colors readable in the hub's dark mode (platform 2.5.3); app label written only when it changes; warning when the daily check has no time set, and offline checks still run in that case |
| 1.5.1 | 2026-12-21 | Fixes: 60-second check loop when a device sits just above the threshold; duplicate alerts from simultaneous reports; repeated limit notices; overnight windows with selected days; CRITICAL tag in summaries. Offline checks run without scheduled checks (new installs default to 48 hours), devices with no battery reading are listed, new settings warnings, plain punctuation in texts to save SMS segments |
| 1.5.0 | 2026-12-19 | Device Status list on the main page with status, alert history and next reminder; Refresh and Poll now buttons |
| 1.4.0 | 2026-12-19 | Every message customizable (lists, reminders, recovered/offline, summaries, limit notices, test label); `\n` line breaks |
| 1.3.2 | 2026-12-19 | Separate hub-name setting for Twilio texts (off by default) |
| 1.3.1 | 2026-12-19 | Fix "unexpected token: >" compile error on Hubitat |
| 1.3.0 | 2026-12-19 | Overall message cap per hour/day/week (all messages or SMS only), optional limit notice, catch-up when the limit frees up |
| 1.2.0 | 2026-12-19 | Custom message templates, extra text on every alert, one-off message button; test notification uses templates |
| 1.1.0 | 2026-12-19 | Alert Timing: window (days/hours, hold or skip), repeat interval, stop after N alerts or a set duration |
| 1.0.0 | 2026-12-19 | Initial release |
