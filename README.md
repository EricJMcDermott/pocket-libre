# Pocket Libre for Android: the app file

GitHub takes no file over 100 MB, so the signed app is stored here in parts.
On a Mac or Linux computer this downloads it, puts it together and checks it:

```bash
curl -fsSL https://raw.githubusercontent.com/EricJMcDermott/pocket-libre/cursor/android-companion-app-c675/desktop/get-apk.sh | bash
```

`PocketLibre-Android.apk` is then in your Downloads folder.
On Windows, download all parts into one folder and run
`copy /b PocketLibre-Android.apk.part-* PocketLibre-Android.apk`.
