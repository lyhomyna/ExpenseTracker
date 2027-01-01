# Tracker guide

English, offline Android app for independent UAH and EUR balances. See the [functional requirements](REQUIREMENTS.md), [design system](DESIGN_SYSTEM.md) and [interactive gallery](design/index.html) for version 0.16. Open the HTML file directly in a browser. The gallery uses sample data and simulates QR transfers and erasure. Edit design/expenses.fragment.html and run `node design/build.mjs` to rebuild the standalone page.

## Build on Windows

Use JDK 17 and Android SDK 37.2 with Build Tools 36.0.0 and 37.0.0. Set sdk.dir in local.properties to your local SDK path. The included Gradle wrapper downloads dependencies on the first build.

    .\gradlew.bat :app:test :app:assembleRelease

From the project root, sign and verify the APK in Windows PowerShell.

    .\scripts\sign-release.ps1
    .\scripts\verify-release.ps1

The scripts expect `.sdk` in the project root. The signed APK is `app/build/outputs/apk/release/Tracker-0.16.apk`. Debug builds have their own app ID. Do not distribute a debug build.

The first signing run creates a private PKCS12 key and a Windows DPAPI-protected password in %LOCALAPPDATA%\ExpenseTrackerSigning. Keep them private. The password is tied to your Windows account and machine. Back up the key and its password securely before moving machines. Another signing key cannot update an existing installation.

## Data model

Room stores UAH in expenses.db and EUR in expenses-eur.db. Amounts are integer kopiykas or cents. Switching via ⋮ → currency code returns to Expenses and remembers the choice without moving entries or fetching rates. Existing data stays in UAH. EUR starts empty. Dates are local calendar days stored as epoch days. Adjustments change the current balance without counting toward income or spending. Entries have stable identifiers for future sync. Sync runs only when requested. No account is required. Clearing app storage or uninstalling can erase the ledger.

## Using Tracker

Select a day by tapping or dragging across the daily bars. Tap a category to add an expense for that day. Save keeps the keypad open. Tap a row to change the amount or swipe left to remove it. Undo is available briefly. Delete for month permanently removes the category and its expenses in the displayed month after confirmation. It does not affect other initialized months.

Monthly income lists dated deposits. Balance adjusts the current total independently of spending and deposits.

Expenses ranks categories by spending on the selected day. Statistics ranks them by spending for the selected month or year. Highest amounts appear first. Ties and exports keep the original category order. In Month, select a slice or a category to highlight it. Long-press either to open the read-only expense sheet for that category and month. It lists the newest days first and breaks down daily totals with multiple expenses. Swipe down or tap Close to return. In Year, the dashed line shows the median for months with spending. Tap a past or current month column or its label to see the exact amount above the chart. Tap it again to restore the median. Long-press any past or current month column to open Month for that year and month. Returning home preserves the selected expense date.

See [DESIGN_SYSTEM.md](DESIGN_SYSTEM.md) for spacing, typography, component dimensions and theme rules.


## Monthly categories in 0.6

Schema 2 keeps Category IDs and adds ExpenseMonth and MonthlyCategory. The migration preserves the original catalog for every month containing entries and for the current month. The baseline row stores the original list for earlier dates. Opening an expense month or recording a transaction initializes that month from the nearest earlier snapshot, even when empty. Statistics is read-only. Reusing a category name reactivates the original ID without restoring deleted entries.

Run python tests/monthly_categories.py from the project root for the standalone SQLite checks.

## Wi-Fi sync

After running `cli/build.ps1`, copy just the binary for your OS and CPU from dist/{windows,linux,darwin}/{amd64,arm64}. Choose amd64 for Intel/AMD x64 and arm64 for Apple Silicon or Windows on ARM. On Linux and macOS use chmod +x tracker. No Go or Node installation is needed.

1. Connect both devices to the same private network. Ethernet on the computer works too. Open a terminal in a private folder for your reports.
2. Run tracker sync --from-phone if installed on PATH, .\tracker.exe sync in PowerShell or ./tracker sync on Unix. Allow the executable on your private network if prompted. If the displayed IP is wrong, set TRACKER_IP to the LAN IPv4 address and retry.
3. In Tracker, open the Expenses menu (⋮) and tap Scan QR, allow the camera and scan your terminal in portrait mode. Verify the IP and tap Send. On Android 17+ select the matching Tracker-PORT in the system picker. This requires multicast DNS (UDP 5353) and the new Go CLI. Guest Wi-Fi and client isolation can prevent discovery. No general Nearby devices grant is requested.
4. Wait for confirmation. The QR expires after three minutes. Press Ctrl+C to cancel. If a file is locked, close it and retry with a new QR.

During sync the CLI advertises the service name, LAN address and port using mDNS. The TLS certificate fingerprint and one-time token are only in the QR. Keep it private. The receiver accepts one authorized snapshot up to 32 MiB. The files on disk are unencrypted.

Sync exports the active ledger only. For EUR it replaces tracker-EUR.json and calculations-YYYY-EUR.ods for each year in the snapshot. Keep manual changes in separate copies. Unrelated years remain untouched. Each initialized month has its own sheet with daily amounts and totals. The CLI embeds styles and chart formatting from template.ods. Categories follow the phone order. Months with spending include a pie chart below the daily balance. Adjustments appear only when a daily adjustment is nonzero. Expenses are subtracted from the balance. Adjustments affect only the balance. Opening balances carry forward across years. The original tracker sync command still exports from the phone.

## Import a selected spreadsheet

    tracker sync --from-pc --file ./calculations-2026-EUR.ods

Save the workbook first. Choose the matching currency on the phone. Specify one file named calculations-YYYY-EUR.ods or calculations-YYYY-UAH.ods. Leave the currency code in A4 intact. Legacy calculations-YYYY.ods files are treated as UAH. The CLI reads all monthly sheets in the selected file and sends daily amounts and category names over a one-time HTTPS connection. Keep the QR private. Anyone with a copy can request the data while it is active.

Open Expenses → ⋮ → Scan QR. Choose Review and inspect the proposed changes before tapping Apply changes. Cancel leaves the ledger intact.

Use the Tracker template with English month tabs and day numbers in row 4. Use amounts with up to two decimal places. Income (Total +) and signed Adjustments use plain numbers. Each expense cell accepts a positive number or a sum of positive numbers such as `=302+99`. References, functions and other operators are unsupported. Start, End, Total -, Current balance and the summary below are ignored. Importing a single year does not reconstruct an opening balance from earlier years.

- Categories are matched by name ignoring case. Missing categories are added in sheet order for that month. Renaming creates a separate category. Removing a row does not delete the original.
- Blank inputs leave phone entries intact. Explicit zero clears the corresponding daily group after confirmation.
- Several expenses in the same category on the same day export as an addition formula. Tracker imports each term as a separate expense. An identical list preserves existing entries. A changed breakdown replaces the group even if its total stays the same. For a plain number, equal totals preserve individual transactions and a different nonzero total replaces the group with one entry. Review carefully if the phone has newer entries. Export a backup to a separate folder before importing.
- Changes are applied in one database transaction. If phone data changed during review, scan again.

## Manage data

New installations have no categories or transactions. Existing data survives an update. Tap ⋮ to show the currency selector, theme toggle and QR scanner. Hold ⋮ to open the erase confirmation. Only confirming Erase all data clears BOTH ledgers and preferences. Reopen Tracker to start empty. Computer files are untouched.

## CLI development

With Go 1.23.6 or newer, run go test ./... and go build -o tracker . from cli (use tracker.exe on Windows). Run cli/build.ps1 with PowerShell to build all six targets. Use tracker --license to list dependency licenses.
