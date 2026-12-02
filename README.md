# Bill Audit — Android app

Scan a bill (receipt) with your phone. The app reads every item, finds the full product name, sorts items into spending categories, and at the end of each month gives you an audit report you can export as a PDF. Amounts are in Canadian dollars.

## What it does

| Step | How |
|---|---|
| **Scan** | Take a photo of the bill, or pick one from your gallery. Text is read on the phone with Google ML Kit, so this step works offline. |
| **Read the bill** | Finds the store, date, items, discounts, weighed produce, subtotal, GST/HST/PST/QST and total. Then it checks that the items add up to the bill. |
| **Full product names** | Short receipt text like `PC BNLS SKNLS CHKN BRST` is turned into a real name. It tries, in order: names it already knows → produce codes (4011 = Bananas) → a **barcode lookup online** (Open Food Facts, Open Beauty Facts, Open Products Facts, UPCitemdb) → expanding the abbreviation and **searching by name online**. Each name it finds is saved, so the same product is only looked up once. The original bill text is kept with the item, and a 🔎 button opens a web search for that item. |
| **Categorize** | Groceries, Dining & Takeout, Household, Personal Care, Health & Pharmacy, Electronics, Clothing, Other. These are based on the product name, the online database's category and the store. When you move an item to a different category, the app **remembers** it for next time. If you rename an item, that's remembered too. |
| **Review** | Before saving, you see every item with its price and category and can fix anything. |
| **Month-end audit** | Shows the total spent, sales tax, spending per category with its share, the change from last month, and budgets (optional, set them under Categories). It also lists the largest items and your stores, plus **findings**: duplicate bills, bills whose items don't add up, tax above 15%, budgets exceeded, categories up 25% or more, price increases on things you've bought before, frequent purchases, large purchases, and too much left in "Other". |
| **PDF** | From the report screen, save the PDF or share it (email, Drive, WhatsApp…). |
| **Reminder** | On the 1st of each month you get a notification: "Your November audit is ready". Tap it to open the report. |

## Build and install (about 10 minutes the first time)

1. Install **Android Studio** (free) from developer.android.com/studio.
2. Unzip this folder, then in Android Studio choose **File → Open** and select the `BillAudit` folder.
3. Wait for "Gradle sync" to finish. The first sync downloads the libraries. If Android Studio offers to update the Android Gradle Plugin, you can accept.
4. To put the app on your phone:
   - On the phone, go to **Settings → About phone** and tap **Build number** 7 times to unlock Developer options. Then turn on **Settings → System → Developer options → USB debugging**.
   - Plug the phone in with USB, accept the prompt on the phone, pick your phone in the device list at the top of Android Studio, and press ▶ **Run**.
5. Or build an APK file you can copy to the phone: **Build → Build App Bundle(s) / APK(s) → Build APK(s)**. The file appears in `app/build/outputs/apk/debug/app-debug.apk`. Open it on the phone and allow "install unknown apps" when asked.

Requires Android 8.0 or newer.

## Tips for good scans
- Lay the bill flat in good light, and fill the frame with it.
- For long bills, take the photo from a bit further away so the whole bill is in one shot, or scan it in two parts and merge the items.
- Check the green ✓ or the red warning under the totals. If items don't add up, an item was missed or misread.

## Privacy
Bills, photos and reports are stored only on your phone. Only the product **code or short item text** is sent to the product-name services (never prices, stores or photos). With no internet connection, the app still works; it just keeps the bill's own text, with abbreviations expanded.

## Project layout
```
app/src/main/java/ca/billaudit/
  core/      Bill parsing, abbreviation expansion, categorizer, audit engine (plain Kotlin, unit-tested)
  data/      Room database, repository, online product-name lookup
  ocr/       ML Kit text recognition + photo storage
  pdf/       PDF report writer
  work/      Month-end reminder (WorkManager)
  ui/        Jetpack Compose screens: Home, Review bill, Audit report, Categories
app/src/test/  Unit tests for the core logic (sample Loblaws, Walmart and Tim Hortons bills)
```
Run the tests in Android Studio by right-clicking `app/src/test` and choosing **Run 'Tests'**.
