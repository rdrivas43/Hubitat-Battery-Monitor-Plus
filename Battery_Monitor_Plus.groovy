/**
 *  Battery Monitor Plus
 *
 *  Monitors battery levels on selected Hubitat devices and sends notifications when
 *  they drop below a threshold. Supports:
 *    - Real-time alerts when a device reports a low battery
 *    - Scheduled checks (every N hours or daily at a set time)
 *    - Optional polling (refresh) of devices before a scheduled check
 *    - Re-alert interval, critical threshold, recovery notices
 *    - Stale / offline device detection
 *    - Alert window (days/hours), repeat frequency and duration, message caps
 *    - Custom message templates
 *    - Hubitat notification devices AND Twilio SMS
 *
 *  Namespace: rdrcode
 *  Repo:      https://github.com/rdrivas43/Hubitat-Battery-Monitor-Plus
 *
 *  ----------------------------------------------------------------------------
 *  Version history
 *  ----------------------------------------------------------------------------
 *  1.6.0  2027-01-01  Twilio API Key support; phone numbers masked in logs and on the app page; checks
 *                     whether texts were delivered and tells your notification devices when one fails;
 *                     tapping Done no longer cancels waiting text retries; device names are escaped
 *                     in the status list; battery reports no longer recount every device.
 *  1.5.2  2026-12-27  Failed texts are retried after 1 and 5 minutes when the problem is temporary (hub
 *                     2.5.3 no longer retries web requests itself); app label only written when it
 *                     changes; colors readable in the hub's dark mode; warning when the daily check
 *                     has no time set, and offline checks still run in that case.
 *  1.5.1  2026-12-21  Fixes: no more 60-second check loop when a device sits just above the
 *                     threshold; single-threaded so simultaneous reports can't clash; limit
 *                     notice sent once per period and only when an alert is held; offline
 *                     checks run even with scheduled checks off; overnight windows with
 *                     selected days; CRITICAL tag in summaries; devices with no reading are
 *                     listed; settings warnings; plain punctuation in texts to save segments.
 *  1.5.0  2026-12-19  Device Status list on the main page (battery bar, status, offline flag,
 *                     alert history and next reminder), Refresh and Poll now buttons.
 *  1.4.0  2026-12-19  Every message is now customizable (lists, reminders, recovered/offline,
 *                     summaries, limit notices, test label); \\n for line breaks.
 *  1.3.2  2026-12-19  Separate hub-name setting for Twilio texts (off by default).
 *  1.3.1  2026-12-19  Fix "unexpected token: >" compile error on Hubitat (cast precedence).
 *  1.3.0  2026-12-19  Overall message cap per hour/day/week (all messages or SMS only),
 *                     optional "limit reached" notice, catch-up when the limit frees up.
 *  1.2.0  2026-12-19  Custom message templates with placeholders, extra text on every
 *                     alert, one-off message button; test notification uses templates.
 *  1.1.0  2026-12-19  Alert Timing: alert window (days + hours, hold or skip), repeat
 *                     every N minutes/hours/days, stop after N alerts or a set duration.
 *  1.0.0  2026-12-19  Initial release: real-time + scheduled checks, optional polling,
 *                     critical threshold, recovery and stale-device notices, Twilio SMS.
 */

import groovy.transform.Field

@Field static final String  APP_VERSION = "1.6.0"
@Field static final String  APP_DATE    = "2027-01-01"
@Field static final Integer RECOVERY_MARGIN = 5          // % above threshold before a device counts as recovered
@Field static final List    SMS_RETRY = [60, 300]        // seconds before each retry of a failed text
@Field static final List    DELIVERY_CHECKS = [60, 300]  // seconds before each look-up of a text's delivery status
@Field static final Integer SMS_CHUNK = 1500             // Twilio Body max is 1600 chars
@Field static final String  DEFAULT_NAME = "Battery Monitor Plus"
@Field static final Map T_DEFAULTS = [
    listHeader     : "Low batteries (%count%):",
    listLine       : "• %device%: %level%",
    reminder       : "Reminder — ",
    recoveredHeader: "Recovered:",
    recoveredLine  : "• %device%: %level%",
    staleHeader    : "No activity in %hours%h (%count%):",
    staleLine      : "• %device% (last %ago%)",
    allOk          : "All %count% devices are above %threshold%.",
    noReading      : "No battery reading (%count%): %list%",
    limit          : "Message limit reached (%max% per %period%). Further alerts are paused until %until%.",
    smsLimit       : "SMS limit reached (%max% per %period%). Texts paused until %until%; app notifications continue.",
    testPrefix     : "TEST — "
]

definition(
    name: "Battery Monitor Plus",
    namespace: "rdrcode",
    author: "rdrcode",
    description: "Monitor device batteries, poll on a schedule, and alert via Hubitat notifications or Twilio SMS.",
    category: "Convenience",
    iconUrl: "",
    iconX2Url: "",
    singleInstance: false,
    singleThreaded: true,          // battery reports often arrive together; run them one at a time
    importUrl: "https://raw.githubusercontent.com/rdrivas43/Hubitat-Battery-Monitor-Plus/main/Battery_Monitor_Plus.groovy"
)

preferences {
    page(name: "mainPage")
    page(name: "statusPage")
}

/* ============================== PAGES ============================== */

def mainPage() {
    dynamicPage(name: "mainPage", title: "", install: true, uninstall: true) {

        section("<h2>${DEFAULT_NAME}</h2><small>Version ${APP_VERSION} (${APP_DATE})</small>") {
            input "appName", "text", title: "Name this app", defaultValue: DEFAULT_NAME, required: false, submitOnChange: true
        }

        if (batteryDevices) {
            section("<b>Device Status</b>", hideable: true, hidden: (showStatusOnMain == false)) {
                paragraph buildStatusTable()
                input "btnRefreshList", "button", title: "Refresh list", width: 4
                input "btnPollNow", "button", title: "Poll devices now", width: 4
                if (state.lastPoll) paragraph "<small>Last poll sent: ${fmtDate(new Date(state.lastPoll as Long))} — " +
                                              "click Refresh list after a few seconds to see new values.</small>"
                input "showStatusOnMain", "bool", title: "Keep this list expanded when the app opens", defaultValue: true, submitOnChange: true
            }
        }

        section("<b>Devices & Thresholds</b>") {
            input "batteryDevices", "capability.battery", title: "Battery devices to monitor",
                  multiple: true, required: true, submitOnChange: true
            input "threshold", "number", title: "Low battery threshold (%)",
                  range: "1..100", defaultValue: 25, required: true, submitOnChange: true
            input "criticalThreshold", "number", title: "Critical threshold (%) — alerts again immediately when crossed (optional)",
                  range: "0..100", required: false, submitOnChange: true
            if (criticalThreshold != null && (criticalThreshold as Integer) >= lowThreshold()) {
                paragraph warnHtml("The critical threshold should be lower than the low battery threshold.")
            }
            input "notifyRecovery", "bool", title: "Notify when a device recovers (battery replaced)", defaultValue: true
            input "staleHours", "number", title: "Flag devices with no activity in N hours (0 = off)",
                  range: "0..2160", defaultValue: 48, required: false
            paragraph "<small>Recommended: some sensors stop reporting without ever showing a low battery.</small>"
            if (batteryDevices) {
                href "statusPage", title: "Open device status in its own page",
                     description: "${batteryDevices.size()} devices monitored"
            }
        }

        section("<b>Alert Timing</b>") {
            paragraph "<b>When</b> — alerts are only sent inside this window (leave blank for any time)"
            input "alertDays", "enum", title: "Days",
                  options: ["Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday"],
                  multiple: true, required: false
            input "alertStart", "time", title: "From", required: false, width: 6
            input "alertEnd", "time", title: "Until", required: false, width: 6
            if ((alertStart && !alertEnd) || (!alertStart && alertEnd)) {
                paragraph "<span style='color:#e0483a'>Set both From and Until, or neither.</span>"
            }
            input "outsideWindow", "enum", title: "Alerts that come up outside the window",
                  options: [["hold": "Hold them and send when the window opens"],
                            ["drop": "Skip them; alert at the next check inside the window"]],
                  defaultValue: "hold", required: true, submitOnChange: true
            String skipWarn = skippedAlertWarning()
            if (skipWarn) paragraph warnHtml(skipWarn)
            if (criticalThreshold != null) {
                input "criticalBypass", "bool", title: "Critical alerts ignore the window and mode limits", defaultValue: true
            }

            paragraph "<b>How often</b> — repeat reminders while a device stays low"
            input "realertEvery", "number", title: "Repeat every (0 = alert once until it recovers)",
                  range: "0..10080", defaultValue: 24, required: false, width: 6, submitOnChange: true
            input "realertUnit", "enum", title: "Unit",
                  options: [["minutes": "Minutes"], ["hours": "Hours"], ["days": "Days"]],
                  defaultValue: "hours", required: true, width: 6, submitOnChange: true

            if ((((realertEvery ?: 0) as Integer) > 0)) {
                paragraph "<b>For how long</b> — when to stop repeating (the device stays flagged until it recovers)"
                input "maxAlerts", "number", title: "Stop after this many alerts per device (0 = no limit)",
                      range: "0..1000", defaultValue: 0, required: false
                input "stopAfterValue", "number", title: "…or stop after this long since the first alert (0 = no limit)",
                      range: "0..1000", defaultValue: 0, required: false, width: 6
                input "stopAfterUnit", "enum", title: "Unit",
                      options: [["hours": "Hours"], ["days": "Days"]],
                      defaultValue: "days", required: true, width: 6
                input "finalNotice", "bool", title: "Label the last reminder as final", defaultValue: true
            }
            paragraph "<b>How many</b> — cap the total number of messages, across all devices"
            input "maxMessages", "number", title: "Maximum messages (0 = no limit)",
                  range: "0..1000", defaultValue: 0, required: false, width: 6, submitOnChange: true
            input "maxMessagesPeriod", "enum", title: "Per",
                  options: [["hour": "Hour"], ["day": "Day (24h)"], ["week": "Week"]],
                  defaultValue: "day", required: true, width: 6
            if ((((maxMessages ?: 0) as Integer) > 0)) {
                input "limitScope", "enum", title: "Limit applies to",
                      options: [["all": "All messages (alerts wait until the limit frees up)"],
                                ["sms": "Twilio SMS only (Hubitat notifications keep going)"]],
                      defaultValue: "all", required: true
                input "limitNotice", "bool", title: "Send one notice when the limit is reached", defaultValue: true
                paragraph "<small>A message that lists several devices counts as one. Test and one-off messages don't count" +
                          "${criticalThreshold != null ? '; critical alerts ignore the limit when they ignore the window' : ''}.</small>"
            }
            paragraph "<small><i>${describeTiming()}</i></small>"
        }

        section("<b>Schedule & Polling</b>") {
            input "realtimeAlerts", "bool", title: "Alert immediately when a device reports a low battery", defaultValue: true
            input "checkMode", "enum", title: "Scheduled check",
                  options: [["off": "Off (real-time only)"], ["interval": "Every N hours"], ["daily": "Daily at a set time"]],
                  defaultValue: "daily", required: true, submitOnChange: true
            if (checkMode == "interval") {
                input "intervalHours", "enum", title: "Check every",
                      options: [["1": "1 hour"], ["2": "2 hours"], ["3": "3 hours"], ["4": "4 hours"],
                                ["6": "6 hours"], ["8": "8 hours"], ["12": "12 hours"]],
                      defaultValue: "6", required: true
            }
            if ((checkMode ?: "daily") == "daily") {
                input "checkTime", "time", title: "Time of day", required: true, submitOnChange: true
                if (!checkTime) paragraph warnHtml("Set a time of day, or the daily check won't run.")
            }
            if (checkMode && checkMode != "off") {
                input "refreshBeforeCheck", "bool", title: "Poll devices (send refresh) before each scheduled check",
                      defaultValue: false, submitOnChange: true
                if (refreshBeforeCheck) {
                    input "refreshWait", "number", title: "Seconds to wait for devices to respond",
                          range: "5..300", defaultValue: 30
                    paragraph "<small>Note: battery-powered sleepy devices (most Zigbee/Z-Wave sensors) usually won't answer " +
                              "a refresh until they next wake up. Polling mainly helps mains-powered or always-listening devices " +
                              "such as locks and some cloud-integrated devices.</small>"
                }
                input "sendSummary", "bool", title: "Send a summary even when nothing is low", defaultValue: false
            }
        }

        section("<b>Notifications</b>") {
            input "notifyDevices", "capability.notification", title: "Hubitat notification devices (Hubitat app, Pushover, etc.)",
                  multiple: true, required: false, submitOnChange: true
            if (!notifyDevices && !useTwilio) {
                paragraph warnHtml("Nowhere to send alerts yet. Choose a notification device here or turn on Twilio SMS below.")
            }
            input "includeHubName", "bool", title: "Prefix Hubitat notifications with the hub name (${location?.name})", defaultValue: true
            input "includeHubNameSms", "bool", title: "Prefix Twilio text messages with the hub name", defaultValue: false
            input "restrictModes", "mode", title: "Only send notifications in these modes (blank = all)", multiple: true, required: false
        }

        section("<b>Custom Messages</b>") {
            input "lowTemplate", "text", title: "Low battery message",
                  defaultValue: "Low battery: %device% is at %level%", required: false
            if (criticalThreshold != null) {
                input "criticalTemplate", "text", title: "Critical battery message",
                      defaultValue: "CRITICAL battery: %device% is at %level%", required: false
            }
            input "recoveryTemplate", "text", title: "Recovered message",
                  defaultValue: "Battery OK: %device% is now at %level%", required: false
            input "customFooter", "textarea", title: "Extra text added to every alert (optional)",
                  description: "e.g. Spare batteries are in the hall closet", required: false, rows: 2
            paragraph "<small>Placeholders: <code>%device%</code> device name · <code>%level%</code> battery level (e.g. 18%) · " +
                      "<code>%threshold%</code> your threshold · <code>%hub%</code> hub name · <code>%time%</code> current time · " +
                      "<code>%app%</code> app name. Use <code>\\n</code> for a line break. Clear a box to go back to the default.</small>"
            input "showMoreTemplates", "bool", title: "Customize all other messages (lists, reminders, summaries, notices)",
                  defaultValue: false, submitOnChange: true
            if (showMoreTemplates) {
                paragraph "<b>When several devices are in one message</b>"
                input "listHeaderTemplate", "text", title: "List heading", defaultValue: T_DEFAULTS.listHeader, required: false
                input "listLineTemplate", "text", title: "Each device line", defaultValue: T_DEFAULTS.listLine, required: false
                input "reminderTemplate", "text", title: "Reminder prefix (added in front of repeat reminders)",
                      defaultValue: T_DEFAULTS.reminder, required: false
                paragraph "<b>Recovered and offline devices</b>"
                input "recoveredHeaderTemplate", "text", title: "Recovered heading", defaultValue: T_DEFAULTS.recoveredHeader, required: false
                input "recoveredLineTemplate", "text", title: "Recovered device line", defaultValue: T_DEFAULTS.recoveredLine, required: false
                input "staleHeaderTemplate", "text", title: "Offline heading", defaultValue: T_DEFAULTS.staleHeader, required: false
                input "staleLineTemplate", "text", title: "Offline device line", defaultValue: T_DEFAULTS.staleLine, required: false
                paragraph "<b>Summaries and notices</b>"
                input "allOkTemplate", "text", title: "Summary when nothing is low", defaultValue: T_DEFAULTS.allOk, required: false
                input "noReadingTemplate", "text", title: "Devices with no battery reading (reports and summaries)",
                      defaultValue: T_DEFAULTS.noReading, required: false
                input "limitTemplate", "text", title: "Message limit reached notice", defaultValue: T_DEFAULTS.limit, required: false
                input "smsLimitTemplate", "text", title: "SMS limit reached notice (texts only)", defaultValue: T_DEFAULTS.smsLimit, required: false
                input "testPrefixTemplate", "text", title: "Test notification label", defaultValue: T_DEFAULTS.testPrefix, required: false
                paragraph "<small>Extra placeholders here: <code>%count%</code> number of devices · <code>%hours%</code> offline hours setting · " +
                          "<code>%ago%</code> time since last activity · <code>%list%</code> device names · <code>%max%</code> message limit · <code>%period%</code> hour/day/week · " +
                          "<code>%until%</code> when alerts resume. Critical/final-reminder tags are added after each device line.</small>"
            }
            input "customMessage", "text", title: "One-off message to send now", required: false
            input "btnSendCustom", "button", title: "Send this message"
        }

        section("<b>Twilio SMS</b>") {
            input "useTwilio", "bool", title: "Send SMS via Twilio", defaultValue: false, submitOnChange: true
            if (useTwilio) {
                input "twilioSid", "text", title: "Account SID (starts with AC)", required: true
                input "twilioKeySid", "text", title: "API Key SID (starts with SK). Recommended; leave blank to use the Auth Token", required: false
                input "twilioToken", "password", title: "API Key Secret (or Auth Token if there's no API Key)", required: true
                input "twilioFrom", "text", title: "From number in E.164 format (e.g. +16175551234)", required: false
                input "twilioMsgSvc", "text", title: "…or Messaging Service SID (starts with MG) — used instead of From if set", required: false
                input "twilioTo", "text", title: "Send to (E.164, comma-separated for multiple)", required: true
                String warn = twilioConfigWarning()
                if (warn) paragraph "<span style='color:#e0483a'>${esc(warn)}</span>"
            }
        }

        section("<b>Actions</b>") {
            input "btnTest", "button", title: "Send test notification"
            input "btnCheckNow", "button", title: "Run battery check now"
            if (state.lastCheck) paragraph "<small>Last check: ${fmtDate(new Date(state.lastCheck as Long))}</small>"
            if (state.lastTwilioResult) paragraph "<small>Last Twilio result: ${esc(state.lastTwilioResult)}</small>"
        }

        section("<b>Logging</b>") {
            input "logEnable", "bool", title: "Enable debug logging (auto-off after 30 min)", defaultValue: false
            input "infoEnable", "bool", title: "Log notifications as info", defaultValue: true
        }
    }
}

def statusPage() {
    dynamicPage(name: "statusPage", title: "Battery Status") {
        section {
            paragraph buildStatusTable()
        }
    }
}

/* ============================== LIFECYCLE ============================== */

def installed() {
    logDebug "Installed"
    initialize()
}

def updated() {
    logDebug "Updated"
    unsubscribe()
    // Only the timers set up again below. Text retries and delivery checks must survive tapping Done.
    ["scheduledCheck", "offlineCheck", "windowOpened", "repeatCheck", "quotaReset", "evaluateAll", "logsOff"].each { unschedule(it) }
    initialize()
}

def uninstalled() {
    unschedule()
}

def initialize() {
    if (state.alerted == null) state.alerted = [:]
    if (state.critical == null) state.critical = [:]
    if (state.stale == null) state.stale = [:]
    if (state.alertCount == null) state.alertCount = [:]
    if (state.firstAlert == null) state.firstAlert = [:]
    if (state.pendingRecovered == null) state.pendingRecovered = []
    if (state.version != APP_VERSION) {
        log.info "${DEFAULT_NAME} ${state.version ? "updated ${state.version} → " : 'installed '}${APP_VERSION}"
        state.version = APP_VERSION
        state.remove("limitNotified")      // replaced by limitNoticeAt / smsLimitNoticeAt in 1.5.1
        state.remove("smsLimitNotified")
    }
    migrateSettings()
    pruneState()
    state.lowNow = [:]                     // thresholds may have changed
    if (state.lastTwilioResult) state.lastTwilioResult = maskNumbers(state.lastTwilioResult as String)   // saved unmasked before 1.6.0

    if (realtimeAlerts != false && batteryDevices) {
        subscribe(batteryDevices, "battery", batteryHandler)
    }
    if (restrictModes) subscribe(location, "mode", modeHandler)

    // Fire when the alert window opens so held alerts / repeats resume
    if (alertStart && alertEnd) {
        schedule(alertStart, "windowOpened")
    } else if (alertDays) {
        schedule("0 0 0 * * ?", "windowOpened")
    }

    switch (checkMode) {
        case "interval":
            Integer h = (intervalHours ?: "6") as Integer
            Integer m = new Random().nextInt(60)          // spread load off the top of the hour
            String cron = (h == 1) ? "0 ${m} * * * ?" : "0 ${m} 0/${h} * * ?"
            schedule(cron, "scheduledCheck")
            logDebug "Scheduled check: ${cron}"
            break
        case "daily":
            if (checkTime) {
                schedule(checkTime, "scheduledCheck")
                logDebug "Scheduled daily check at ${checkTime}"
                break
            }
            log.warn "The daily check has no time set, so it won't run. Open the app and choose a time."
            // falls through: still look for silent devices
        default:
            logDebug "Scheduled checks off"
            // Nothing else would notice a silent device, so look once an hour
            if (((staleHours ?: 0) as Integer) > 0) schedule("0 ${new Random().nextInt(60)} * * * ?", "offlineCheck")
    }

    if (logEnable) runIn(1800, "logsOff")
    scheduleNextRepeat()
    updateAppLabel()
}

// Carry over the old "re-alert every N hours" setting from the first version
private void migrateSettings() {
    if (settings.realertEvery == null && settings.realertHours != null) {
        app.updateSetting("realertEvery", [value: settings.realertHours.toString(), type: "number"])
        app.updateSetting("realertUnit", [value: "hours", type: "enum"])
        app.removeSetting("realertHours")
    }
}

/* ============================== EVENT HANDLING ============================== */

def batteryHandler(evt) {
    def dev = evt.getDevice()
    Integer level = toLevel(evt.value)
    if (level == null) return
    String id = dev.id.toString()
    logDebug "${dev.displayName} battery event: ${level}%"

    if (level <= lowThreshold()) {
        boolean crit = isCritical(level)
        if (dueForAlert(id, level)) {
            if (canAlertNow(crit)) {
                notify(renderAlert(crit ? "critical" : "low", dev.displayName, level) + alertSuffix(id, level, false))
                markAlerted(id, level)
            } else {
                logDebug "Held alert for ${dev.displayName} (outside alert window/mode, or message limit reached)"
                noteHeldByLimit()
            }
        }
        scheduleNextRepeat()                // even when not due: re-arms after the level dipped back down
    } else if (isRecovered(id, level)) {
        clearAlerted(id)
        if (notifyRecovery != false) {
            if (canAlertNow(false)) notify(renderAlert("recovery", dev.displayName, level))
            else {
                if (keepHeldRecovery()) addPendingRecovery(tpl("recoveredLineTemplate", "recoveredLine", dev.displayName, level))
                noteHeldByLimit()
            }
        }
        scheduleNextRepeat()
    }
    // Recount for the app label only when this device went low or came back
    boolean low = level <= lowThreshold()
    if (state.lowNow?.get(id) != low) {
        setMapKey("lowNow", id, low)
        updateAppLabel()
    }
}

def modeHandler(evt) {
    if (outsideWindow != "drop" && canAlertNow(false)) evaluateAll([catchup: true])
    else scheduleNextRepeat()
}

def windowOpened() {
    // canAlertNow is false on e.g. a day not in the selected days
    if (outsideWindow != "drop" && canAlertNow(false)) evaluateAll([catchup: true])
    else scheduleNextRepeat()
}

// Hourly, only when scheduled checks are off and offline detection is on
def offlineCheck() {
    evaluateAll([catchup: true])
}

def repeatCheck() {
    evaluateAll([repeat: true])
}

def appButtonHandler(String btn) {
    switch (btn) {
        case "btnTest":
            // Sample alert built from your low-battery template, plus your extra text
            def sample = batteryDevices ? batteryDevices.min { toLevel(it.currentValue("battery")) ?: 999 } : null
            String sName = sample?.displayName ?: "Test Device"
            Integer sLevel = sample ? (toLevel(sample.currentValue("battery")) ?: 15) : 15
            notify(tpl("testPrefixTemplate", "testPrefix") + renderAlert("low", sName, sLevel), true, true)
            break
        case "btnRefreshList":
            break                                   // the button press reloads the page with current values
        case "btnPollNow":
            pollDevices()
            state.lastPoll = now()
            break
        case "btnSendCustom":
            if (customMessage?.trim()) {
                notify(renderTemplate(customMessage.trim(), null, null), false, true)
                app.removeSetting("customMessage")
            } else {
                log.warn "Custom message is empty — type a message first"
            }
            break
        case "btnCheckNow":
            runCheck(true)
            break
    }
}

/* ============================== SCHEDULED CHECK ============================== */

def scheduledCheck() {
    runCheck(false)
}

private void runCheck(boolean manual) {
    if (refreshBeforeCheck && checkMode != "off") {
        pollDevices()
        Integer wait = (refreshWait ?: 30) as Integer
        runIn(wait, "evaluateAll", [data: [manual: manual]])
    } else {
        evaluateAll([manual: manual])
    }
}

def pollDevices() {
    Integer count = 0
    batteryDevices?.each { d ->
        if (d.hasCommand("refresh")) {
            try {
                d.refresh()
                count++
                pauseExecution(250)                   // be gentle on the mesh
            } catch (e) {
                log.warn "Refresh failed for ${d.displayName}: ${e.message}"
            }
        }
    }
    logDebug "Sent refresh to ${count} device(s)"
}

def evaluateAll(data = null) {
    boolean manual = (data?.manual) ? true : false
    boolean quiet  = (data?.catchup || data?.repeat) ? true : false   // no "all OK" summaries
    boolean okNormal = manual || canAlertNow(false)
    boolean okCrit   = manual || canAlertNow(true)
    state.lastCheck = now()

    List lowAll = []        // every device currently low
    List lowDue = []        // low devices that are due for an alert (and allowed now)
    List<String> recovered = []
    List staleNew = []
    List staleAll = []
    List<String> noReading = []
    boolean held = false    // something is waiting to be sent

    batteryDevices?.each { d ->
        String id = d.id.toString()
        Integer lvl = toLevel(d.currentValue("battery"))

        if (lvl != null) {
            if (lvl <= lowThreshold()) {
                boolean crit = isCritical(lvl)
                Map item = [name: d.displayName, level: lvl, suffix: crit ? " (CRITICAL)" : ""]
                lowAll << item
                if (dueForAlert(id, lvl)) {
                    if (crit ? okCrit : okNormal) {
                        item.suffix = alertSuffix(id, lvl, true)
                        lowDue << item
                        markAlerted(id, lvl)
                    } else {
                        held = true
                    }
                }
            } else if (isRecovered(id, lvl)) {
                clearAlerted(id)
                if (notifyRecovery != false) {
                    String line = tpl("recoveredLineTemplate", "recoveredLine", d.displayName, lvl)
                    if (okNormal) recovered << line
                    else {
                        if (keepHeldRecovery()) addPendingRecovery(line)
                        held = true
                    }
                }
            }
        } else {
            noReading << d.displayName.toString()
        }

        Integer sh = (staleHours ?: 0) as Integer
        if (sh > 0) {
            Date last = lastSeen(d)
            boolean isStale = (last == null) || ((now() - last.time) > sh * 3600000L)
            if (isStale) {
                String ago = last ? "${((now() - last.time) / 3600000L) as Long}h ago" : "never"
                staleAll << [name: d.displayName, ago: ago]
                if (!state.stale?.get(id)) {
                    if (okNormal) {
                        staleNew << [name: d.displayName, ago: ago]
                        setMapKey("stale", id, now())
                    } else {
                        held = true
                    }
                }
            } else if (state.stale?.get(id)) {
                removeMapKey("stale", id)
            }
        }
    }

    // Deliver recoveries that were held while outside the window
    if (okNormal && state.pendingRecovered) {
        recovered = (state.pendingRecovered as List<String>) + recovered
        state.pendingRecovered = []
    }

    lowAll.sort { it.level }
    lowDue.sort { it.level }

    List<String> lines = []
    if (manual || (sendSummary && !quiet && okNormal)) {
        // Full report
        if (lowAll) {
            lines << tpl("listHeaderTemplate", "listHeader", null, null, [count: lowAll.size()])
            lowAll.each { lines << tpl("listLineTemplate", "listLine", it.name, it.level) + it.suffix }
        } else {
            Integer readable = (batteryDevices?.size() ?: 0) - noReading.size()
            if (readable > 0 || !noReading) lines << tpl("allOkTemplate", "allOk", null, null, [count: readable])
        }
        if (noReading) {
            lines << tpl("noReadingTemplate", "noReading", null, null, [count: noReading.size(), list: noReading.join(", ")])
        }
        if (staleAll) {
            lines << tpl("staleHeaderTemplate", "staleHeader", null, null, [count: staleAll.size(), hours: staleHours])
            staleAll.each { lines << tpl("staleLineTemplate", "staleLine", it.name, null, [ago: it.ago]) }
        }
    } else {
        // Only what's new / due
        if (lowDue.size() == 1) {
            def one = lowDue[0]
            lines << (data?.repeat ? tpl("reminderTemplate", "reminder") : "") +
                     renderAlert(isCritical(one.level) ? "critical" : "low", one.name, one.level) +
                     (one.suffix?.replace("CRITICAL, ", "")?.replace(" (CRITICAL)", "") ?: "")
        } else if (lowDue) {
            lines << (data?.repeat ? tpl("reminderTemplate", "reminder") : "") +
                     tpl("listHeaderTemplate", "listHeader", null, null, [count: lowDue.size()])
            lowDue.each { lines << tpl("listLineTemplate", "listLine", it.name, it.level) + it.suffix }
        }
        if (staleNew) {
            lines << tpl("staleHeaderTemplate", "staleHeader", null, null, [count: staleNew.size(), hours: staleHours])
            staleNew.each { lines << tpl("staleLineTemplate", "staleLine", it.name, null, [ago: it.ago]) }
        }
    }
    if (recovered) {
        lines << tpl("recoveredHeaderTemplate", "recoveredHeader", null, null, [count: recovered.size()])
        lines.addAll(recovered)
    }

    if (lines) notify(lines.join("\n"))
    else logDebug "Check complete — nothing to report"
    if (held) noteHeldByLimit()

    scheduleNextRepeat()
    updateAppLabel(lowAll.size())
}

/* ============================== ALERT STATE ============================== */

private boolean dueForAlert(String id, Integer level) {
    Long last = state.alerted?.get(id) as Long
    if (!last) return true
    if (isCritical(level) && !state.critical?.get(id)) return true   // newly critical always alerts
    if (repeatsExhausted(id)) return false
    Long iv = repeatIntervalMs()
    return iv > 0 && (now() - last) >= iv
}

private boolean repeatsExhausted(String id) {
    Integer max = (maxAlerts ?: 0) as Integer
    Integer cnt = (state.alertCount?.get(id) ?: 0) as Integer
    if (max > 0 && cnt >= max) return true
    Long dur = stopAfterMs()
    Long first = state.firstAlert?.get(id) as Long
    return dur > 0 && first && (now() - first) >= dur
}

// Text appended to an alert line: critical flag and/or "final reminder"
private String alertSuffix(String id, Integer level, boolean listStyle) {
    List<String> tags = []
    if (listStyle && isCritical(level)) tags << "CRITICAL"
    Integer max = (maxAlerts ?: 0) as Integer
    Integer cnt = (state.alertCount?.get(id) ?: 0) as Integer
    if (finalNotice != false && repeatIntervalMs() > 0 && max > 0 && cnt + 1 >= max) tags << "final reminder"
    return tags ? " (${tags.join(', ')})" : ""
}

private void markAlerted(String id, Integer level) {
    setMapKey("alerted", id, now())
    if (!state.firstAlert?.get(id)) setMapKey("firstAlert", id, now())
    setMapKey("alertCount", id, ((state.alertCount?.get(id) ?: 0) as Integer) + 1)
    if (isCritical(level)) setMapKey("critical", id, true)
}

private void clearAlerted(String id) {
    ["alerted", "critical", "alertCount", "firstAlert"].each { removeMapKey(it, id) }
}

private boolean isRecovered(String id, Integer level) {
    return state.alerted?.containsKey(id) && level >= Math.min(100, lowThreshold() + RECOVERY_MARGIN)
}

private boolean isCritical(Integer level) {
    return criticalThreshold != null && level <= (criticalThreshold as Integer) && level <= lowThreshold()
}

private Integer lowThreshold() {
    return (threshold ?: 25) as Integer
}

private void addPendingRecovery(String line) {
    List<String> l = (state.pendingRecovered ?: []) as List<String>
    if (!l.contains(line)) l << line
    state.pendingRecovered = l.takeRight(25)
}

/* ============================== TIMING ============================== */

private Long repeatIntervalMs() {
    Integer n = (realertEvery ?: 0) as Integer
    if (n <= 0) return 0L
    switch (realertUnit ?: "hours") {
        case "minutes": return n * 60000L
        case "days":    return n * 86400000L
        default:        return n * 3600000L
    }
}

private Long stopAfterMs() {
    Integer n = (stopAfterValue ?: 0) as Integer
    if (n <= 0) return 0L
    return (stopAfterUnit == "hours") ? n * 3600000L : n * 86400000L
}

// Is a notification allowed right now? A pure check: it never sends or schedules anything.
private boolean canAlertNow(boolean critical) {
    if (critical && criticalThreshold != null && criticalBypass != false) return true
    return inWindowAndMode() && limitAllows()
}

private boolean inWindowAndMode() {
    if (restrictModes && !(location.mode in restrictModes)) return false
    return inAlertWindow()
}

private boolean limitAllows() {
    return limitScope == "sms" || quotaAvailable("sentLog")
}

// "Skip" only applies to the window and modes; messages held by the limit are always kept
private boolean keepHeldRecovery() {
    return outsideWindow != "drop" || inWindowAndMode()
}

/* ============================== MESSAGE LIMIT ============================== */

private Long limitPeriodMs() {
    switch (maxMessagesPeriod ?: "day") {
        case "hour": return 3600000L
        case "week": return 7 * 86400000L
        default:     return 86400000L
    }
}

private List<Long> recentSends(String key) {
    Long win = limitPeriodMs()
    return ((state[key] ?: []) as List).collect { it as Long }.findAll { now() - it < win }
}

private boolean quotaAvailable(String key) {
    Integer max = (maxMessages ?: 0) as Integer
    if (max <= 0) return true
    return recentSends(key).size() < max
}

private void recordSend(String key) {
    if (((maxMessages ?: 0) as Integer) <= 0) return
    List<Long> l = recentSends(key)
    l << now()
    state[key] = l
}

// Seconds until enough counted messages age out of the window to allow another one
private Integer secondsUntilQuotaFrees(String key) {
    List<Long> l = recentSends(key).sort()
    Integer max = (maxMessages ?: 0) as Integer
    if (!l || max <= 0) return 60
    Long freeAt = l[Math.max(0, l.size() - max)] + limitPeriodMs()
    return Math.max(60, (((freeAt - now()) / 1000L) as Integer) + 2)    // +2 so we never wake up early
}

// Resume automatically once the message limit frees up
private void armQuotaReset() {
    if (inWindowAndMode() && !limitAllows()) runIn(secondsUntilQuotaFrees("sentLog"), "quotaReset")
}

// Call when an alert is being held: if the message limit is the reason, resume later and
// tell the user, at most once per limit period.
private void noteHeldByLimit() {
    if (!inWindowAndMode() || limitAllows()) return
    armQuotaReset()
    if (!limitNoticeDue("limitNoticeAt")) return
    String until = fmtShort(now() + secondsUntilQuotaFrees("sentLog") * 1000L)
    log.warn "Message limit reached (${maxMessages} per ${maxMessagesPeriod ?: 'day'}); alerts paused until ${until}"
    if (limitNotice != false) {
        notify(tpl("limitTemplate", "limit", null, null, [max: maxMessages, period: maxMessagesPeriod ?: "day", until: until]), false, true)
    }
}

// True once per limit period for the given notice; records that it was used
private boolean limitNoticeDue(String key) {
    Long last = state[key] as Long
    if (last && (now() - last) < limitPeriodMs()) return false
    state[key] = now()
    return true
}

def quotaReset() {
    if (canAlertNow(false)) evaluateAll([catchup: true])     // send anything that was waiting
    else scheduleNextRepeat()
}

private boolean inAlertWindow() {
    TimeZone tz = location.timeZone ?: TimeZone.getDefault()
    Date n = new Date()
    Date dayRef = n
    boolean inHours = true
    if (alertStart && alertEnd) {
        Integer cur = minutesOfDay(n, tz)
        Integer s = minutesOfDay(toDateTime(alertStart), tz)
        Integer e = minutesOfDay(toDateTime(alertEnd), tz)
        if (s < e) {
            inHours = cur >= s && cur < e
        } else if (s > e) {                                  // overnight window
            inHours = cur >= s || cur < e
            if (cur < e) dayRef = new Date(n.time - 86400000L)   // early hours belong to the day it opened
        }
    }
    return inHours && (!alertDays || (dayRef.format("EEEE", tz) in alertDays))
}

// Explains when the "skip" option could mean an alert is never sent
private String skippedAlertWarning() {
    if (outsideWindow != "drop") return null
    boolean hasHours = alertStart && alertEnd
    if (!hasHours && !alertDays) return null
    if (checkMode == "off" && ((staleHours ?: 0) as Integer) <= 0) {
        return "Scheduled checks are off, so alerts skipped outside the window may never be sent. Turn on a scheduled check or choose Hold."
    }
    if (checkMode == "daily" && checkTime && hasHours) {
        TimeZone tz = location.timeZone ?: TimeZone.getDefault()
        Integer c = minutesOfDay(toDateTime(checkTime), tz)
        Integer s = minutesOfDay(toDateTime(alertStart), tz)
        Integer e = minutesOfDay(toDateTime(alertEnd), tz)
        boolean inside = (s == e) || (s < e ? (c >= s && c < e) : (c >= s || c < e))
        if (!inside) return "The daily check runs outside the alert window, so skipped alerts may never be sent. Move the check inside the window or choose Hold."
    }
    return null
}

private Integer minutesOfDay(Date d, TimeZone tz) {
    return d.format("H", tz).toInteger() * 60 + d.format("m", tz).toInteger()
}

// Schedule the next repeat reminder for whichever low device is due soonest
private void scheduleNextRepeat() {
    armQuotaReset()
    Long iv = repeatIntervalMs()
    if (!iv) { unschedule("repeatCheck"); return }
    boolean normalOk = canAlertNow(false)
    boolean critOk = canAlertNow(true)
    Long next = null
    batteryDevices?.each { d ->
        String sid = d.id.toString()
        Long last = state.alerted?.get(sid) as Long
        if (!last || repeatsExhausted(sid)) return
        // Only devices that are low right now. One hovering between the threshold and the
        // recovery level has nothing to send, and would otherwise be "due" every minute.
        Integer lvl = toLevel(d.currentValue("battery"))
        if (lvl == null || lvl > lowThreshold()) return
        // Outside the window only critical devices (with bypass) keep repeating;
        // the rest resume when the window opens.
        if (!(isCritical(lvl) ? critOk : normalOk)) return
        Long due = last + iv
        if (next == null || due < next) next = due
    }
    if (next == null) { unschedule("repeatCheck"); return }
    Integer secs = Math.max(60, (((next - now()) / 1000L) as Integer) + 1)
    runIn(secs, "repeatCheck")
    logDebug "Next repeat check in ${secs}s"
}

private String describeTiming() {
    TimeZone tz = location.timeZone ?: TimeZone.getDefault()
    List<String> parts = []
    String days = alertDays ? (alertDays.size() == 7 ? "every day" : alertDays.collect { it.take(3) }.join(", ")) : "every day"
    String hours = (alertStart && alertEnd) ?
        "${toDateTime(alertStart).format('h:mm a', tz)}–${toDateTime(alertEnd).format('h:mm a', tz)}" : "any time"
    parts << "Alerts go out ${days}, ${hours}"
    if (alertDays || (alertStart && alertEnd)) {
        parts << (outsideWindow == "drop" ? "outside that they're skipped" : "outside that they're held until the window opens")
    }
    Integer n = (realertEvery ?: 0) as Integer
    if (n > 0) {
        String r = "repeats every ${n} ${realertUnit ?: 'hours'} while low"
        List<String> stops = []
        if ((((maxAlerts ?: 0) as Integer) > 0)) stops << "up to ${maxAlerts} alerts"
        if ((((stopAfterValue ?: 0) as Integer) > 0)) stops << "for ${stopAfterValue} ${stopAfterUnit ?: 'days'}"
        parts << (stops ? "${r}, ${stops.join(' or ')}" : "${r}, until it recovers")
    } else {
        parts << "one alert per device until it recovers"
    }
    Integer cap = (maxMessages ?: 0) as Integer
    if (cap > 0) {
        parts << "no more than ${cap} message${cap == 1 ? '' : 's'} per ${maxMessagesPeriod ?: 'day'}" +
                 (limitScope == "sms" ? " by SMS" : "")
    }
    return parts.join("; ") + "."
}

// Reassign maps so Hubitat reliably persists nested changes
private void setMapKey(String name, String key, value) {
    Map m = (state[name] ?: [:]) as Map
    m[key] = value
    state[name] = m
}

private void removeMapKey(String name, String key) {
    Map m = (state[name] ?: [:]) as Map
    m.remove(key)
    state[name] = m
}

private void pruneState() {
    Set ids = (batteryDevices ?: []).collect { it.id.toString() } as Set
    ["alerted", "critical", "stale", "alertCount", "firstAlert"].each { n ->
        Map m = (state[n] ?: [:]) as Map
        state[n] = m.findAll { k, v -> ids.contains(k.toString()) }
    }
}

/* ============================== NOTIFICATIONS ============================== */

// Builds a single-device message from the matching template
private String renderAlert(String kind, String deviceName, Integer level) {
    String tmpl
    switch (kind) {
        case "critical": tmpl = criticalTemplate ?: "CRITICAL battery: %device% is at %level%"; break
        case "recovery": tmpl = recoveryTemplate ?: "Battery OK: %device% is now at %level%"; break
        default:         tmpl = lowTemplate ?: "Low battery: %device% is at %level%"
    }
    return renderTemplate(tmpl, deviceName, level)
}

// Renders one of the configurable templates by key, falling back to its default
private String tpl(String settingName, String defaultKey, String deviceName = null, Integer level = null, Map extra = [:]) {
    String t = settings[settingName]
    if (t == null || t.toString().trim() == "") t = T_DEFAULTS[defaultKey]
    return renderTemplate(t.toString(), deviceName, level, extra)
}

private String renderTemplate(String tmpl, String deviceName, Integer level, Map extra = [:]) {
    TimeZone tz = location.timeZone ?: TimeZone.getDefault()
    String out = tmpl
    extra?.each { k, v -> out = out.replace("%${k}%", v != null ? v.toString() : "") }
    return out
        .replace("\\n", "\n")
        .replace("%device%", deviceName ?: "")
        .replace("%level%", level != null ? "${level}%" : "")
        .replace("%threshold%", "${threshold ?: ''}%")
        .replace("%hub%", location.name ?: "")
        .replace("%time%", new Date().format("h:mm a", tz))
        .replace("%app%", appName ?: DEFAULT_NAME)
}

// Delivers a message. Window/mode gating is done by callers via canAlertNow().
// bypassLimit = true for test, one-off and limit-notice messages (not counted, never blocked)
private void notify(String msg, boolean withFooter = true, boolean bypassLimit = false) {
    if (withFooter && customFooter?.trim()) msg = "${msg}\n${renderTemplate(customFooter.trim(), null, null)}"
    String full = (includeHubName != false) ? "[${location.name}] ${msg}" : msg       // Hubitat notifications
    String sms  = (includeHubNameSms == true) ? "[${location.name}] ${msg}" : msg       // Twilio texts

    if (!notifyDevices && !useTwilio) log.warn "No notification device or Twilio set up; message not delivered"
    notifyDevices?.each { d ->
        try { d.deviceNotification(full) } catch (e) { log.warn "Notification to ${d.displayName} failed: ${e.message}" }
    }
    if (!bypassLimit && limitScope != "sms") recordSend("sentLog")

    if (useTwilio) {
        if (bypassLimit || limitScope != "sms") {
            sendTwilio(sms)
        } else if (quotaAvailable("smsLog")) {
            sendTwilio(sms)
            recordSend("smsLog")
        } else if (limitNoticeDue("smsLimitNoticeAt")) {
            String until = fmtShort(now() + secondsUntilQuotaFrees("smsLog") * 1000L)
            log.warn "SMS limit reached; texts paused until ${until} (Hubitat notifications continue)"
            if (limitNotice != false) {
                String prefix = (includeHubNameSms == true) ? "[${location.name}] " : ""
                sendTwilio(prefix + tpl("smsLimitTemplate", "smsLimit", null, null, [max: maxMessages, period: maxMessagesPeriod ?: "day", until: until]))
            }
        } else {
            logDebug "SMS skipped (limit reached)"
        }
    }
    if (infoEnable != false) log.info full.replace("\n", " | ")
}

private void sendTwilio(String msg) {
    String warn = twilioConfigWarning()
    if (warn) { log.warn "Twilio not sent: ${warn}"; return }

    List<String> numbers = parseNumbers(twilioTo)
    List<String> parts = chunkMessage(smsText(msg), SMS_CHUNK)

    numbers.each { to ->
        parts.eachWithIndex { part, i ->
            String bodyText = parts.size() > 1 ? "(${i + 1}/${parts.size()}) ${part}" : part
            postSms([to: to.toString(), body: bodyText.toString(), tries: 0])
        }
    }
}

private Map twilioRequest(String file) {
    String sid = twilioSid.trim()
    String user = twilioKeySid?.trim() ?: sid          // API Key if there is one, else the Account SID
    String auth = "${user}:${twilioToken.trim()}".bytes.encodeBase64().toString()
    return [
        uri        : "https://api.twilio.com",
        path       : "/2010-04-01/Accounts/${sid}/${file}".toString(),
        contentType: "application/json",
        headers    : [Authorization: "Basic ${auth}".toString()],
        timeout    : 20
    ]
}

// job: to, body, tries (retries used so far)
private void postSms(Map job) {
    Map form = [To: job.to, Body: job.body]
    if (twilioMsgSvc?.trim()) form.MessagingServiceSid = twilioMsgSvc.trim()
    else form.From = twilioFrom.trim()

    Map params = twilioRequest("Messages.json")
    params.requestContentType = "application/x-www-form-urlencoded"
    params.body = urlEncode(form)
    try {
        asynchttpPost("twilioResponse", params, job)
    } catch (e) {
        log.error "Twilio request error: ${e.message}"
    }
}

def retrySms(Map job) {
    if (!useTwilio || twilioConfigWarning() || !(job.to in parseNumbers(twilioTo))) return   // settings changed meanwhile
    postSms(job)
}

// One fancy character drops a text from 160 to 70 characters per segment, so use plain ones
private String smsText(String msg) {
    return msg.replace("•", "-").replace("·", "-").replace("—", "-").replace("–", "-").replace("…", "...")
              .replace("“", '"').replace("”", '"').replace("‘", "'").replace("’", "'")
}

def twilioResponse(resp, data) {
    String to = mask(data?.to)
    int code = (resp.status ?: 0) as int
    if (code in [200, 201]) {
        logDebug "Twilio SMS to ${to} accepted (HTTP ${code})"
        twilioResult("Accepted for ${to}, checking delivery")
        // Accepted isn't delivered: Twilio or the carrier can still block it, so look up the outcome shortly
        String sid = null
        try { sid = resp.getJson()?.sid } catch (ignored) {}
        if (sid) runIn(DELIVERY_CHECKS[0] as Integer, "checkDelivery", [overwrite: false, data: [to: data.to, sid: sid, checks: 1]])
        return
    }
    String detail = twilioError(resp)
    int tries = (data?.tries ?: 0) as int
    // 408 is also what a hub without internet gets. A rare duplicate text beats a missed alert.
    if ((code == 0 || code == 408 || code == 429 || code >= 500) && data?.body && tries < SMS_RETRY.size()) {
        Integer wait = SMS_RETRY[tries] as Integer
        log.warn "Twilio SMS to ${to} failed (HTTP ${code}): ${detail}. Retrying in ${wait} seconds"
        twilioResult("Failed to ${to} (HTTP ${code}), retrying")
        runIn(wait, "retrySms", [overwrite: false, data: [to: data.to, body: data.body, tries: tries + 1]])
        return
    }
    smsFailed(to, "HTTP ${code}: ${detail}")
}

def checkDelivery(Map job) {
    if (!useTwilio || twilioConfigWarning()) return
    asynchttpGet("deliveryResponse", twilioRequest("Messages/${job.sid}.json"), job)
}

def deliveryResponse(resp, data) {
    String to = mask(data.to)
    int checks = (data.checks ?: 1) as int
    Map m = [:]
    if (resp.status == 200) {
        try { m = (resp.getJson() ?: [:]) as Map } catch (ignored) {}
    }
    if (m.status == "delivered") {
        logDebug "Twilio SMS to ${to} delivered"
        twilioResult("Delivered to ${to}")
    } else if (m.status in ["failed", "undelivered"]) {
        String hint = m.error_code?.toString() == "30034" ? " - this Twilio number isn't registered for US texting (A2P 10DLC)" : ""
        smsFailed(to, "${m.status}, Twilio error ${m.error_code ?: 'unknown'}${hint}")
    } else if (checks < DELIVERY_CHECKS.size()) {
        runIn(DELIVERY_CHECKS[checks] as Integer, "checkDelivery", [overwrite: false, data: [to: data.to, sid: data.sid, checks: checks + 1]])
    } else {
        twilioResult("Accepted for ${to}, delivery not confirmed")
    }
}

// Final failure: also tell the notification devices, so it doesn't go unnoticed
private void smsFailed(String to, String reason) {
    log.error "Twilio SMS to ${to} failed (${reason})"
    twilioResult("FAILED to ${to} (${reason})")
    notifyDevices?.each { d ->
        try { d.deviceNotification("${appName ?: DEFAULT_NAME}: text to ${to} failed (${reason})".toString()) }
        catch (e) { log.warn "Notification to ${d.displayName} failed: ${e.message}" }
    }
}

private void twilioResult(String text) { state.lastTwilioResult = "${text} (${fmtDate(new Date())})".toString() }

// Twilio's own message when there is one, without full phone numbers
private String twilioError(resp) {
    String raw = ""
    try { raw = resp.getErrorData()?.toString() ?: "" } catch (ignored) {}
    try {
        Map body = parseJson(raw) as Map
        if (body?.message) raw = "${body.message} (Twilio error ${body.code})"
    } catch (ignored) {}
    if (!raw) try { raw = resp.getErrorMessage() ?: "" } catch (ignored) {}
    return maskNumbers(raw ?: "no details")
}

private String mask(to) {
    String s = to?.toString() ?: ""
    return "***" + (s.length() > 4 ? s[-4..-1] : "")
}
private String maskNumbers(String s) { return s.replaceAll(/(?:\+|%2B)\d{3,11}(\d{4})/, '***$1') }

private String twilioConfigWarning() {
    if (!useTwilio) return null
    List<String> problems = []
    if (!twilioSid?.trim()?.startsWith("AC")) problems << "Account SID should start with AC"
    if (!twilioToken?.trim()) problems << "API Key Secret or Auth Token is required"
    if (twilioKeySid?.trim() && !twilioKeySid.trim().startsWith("SK")) problems << "API Key SID should start with SK"
    if (twilioMsgSvc?.trim()) {
        if (!twilioMsgSvc.trim().startsWith("MG")) problems << "Messaging Service SID should start with MG"
    } else if (!isE164(twilioFrom)) {
        problems << "From number must be E.164 (e.g. +16175551234) or set a Messaging Service SID"
    }
    List<String> nums = parseNumbers(twilioTo)
    if (!nums) problems << "At least one To number is required"
    nums.findAll { !isE164(it) }.each { problems << "To number ${mask(it)} isn't E.164 (e.g. +16175551234)" }
    return problems ? problems.join("; ") : null
}

/* ============================== STATUS TABLE ============================== */

private String buildStatusTable() {
    if (!batteryDevices) return "No devices selected."
    Integer thr = (threshold ?: 25) as Integer
    Integer sh  = (staleHours ?: 0) as Integer
    TimeZone tz = location.timeZone ?: TimeZone.getDefault()

    List rows = batteryDevices.collect { d ->
        Integer lvl = toLevel(d.currentValue("battery"))
        Date last = lastSeen(d)
        boolean offline = sh > 0 && (last == null || (now() - last.time) > sh * 3600000L)
        String status; Integer rank
        if (lvl == null)            { status = "Unknown";  rank = 1 }
        else if (isCritical(lvl))   { status = "Critical"; rank = 0 }
        else if (lvl <= thr)        { status = "Low";      rank = 0 }
        else                        { status = "OK";       rank = 3 }
        if (offline && rank > 2) rank = 2
        [dev: d, level: lvl, status: status, offline: offline, rank: rank, last: last]
    }.sort { a, b -> a.rank <=> b.rank ?: ((a.level ?: 999) <=> (b.level ?: 999)) ?: a.dev.displayName <=> b.dev.displayName }

    Map statusColor = ["Critical": "#e0483a", "Low": "#e0483a", "OK": "#27925a", "Unknown": "#838383"]
    String th = "style='text-align:left;padding:4px 8px;border-bottom:1px solid rgba(128,128,128,.5);white-space:nowrap'"
    String td = "style='padding:4px 8px;border-bottom:1px solid rgba(128,128,128,.25);vertical-align:top'"
    StringBuilder sb = new StringBuilder()
    sb << "<div style='overflow-x:auto'><table style='border-collapse:collapse;width:100%;font-size:14px'>"
    sb << "<tr><th ${th}>Device</th><th ${th}>Battery</th><th ${th}>Status</th><th ${th}>Alerts</th>" +
          "<th ${th}>Battery reported</th><th ${th}>Last activity</th><th ${th}>Pollable</th></tr>"

    rows.each { r ->
        def d = r.dev
        String id = d.id.toString()
        Integer lvl = r.level
        String color = lvl == null ? "#838383" : (lvl <= thr ? "#e0483a" : (lvl <= thr + 10 ? "#c47a00" : "#27925a"))
        String bar = lvl == null ? "" :
            "<div style='width:60px;height:6px;background:rgba(128,128,128,.25);border-radius:3px;margin-top:3px'>" +
            "<div style='width:${Math.max(0, Math.min(100, lvl)) * 0.6}px;height:6px;background:${color};border-radius:3px'></div></div>"

        String statusHtml = "<b style='color:${statusColor[r.status]}'>${r.status}</b>"
        if (r.offline) statusHtml += " <span style='color:#a45fc0'>· Offline</span>"

        // Alert history for this device
        String alerts = "—"
        Long lastAlert = state.alerted?.get(id) as Long
        if (lastAlert) {
            Integer cnt = (state.alertCount?.get(id) ?: 1) as Integer
            alerts = "${cnt} sent, last ${new Date(lastAlert).format('MMM d h:mm a', tz)}"
            if (repeatsExhausted(id)) alerts += "<br><small>Reminders stopped</small>"
            else if (repeatIntervalMs() > 0) {
                Long nextAt = lastAlert + repeatIntervalMs()
                alerts += "<br><small>Next reminder ${nextAt <= now() ? 'due now' : new Date(nextAt).format('MMM d h:mm a', tz)}</small>"
            }
        } else if (lvl != null && lvl <= thr) {
            alerts = "<small>Not alerted yet (outside alert window or limit)</small>"
        }

        Date batDate = d.currentState("battery")?.date
        sb << "<tr>"
        sb << "<td ${td}><a href='/device/edit/${d.id}' target='_blank'>${esc(d.displayName)}</a></td>"
        sb << "<td ${td}><b style='color:${color}'>${lvl == null ? '—' : "${lvl}%"}</b>${bar}</td>"
        sb << "<td ${td}>${statusHtml}</td>"
        sb << "<td ${td}>${alerts}</td>"
        sb << "<td ${td}>${batDate ? fmtDate(batDate) : '—'}</td>"
        sb << "<td ${td}>${r.last ? fmtDate(r.last) : '—'}</td>"
        sb << "<td ${td}>${d.hasCommand('refresh') ? 'Yes' : 'No'}</td>"
        sb << "</tr>"
    }
    sb << "</table></div>"

    Integer lowCount  = rows.count { it.status in ["Low", "Critical"] }
    Integer critCount = rows.count { it.status == "Critical" }
    Integer offCount  = rows.count { it.offline }
    List<String> summary = ["${rows.size()} devices", "${lowCount} low"]
    if (criticalThreshold != null) summary << "${critCount} critical"
    if (sh > 0) summary << "${offCount} offline"
    sb << "<p><small>${summary.join(' · ')} · threshold ${thr}% · updated ${new Date().format('h:mm:ss a', tz)}</small></p>"
    return sb.toString()
}

/* ============================== HELPERS ============================== */

private String esc(s) {
    return (s == null ? "" : s.toString()).replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            .replace("\"", "&quot;").replace("'", "&#39;")
}

private void updateAppLabel(Integer lowCount = null) {
    if (lowCount == null) {
        Integer thr = (threshold ?: 25) as Integer
        lowCount = (batteryDevices ?: []).count { d ->
            Integer l = toLevel(d.currentValue("battery"))
            l != null && l <= thr
        }
    }
    String base = appName ?: DEFAULT_NAME
    String label = lowCount > 0 ? "${base} <span style='color:#e0483a'>(${lowCount} low)</span>" : base
    if (app.label != label) app.updateLabel(label)      // skip the database write when nothing changed
}

private Date lastSeen(d) {
    Date act = null
    try { act = d.getLastActivity() } catch (ignored) {}
    return act ?: d.currentState("battery")?.date
}

private Integer toLevel(v) {
    if (v == null) return null
    try {
        return Math.round(v.toString().toDouble()) as Integer
    } catch (e) {
        return null
    }
}

private List<String> parseNumbers(String s) {
    if (!s) return []
    return s.split(/[,;\s]+/).collect { it.trim() }.findAll { it }
}

private boolean isE164(String s) {
    return s?.trim() ==~ /^\+[1-9]\d{6,14}$/
}

private String urlEncode(Map m) {
    return m.collect { k, v ->
        "${URLEncoder.encode(k.toString(), 'UTF-8')}=${URLEncoder.encode(v.toString(), 'UTF-8')}"
    }.join("&")
}

private List<String> chunkMessage(String msg, Integer max) {
    if (msg.length() <= max) return [msg]
    List<String> out = []
    StringBuilder cur = new StringBuilder()
    msg.split("\n").each { line ->
        if (cur.length() + line.length() + 1 > max && cur.length() > 0) {
            out << cur.toString()
            cur = new StringBuilder()
        }
        while (line.length() > max) {           // extremely long single line
            out << line.substring(0, max)
            line = line.substring(max)
        }
        if (cur.length() > 0) cur << "\n"
        cur << line
    }
    if (cur.length() > 0) out << cur.toString()
    return out
}

private String fmtShort(Long ms) {
    return new Date(ms).format("MMM d h:mm a", location.timeZone ?: TimeZone.getDefault())
}

private String warnHtml(String msg) {
    return "<span style='color:#e0483a'>${msg}</span>"
}

private String fmtDate(Date d) {
    return d.format("MMM d, yyyy h:mm a", location.timeZone ?: TimeZone.getDefault())
}

def logsOff() {
    log.warn "Debug logging disabled"
    app.updateSetting("logEnable", [value: "false", type: "bool"])
}

private void logDebug(String msg) {
    if (logEnable) log.debug msg
}
