# Jonli Tarjimon (Web / React)

Brauzerda ishlaydigan jonli ovozli tarjimon, tarjimali WebRTC qo'ng'iroq, YouTube subtitr va video/audio fayl tarjimoni.

## Imkoniyatlar

- **Jonli suhbat rejimi**: Mikrofon orqali nutqni tinglaydi, tilni avtomatik (yoki tanlangan til bo'yicha) aniqlaydi, o'zbekcha va suhbatdosh tili o'rtasida tarjima qilib ovozda aytadi. "Bosib turib gapiring" tugmasi bilan o'zbekcha gaplarni aniq ajratish mumkin.
- **Media tarjimasi**: Boshqa brauzer varag'i yoki ilovada o'ynayotgan ovozni ushlab, o'zbekchaga tarjima qiladi va ekranda subtitr ko'rsatadi.
- **Tarjimali internet qo'ng'iroq (WebRTC)**: 6 xonali raqam, `wss://0.peerjs.com` signaling va P2P audio + tarjima matn kanali orqali ikki tomonlama tarjimali qo'ng'iroq.
- **YouTube (ilova ichida)**: YouTube havolasini ochib, jonli o'zbekcha subtitr bilan ko'rish.
- **Fayldan tarjima (video / audio)**: Lokal video/audio faylni ochish, fon tarjimasi, kesh (`localStorage`), o'zbekcha ovoz bilan aytish va `.uz.srt` subtitr eksporti.

## Ishga tushirish

```bash
npm install
npm run dev
```

Server `http://0.0.0.0:3000` da ishga tushadi. Server tomonida Gemini API (`GEMINI_API_KEY`) orqali nutqni aniqlash, 40 tilga tarjima va ovoz sintezi bajariladi.
