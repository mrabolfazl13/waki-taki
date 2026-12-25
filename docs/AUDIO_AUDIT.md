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

---

# پیوست میدانی ۲ — گزارش نسخهٔ ۰.۱.۱۳ (۲۰۲۶-۱۲-۲۵ ۱۵:۳۵) و رفع در نسخهٔ ۰.۱.۱۴

## چه چیزی در لاگ اثبات شد؟

این لاگ کل زنجیرهٔ رمزنگاری و شبکه را از بابت صحت **بری از ابتدا** اثبات کرد:

| مرحله | شاهد در لاگ | نتیجه |
|---|---|---|
| میکروفون | `mic frame #100 rms=6095 peak=16760` | سالم |
| توزیع کلید فرستنده | `built 1/1 envelopes` و `envelope accepted ... (ct=217)` | سالم |
| یکنواختی شمارنده | `seq=1..762` | سالم |
| رمزگشایی در گیرنده | `media.rx: total=762 lastSecond=51` و `decryptMedia: OK seq=... bytes=61` | سالم |
| رمزگشایی کدک صدا | `packetsDecoded=0` و صدها خط `decode: rebuilding playback codec` | **معیوب** |

یعنی هم‌نرخ بودن `media.tx` و `media.rx` لازم است اما **کافی نیست**: بسته می‌تواند
با موفقیت رمزگشایی شود ولی کدک صدا از آن هیچ نمونه‌ای بیرون ندهد.

## عیب‌های جدید تأییدشده

### A-7 — کدک MediaCodec Opus در گیرنده (شیائومی Android 13) صفر PCM تولید می‌کند
بسته‌های ۶۱ بایتی معتبر (فریم ۲۰ms Opus با نرخ ۲۴kbps = ۶۰ بایت + ۱ بایت TOC) به دکودر داده
شدند و حتی یک فریم هم پخش نشد. علاوه بر آن بسته‌های ۳ بایتیِ سکوت (`rms=0` در ۵ فریم اول هر
فشردن) وارد دکودر می‌شدند.

### A-8 — طوفان بازسازی کدک (Decoder rebuild storm)
منطق بازیابی کدک، «خروجی خالی» را به نشانهٔ خرابی کدک تلقی می‌کرد و پس از ۸ مورد کدک را
از نو می‌ساخت. در عمل: کدک بسته‌های در صف و وضعیت داخلی‌اش را از دست می‌داد، هر بازسازی
حدود ۳۵۰–۴۰۰ms طول می‌کشید (بیش از ۱۷ دورهٔ زمانی فریم) و در تمام این مدت بسته‌های واقعی
هم ریخته می‌شدند → حلقهٔ بی‌پایان `packetsDecoded=0`.
**رفع:** حذف کامل `MediaCodec` از مسیر صدا و جایگزینی با `ImaAdpcmCodec` خالص Kotlin
(۴ بیت ADPCM استاندارد صوتی، هر بسته ۴۸۴ بایت برای ۲۰ms و شامل predictor/index خودش است،
هر بسته مستقل دیکد می‌شود و `decode` همیشه دقیقاً ۹۶۰ نمونه برمی‌گرداند). منطق rebuild
دکودر/انکودر نیز به‌کلی حذف شد.

### A-9 — کندی دوبرابری پخش (`WRITE_BLOCKING` + `delay(20)`)
در `playbackLoop` پس از `AudioTrack.write(..., WRITE_BLOCKING)` که خودش با سرعت سخت‌افزاری
صوت مسدود می‌شود، یک `delay(20)` هم اضافه شده بود؛ مصرف بافر تا ۲ برابر کندتر از نرخ رسیدن
فریم‌ها (۵۰ فریم/ثانیه) می‌شد، بافر jitter پر و سرریز می‌شد و بسته‌ها drop می‌شدند.
**رفع:** حذف `delay` اضافی و سپردن تنظیم سرعت به خود `AudioTrack`.

### A-10 — «نوبت صحبت» به‌اشتباه خطای قرمز و عدم ادامهٔ مکالمه
وقتی کاربر دیگری کف صحبت را داشت، سرور پاسخ `floor.denied reason=queued queue=1` می‌داد
و کنترلر آن را `Result.failure` برمی‌گرداند → لاگ `[E] PTT press FAILED` و پیام خطای
«کف صحبت رد شد»؛ حتی اگر لحظهٔ بعد کف به کاربر داده می‌شد هیچ اتفاقی نمی‌افتاد.
**رفع:** در صورت داشتن `queuePosition`، وضعیت `FloorState.Queued` حفظ می‌شود (UI از قبل
«در صف صحبت (نوبت X)» را نمایش می‌دهد)، `press` موفق برمی‌گرداند و به محض دریافت
`FloorGranted` (مشروط به نگهداشته‌شدن دکمه و تغییر نکردن کانال) ارسال خودکار آغاز می‌شود.
همچنین رقابت subscribe-before-send در `press` نیز رفع شد (اشتراک `UNDISPATCHED` پیش از
ارسال درخواست کف تا پاسخ سریع loopback گم نشود).

### A-11 — تأخیر طولانی اتصال ترانسپورت محلی (دقیقه‌ها در وضعیت RECONNECTING)
در لاگ از ۱۵:۳۲:۲۲ تا ۱۵:۳۴:۲۲ سوکت محلی `DISCONNECTED` بود و PTT با `Transport unavailable`
رد می‌شد. علت، تایم‌اوت handshake ۱۲ ثانیه‌ای و backoff توان ۲ تا سقف ۳۰ ثانیه در برابر IP
منقضی‌شدهٔ میزبان بود. **رفع:** تایم‌اوت handshake محلی به ۴ ثانیه و سقف backoff محلی به
۳ ثانیه کاهش یافت.
