#!/bin/bash
# Runs on GitHub's throwaway Android emulator only. Drives the real app: screen off and dozing, snooze, "I'm up", its process
# killed, the app updated and the emulator restarted mid-alarm. Usage: e2e.sh APK OUTDIR
set -uo pipefail
APK=$1; OUT=$2; mkdir -p "$OUT"; PKG=com.arizerner.alarm; FAILED=0
case "$(adb get-serialno)" in emulator-*) ;; *) echo "not an emulator, refusing" >&2; exit 2 ;; esac

d() { adb shell am broadcast --include-stopped-packages -n $PKG/.DebugReceiver "$@" | grep -o 'data=".*"'; }
state() { d --es op dump; }
shot() { adb exec-out screencap -p > "$OUT/$1.png"; }
ok() { echo "ok   $1"; }
bad() { echo "FAIL $1"; FAILED=1; }
# want NAME PATTERN SECONDS: the state matches within that time. never: it doesn't match throughout.
want() { local k s=""; for ((k = 0; k < $3; k++)); do s=$(state); [[ $s =~ $2 ]] && { ok "$1"; return; }; sleep 1; done; bad "$1: $s"; }
never() { local k s=""; for ((k = 0; k < $3; k++)); do s=$(state); [[ $s =~ $2 ]] && { bad "$1: $s"; return; }; sleep 1; done; ok "$1"; }
check() { if eval "$2"; then ok "$1"; else bad "$1"; return 1; fi; }
# The screen as text, and a tap on whatever carries that text: positions differ between screens.
# A just-booted emulator often shows "Pixel Launcher isn't responding" over the app (run 49316920467): tap Wait and read again.
dump() { adb shell rm -f /sdcard/ui.xml; adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml 2>/dev/null; }   # no stale screen if the dump fails
ui() {
    local x k b; x=$(dump)
    for k in 1 2 3; do
        [[ $x == *"isn't responding"* ]] || break
        b=$(grep -oE 'text="Wait"[^>]*bounds="[^"]*"' <<<"$x" | tail -1 | grep -oE '[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+' | tr -c '0-9\n' ' ')
        echo "note: dismissed a system \"isn't responding\" dialog" >&2
        if [ -n "$b" ]; then set -- $b; adb shell input tap $((($1 + $3) / 2)) $((($2 + $4) / 2)); else adb shell input keyevent KEYCODE_BACK; fi
        sleep 2; x=$(dump)
    done
    printf '%s\n' "$x"
}
press() {
    local b k
    for k in 1 2 3 4; do
        b=$(ui | grep -oE "text=\"$1\"[^>]*bounds=\"[^\"]*\"" | tail -1 | grep -oE '[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+' | tr -c '0-9\n' ' ')
        [ -n "$b" ] && break; sleep 2
    done
    [ -n "$b" ] || { bad "no \"$1\" on screen"; return; }
    set -- $b; adb shell input tap $((($1 + $3) / 2)) $((($2 + $4) / 2)); sleep 2
}
seen() { local k; for k in 1 2 3 4; do [[ $(ui) == *"$2"* ]] && { ok "$1"; return; }; sleep 2; done; bad "$1"; }   # a slow emulator can take a few seconds to draw
clean() { d --es op up >/dev/null; d --es op wipe >/dev/null; sleep 1; }
booted() { adb wait-for-device; until [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]; do sleep 2; done; }
restart() { adb reboot; sleep 5; booted; }
vol() { adb shell cmd media_session volume --stream 4 --get | grep -o 'volume is [0-9]*'; }
applog() { adb shell run-as $PKG cat /data/user_de/0/$PKG/files/log.txt; }
# When the ring screen doesn't come up (failed 2 of 4 runs, 2026-12-14/16, while the alarm itself rang): keep what the phone shows.
onscreen_why() {
    shot "$1"
    { adb shell dumpsys activity activities | grep -E 'ResumedActivity|mFocusedApp|isSleeping|KeyguardController'
      adb shell dumpsys window | grep -E 'mCurrentFocus|mFocusedApp|mDreamingLockscreen|mShowingDream|isKeyguardShowing|mAwake|interactiveState'
      adb shell dumpsys power | grep -E 'mWakefulness=|mInteractive'
      adb shell dumpsys notification --noredact | grep -E 'com.arizerner.alarm|fullscreenIntent|fullScreenIntent'
      adb logcat -d -t 400 | grep -iE 'fullscreen|full_screen|FSI|RingActivity|BackgroundActivityStart|ActivityTaskManager.*(START|Abort)' | tail -60
    } > "$OUT/$1.txt" 2>&1
    echo "     (saved $1.png and $1.txt)"
}
# Screen off for real: a lone KEYCODE_SLEEP sometimes doesn't take, and with the screen awake and the app open Android shows the
# ring as a heads-up, not the full-screen alarm (run 49690693205: mWakefulness=Awake, MainActivity on top).
asleep() { local k; for k in 1 2 3 4 5; do adb shell input keyevent KEYCODE_SLEEP; sleep 1
    adb shell dumpsys power | grep -qE "mWakefulness=(Asleep|Dozing)" && return; done; bad "the screen turns off"; }
nextalarm() { adb shell dumpsys alarm | grep -A2 'Next alarm clock' | grep -oE 'time:[0-9]+' | head -1; }      # the instant only: the rest counts down

adb install -r "$APK" >/dev/null
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS
adb shell am start -W -n $PKG/.MainActivity >/dev/null; sleep 4; shot main
echo "== pages"
press "New alarm"; seen "the editor opens" "Three stages"; shot editor
press "One sound"; press "Sound"; seen "the sounds to pick from" "Audio file"; shot sounds
press "Harsh"; check "picking a sound plays it at the media volume" 'adb shell dumpsys audio | grep state:started | grep -q USAGE_MEDIA && ! adb shell dumpsys audio | grep state:started | grep -q USAGE_ALARM'
press "Silent"; press "Done"; seen "the pick shows" "Silent"; shot editor-one
press "Save"; seen "the list says vibrate only" "Vibrate only"; shot one
press "New alarm"; check "a new alarm starts like the last one" '[[ $(ui) != *"Minutes between"* && $(ui) == *"Silent"* ]]'; adb shell input keyevent KEYCODE_BACK; clean
press "Settings"; seen "Settings opens" "Loudest volume"; shot settings
press "Start test alarm"; want "the test button arms a test alarm" 'armed=\[[^]]*test' 5
d --es op up >/dev/null; d --es op delete --es id test >/dev/null
adb shell cmd uimode night yes; sleep 3; adb shell am start -W -n $PKG/.MainActivity >/dev/null; sleep 2
press "Settings"; seen "Settings opens in dark mode" "Loudest volume"; shot dark-settings; adb shell input keyevent KEYCODE_BACK; sleep 1
d --es op daily --ei h 7 >/dev/null; sleep 6; seen "the list shows a new alarm" "7:00 AM"; seen "a three-stage card shows when it starts and ends" "6:30 AM – 7:00 AM"; shot dark
adb shell cmd uimode night no; sleep 2; clean

echo "== quick-settings button"
d --es op daily --ei h 7 >/dev/null
adb shell cmd statusbar add-tile $PKG/.NextAlarmTile; sleep 2; adb shell cmd statusbar expand-settings; sleep 3; seen "it shows the next alarm" "7:00 AM"; check "the button is called Alarm" '[[ $(ui) != *"Next alarm"* ]]'; shot tile
adb shell cmd statusbar collapse; adb shell input keyevent KEYCODE_HOME; sleep 2
adb shell cmd statusbar click-tile $PKG/.NextAlarmTile; sleep 3
check "it opens the app" 'adb shell dumpsys activity activities | grep -q "ResumedActivity.*MainActivity"'; clean

echo "== skip, pause, pick a date"
soon() { adb shell dumpsys notification --noredact | grep -o 'tag=soon' | head -1; }
adb shell am start -W -n $PKG/.MainActivity >/dev/null; d --es op daily --ei h 7 >/dev/null; sleep 6; shot skip-before
A=$(nextalarm); press "Skip t[a-z]*"; seen "the list says it's skipped" "Skipping"; shot skipped
check "the next alarm moved a day" '[ "$A" != "$(nextalarm)" ]'
press "Don[^\"]*t skip"; check "and back" '[ "$A" = "$(nextalarm)" ]'
press "Settings"; press "Pause until[^\"]*"; seen "a calendar opens" "Cancel"; shot calendar; press "Cancel"; adb shell input keyevent KEYCODE_BACK; sleep 1
press "New alarm"; seen "a date can be picked" "Pick a date"; adb shell input keyevent KEYCODE_BACK; clean
check "no heads-up without an alarm" '[ -z "$(soon)" ]'
d --es op set --ei in 3000 --ei gap 60 >/dev/null; sleep 1; check "a heads-up shows before an alarm" '[ -n "$(soon)" ]'
adb shell cmd statusbar expand-notifications; sleep 2; seen "it offers to turn it off" "Turn off"; shot heads-up
press "Turn off"; adb shell cmd statusbar collapse; want "turning it off there works" 'armed=\[\] alarms=\[t:false\]' 5
check "and the heads-up goes away" '[ -z "$(soon)" ]'; clean

echo "== another app or an assistant sets an alarm"
E=android.intent.extra.alarm
adb shell am start -W -a android.intent.action.SET_ALARM -p $PKG --ei $E.HOUR 5 --ei $E.MINUTES 45 --ez $E.SKIP_UI true 2>&1 | tail -3
want "it's set" 'armed=\[[^]]+\] alarms=\[a[a-z0-9]*:true\]' 5; clean

echo "== one sound"
d --es op set --ei in 40 --ei gap 10 --ez one true --es sound gentle >/dev/null; want "only the alarm itself is armed" 'armed=\[t/2\]' 3
never "nothing rings early" 'ringing=true' 10; want "it rings with its own sound" 'ringing=true playing=gentle stage=2' 60
d --es op snooze >/dev/null; want "snooze" 'ringing=false.*snoozed=true' 3; clean

echo "== vibrate only, and silent"
V0=$(vol); asleep
d --es op set --ei in 5 --ez one true --es sound silent >/dev/null; want "vibrates" 'ringing=true playing=vibrate stage=2' 15; sleep 2
check "no sound" '! adb shell dumpsys audio | grep state:started | grep -q USAGE_ALARM'
check "alarm volume untouched" '[ "$V0" = "$(vol)" ]'
check "the alarm is on screen" '(for k in 1 2 3 4 5; do adb shell dumpsys activity activities | grep -q "ResumedActivity.*RingActivity" && exit 0; sleep 2; done; exit 1)' || onscreen_why ring-missing; clean
d --es op set --ei in 5 --ez one true --es sound silent --ez vibrate false >/dev/null; want "silent" 'ringing=true playing=silent' 15; clean
d --es op set --ei in 5 --ez one true --es sound loud >/dev/null; want "a loud one rings" 'playing=loud .*id=t' 15
d --es op set --es id u --ei in 4 --ez one true --es sound silent >/dev/null; sleep 8
want "a silent one doesn't quiet it" 'playing=loud .*id=t' 3; clean

echo "== own sound files"
d --es op set --ei in 5 --ez one true --es sound copy >/dev/null; want "a copied sound plays" 'ringing=true playing=file' 15; clean
d --es op set --ei in 5 --ez one true --es sound gone >/dev/null; want "a lost file falls back to a built-in sound" 'ringing=true playing=bright' 15; clean

echo "== three stages, phone dozing"
VOL=$(vol); SEEN=$(applog | wc -l)
adb shell dumpsys battery unplug; sleep 2; asleep; sleep 1      # unplugging wakes the screen
adb shell dumpsys deviceidle force-idle | tail -1
d --es op set --ei in 150 --ei gap 60 >/dev/null
check "Android lists it as the next alarm clock" '[ -n "$(nextalarm)" ]'
sleep 10; check "the phone is asleep just before" 'adb shell dumpsys power | grep -qE "mWakefulness=(Asleep|Dozing)"'
want "stage 1 rings" 'ringing=true playing=gentle stage=0' 60; sleep 2
check "it plays on the alarm channel" 'adb shell dumpsys audio | grep state:started | grep -q USAGE_ALARM'
check "the screen came on" 'adb shell dumpsys power | grep -q mWakefulness=Awake'
check "with the alarm showing" 'adb shell dumpsys activity activities | grep -q "ResumedActivity.*RingActivity"'
shot stage1
want "stage 2 rings" 'ringing=true playing=clear stage=1' 60; sleep 2; shot stage2
want "stage 3 rings" 'ringing=true playing=bright stage=2' 60; sleep 2; shot stage3
# The quiet between stages is short here and polling a dozing phone is slow, so the app's own log is the witness.
check "each stage rang, went quiet, and led to the next" '[ "$(applog | tail -n +$((SEEN + 1)) | grep -oE "(ringing|unanswered:?) t stage [123]" | tr "\n" " ")" = "ringing t stage 1 unanswered: t stage 1 ringing t stage 2 unanswered: t stage 2 ringing t stage 3 " ]'
never "stage 3 keeps ringing" 'ringing=false' 20
d --es op up >/dev/null; want "I'm up stops everything" 'ringing=false playing= stage=null .*armed=\[\]' 5
check "alarm volume is put back" '[ "$VOL" = "$(vol)" ]'
adb shell dumpsys deviceidle unforce >/dev/null; adb shell dumpsys battery reset; clean

echo "== snooze and I'm up"
d --es op set --ei in 50 --ei gap 20 >/dev/null; want "rings" 'ringing=true.*stage=0' 25
d --es op snooze >/dev/null; want "snooze is quiet" 'ringing=false playing= stage=0' 3
want "the next stage still comes" 'ringing=true playing=clear stage=1' 25
d --es op up >/dev/null; want "Keel's record has rang, snoozed and I'm up" 'events=.*rang1,snoozed1,rang2,up2' 3; never "I'm up cancels the last stage" 'ringing=true' 30; clean
d --es op set --ei in 5 --ei gap 60 >/dev/null; want "last stage" 'ringing=true playing=bright' 12
d --es op snooze >/dev/null; want "the last snooze is armed" 'ringing=false.*snoozed=true armed=\[t/snooze\]' 3; clean

echo "== two alarms at once"
d --es op set --es id u --ei in 70 --ei gap 30 >/dev/null; d --es op set --ei in 8 --ei gap 60 >/dev/null
want "first alarm's last stage" 'ringing=true playing=bright stage=2 id=t' 15; sleep 12
want "the other's gentle stage doesn't interrupt it" 'ringing=true playing=bright stage=2 id=t' 3
d --es op up >/dev/null; want "one I'm up answers both" 'stage=null .*armed=\[\]' 5; clean

echo "== process killed while ringing"
d --es op set --ei in 5 --ei gap 60 >/dev/null; want "rings" 'ringing=true playing=bright' 12
adb shell run-as $PKG kill -9 "$(adb shell pidof $PKG)"; sleep 3
want "rings again" 'ringing=true playing=bright stage=2' 40; clean

echo "== app updated while ringing"
d --es op set --ei in 5 --ei gap 60 >/dev/null; want "rings" 'ringing=true playing=bright' 12
adb install -r "$APK" >/dev/null; want "rings again after the update" 'ringing=true playing=bright stage=2' 25; clean

echo "== Keel's ring now"
asleep; d --es op ring --es id now >/dev/null; want "rings now, screen off, one sound" 'ringing=true playing=bright stage=2 id=now' 15; clean

echo "== conditional alarms in the list (Ari, #alarm 9457)"
adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard; sleep 1
d --es op watch --es id w1 --es label "'When Fresh is delivered'" --ei in 7200 >/dev/null   # quoted again for adb's remote shell
want "Keel's watch is kept" 'watches=\[w1\]' 5
never "a watch alone rings nothing and arms nothing" 'ringing=true|armed=\[[^]]' 5
check "nor is it Android's next alarm clock" '[ -z "$(nextalarm)" ]'
adb shell am start -W -n $PKG/.MainActivity >/dev/null; sleep 2
seen "its row shows the label" "When Fresh is delivered"; seen "and how long Keel waits" "Rings when it happens, until"; shot watch-row
press "Cancel"; seen "Cancel asks first" "Cancel this alarm?"; press "Keep"; want "Keep keeps it" 'watches=\[w1\]' 3
press "Cancel"; press "Cancel it"; want "Cancel it removes it" 'watches=\[\]' 5
check "and tells Keel (a watch_cancel event)" 'adb shell run-as $PKG cat /data/user_de/0/$PKG/files/events.jsonl | grep "\"kind\":\"watch_cancel\"" | grep "\"id\":\"w1\"" | grep -q "When Fresh is delivered"'
check "the row is gone" '[[ $(ui) != *"When Fresh is delivered"* ]]'
d --es op watch --es id w2 --es label "'Second watch'" >/dev/null; want "another shows" 'watches=\[w2\]' 5
d --es op unwatch --es id w2 >/dev/null; want "unwatch removes it" 'watches=\[\]' 5
d --es op watch --es id w3 --es label "'Third watch'" >/dev/null; want "a third shows" 'watches=\[w3\]' 5
d --es op ring --es id w3 >/dev/null; want "Keel's ring for it rings and drops the row" 'ringing=true .*watches=\[\]' 15
d --es op watch --es id w4 --ei in 3 >/dev/null; sleep 5; want "a watch past its time disappears" 'watches=\[\]' 3
clean

echo "== timers (Ari, #alarm 8745: timer and stopwatch like the Clock app's)"
awake() { adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard; sleep 1; }
notes() { adb shell dumpsys notification --noredact | grep -oE "pkg=$PKG[^)]*tag=$1" | head -1; }
awake; adb shell am start -W -n $PKG/.MainActivity >/dev/null; sleep 2
press "Timer"; seen "the timer tab opens on the keypad" "00h 00m 00s"; shot timer-keypad
press "1"; press "3"; press "0"; seen "digits shift in from the right" "00h 01m 30s"
press "Start"; want "Start starts it" 'timers=\[t[a-z0-9]+:run:(8[0-9]|90):alarm\]' 5; shot timer-card
check "a running timer has a notification" '[ -n "$(notes timer)" ]'
press "Pause"; want "Pause" 'timers=\[[a-z0-9]+:pause:' 5
press "Resume"; want "Resume" 'timers=\[[a-z0-9]+:run:' 5
press "Delete"; want "Delete" 'timers=\[\]' 5; check "and its notification goes" '[ -z "$(notes timer)" ]'
press "Alarms"; seen "back to the alarms" "New alarm"; clean

asleep; d --es op timer --es id tm --ei in 6 >/dev/null
want "a timer rings when it's up, screen off" 'timers=\[tm:ring:[-0-9]+:alarm\] tsound=bright' 20; sleep 2
check "on the alarm channel" 'adb shell dumpsys audio | grep state:started | grep -q USAGE_ALARM'
check "time's up is on screen" '(for k in 1 2 3 4 5; do adb shell dumpsys activity activities | grep -q "ResumedActivity.*TimerUpActivity" && exit 0; sleep 2; done; exit 1)' || onscreen_why timer-missing
shot timer-up; sleep 2
want "it counts on in overtime" 'timers=\[tm:ring:-[1-9][0-9]*:alarm\] tsound=bright' 3
press "\+1 min"; want "+1 min gives it another minute, quietly" 'timers=\[tm:run:(5[0-9]|60):alarm\] tsound= ' 5
check "the sound stopped" '! adb shell dumpsys audio | grep state:started | grep -q USAGE_ALARM'
d --es op tact --es id tm --es action stop >/dev/null; want "Stop puts one of ours back to its length" 'timers=\[tm:pause:6:alarm\]' 3; clean

# == A recipe's timer: its name, the recipe smaller underneath, and Open recipe on the ring screen (asks of @recipes, 2026-12-22)
OPEN='intent:#Intent;component=com.arizerner.alarm/.MainActivity;end'
asleep; d --es op timer --es id rt --ei in 4 --es from recipes --ez once true --es label "'Simmer · Beef stroganoff, step 5'" --es open "'$OPEN'" >/dev/null   # quoted again for adb's remote shell
want "a recipe timer rings" 'timers=\[rt:ring:[-0-9]+:recipes\]' 15
check "its ring screen is up" '(for k in 1 2 3 4 5; do adb shell dumpsys activity activities | grep -q "ResumedActivity.*TimerUpActivity" && exit 0; sleep 2; done; exit 1)' || onscreen_why recipe-timer-missing
seen "the ring screen names what's timed" "Simmer"; seen "and the recipe underneath" "Beef stroganoff, step 5"
press "Open recipe"
check "Open recipe opens where the timer came from" '(for k in 1 2 3 4 5; do adb shell dumpsys activity activities | grep -q "ResumedActivity.*/\.MainActivity" && exit 0; sleep 1; done; exit 1)'
d --es op tact --es id rt --es action add >/dev/null; want "+1 min while ringing runs one more minute, quietly" 'timers=\[rt:run:(5[0-9]|60):recipes\] tsound= ' 5
d --es op tact --es id rt --es action stop >/dev/null; want "Stop removes another app's timer" 'timers=\[\]' 3; clean

d --es op timer --es id tm --ei in 30 >/dev/null; sleep 2; d --es op tact --es id tm --es action pause >/dev/null
want "paused" 'timers=\[tm:pause:2[4-9]:' 3; A=$(state | grep -oE 'timers=[^ ]*'); sleep 4
check "a paused timer stands still" '[ "$A" = "$(state | grep -oE "timers=[^ ]*")" ]'
d --es op tact --es id tm --es action resume >/dev/null; want "resumed, it counts down again" 'timers=\[tm:run:2[0-9]:' 3
never "it doesn't ring early" 'tm:ring' 16; want "it rings on time" 'timers=\[tm:ring:.*tsound=bright' 15; clean

d --es op timer --es id tm --ei in 15 >/dev/null; sleep 1
adb shell run-as $PKG kill -9 "$(adb shell pidof $PKG)"; sleep 18      # no polling: the dump would start the app again
want "a timer rings after the app was killed" 'timers=\[tm:ring:.*tsound=bright' 10
adb shell run-as $PKG kill -9 "$(adb shell pidof $PKG)"; sleep 3
want "and rings again when killed while ringing" 'timers=\[tm:ring:.*tsound=bright' 40; clean

d --es op set --ei in 4 --ez one true --es sound loud >/dev/null; want "an alarm rings" 'ringing=true playing=loud' 12
d --es op timer --es id tm --ei in 3 >/dev/null
want "a timer that's up while an alarm rings stays quiet" 'ringing=true playing=loud .*timers=\[tm:ring:[-0-9]+:alarm\] tsound= ' 10
never "and doesn't take over" 'tsound=bright|ringing=false' 4
d --es op up >/dev/null; want "it rings once the alarm is answered" 'ringing=false.*tsound=bright' 5; clean

E=android.intent.extra.alarm
awake; adb shell input keyevent KEYCODE_HOME; sleep 1
adb shell am start -W -a android.intent.action.SET_TIMER -p $PKG --ei $E.LENGTH 300 --es $E.MESSAGE Eggs --ez $E.SKIP_UI true 2>&1 | tail -3
want "an assistant's set-timer request starts one" 'timers=\[t[a-z0-9]+:run:(29[0-9]|300):app\]' 5
check "without opening the app" '! adb shell dumpsys activity activities | grep -q "ResumedActivity.*MainActivity"'
check "with its notification" '[ -n "$(notes timer)" ]'
adb shell am start -W -a android.intent.action.SET_TIMER -p $PKG 2>&1 | tail -1; seen "one without a length opens the keypad" "00h 00m 00s"; shot set-timer
adb shell am start -W -a android.intent.action.SHOW_TIMERS -p $PKG >/dev/null 2>&1; seen "show-timers opens the timers" "Eggs"
adb shell input keyevent KEYCODE_HOME; clean

R=$(adb shell content call --uri content://com.arizerner.alarm.alarms --method timer_start --extra seconds:i:60 --extra label:s:x 2>&1)
check "another app's timer request is refused" '[[ $R == *"ok=false"* ]]' || echo "     $R"
check "and so is its list request" '[[ $(adb shell content call --uri content://com.arizerner.alarm.alarms --method timers 2>&1) == *"ok=false"* ]]'
want "nothing started" 'timers=\[\]' 2

echo "== a running timer shows on the lock screen, even with silent notifications hidden there (Ari, #apps 2026-12-22)"
adb shell settings put secure lock_screen_show_silent_notifications 0
d --es op timer --es id lk --ei in 600 --es label Pasta >/dev/null
check "its channel is normal importance and makes no sound" 'adb shell dumpsys notification | grep -qE "mId=.running.*mImportance=3.*mSound=null"' || adb shell dumpsys notification | grep -E "mId=.running" | head -2
LK=$(adb shell locksettings get-disabled | tr -d '\r'); adb shell locksettings set-disabled false   # a swipe lock screen; the emulator has none
asleep; adb shell input keyevent KEYCODE_WAKEUP; sleep 2
check "the lock screen is up" 'adb shell dumpsys window | grep -qiE "(KeyguardShowing|mShowingLockscreen|isKeyguardShowing)[=:] ?true"' || shot no-lockscreen
# uiautomator can't read a screen with a ticking countdown (it never goes idle), so: the posted notification, and a screenshot.
check "the countdown is posted on that channel" 'adb shell dumpsys notification --noredact | grep -A30 "pkg=com.arizerner.alarm" | grep -q "channel=running"'
shot timer-lockscreen
promoted() {   # API 36 prints flag names (…|PROMOTED_ONGOING|…); older builds print hex (0x40000)
    local x f; x=$(adb shell dumpsys notification --noredact | grep -A40 "pkg=com.arizerner.alarm")
    grep -q PROMOTED_ONGOING <<<"$x" && return 0
    for f in $(grep -oE "flags=0x[0-9a-fA-F]+" <<<"$x" | cut -d= -f2); do (( f & 0x40000 )) && return 0; done; return 1; }
check "Android 16 shows it as a Live Update (FLAG_PROMOTED_ONGOING: chip and top of the lock screen)" promoted || adb shell dumpsys notification --noredact | grep -A40 "pkg=com.arizerner.alarm" | grep -iE "flags=|promot" | head -6
adb shell settings put secure lock_screen_show_silent_notifications 1; adb shell locksettings set-disabled "${LK:-true}"; awake
adb shell input keyevent KEYCODE_HOME; sleep 2; shot timer-chip
# The phone's own readout for Keel (a "diag" alarm event), since Ari's phone drew no chip where the emulator marks it promoted.
DIAG=$(adb shell run-as $PKG cat /data/user_de/0/$PKG/files/events.jsonl | grep '"kind":"diag"' | tail -1); echo "   diag: $DIAG"
check "the phone reports the chip readout to Keel (diag event, promoted)" 'grep -q "\"label\":\"sdk=36[^\"]* flag=1 " <<<"$DIAG"'
clean

echo "== stopwatch"
awake; adb shell am start -W -n $PKG/.MainActivity >/dev/null; sleep 2
press "Stopwatch"; press "Start"; sleep 3; press "Lap"; seen "a lap is listed" "Lap 1"; shot stopwatch
swsec() { state | grep -oE 'sw=run:[0-9]+' | grep -oE '[0-9]+$'; }      # the emulator's taps are slow: compare, don't guess
want "it runs" 'sw=run:([3-9]|[1-9][0-9]):laps1' 3
check "with a notification" '[ -n "$(notes sw)" ]'
S=$(swsec); adb shell run-as $PKG kill -9 "$(adb shell pidof $PKG)"; sleep 4
check "it keeps time across the app being killed" '[ -n "$S" ] && [ "$(swsec)" -ge $((S + 3)) ] && [[ $(state) == *laps1* ]]'
adb shell am start -W -n $PKG/.MainActivity >/dev/null; sleep 2; press "Stopwatch"; seen "and shows its laps again" "Lap 1"
press "Pause"; want "Pause" 'sw=stop:[0-9]+:laps1' 3; press "Reset"; want "Reset" 'sw=stop:0:laps0' 3
check "the notification goes" '[ -z "$(notes sw)" ]'
press "Alarms"; adb shell input keyevent KEYCODE_HOME; clean

echo "== another app can't read or change alarms"
d --es op set --ei in 3000 --ei gap 60 >/dev/null
check "reading is refused" 'adb shell content query --uri content://com.arizerner.alarm.alarms/alarms 2>&1 | grep -q "Only Keel may use this"'
adb shell content call --uri content://com.arizerner.alarm.alarms --method remove --extra id:s:t >/dev/null 2>&1
adb shell am start -W -a com.arizerner.alarm.REMOVE -p $PKG --es id t >/dev/null 2>&1; sleep 2
adb shell am start -W -a com.arizerner.alarm.RING -p $PKG --es id zr >/dev/null 2>&1; sleep 6
adb shell am start -W -a com.arizerner.alarm.SET -p $PKG --es id zz --es time 06:00 >/dev/null 2>&1; sleep 2; shot foreign
want "nothing was removed or added" 'alarms=\[t:true\]' 2
adb shell am start -W -n $PKG/.MainActivity >/dev/null 2>&1; adb shell input keyevent KEYCODE_BACK; clean

echo "== time zone"
adb shell cmd alarm set-timezone Asia/Tokyo; d --es op daily --ei h 7 >/dev/null; sleep 1; A=$(nextalarm)
adb shell cmd alarm set-timezone America/Los_Angeles; sleep 3; B=$(nextalarm)
check "a routine alarm moves with the zone" '[ "$A" != "$B" ]'; clean

echo "== restarted, with a PIN: rings before the first unlock"
adb shell locksettings set-pin 1234
d --es op set --ei in 170 --ei gap 30 --es sound copy >/dev/null; restart
check "still locked" 'adb shell dumpsys user | grep -q RUNNING_LOCKED'
want "an early stage rings" 'ringing=true playing=(gentle|clear)' 170; sleep 5
check "the alarm screen is up before the first unlock" 'adb shell dumpsys activity activities | grep -q "ResumedActivity.*RingActivity"'; shot locked
want "the last stage rings, with a copied sound" 'ringing=true playing=file stage=2' 80; clean

echo "== phone off at the time"
d --es op set --ei in 12 --ei gap 3 >/dev/null; restart
want "rings on coming back" 'ringing=true playing=bright stage=2' 60; clean
adb shell locksettings clear --old 1234

adb shell run-as $PKG cat /data/user_de/0/$PKG/files/log.txt > "$OUT/app-log.txt" 2>&1
adb logcat -d -b crash > "$OUT/crash.txt"; check "no crashes" '! grep -q "$PKG" "$OUT/crash.txt"'
exit $FAILED
