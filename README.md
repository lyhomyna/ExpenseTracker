# ExpenseTracker

Tracker is an offline Android app for tracking spending, income and a single UAH balance. Its optional CLI transfers data over your local network and creates OpenDocument spreadsheets. No account required.

## Install the CLI

Install [Go](https://go.dev/dl/) 1.23.6 or later. Clone or download this repository, then open a terminal in its root.

**Windows (PowerShell)**

```powershell
cd cli
go install .
$env:Path += ";$(go env GOPATH)\bin"
tracker --license
```

**macOS and Linux (zsh or bash)**

```sh
cd cli
go install .
export PATH="$(go env GOPATH)/bin:$PATH"
tracker --license
```

The PATH change lasts for this session. Add the same directory to your user PATH for future terminals. If you set GOBIN, use that directory instead.

## Sync

Connect both devices to the same private network. Open a terminal in a private folder for your reports.

**Export from Android**

```sh
tracker sync --from-phone
```

In Tracker, open **Expenses → ⋮ → Scan QR**, scan the terminal code, check the address and tap **Send**. If prompted, select the matching **Tracker-PORT** service.

Exports overwrite `tracker.json` and `calculations-YYYY.ods` for each included year. These files are unencrypted. Keep backups and edits in a separate folder.

**Import an edited workbook**

```sh
tracker sync --from-pc --file ./calculations-2026.ods
```

Replace the year with yours. Scan the new QR code, tap **Review**, then **Apply changes**. Blank cells leave existing entries intact. A zero clears that day's entries for the row.

Keep QR codes private. They expire after three minutes. Press Ctrl+C to cancel.

## Android and development

With JDK 17 and Android SDK 37.2 configured, run `./gradlew :app:assembleDebug` (Windows uses `.\gradlew.bat :app:assembleDebug`). Run `go test ./...` inside `cli` for CLI tests.

See the [guide](GUIDE.md) for signing, spreadsheet rules and sync troubleshooting.

## License

[MIT](LICENSE) · [CLI dependency licenses](cli/LICENSES.txt)
