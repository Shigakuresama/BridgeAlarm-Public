# Android verification

Use disposable devices, invented events and separate test accounts. Never run a seed, deletion or offline-removal scenario on a personal device or production service. Keep public evidence free of account details, private titles, phrases, codes and diagnostic dumps. See [build instructions](../CONTRIBUTING.md).

## Repeatable checks

```sh
source scripts/env.sh
./scripts/ci.sh --bundle
# Keep synthetic journeys separate from the hosted release.
./gradlew -PalarmomentOrigin= :app:assembleDebug :app:assembleDebugAndroidTest
./scripts/emulator-check.sh
./scripts/emulator-check.sh --challenges
npm --prefix server ci --ignore-scripts --no-audit --no-fund
npm --prefix server test
npm --prefix server run build
ALARMOMENT_SUPPORT=support@example.invalid npm --prefix server run bundle
shellcheck -x scripts/*.sh ios/check.sh ios/Tests/fixture.sh
```

The Android job starts an empty API 36 emulator and verifies its directory and account count before changing permissions or calendar data. It runs the precise classes and methods in [emulator-check.sh](../scripts/emulator-check.sh), including the migration suite, and checks instrumentation status codes. A shell exit by itself cannot prove success. A missing, skipped, repeated or failed test fails the check. The job saves screenshots from invented data in `app/build/reports/emulator`. It does not exercise a Google account or the deployed service.

For the real development upgrade, set `ALARMOMENT_BETA10_APK` to the absolute path of your own debug APK built from `v0.5.0-beta10` with the same local debug signer. Run `./scripts/emulator-check.sh` again. On the new emulator the script sets two alarms through the old editor, skips one date, pauses the other alarm, installs the current APK in place and verifies both saved IDs, timing, phrase and skip state. The guide must stay out of the way. The ordinary run exercises the existing-data journey without a second APK.

The Node suite uses disposable PostgreSQL test storage. It covers independent function instances, overlapping writes, lost responses, deletion and one-use codes. The [phone exchange](../contracts/fixtures/friend-check.json) contains six synthetic views. The HTTP test compares them with two fresh function handlers, normalizing random IDs and replacing the one-use code with a leading-zero example. Android reads the same snapshots to test scheduling, visibility and completion. Signed identity fixtures exercise validation with test keys. Only a real account on a correctly signed build can verify Google sign-in.

## Acceptance checklist

| Journey | What to observe |
| --- | --- |
| Daily calendar edits | With a category closed, change just the time of a daily series. If Android returns only the first occurrence, check the new time on the heading and the other dates already scheduled. A partial read must keep sharing paused. Verify that a full read clears the warning, a shorter rule removes the extra dates and an explicit cancellation stays canceled. |
| Fresh phone | Start immediately, skip, close and reopen. The first launch never opens an Android permission dialog without a tap. Home has no permission checklist. An optional tip can appear on later visits. The guide remains in Settings. |
| Access | Run the guide again. Deny and revisit each grant, return from Android settings, rotate, and disable a notification channel. Android 9 skips the newer special-access screens. Use my calendar has its own disclosure. |
| Alarm timing | Exercise once, daily, weekdays, custom days and time-zone changes. Rename a skipped repeat and a paused alarm. Check the real next date and paused state. Withdraw exact access. Pending entries cannot replace the confirmed headline. |
| Daily completion | Stop a daily alarm and let a second alarm become the next one. Filter by name and Completed today, change the first alarm, cancel and reload. Confirm both Android times. Save a rename and verify that the row stays visible. Rename again so only the name filter stops matching. Completed today should remain selected. Repeat with a finished one-time alarm and cancel Edit & reuse. |
| Exact advance | Open Ring early for a personal alarm, one calendar event and one group occurrence. Compare the date, seconds and schedule before Apply, after Apply and after saving. Let a daily draft pass its preview time while the picker stays open. The next day should appear without writing an alarm. |
| Media | Assign a separate image to a category, import a short GIF, opt in, pause, switch challenges and then replace it. A replacement starts still. Recover a thumbnail during an import and check that removing the file still cancels a late result. Try system animation removal. |
| Calendar | Use *Studio* and *Focus*. Change only the lead. Compare preview, additions, removals and late sync with the actual phone schedule. Cancel before confirming. Retry with an event moved while reviewing. A failed or partial read cannot erase the schedule. |
| Calendar confirmation | Try a prefix mismatch, single-event override, then an exact match. Inspect the linked confirmation after moving or removing the event. Confirm current state, avoiding any duplicate alarm. |
| Navigation | Check the four labels, invitation count, Back, tab selection and scroll retention. Fold, unfold, rotate and test small screens, dark mode, disabled animations and Spanish at 200% text size. |
| Recovery | Simulate a failed manual write. Review and retry once. Deliberately mistype a phrase, including accents and spacing. Preserve the text and focus the first mismatch. Silent practice leaves the schedule alone. |
| Existing Beta 10 install | On a spare device install the earlier development APK, add a daily alarm and preferences, then install the same-signer development APK with `adb install -r`. Check identity, challenge, preferences, next time and existing calendar rules. Do not expect a transfer into a different package. |

## Calendar typing and the alarm screen

People who already use a topic phrase can open an alarm's details, choose **Use event titles**, review a sample and confirm the change for that calendar. The other route is **Calendars → Edit rules → Event title → Save rules**. The separate **Calendar name** option repeats the calendar's name for every event. A title can include the calendar prefix. Check the preview before saving. If the text looks like a link, an email, a phone number or an access code, or cannot be typed as a supported phrase, the preview uses a neutral sentence.

- Save one new calendar, edit a title and move another event. Compare the next Android schedule with the event list. Reopen and repeat the sync. Check the preview again from the Challenge library after changing just one event to Code + math. A failed read must leave saved alerts available. A live challenge must keep the same answer until it ends.
- On Android 14 or later, disable only full-screen access and schedule a two-minute test. Check that **Test scheduled** shows the time, **Check screen access** and **Cancel test**. Use the repair action, allow access and return. Check **Lock your screen** and the identical time. Cancel and verify the test disappears.
- With a group alarm already set on three phones, repeat the permission change on one phone. Check for **On this phone** in Groups and the group detail. Check that all three schedule confirmations stay visible. Restore access and check that the warning clears. Repeat with the alarm channel quiet. Choose **Default** or **Alerting** and turn on **Pop on screen**.
- With notifications and full-screen alerts enabled, set a test for two minutes and turn the screen off. Confirm the alarm wakes the display. Type a few letters, pause, make a mistake and finish. With **Pause sound during challenges** on, sound should stay paused until you leave, turn off the display or solve the challenge.
- Use a second test while working in another app. Android can show an [alarm banner while unlocked](https://source.android.com/docs/core/permissions/fsi-limits). Tap **Open challenge** and verify that the title is visible only after opening it. Check that the banner clears once the challenge is open. Enter part of the answer, press Home and tap the alarm notification. Verify that the original answer remains and only one alarm is active. Check the same flow from a draft inside Alarmoment. Finish the challenge and confirm the draft is intact.
- Run the silent ringer and **Do Not Disturb → Alarms only** tests independently. Start with a positive alarm volume, lock the emulator and confirm one alarm plays, opens the challenge and keeps the alarm volume unchanged. Restore the initial interruption mode after each test.
- In the Play build and the standalone Demo (0.5.7 and later), deny Display over other apps and check that Home shows **Let alarms open full screen** and Alarm setup lists **Open over other apps · Off**. Tap **Allow**, grant it for the app under test and return: the prompt disappears and the row reads On. Ring an alarm over Android Settings and confirm the challenge opens once; returning Home must not force another takeover. Turn **Open over other apps** off in Alarm setup and confirm the alarm uses the banner; update the app and confirm it stays off. Tap the answer box of a phrase alarm and confirm the sound stops before typing. The [normal Android permission rules](https://developer.android.com/guide/components/activities/background-starts) still apply.
- In the developer build (0.5.8 and later), create a bubble reminder with **Persistent bubble** on and a Position, turn on **Show on my phone screen** and go Home. After the bubble floats away, a circle with its letter and **×1** appears at that position. Tap it to read the reminder, tap elsewhere to fold it, drag it and rotate the phone. Open the keyboard in another app, open a photo full screen and open Alarmoment: the circle disappears each time and returns afterwards. Tap ✕, turn the reminder off and delete it: each removes the circle. Android's Settings app hides every overlay, so test over another app. `BubbleDotsTest` covers the window, the count, opening and removal.

## Lock-screen and sound tests

Run `./scripts/emulator-check.sh --challenges` for a second, offline Android 16 device. Each of the eight modes wakes the sleeping emulator, plays a single alarm and must close the challenge and foreground notification when solved. The test reads the visible prompts or turned cards. The code and math stages share a single attempt. With sound pause enabled, leave a phrase incomplete for more than a minute, including a wrong submission and a correction. Check both Android’s active alarm players and the alarm state. Leaving should restore playback, and a new edit in a partly filled answer must pause it again. With sound pause disabled, editing must keep the player active. The camera sees a synthetic QR containing only `https://example.invalid/alarmoment-test`. Use `--qr-only` for a short practice scan. Neither test opens the encoded address or uses a phone attached to the host.

The normal run also tests the typing pause, leaving and returning, a silent ringer with a nonzero alarm stream, separate fallback notifications, camera refusal, flash control on supported cameras and the alarm player's gradual gain. Those observations cannot measure audibility, hardware flash brightness or vendor-specific lock screens.

On a disposable emulator, the volume test changes the Android alarm slider while Sound & snooze stays open, verifies the new reading and restores the previous value. A separate case enters and leaves Total silence while Home remains visible. The shipping app only reads the level. A [simulated startup failure](screenshots/ring-retry.png) exercises Retry and Close. Both the back gesture and Close check for a live alarm again before leaving.

1. On a **physical phone**, record Android version, model, build, wake access, notification channels, volume and power mode. Start the two-minute sound test, cancel it and verify it disappears. Schedule a second one. Lock the device, take it offline, and verify the visible challenge and actual sound. Answer the hearing question yourself.
2. Repeat from an ordinary scheduled alarm. Test snooze, stop, time-zone changes, low volume, Do Not Disturb and normal battery restrictions. Stop and snooze must end both normal playback and the backup alert. Review notification-disabled behavior. Restore the original settings afterward.
3. Restart the phone after scheduling, with enough time to finish booting. Test before the first unlock and after it. Ensure an already solved occurrence stays solved. Record human hearing separately from Android reporting an active audio stream.
4. Test with the application process gone, without using Android’s Force stop. Force stop prevents normal alarm delivery. Do not depend on an emulator result for a specific manufacturer.

The offline emulator tests count active alarm players through [Android's playback API](https://developer.android.com/reference/android/media/AudioManager#getActivePlaybackConfigurations()). A control starts two players and checks the count as it rises to two and returns to zero. The remaining cases disable the sound service to check a single backup alert, recovery, snooze, stop and blocked notifications. A person must still confirm the sound on a physical phone.

## Family controls

On a new install, open Groups. No date should be preselected. Skip the question, restart, then reopen Groups. Confirm that only personal tools are available. On a fresh instance repeat for a child and for someone turning 18 tomorrow. The date must stay on the phone and disappear after submission. With a secure device lock, reset the choice in Settings and complete the adult path. Check that Back from the safety notice stays offline. Disable Groups, cancel the device credential prompt and verify that the choice remains locked. An unlocked, reset phone must ask the neutral question again. Test a signed-in handover with no pending personal alarm on a disposable phone first.

## Settings, views and larger groups

- Open **By category** with a large category, a second group and unassigned alarms. Scroll into the first group, collapse it from its pinned heading, then collapse all and reopen the app. Search for one of the hidden alarms, clear the search and edit an alarm into the closed group. Confirm the group's count and next time, the underlying alarm times, and Android's next alarm. Switch the layout between Cards and Compact with **Group by category** on, then open **Calendars → By event** and back. On an install that last used the old **By event** layout, confirm the one-time notice “Event alarms are now grouped in Calendars” appears once, opens Calendars, and stays dismissed.
- Update from 14 with a custom bubble. Confirm its message, background and next appearance survive and its text opacity is 100% at 1×. Change just the text to 75% and motion to 1.5×. Compare the pinned preview, full test and next actual reminder. The trip takes six seconds. Check reduced motion and confirm the next scheduled time is unchanged.
- Replay the introduction in **Settings → Alarm setup → Run setup guide**. Check both languages with Android's largest text, skipping before any permissions are requested. An in-place upgrade with existing alarms should go directly to Home.
- Follow the initial guide to the phone’s Do Not Disturb controls, return, skip a guide, switch the app language, and reopen the same guide from Tutorials. Check both English and Spanish.
- Connect two independent synthetic calendars. Give one a 15-minute lead, hide the other and reopen Agenda. Confirm the hidden calendar’s alarm still appears at its original time in Alarms. Show it again and compare both times. A failed read must preserve existing rows.
- Update with a reminder saved before style presets (for example dark blue, medium, 85% background). Open it: its look is unchanged and **Custom** shows. Tap each of the four styles, check that the message, schedule, persistent circle and position stay, then change one detail and confirm **Custom** returns. Save, restart and reopen. A new reminder starts as **Soft pill**. Check Spanish at Android's largest text.
- Create two reminders with different intervals, sizes, colors and text effects. Pause or delete one, restart and check the other. Try a full-screen picture and restore the default. Try every challenge silently. Decline the camera, try the fallback, then capture a photo and scan a test QR on a camera-capable device. No image or decoded link should leave the phone.
- Ask the assistant for a weekday alarm, change the lead, switch languages and choose a memory challenge. Verify a draft creates no Android alarm until the user reviews and saves. Try an ambiguous time and an unavailable calendar.
- Use three separate adult test accounts on an isolated service. Have the organizer add two guests. Accept separately, decline and re-invite one guest. Check only the organizer sees the complete roster. Schedule one alarm and verify three confirmations for the same occurrence, time and revision. Ring all three, snooze one, solve another and check the third is still ringing. Leave from one guest and make sure the other two retain the schedule. Use a separate pair for check-ins and shared calendars.
- First week: on a fresh install, let a real test alarm ring the next morning and stop it. Open Alarms and confirm the check-in names its time, sits below any "may not ring" warning and never appears while an alarm rings. Answer **Yes, it worked**, restart and confirm only the one-time bubble suggestion remains. On a second install, answer **Something went wrong** and confirm Alarm setup opens and **Email us** opens an empty draft with nothing attached. Check the evening capybara line (after 6 PM with a morning alarm) and the morning red panda line (after clearing an alarm) in both languages at 200% text. Solve the Memory challenge with and without **Remove animations**.
- Pause a weekday alarm until next Monday. Confirm Home and the widget show its Monday time, the row reads “Paused until”, and Android's next alarm is not before Monday. Restart the phone and change the time zone, then check again. Tap **Resume now** and confirm the next ordinary weekday returns. Repeat in Spanish at 200% text on a narrow screen.
- Turn on **Check I'm awake** for a test alarm a few minutes away, stop it, and leave the phone locked. After 5 minutes a quiet “Still awake?” notification appears; ignore it and confirm the alarm rings again a minute later, and that stopping it schedules nothing further. Repeat, tap **I'm up**, and confirm nothing rings. Restart the phone between the stop and the check once.
- Tap **+**, choose **+15 min** near midnight and save. Confirm the alarm rings the next day at that time, once, and appears in the list with Edit and Delete.
- Back up personal alarms and reminders to a file and an account. Verify the wrong passphrase changes nothing. Restore on a clean install and check the new items are paused. Repeat the restore without duplicating alarms. Confirm a live group remains unchanged and another account cannot see the backup. Remove the test backup and designated test accounts.

## Two Android phones and hosted staging

Use an approved, isolated HTTPS staging deployment with its own database. Leave Google disabled for password-only tests. Never point the fixtures at production. Build both phones with that staging origin and the same contact. For the synthetic calendar, use the debug build on two dedicated, empty emulators. Run the display scripts in separate terminals or interactive windows.

```sh
: "${ALARMOMENT_ORIGIN:?Set the approved staging origin}"
./scripts/ci.sh
./scripts/android-preview.sh --phone A
./scripts/android-preview.sh --phone B
```

Verify the AVD names, directories, account count and serials. Allow core alarm access in the guide on both devices. Seed phone A with `./scripts/seed-emulator.sh emulator-5580` and allow calendar access on A. Install `app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` with `adb -s SERIAL install -r -t` on both. Run the calendar flow on A first, then start the pair with fresh fictitious usernames. The following example uses phone A. For B use `emulator-5582` and swap the two names.

```sh
adb -s emulator-5580 shell am instrument -w -e isolated yes \
  -e class 'app.bridgealarm.BridgeFlowsTest#calendar' \
  app.bridgealarm.dev.test/androidx.test.runner.AndroidJUnitRunner

adb -s emulator-5580 shell am instrument -w -e isolated yes \
  -e testOrigin "$ALARMOMENT_ORIGIN" -e person alex -e other sam \
  -e class 'app.bridgealarm.GroupFlowsTest#account' \
  app.bridgealarm.dev.test/androidx.test.runner.AndroidJUnitRunner
```

Check each method for one executed, passing case. Use the group command with the following methods in order.

| Devices and methods | Check |
| --- | --- |
| A and B `account`, A `invite`, B `join` | A different account on each phone. The invitation is visible and requires acceptance. |
| B `memberAdds`, both `bothScheduled` and `repeatOverview` | Cancel writes nothing. Confirm schedules the same revision. Verify both phones acknowledge the actual time. |
| A `share`, B `receivedCalendar` | B sees neutral labels and times. A reuses personal rows. Check that changing a time while B is offline leaves the second acknowledgement pending. |
| B `observeMinute` and immediately A `testMinute` | Both ring. Snooze on B without stopping A. Complete the snooze before moving on. |
| A `friendRequest`, B `friendAccept` | Only A rings after acceptance. Ask for the code on A, run `friendReply` on B when the request arrives, and verify on A. Repeat separately with a declined request, offline backup and expired code. |
| A `rights`, B `checkReadOnly` | Revoking Add removes that control. A conflicting edit must keep the draft until reviewed. |
| A offline `leaveWhileOffline` and `stayGoneAfterRestart` | Disconnect A from the network first. Leaving clears only the shared alarms. No resurrection after restart. |
| Reconnect A, both `removalSynced` | The removal reaches the other phone. Personal alarms remain. |

Exercise report, blocking, account deletion in-app and the browser deletion page on distinct staging accounts. Verify results at the service and on both devices. When Google is enabled, also exercise login, cancellation, linking, reauthentication and browser deletion with designated Google test accounts. Remove test accounts and turn off test alarms when done. Record staging, production and Play review separately.
