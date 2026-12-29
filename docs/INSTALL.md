# Pochette: getting started

Pochette is an Android app for the Pocket recorder. It fetches your recordings,
plays them, writes down what was said and tells the speakers apart, all on the
phone. A small companion shows the same notes on your Mac.

You need an Android phone with Android 10 or newer (any Pixel from the 3 on),
about 1 GB of free space, and your Pocket.

## 1. Put the app on the phone

1. On the phone, open
   **[github.com/EricJMcDermott/pocket-libre/releases](https://github.com/EricJMcDermott/pocket-libre/releases)**
   and tap `Pochette-Android.apk`. It is about 660 MB because the speech model
   is inside, so use WiFi.
2. Open the downloaded file. Android asks whether your browser may install
   apps: tap **Settings**, switch on **Allow from this source**, go back, tap
   **Install**. You can switch it off again afterwards.
3. Open **Pochette**.

If the release page is empty, a Mac can fetch the file instead. Paste this into
Terminal, then send the file from your Downloads folder to the phone:

```bash
curl -fsSL https://raw.githubusercontent.com/EricJMcDermott/pocket-libre/cursor/android-companion-app-c675/desktop/get-apk.sh | bash
```

**You already have "Pocket Libre" 1.0?** Don't remove it. Install Pochette over
it the same way: it's the same app with a new name, and every recording, note
and setting stays.

## 2. Hear your first recording

1. Tap **Connect your Pocket** and follow the four short steps. Android asks
   whether Pochette may find nearby devices: allow it.
2. Keep the Pocket next to the phone. The newest recording arrives first.
3. Tap it, then the big play button.

No Pocket at hand? In the library, choose **Add from a file** and pick any audio
file.

**The Pocket was used with another app before?** It keeps the first key it was
given and refuses everybody else. Pochette tells you so and changes nothing.
Only a reset with the Pocket's own button opens it again, and *a reset can erase
what is still on it*. Fetch those recordings with the old app first.

## 3. Read, search, write notes

- **Transcript** shows who said what. Tap a line to hear it. Press and hold it to
  add it to your tasks, bookmark, copy or correct it, or ask Claude about it. Tap
  a speaker's name to change it everywhere in that recording.
- The magnifier in a transcript finds a word in it. The one in the library
  searches everything.
- **Notes** has Claude's summary at the top once you've asked for one, then the
  action items. Tap **+** to keep a suggestion as a task. **Add a personal
  note** is below.
- **Ask** answers questions about a recording, with your own Claude key.
- Tags sort recordings. They stay on the phone. If you have recordings in
  several languages, the library can show one language at a time.

Writing down speech takes time and battery, more so for long recordings. You can
leave the app meanwhile; a notification shows how far it is.

If a transcript came out in the wrong language, tap the language under the
recording's title and choose the right one.

## 4. Your Mac

Works with macOS 10.15 or newer. A MacBook from 2014 can have macOS 11 Big Sur.

1. On the Mac, open **Terminal** (press ⌘ and space, type `Terminal`, press
   Return). Paste this line and press Return. The line starts with `curl`.

   ```
   curl -fsSL https://raw.githubusercontent.com/EricJMcDermott/pocket-libre/main/desktop/install.sh | bash
   ```

   It needs no password and no other software. After a minute Pochette opens in
   the browser. Later, start it from **Applications**.
2. If the Mac asks whether Python may accept incoming connections, choose
   **Allow**. Otherwise the phone can't reach it.
3. Click **Connect a phone**. A picture with a code appears.
4. On the phone: **Settings**, **Your Mac**, **Scan the code**. No camera?
   Tap **Type it in instead** and copy the address and code next to the picture.
5. On the Mac, click **Allow**.

Both have to be on the same WiFi. Notes, titles, transcripts and tasks then
travel within seconds while both are open, and each side keeps working without
the other. Audio goes to the Mac only if you switch on **The audio too**. If the
same thing was changed on both sides at once, both versions are kept and you
choose.

To update, paste the same line again. To remove the program and keep the notes:

```
curl -fsSL https://raw.githubusercontent.com/EricJMcDermott/pocket-libre/main/desktop/install.sh | bash -s -- --uninstall
```

### Summaries on the Mac (optional)

The Mac can write summaries and to-dos itself, with Qwen3.5 35B-A3B. No account,
no key, and the transcript stays on your WiFi.

It needs macOS 11, 16 GB of memory and 13 GB of free disk space. Intel Macs need
a processor with AVX2, as in the 2014 MacBook Pro. Paste into **Terminal**.
Keep the spaces around `--`, so the end of the line is `bash -s -- --with-llm`:

```
curl -fsSL https://raw.githubusercontent.com/EricJMcDermott/pocket-libre/main/desktop/install.sh | bash -s -- --with-llm
```

If Apple's Command Line Tools are missing, a window offers them. Install them,
then paste the line again. It builds `llama-server` and downloads the model
(10.7 GB). After an interruption, paste it again: the download goes on where it
stopped.

On the phone, open a recording and tap **Summarise on your Mac**. Your Mac works
on one recording at a time; others wait. You can leave the app meanwhile. German,
Italian and English are tested. To-dos link to the line where they were said.
Summaries can contain mistakes, so check what matters in the transcript.

To have it happen by itself, switch on **Settings**, **Your Mac**, **Summarise
every new recording**. Each recording transcribed from then on is sent once the
speakers are known, one at a time. If your Mac isn't there, it waits until both
are open on the same WiFi. Recordings that already have a summary are left
alone, and older ones without one can be done by hand. Recordings marked **Never
send to Claude** are included, since nothing leaves your WiFi.

The model takes about 12 GB of memory. It loads when a recording needs it and is
unloaded after three minutes without work. With 16 GB, close large programs
first. **Offline AI** in Pochette on the Mac shows its state, loads it and stops
it. So does Terminal:

```bash
cd ~/Library/Application\ Support/Pocket\ Libre/program
./llm status        # or start, stop, remove
./llm setup --idle-seconds 600 --port 8750
```

`remove` deletes the model and keeps your notes. Updating Pochette keeps the
model.

## 5. Claude (optional)

Everything above works without it. With it you get summaries and can ask
questions. Once everything is installed, it's the only part that uses the
internet, and only when you tap.

1. Open [console.anthropic.com](https://console.anthropic.com) and sign in. Add
   a little credit under **Billing**.
2. Under **API keys**, create a key and copy it.
3. In Pochette: **Settings**, **Claude**, paste it, **Check that it works**.

The transcript you choose is sent to Anthropic. Never the audio, your notes or
other recordings. You see what is sent before it goes. A recording can be kept
out for good: open it, **⋮**, **Never send to Claude**. The key is encrypted on
the phone and never goes to the Mac. Such a recording can still be summarised
on your Mac.

## 6. Storage

**On the Pocket.** Fetching never deletes anything there. To make room, open the
Pocket screen (the recorder symbol in the library) and tap **Free up space**. It
offers what is already on your phone and lets you choose. Before each one is
deleted, its copy on the phone is checked; afterwards the Pocket is asked again
to be sure it's gone. Keep the Pocket close until it says it's done.

When you delete a single recording in the app, a switch asks whether to
**delete it on your Pocket as well**. It is off unless you turn it on. Left off,
the recording stays on the Pocket and isn't fetched again. Changed your mind?
**Fetch deleted recordings again** is on the Pocket screen.

**On the phone.** An hour of audio takes 15 to 30 MB.

## 7. Keep copies

- One recording: open it, tap the share symbol, choose audio, notes or
  subtitles. The audio is the original file, unchanged.
- Everything: connect the Mac and switch on **The audio too**. That is a second
  copy of your library.

The app keeps its data out of Google's phone backup, so **a new or reset phone
starts empty**. Make sure the Mac has the audio, or export what matters, before
you change phones or uninstall the app.

## 8. When something is wrong

| What you see | What helps |
| --- | --- |
| The Pocket isn't found | Press its button once and keep it near. Close the official Pocket app on every phone. |
| Fetching stops | **Cancel** works at once. Tap **Fetch recordings** again; what has arrived stays. One unreadable recording no longer holds up the rest. |
| Fast transfer over WiFi fails | Pochette goes on over Bluetooth by itself. |
| Your phone was replaced or the app removed | The new app has no key for the Pocket. It has to be reset with its button, which can erase it. |
| The Mac doesn't answer | Same WiFi? Pochette open on the Mac? Python allowed in the Mac's firewall settings? |
| The Mac doesn't offer summaries | **Settings**, **Your Mac** on the phone says whether the model is set up. |
| "Memory ran out" | Close browsers and other large programs on the Mac, then tap **Try again**. |
| Another program uses port 8740 | On the Mac: `./llm setup --port 8750` in the folder above. |
| The app closed by itself | Open **Settings**. At the bottom, **Copy last crash log** appears. Paste it into a message to whoever helps you. It holds technical lines, no recordings and no notes, and is sent nowhere by itself. |
| "App not installed" during an update | The file is damaged or signed by somebody else. Download it again. Don't uninstall the old app to get past this: that deletes its recordings. |
