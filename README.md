# Jonli Tarjimon (1-bosqich)

Telefonning o'zida, bepul va internetsiz ishlaydigan ovozli tarjimon.

## Nima qiladi

**Suhbat rejimi** (bitta telefon, karnay orqali):
- Suhbatdosh istalgan tilda gapiradi — ilova tilni o'zi aniqlaydi va sizga o'zbekcha aytadi.
- Siz o'zbekcha gapirasiz — ilova suhbatdosh tiliga o'girib, uning tilida aytadi.
- Ishonchli bo'lishi uchun o'zingiz gapirganda **"Bosib turib gapiring"** tugmasini bosib turing.
- Suhbatdosh tilini qo'lda tanlab qo'ysangiz, aniqlash xatolari kamayadi.

**Media rejimi** (kino, YouTube, audio, podkast):
- Boshqa ilovada o'ynayotgan ovozni ushlab, o'zbekchaga o'girib aytadi. Quloqchin tavsiya etiladi.
- Netflix kabi himoyalangan (DRM) ilovalar ovozini Android bermaydi — ularda ishlamaydi.

## Ishlatilgan bepul texnologiyalar

| Bosqich | Texnologiya | Hajmi |
| --- | --- | --- |
| Gap boshlanishi/tugashini aniqlash | Silero VAD | ilova ichida |
| Nutqni matnga o'girish + til aniqlash | Whisper (sherpa-onnx, int8) | small ≈ 375 MB |
| Tarjima (200 til) | Meta NLLB-200 600M (int8) | ≈ 910 MB |
| O'zbekcha ovoz | Meta MMS-TTS (kirillcha, lotin matn avtomatik o'giriladi) | ilova ichida |
| Boshqa tillar ovozi | Telefonning tizim ovozi (Google TTS) | telefonda bor |

Modellar birinchi ishga tushirishda bir marta yuklanadi (≈ 1.3 GB, Wi-Fi tavsiya). Keyin internet kerak emas.

## Talablar
- Android 10 yoki yangiroq, 64-bit (arm64).
- Kamida 6 GB, yaxshisi 8 GB operativ xotira.
- 2 GB bo'sh joy.

## APK ni bepul yig'ish (kompyutersiz ham bo'ladi)

1. [github.com](https://github.com) da bepul akkaunt oching.
2. Yangi repozitoriy yarating (masalan `jonli-tarjimon`).
3. Shu papkadagi barcha fayllarni yuklang ("Add file → Upload files").
   Muhim: `.github/workflows/build.yml` fayli ham yuklanishi kerak. Brauzer nuqta bilan boshlanadigan
   papkani o'tkazib yuborsa, "Add file → Create new file" bosib, nomiga `.github/workflows/build.yml`
   yozing va fayl ichidagisini ko'chirib qo'ying.
4. "Actions" bo'limida "APK yig'ish" ishga tushadi (taxminan 15–25 daqiqa).
5. Tayyor bo'lgach, repozitoriyning **Releases** bo'limida `JonliTarjimon-N.apk` paydo bo'ladi.
   Uni telefoningizdan yuklab, o'rnating ("noma'lum manbalardan o'rnatish"ga ruxsat bering).

Android Studio orqali yig'moqchi bo'lsangiz: avval `build.yml` dagi yuklash qadamlarini qo'lda bajaring
(sherpa-onnx `.aar` → `app/libs/sherpa-onnx.aar`, `silero_vad.onnx` → `app/src/main/assets/`,
o'zbekcha ovoz uchun `python tools/export_mms_tts.py app/src/main/assets/tts_uz`).

## Birinchi ishga tushirish
1. Mikrofon va bildirishnoma ruxsatini bering.
2. "Modellarni yuklab olish" ni bosing. Uzilib qolsa, qayta bosing — davom ettiradi.
3. "Suhbat tarjimasini boshlash" yoki "Media tarjimasini boshlash" ni bosing.
   Media uchun Android "ekran/ovozni yozish" ruxsatini so'raydi — "Boshlash" ni bosing.

## Cheklovlar
- Har bir gapdan keyin 3–6 soniya kechikish bo'ladi (telefon kuchiga bog'liq).
- Qo'shiqlarda musiqa fonida so'zlarni aniqlash qiyin.
- O'zbekcha ovoz biroz "robot"ga o'xshaydi.
- Oddiy telefon (GSM) qo'ng'irog'ini Android tarjima qilishga ruxsat bermaydi.
  Internet orqali qo'ng'iroq tarjimasi — keyingi bosqich.

## Keyingi bosqich (2)
- Ilova ichida internet qo'ng'irog'i (WebRTC): har ikki tomon o'z tilida eshitadi.
