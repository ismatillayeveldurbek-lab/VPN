# Tulpor VPN — qo'llanma

> Bu fayl ish davomida to'ldirib boriladi. Unga parollar va kalitlar yozilmaydi:
> ularni alohida, xavfsiz joyda saqlang.

## 1. Serverga ulanish
```bash
ssh root@SERVER_IP
```
- Parol yozilayotganda ekranda hech narsa ko'rinmaydi, bu normal.
- Parolni ~2 daqiqa ichida kiriting, aks holda server ulanishni uzadi (`Connection closed`).
- Parol esdan chiqsa: my.contabo.com → VPS → Manage → Reset password.
- **Muhim:** quyidagi barcha server buyruqlari faqat serverga ulangandan keyin yoziladi. Satr boshida `root@vmi3798686:~#` turishi kerak. Agar `C:\Users\...>` ko'rinsa, siz hali o'z kompyuteringizdasiz, avval `ssh` bilan ulaning.

## 2. VPN server
| Vazifa | Buyruq |
|---|---|
| O'rnatish / qayta o'rnatish | `curl -fsSL https://raw.githubusercontent.com/ismatillayeveldurbek-lab/VPN/feature/android-app/server/install.sh \| sudo bash` |
| vless:// havolani qayta ko'rish | `curl -fsSL …/install.sh \| sudo bash -s link` |
| Yangi qurilma uchun kalit | `curl -fsSL …/install.sh \| sudo bash -s add-user` |
| Xray holati | `systemctl status xray --no-pager` |
| Xray'ni qayta ishga tushirish | `systemctl restart xray` |
| Xray jurnali | `journalctl -u xray -n 50 --no-pager` |

## 3. Backend (hisob tizimi, admin panel)
| Vazifa | Buyruq |
|---|---|
| O'rnatish / yangilash | `curl -fsSL …/install.sh \| sudo bash -s backend` |
| Faqat obunachilar ulansin (doimiy havolalarni o'chirish) | `curl -fsSL …/install.sh \| sudo bash -s lock` |
| Admin parolini ko'rish | `grep ADMIN_PASSWORD /etc/tulpor/backend.env` |
| Admin parolini almashtirish | `sed -i "s\|^TULPOR_ADMIN_PASSWORD=.*\|TULPOR_ADMIN_PASSWORD=\"$(openssl rand -hex 12)\"\|" /etc/tulpor/backend.env && systemctl restart tulpor-backend` |
| Kirish kodlarini ko'rish (email ulanmaguncha) | `journalctl -u tulpor-backend -n 20 \| grep "LOGIN CODE"` |
| Holati | `systemctl status tulpor-backend --no-pager` |
| Qayta ishga tushirish | `systemctl restart tulpor-backend` |
| Jurnal | `journalctl -u tulpor-backend -n 50 --no-pager` |
| Sozlamalar fayli | `nano /etc/tulpor/backend.env`, keyin `systemctl restart tulpor-backend` |
| Ma'lumotlar bazasi (zaxira uchun) | `/var/lib/tulpor/tulpor.db` |

Admin panel: `https://SERVER_IP:8443/admin`, login `admin`.
Brauzer ogohlantirsa: **Advanced → Proceed**, yoki sahifada `thisisunsafe` deb yozing.

### Email (Brevo) orqali kirish kodlari
1. brevo.com: Settings → Senders → jo'natuvchi emailni tasdiqlash.
2. Settings → SMTP & API → SMTP: Login va yangi SMTP kalit (kalit bir marta ko'rsatiladi).
3. Serverda (buyruqlarni bittadan bajaring; kalit ekranda ko'rinmaydi va tarixga yozilmaydi):
   ```bash
   read -p "Brevo login: " U
   read -s -p "SMTP kalit: " K; echo
   sed -i -e 's|^TULPOR_SMTP_HOST=.*|TULPOR_SMTP_HOST="smtp-relay.brevo.com"|' -e "s|^TULPOR_SMTP_USER=.*|TULPOR_SMTP_USER=\"$U\"|" -e "s|^TULPOR_SMTP_PASS=.*|TULPOR_SMTP_PASS=\"$K\"|" -e 's|^TULPOR_SMTP_FROM=.*|TULPOR_SMTP_FROM="tulporvpn@gmail.com"|' /etc/tulpor/backend.env
   grep SMTP_PASS /etc/tulpor/backend.env | awk -F'"' '{print "Kalit uzunligi:", length($2)}'
   systemctl restart tulpor-backend
   ```
   Kalit uzunligi ~90 bo'lishi kerak (0 bo'lsa, kalit yozilmagan).
4. Kod kelmasa: `journalctl -u tulpor-backend -n 20 --no-pager | grep -i "send code"`. Agar `timeout` chiqsa, portni `2525` qilib ko'ring.
5. Brevo bepul tarifi: kuniga 300 ta xat.
6. **SMTP kaliti muddati:** 1 yil (keyingi muddat: 29.11.2027), yoki 90 kun ishlatilmasa bekor bo'ladi. Kodlar kelmay qolsa, Brevo → SMTP & API → yangi kalit yarating, `TULPOR_SMTP_PASS` ga yozing va backend'ni qayta ishga tushiring.
7. Jo'natuvchi: `Tulpor VPN <tulporvpn@gmail.com>`. Gmail manzil Brevo'da "freemail" deb ogohlantiriladi: xatlar spamga tushishi mumkin. Ishonchli yetkazish uchun o'z domeningizni olib, Brevo'da tasdiqlang (Senders, domains → Domains).

### Ilovadagi admin panel
Admin panel nafaqat brauzerda, balki **Tulpor ilovasida** ham bor:
1. Veb-panel → Sozlamalar → **Admin emaili** maydoniga o'z emailingizni yozing.
2. Ilovada shu email bilan kiring (Sozlamalar → Hisob).
3. Sozlamalarda **"Admin panel"** paydo bo'ladi: to'lovlar (chek rasmlari bilan), foydalanuvchilar, sozlamalar.

Boshqa foydalanuvchilar bu bo'limni ko'rmaydi, server ham ularga ruxsat bermaydi. Admin emailini almashtirsangiz, huquq darhol yangi emailga o'tadi.

### Admin panel → Sozlamalar
Karta raqami, karta egasi, tariflar, sinov muddati va xabar emailini **admin panelning "Sozlamalar" bo'limidan** o'zgartirasiz. O'zgarish darhol kuchga kiradi, serverni qayta ishga tushirish kerak emas. Bu qiymatlar serverdagi fayldagi (`backend.env`) qiymatlardan ustun turadi.

### To'lovlar (karta orqali + chek)
| Vazifa | Buyruq |
|---|---|
| Karta, tariflar, xabar emaili | `curl -fsSL …/install.sh \| sudo bash -s payment` |
| Hozirgi sozlamalar | `grep -E "PAY_\|PLANS\|ADMIN_EMAIL" /etc/tulpor/backend.env` |

- Tariflar formati: `kun:narx`, vergul bilan. Masalan `30:25000,90:65000,365:180000`.
- Foydalanuvchi ilovada tarif tanlaydi, kartaga pul o'tkazadi va chek rasmini yuklaydi.
- Admin panel → **To'lovlar**: chekni ko'rib, **Tasdiqlash** (obuna avtomatik uzayadi) yoki **Rad etish** (sababi bilan) ni bosasiz. Foydalanuvchiga email boradi.
- Chek rasmlari serverda saqlanadi: `/var/lib/tulpor/receipts/`.

### Yangi versiyani e'lon qilish (ilova ichidan yangilanish)
1. Admin panel (brauzer yoki ilova) → **Yangilanish** bo'limi.
2. **Universal APK** faylni tanlang (`TulporVPN-X.Y.Z-universal.apk` — barcha telefonlarda ishlaydi).
3. "Nima yangi" matnini yozing. Kerak bo'lsa **Majburiy yangilanish**ni belgilang (eski versiya yangilanmaguncha ishlamaydi).
4. **Yuklash va e'lon qilish**. Versiya raqami fayldan avtomatik o'qiladi; u hozirgisidan katta bo'lishi shart.

Foydalanuvchilar ilovani ochganda "Yangi versiya" oynasini ko'radi → **Yangilash** → **O'rnatish**. Birinchi marta Android "Noma'lum ilovalarni o'rnatish" ruxsatini so'raydi. Yangi APK albatta **o'sha imzo kaliti** bilan imzolangan bo'lishi kerak.
Fayl serverda: `/var/lib/tulpor/release/`.

### Sotuv funksiyalari (admin panel)
| Bo'lim | Nima qiladi |
|---|---|
| **Statistika** | Bugungi, 7 va 30 kunlik tushum; faol obunachilar; yangi foydalanuvchilar; 14 kunlik grafiklar |
| **Promo-kodlar** | Chegirma (%) yoki qo'shimcha kun beradigan kod; necha marta ishlatilishi va muddatini belgilaysiz; o'chirib qo'yish mumkin |
| **Sozlamalar → Valyuta** | Narxlar yonidagi yozuv: `rubl`, `₽` yoki `so'm` |
| **Sozlamalar → Telegram yordam** | Ilovadagi "Yordam" tugmasi va yuklab olish sahifasidagi havola (masalan `@tulpor_support`) |
| **Sozlamalar → Qurilmalar soni** | Bitta akkaunt nechta telefonda ishlaydi (standart 3). Ortiqchasi kirsa, eng uzoq ishlatilmagani chiqariladi |
| **Sozlamalar → Taklif bonusi** | Do'st taklif kodi bilan birinchi marta to'lasa, ikkalasiga shuncha kun (standart 7) |

- Obuna tugashidan **3 kun** va **1 kun** oldin hamda tugaganda foydalanuvchiga avtomatik email boradi.
- Foydalanuvchi o'z qurilmalarini ilovada ko'radi va keraksizini chiqarib yuboradi (Sozlamalar → Hisob).

### Yuklab olish sahifasi (reklama uchun havola)
- Manzil: `http://<server-IP>/` (sertifikat ogohlantirishisiz ochiladi).
- Sahifada logotip, narxlar, **APK yuklab olish** tugmasi, o'rnatish yo'riqnomasi va Telegram havolasi bor (o'zbekcha/ruscha).
- Tugma admin panel → Yangilanish'da e'lon qilingan oxirgi APK ni beradi.

### Bepul foydalanish yo'q
VPN faqat faol obunasi borlarga ishlaydi. Yangi foydalanuvchiga bepul kunlar berilmasligi uchun Admin panel → Sozlamalar → **Sinov muddati = 0**.

### Ma'lumotlar qayerda saqlanadi va zaxira nusxa
Hamma ma'lumot **o'zingizning serveringizda** (Contabo):
| Joy | Nima bor |
|---|---|
| `/var/lib/tulpor/tulpor.db` | Foydalanuvchilar, emaillar, obuna muddatlari, qurilmalar, to'lovlar, promo-kodlar, sozlamalar |
| `/var/lib/tulpor/receipts/` | Chek rasmlari |
| `/var/lib/tulpor/release/` | E'lon qilingan APK |
| `/etc/tulpor/backend.env` | Admin paroli, SMTP kaliti (maxfiy!) |
| `/usr/local/etc/xray/` | VPN (Xray) sozlamasi va kalitlari |

Zaxira nusxa olish (serverda) va kompyuterga yuklab olish (kompyuterdagi cmd oynasida):
```bash
curl -fsSL https://raw.githubusercontent.com/ismatillayeveldurbek-lab/VPN/feature/android-app/server/install.sh | sudo bash -s backup
```
```bash
scp root@<server-IP>:/root/tulpor-backups/<fayl-nomi>.tar.gz .
```
**Zaxira qayerda qoladi:**
1. **Serverda:** `/root/tulpor-backups/` papkasida (masalan `tulpor-2026-11-30_1405.tar.gz`). Oxirgi 10 tasi saqlanadi, eskilari o'zi o'chadi. Ko'rish: `ls -lh /root/tulpor-backups/`.
   Server buzilsa yoki Contabo hisobi yopilsa, bu nusxalar ham yo'qoladi, shuning uchun 2-qadam shart.
2. **Kompyuterda:** `backup` oxirida chiqqan `scp ...` qatorini **serverdan chiqib**, kompyuterdagi cmd oynasida (`C:\Users\LENOVO>` ko'rinib turganda) bajaring. Server parolini so'raydi. Fayl `C:\Users\LENOVO\` papkasiga tushadi.
3. **Qo'shimcha nusxa:** faylni Google Drive (faqat o'zingizga ochiq papka) yoki fleshkaga ko'chiring.

Zaxira faylida admin paroli va SMTP kaliti bor: uni hech kimga bermang. Haftada bir marta olib turing.

## 4. Ilova
- Ilova ochilganda avval email bilan kirish so'raladi, keyin asosiy ekran ochiladi. Serverlar hisobga avtomatik beriladi (qo'lda kiritish yo'q).
- Telefonda boshqa VPN yoqilgan bo'lsa, Tulpor ulanmaydi: Sozlamalar → VPN → boshqa ilova → "Doimiy VPN"ni o'chiring.
- Muammo bo'lsa: Tulpor → Sozlamalar → **"Ilova haqida" ni 5 marta bosing** → Ulanish jurnali ochiladi → Ulashish.
- **Imzo kaliti** (`tulpor-release.jks` va `keystore.properties`) faqat sizda saqlanadi. U yo'qolsa, ilovaning yangi versiyasini eski versiya ustidan o'rnatib bo'lmaydi.

## 5. Xavfsizlik qoidalari
- Parollar, SMTP kaliti, `vless://` havolalar va imzo kalitini **hech kimga yubormang**, ekran rasmlarida ham ko'rinmasin.
- Biror maxfiy narsa oshkor bo'lsa, darhol almashtiring: SMTP kalit (Brevo'da o'chirib, yangisini yarating), admin parol (yuqoridagi buyruq), server paroli (Contabo panel).
