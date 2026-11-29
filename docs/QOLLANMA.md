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
| Admin parolini ko'rish | `grep ADMIN_PASSWORD /etc/tulpor/backend.env` |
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
3. Serverda `nano /etc/tulpor/backend.env`:
   ```
   TULPOR_SMTP_HOST="smtp-relay.brevo.com"
   TULPOR_SMTP_PORT="587"
   TULPOR_SMTP_USER="<Brevo login>"
   TULPOR_SMTP_PASS="<SMTP kalit>"
   TULPOR_SMTP_FROM="<tasdiqlangan email>"
   ```
   Saqlash: Ctrl+O, Enter. Chiqish: Ctrl+X. Keyin: `systemctl restart tulpor-backend`.
4. Kod kelmasa: `journalctl -u tulpor-backend -n 20 --no-pager | grep -i "send code"`. Agar `timeout` chiqsa, portni `2525` qilib ko'ring.
5. Brevo bepul tarifi: kuniga 300 ta xat.
6. **SMTP kaliti muddati:** 1 yil (keyingi muddat: 29.11.2027), yoki 90 kun ishlatilmasa bekor bo'ladi. Kodlar kelmay qolsa, Brevo → SMTP & API → yangi kalit yarating, `TULPOR_SMTP_PASS` ga yozing va backend'ni qayta ishga tushiring.
7. Jo'natuvchi: `Tulpor VPN <tulporvpn@gmail.com>`. Gmail manzil Brevo'da "freemail" deb ogohlantiriladi: xatlar spamga tushishi mumkin. Ishonchli yetkazish uchun o'z domeningizni olib, Brevo'da tasdiqlang (Senders, domains → Domains).

## 4. Ilova
- Telefonda boshqa VPN yoqilgan bo'lsa, Tulpor ulanmaydi: Sozlamalar → VPN → boshqa ilova → "Doimiy VPN"ni o'chiring.
- Muammo bo'lsa: Tulpor → Sozlamalar → Ulanish jurnali → Ulashish.
- **Imzo kaliti** (`tulpor-release.jks` va `keystore.properties`) faqat sizda saqlanadi. U yo'qolsa, ilovaning yangi versiyasini eski versiya ustidan o'rnatib bo'lmaydi.
