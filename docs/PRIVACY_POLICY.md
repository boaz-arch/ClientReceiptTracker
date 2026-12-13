> **DRAFT. Not legal advice.** A lawyer must review this before the app is published or sold.
> Replace every `[bracketed]` placeholder. The server publishes this file at
> `<PUBLIC_BASE_URL>/legal/privacy` when you deploy it.

# Support Visit: Privacy Policy

Last updated: [date]

**English** · Hebrew version below (עברית בהמשך)

## 1. Who we are

Support Visit ("the app", "the service") is provided by [Vendor legal name], [company number], [address]
("we", "us"). Contact for privacy questions: [privacy email].

The service is used by businesses ("customers") to record field-service visits. Each customer decides
which information about its own clients is entered. For that information the customer is the database
owner (controller), and we process it on the customer's behalf. For the account information of the
people who use the app, we are the controller.

## 2. What we collect

**People who use the app (technicians, managers, admins)**
- Email address, used to sign in with a one-time code and to send reports and invitations.
- Role in the company (admin, manager, technician) and company membership.
- Sign-in codes and session tokens. We store these only as one-way cryptographic hashes.
- If you turn on 2-step verification: the key shared with your authenticator app (stored encrypted)
  and your recovery codes (stored only as one-way hashes).

**Information the customer enters about its own clients and work**
- Client details: name, contact person, email, phone, address, hourly rate, notes.
- Visit records: date, start and end times, visit type, work description, parts used, billing amounts.
- The client's signature and, optionally, the technician's signature.
- Photos taken or attached during a visit.
- The PDF reports and monthly reports generated from the above.
- Receipts a user scans: the photo, date, store, business number, amounts, category and notes. Receipts
  are visible only to the person who added them (not to managers or admins), and are deleted with
  their account. The text is read on the phone; photos are not sent to any other service.
- Tasks (to-do items) and company profile: name, logo, address, company/VAT number, email template.

**Technical information (can be turned off in Settings → Privacy)**
- Crash reports: app version, Android version, phone model, and the technical stack trace (exception
  types and code lines only, with no messages and no content entered in the app).
- Anonymous usage counters: daily counts of events such as "visit submitted" per company, with no user
  identity and no content.

We do **not** collect location, contacts, advertising identifiers, or any data for advertising.

## 3. Why we use it (purposes and legal basis)

- To provide the service: sign-in, syncing visits between a company's phones, generating and emailing
  reports, team management (performance of our contract with the customer).
- To keep the service secure and prevent abuse, e.g. sending limits (legitimate interest).
- To fix crashes and understand which features are used (legitimate interest; you can opt out).
- To meet legal obligations.

## 4. Where it is stored

- **On the phone:** in the app's private storage, removed when the app is uninstalled or when you use
  *Settings → Clear data on this phone* or *Delete account*. It is not included in Google backups or
  phone-to-phone transfers.
- **On our server:** [hosting provider], [country/region]. Traffic is encrypted (HTTPS). Files are
  reachable only through short-lived signed links. Data of each company is kept separate from other
  companies.
- **Backups:** encrypted (AES-256) nightly backups, kept for 30 days.

## 5. Who we share it with

- **Email recipients the user chooses:** visit and monthly reports are emailed from our server to the
  addresses entered in the app (e.g. the client), through our email provider [SMTP provider].
- **Invoicing providers** (only if a customer turns this on): when a user creates an invoice, the
  monthly report's client and billing details are sent to the provider the customer connected (e.g.
  Green Invoice / Morning). Their privacy policy applies to that data.
- **Service providers** who host our server and send our email, under confidentiality obligations.
- **Authorities**, when required by law.

We do not sell personal data.

## 6. How long we keep it

- Visit, client and task data: as long as the customer's account is active, or until deleted in the
  app.
- **Deleting an account** (Settings → Delete account): the account is scheduled for deletion and can
  be restored by signing in again within 14 days. After that its visit reports, PDFs and photos are
  removed from the server and from the company's other phones, unless the user chose to keep them in
  the company's records. Copies in backups expire within 30 days after that.
- Crash reports: the most recent 5,000 reports across all customers. Usage counters: [period].
- Server logs: [period].

## 7. Your rights

Under the Israeli Protection of Privacy Law, 5741-1981 (including Amendment 13) and, where it applies,
the EU GDPR, you may ask to see, correct or delete personal data about you, and object to certain uses.
If your details were entered by a business that uses Support Visit (for example, you are one of its
clients), please contact that business first; we will help them respond. Otherwise contact us at
[privacy email]. You may also complain to the Israeli Privacy Protection Authority or, in the EU, to
your local data protection authority.

## 8. Security

Encryption in transit (HTTPS only), optional 2-step verification with an authenticator app, hashed sign-in codes and tokens, per-company separation, roles that
limit who sees what, an optional app lock (fingerprint, face or screen lock), encrypted backups, and
limits against abuse. No system is perfectly secure; we will notify customers and authorities about
serious incidents as the law requires.

## 9. Children

The service is for businesses and is not intended for anyone under 18.

## 10. Changes

We will post changes here and update the date above. For significant changes we will notify customers
by email or in the app.

---

# Support Visit: מדיניות פרטיות

עודכן לאחרונה: [תאריך]

> **טיוטה, אינה ייעוץ משפטי.** יש להעביר לבדיקת עורך דין לפני פרסום.

## 1. מי אנחנו

Support Visit ("האפליקציה", "השירות") מסופק על ידי [שם המשפטי של הספק], ח.פ. [מספר], [כתובת] ("אנחנו").
לפניות בנושא פרטיות: [כתובת דוא"ל].

השירות משמש עסקים ("לקוחות") לתיעוד ביקורי שירות. כל לקוח מחליט אילו פרטים על הלקוחות שלו נרשמים.
לגבי מידע זה הלקוח הוא בעל המאגר, ואנחנו מעבדים אותו עבורו. לגבי פרטי החשבון של המשתמשים באפליקציה, אנחנו
בעלי המאגר.

## 2. איזה מידע נאסף

**משתמשי האפליקציה (טכנאים, מנהלים, אדמינים)**
- כתובת דוא"ל, לכניסה עם קוד חד־פעמי ולשליחת דוחות והזמנות.
- תפקיד בחברה (אדמין, מנהל, טכנאי) והשתייכות לחברה.
- קודי כניסה ואסימוני התחברות. אנחנו שומרים אותם רק כגיבוב (hash) חד־כיווני.
- אם הפעלתם אימות דו־שלבי: המפתח המשותף עם אפליקציית האימות (נשמר מוצפן) וקודי השחזור (נשמרים רק כגיבוב חד־כיווני).

**מידע שהלקוח מזין על הלקוחות שלו ועל העבודה**
- פרטי לקוח: שם, איש קשר, דוא"ל, טלפון, כתובת, תעריף שעתי, הערות.
- ביקורים: תאריך, שעות התחלה וסיום, סוג ביקור, תיאור העבודה, חלקים, סכומי חיוב.
- חתימת הלקוח ולפי בחירה גם חתימת הטכנאי.
- תמונות שצולמו או צורפו בביקור.
- דוחות PDF ודוחות חודשיים שנוצרים מהמידע הזה.
- קבלות שמשתמש סורק: התמונה, תאריך, חנות, ח.פ., סכומים, קטגוריה והערות. הקבלות גלויות רק למי שהוסיף אותן
  (לא למנהלים או לאדמינים) ונמחקות יחד עם החשבון. הטקסט נקרא בטלפון; התמונות לא נשלחות לשירות אחר.
- משימות, ופרופיל החברה: שם, לוגו, כתובת, ח.פ./עוסק, תבנית דוא"ל.

**מידע טכני (אפשר לכבות בהגדרות ← פרטיות)**
- דוחות קריסה: גרסת האפליקציה, גרסת אנדרואיד, דגם הטלפון ומעקב טכני (סוגי שגיאות ושורות קוד בלבד,
  בלי הודעות ובלי תוכן שהוזן באפליקציה).
- מוני שימוש אנונימיים: ספירה יומית של אירועים כמו "ביקור נשלח" לכל חברה, בלי זהות משתמש ובלי תוכן.

**איננו אוספים** מיקום, אנשי קשר, מזהי פרסום או מידע לצורכי פרסום.

## 3. למה אנחנו משתמשים במידע

- כדי לספק את השירות: כניסה, סנכרון ביקורים בין טלפונים של החברה, הפקת דוחות ושליחתם בדוא"ל, ניהול צוות.
- כדי לשמור על אבטחת השירות ולמנוע ניצול לרעה, למשל מגבלות שליחה.
- כדי לתקן קריסות ולהבין באילו יכולות משתמשים (אפשר לבטל).
- כדי לעמוד בדרישות החוק.

## 4. היכן המידע נשמר

- **בטלפון:** באחסון הפרטי של האפליקציה. נמחק בהסרת האפליקציה, או דרך *הגדרות ← מחיקת הנתונים בטלפון*
  או *מחיקת חשבון*. המידע לא נכלל בגיבויי Google ולא מועבר לטלפון חדש.
- **בשרת שלנו:** [ספק האחסון], [מדינה/אזור]. התעבורה מוצפנת (HTTPS). קבצים נגישים רק דרך קישורים חתומים
  לזמן קצר. המידע של כל חברה נפרד מחברות אחרות.
- **גיבויים:** גיבוי לילי מוצפן (AES-256) שנשמר 30 יום.

## 5. עם מי המידע משותף

- **נמענים שהמשתמש בוחר:** דוחות ביקור ודוחות חודשיים נשלחים בדוא"ל מהשרת שלנו לכתובות שהוזנו באפליקציה
  (למשל הלקוח), דרך ספק הדוא"ל שלנו [ספק SMTP].
- **מערכות הפקת חשבוניות** (רק אם הלקוח הפעיל): ביצירת חשבונית נשלחים פרטי הלקוח והחיוב מהדוח החודשי לספק
  שהלקוח חיבר (למשל חשבונית ירוקה / Morning). מדיניות הפרטיות שלו חלה על מידע זה.
- **נותני שירות** שמארחים את השרת ושולחים את הדוא"ל שלנו, בכפוף לחובת סודיות.
- **רשויות**, כשהחוק מחייב.

איננו מוכרים מידע אישי.

## 6. כמה זמן המידע נשמר

- ביקורים, לקוחות ומשימות: כל עוד החשבון של הלקוח פעיל, או עד שנמחקו באפליקציה.
- **מחיקת חשבון** (הגדרות ← מחיקת חשבון): החשבון מתוזמן למחיקה ואפשר לשחזר אותו בכניסה מחדש תוך 14 יום.
  לאחר מכן דוחות הביקור, קובצי ה־PDF והתמונות שלו נמחקים מהשרת ומהטלפונים האחרים של החברה, אלא אם המשתמש
  בחר להשאיר אותם ברשומות החברה. עותקים בגיבויים פגים תוך 30 יום נוספים.
- דוחות קריסה: 5,000 הדוחות האחרונים מכל הלקוחות. מוני שימוש: [תקופה].
- יומני שרת: [תקופה].

## 7. הזכויות שלך

לפי חוק הגנת הפרטיות, התשמ"א-1981 (כולל תיקון 13), ובמקרים הרלוונטיים לפי ה־GDPR, אפשר לבקש לעיין במידע
עליך, לתקן או למחוק אותו, ולהתנגד לשימושים מסוימים. אם הפרטים שלך הוזנו על ידי עסק שמשתמש ב־Support Visit
(למשל אתה לקוח שלו), פנה קודם לאותו עסק; אנחנו נסייע לו להשיב. אחרת אפשר לפנות אלינו בכתובת [כתובת דוא"ל].
אפשר גם להגיש תלונה לרשות להגנת הפרטיות.

## 8. אבטחה

הצפנה בתעבורה (HTTPS בלבד), אימות דו־שלבי אופציונלי עם אפליקציית אימות, גיבוב של קודי כניסה ואסימונים, הפרדה בין חברות, תפקידים שמגבילים מי רואה מה,
נעילת אפליקציה אופציונלית (טביעת אצבע, פנים או נעילת מסך), גיבויים מוצפנים ומגבלות נגד ניצול לרעה. אין
מערכת מאובטחת לחלוטין; נודיע ללקוחות ולרשויות על אירועים חמורים כנדרש בחוק.

## 9. קטינים

השירות מיועד לעסקים ואינו מיועד למי שמתחת לגיל 18.

## 10. שינויים

נפרסם שינויים בעמוד זה ונעדכן את התאריך. על שינויים מהותיים נודיע ללקוחות בדוא"ל או באפליקציה.
