# WakiTaki — حسابرسی کامل زنجیرهٔ ارسال و دریافت صدا

تاریخ: 2026-12-25 · نسخهٔ مربوطه: 0.1.13

این سند تمام مسیر صدا را از میکروفون تا اسپیکر در حالت آفلاین/محلی و آنلاین بررسی می‌کند،
هر عیب را با محل دقیق کد، علت، اثر و وضعیت رفع مستند می‌سازد.

---

## زنجیرهٔ کامل (و وضعیت هر حلقه)

```
[AudioRecord] → captureLoop (20ms PCM) → MediaCodec encode → SenderKeyManager.encrypt
   → transport.sendMedia → LocalHostServer.handleBinary (floor + fan-out)
   → WsEvent.MediaReceived → SessionController.decryptAndSubmit → JitterBuffer
   → MediaCodec decode → AudioTrack.write → اسپیکر
```

---

## عیب‌های تأییدشده و رفع‌شده در این نسخه

### A-1 — رقابتِ رشته‌ها در `JitterBuffer` (داده از دست می‌رفت / صدا بریده می‌شد)
- **محل**: `core/audio/.../jitter/JitterBuffer.kt`
- **علت**: `push` از `submitEncoded` (دیسپچر `Default`) و `pop` از `playbackLoop` (دیسپچر `IO`)
  به‌طور هم‌زمان به یک `ArrayDeque` و فیلدهای `targetDepth`/`underflowStreak`/`overflowStreak`
  بدون قفل دسترسی داشتند.
- **اثر**: در ۵۰ فریم/ثانیه، حذف/افزودن هم‌زمان → `ConcurrentModificationException`،
  فریم گم‌شده یا شمارش نادرست عمق بافر → بریدگی و گاهی سکوت کامل.
- **رفع**: `@Synchronized` روی `push`، `pop`، `clear` و getterها.

### A-2 — ارسال بیش از یک کوروتین برای هر بسته → خارج از ترتیب رسیدن به بافر
- **محل**: `app/.../session/SessionController.kt` (`onMedia`)
- **علت**: پیش‌تر برای هر `WsEvent.MediaReceived` یک `scope.launch` روی `Dispatchers.Default`
  (چندرشته‌ای) ساخته می‌شد؛ دو بستهٔ مجاور می‌توانستند با ترتیب معکوس رمزگشایی و به بافر برسند.
- **اثر**: Opus/AAC فریم‌ها را جابه‌جا دکود می‌کرد → همهمه/لرزش صدا حتی با رسیدن کامل بسته‌ها.
- **رفع**: یک مصرف‌کنندهٔ تکی و ترتیبی از طریق `Channel<WsEvent.MediaReceived>(256, DROP_OLDEST)`
  به نام `decryptAndSubmit`؛ ترتیب ورود حفظ می‌شود.

### A-3 — `presentationTimeUs = 0` برای تمام فریم‌ها در کدک
- **محل**: `core/audio/.../codec/MediaCodecCodec.kt` (`encode`/`decode`)
- **علت**: هر بسته ورودی با PTS برابر صفر به MediaCodec تحویل داده می‌شد.
- **اثر**: برخی پیاده‌سازی‌های MediaCodec (برخیQualcomm/MediaTek Opus و AAC)
  PTS یکسان را بستهٔ تکراری/دیررس تلقی کرده و خروجی Produce نمی‌کنند؛ کدک «گیر کرده» به نظر می‌رسد.
- **رفع**: شماراندهٔ تک‌نواخت `nextEncodePtsUs`/`nextDecodePtsUs` با گام ۲۰٬۰۰۰ میکروثانیه.

### A-4 — مسابقهٔ subscribe/send در جستجوی باندل کلید (`BundleOffer` گم می‌شد)
- **محل**: `core/network/.../impl/LocalPreKeyBundleDirectory.kt` (`bundleFor`)
- **علت**: ابتدا `BundleRequest` فرستاده می‌شد و سپس `transport.events.first { … }` شروع به گوش‌دادن
  می‌کرد. از آن‌جا که `events` یک `SharedFlow(replay = 0)` است و میزبان محلی روی loopback
  در کمتر از ۱ میلی‌ثانیه پاسخ می‌دهد، پاسخ می‌توانست پیش از subscribe برسد و برای همیشه گم شود.
- **اثر**: `TIMEOUT after 4000ms` → `NO prekey bundle` → `distribute: built 0/1 envelopes`
  → هیچ کلید فرستنده‌ای به گیرنده نرسید → سکوت کامل، در حالی که سوکت متصل نشان می‌داد.
- **رفع**: `async(start = CoroutineStart.UNDISPATCHED)` پیش از `send()`؛ گوش‌دادن قطعاً قبل از ارسال فعال است.

### A-5 — مصرفِ پنجرهٔ replay پیش از احراز هویت AEAD
- **محل**: `core/security/.../group/SenderKeyManager.kt` (`decryptMedia`)، `Primitives.kt` (`ReplayWindow`)
- **علت**: `window.accept(seq)` پیش از `aesGcmDecrypt` فراخوانی می‌شد.
- **اثر**: یک بستهٔ خراب/جعلی با sequence بالا، `highest` را جلو می‌برد و تمام بسته‌های
  معتبر بعدی را «خیلی قدیمی» رد می‌کرد → سکوت دائمی پس از یک بستهٔ بد.
- **رفع**: `wouldAccept` (غیرتغییردهنده) پیش از دکود، و `accept` تنها پس از تأیید موفق AEAD،
  هر دو داخل `synchronized(window)`.

### A-6 — قفلِ کف صحبت بر اثر انقضای پردازش‌نشدهٔ lease
- **محل**: `core/network/.../localhost/LocalFloorController.kt` (`expireIfDue`) و `LocalHostServer.kt` (`handleBinary`)
- **علت**: `expireIfDue` تنها یک کامنت خالی بود و `LocalHostServer` نه `renewLease` را روی ترافیک صدا
  فرا می‌خواند و نه انقضای lease را پردازش می‌کرد.
- **اثر**: (۱) سخنران فعالی که بیش از ۶۰ ثانیه صحبت می‌کرد در میان جمله کف را از دست می‌داد؛
  (۲) دستگاهی که بدون `floor.release` می‌مرد، کف را برای همیشه مسدود می‌کرد و بقیه در صف می‌ماندند.
- **رفع**: `expireIfDue` اکنون واقعاً holder منقضی‌شده را ارتقا می‌دهد؛ میزبان در هر بستهٔ مجاز
  `floor.renewLease` را فرا می‌خواند (ضربان فعالیت صدا).

### A-7 (نسخهٔ 0.1.12) — سه عیب پیشین که از لاگ میدانی استخراج شد
1. `SenderKeyManager.nextSequence`: `merge` مقدار *قبلی* را برمی‌گرداند → تمام بسته‌ها `seq=2`،
   `ReplayWindow` پس از دو بسته بقیه را رد می‌کرد. با `compute` اتمی اصلاح شد.
2. `NetworkModule.syncState` / `LocalPreKeyBundleDirectory` / `SecureSessionManager`:
   `mergedState` می‌توانست `DISCONNECTED` بماند در حالی که سوکت متصل بود → جستجوی باندل
   با «local transport not connected» متوقف می‌شد. با خواندن وضعیت ترانسپورتِ فعال و
   حذف پیش‌شرط وضعیتی اصلاح شد.
3. شمارندهٔ واقعی توان عملیاتی (`DiagLog.tick`) جای خطوط نمونه‌برداری‌شده را گرفت تا ۵۰ fps
   دیگر به‌اشتباه ۱ بسته/۲ ثانیه دیده نشود.

---

## موارد بررسی‌شده و سالم تشخیص‌داده‌شده (بی‌عیب)

| حلقه | نتیجه | شاهد |
|---|---|---|
| مجوز و باز کردن میکروفون | سالم | `AudioRecord ready: state=INITIALIZED`, `mic frame #300 rms=7036` |
| کدگذاری (Encode) | سالم post-fix | `encoded frame bytes=61`, PTS تک‌نواخت |
| رمزنگاری گروهی (AES-GCM + nonce + AAD) | سالم | تطابق `NonceDeriver.mediaAad` با سرآیهٔ سیمی ۲۴ بایتی |
| رلهٔ میزبان (`handleBinary`) | سالم | بدون throttle، fan-out فوری؛ شمارندهٔ `media.relay` |
| توزیع کلید فرستنده (X3DH + DoubleRatchet) | سالم post-A-4 | `PairwiseSessionRoundTripTest` |
| پخش (`AudioTrack`, LOW_LATENCY) | سالم post-A-1/A-2/A-3 | ترتیب و PTS تضمین‌شده |

---

## محدودیت‌های طراحی (عیب نیست، باید دانست)

- **نیمه‌دوپلکس (Half-duplex)**: تنها یک نفر در هر لحظه کف صحبت را دارد؛ «صحبت هم‌زمان» طبق معماری
  پشتیبانی نمی‌شود و این رفتار عمدی است.
- **مهلت ۶۰ ثانیهٔ کف**: با ضربان activity در A-6، تا زمانی که سخنران فعال است lease تمدید می‌شود؛
  پس از سکوت طولانی، کف آزاد و به نفر بعدی در صف داده می‌شود.
- **تحویل کلید هنگام فشردن دکمه**: کلید فرستنده هنگام شروع ارسال به اعضای فعلی کانال پخش می‌شود؛
  عضوی که پس از آن بپیوندد، کلید را در اولین ارسال بعدی فرستنده دریافت می‌کند.
- **رمزنگاری انتها-به-انتها**: میزبان محلی صرفاً رلهٔ کور است و کلیدهای رسانهٔ گروهی را ندارد (§2.2).

---

## نحوهٔ تأیید میدانی

پس از نصب نسخهٔ 0.1.13، یک بار صحبت کنید و «خروجی گزارش عیب‌یابی» را بفرستید.
بخش `---- throughput (counted, not sampled) ----` باید نشان دهد:

```
media.tx:        total=…  lastSecond≈50/s  peak≈50/s
media.host.in:   total≈media.tx
media.relay:     total≈media.tx
media.rx:        total≈media.tx
```

هم‌نرخ بودن این چهار شمارانده به معنای سالم بودن کامل زنجیره است؛ افت ناگهانی هر یک،
محل دقیق افت را مشخص می‌کند.
