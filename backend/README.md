# Tulpor backend

Hisob tizimi: email orqali kirish, har bir foydalanuvchiga shaxsiy kalit, admin panel.
VPN server (Xray) bilan bir mashinada ishlaydi va foydalanuvchilarni Xray API orqali
qo'shadi yoki o'chiradi. Xray qayta ishga tushmaydi, boshqa foydalanuvchilarning
ulanishi uzilmaydi.

## O'rnatish
Avval VPN serverni o'rnating (`server/install.sh`), keyin:

```bash
curl -fsSL https://raw.githubusercontent.com/ismatillayeveldurbek-lab/VPN/feature/android-app/server/install.sh | sudo bash -s backend
```

Skript quyidagilarni chiqaradi:
- admin panel manzili va paroli (`https://SERVER_IP:8443/admin`, login `admin`);
- ilova uchun **API manzili** va **PIN**. Ilova shu ikkisi bilan yig'iladi:
  `-Ptulpor.apiUrl=... -Ptulpor.apiPin=...`.

Brauzer sertifikat haqida ogohlantiradi. Bu normal holat: sertifikat o'zimizniki,
ilova esa uni PIN orqali tekshiradi.

## Sozlamalar
Sozlamalar `/etc/tulpor/backend.env` faylida turadi. O'zgartirgandan keyin quyidagi buyruqni ishga tushiring:

```bash
systemctl restart tulpor-backend
```

| O'zgaruvchi | Ma'nosi |
|---|---|
| `TULPOR_ADMIN_PASSWORD` | Admin panel paroli (kamida 10 belgi) |
| `TULPOR_TRIAL_DAYS` | Yangi foydalanuvchiga beriladigan bepul kunlar (standart 3) |
| `TULPOR_SMTP_HOST/PORT/USER/PASS/FROM` | Kirish kodlarini yuborish uchun email (masalan, Brevo) |
| `TULPOR_LISTEN` | Port (standart `:8443`) |

SMTP sozlanmagan bo'lsa, kirish kodlari jurnalga yoziladi. Ularni ko'rish uchun:

```bash
journalctl -u tulpor-backend -f
```

## Zaxira nusxa
Barcha ma'lumotlar bitta faylda saqlanadi: `/var/lib/tulpor/tulpor.db` (SQLite).

## API
| Yo'l | Tavsif |
|---|---|
| `POST /api/auth/request {email}` | 6 xonali kod yuborish (1 daqiqada 1 marta, IP bo'yicha soatiga 10 ta) |
| `POST /api/auth/verify {email, code}` | `{token, account}`. Kod bir martalik, 10 daqiqa amal qiladi, 5 ta noto'g'ri urinishdan keyin bloklanadi |
| `GET /api/me` (Bearer) | `{email, active, expiresAt, servers:[{name, link}]}` |
| `POST /api/logout` | Sessiyani yopish |
| `/admin`, `/admin/api/*` | Admin panel (HTTP Basic, parol) |

## Testlar
```bash
go test ./...
```

`e2e_test.go` haqiqiy Xray serverini (Reality + XHTTP, API yoqilgan) ishga tushiradi va to'liq oqimni tekshiradi:
- kod orqali kirish → shaxsiy havola → trafik tunneldan o'tadi;
- admin obunani to'xtatadi → havola darhol ishlamay qoladi;
- obuna uzaytiriladi → havola yana ishlaydi;
- bloklanganda sessiya va tunnel yopiladi;
- Xray qayta ishga tushganda foydalanuvchilar qayta tiklanadi.
