# MonitorLink – iş jurnalı

Son yeniləmə: 02.01.2027. Hazır versiya: telefon **1.4**, monitor **1.3**. Kod 29.12.2026-dan bəri dəyişməyib.

**Harada qaldıq:** 1.4 hazırdır, amma əsl telefonda və maşının öz monitorunda sınanmayıb. Samsung telefonda
quraşdırmanın alınıb-alınmadığı hələ məlum deyil.

**Növbəti addımlar**
- 1.4-ü telefona qurmaq (1.3-ün üstünə), sonra ayrı ekranı kabellə yenidən hazırlamaq (4–8-ci addımlar).
- Brauzerdən işə salmağı yoxlamaq (14–16-cı addımlar). Maşınsız da olar: monitorun əvəzinə hotspota qoşulmuş
  kompüterin və ya iPhone-un brauzeri.
- Telefonu kilidləyib 5–10 dəqiqə gözləmək, sonra yenidən «Başlat»: telefon gözləməni arxa fonda dayandırırmı?
- Samsung-da nəticəni öyrənmək: modeli, Android versiyası, xəta varsa, ekranın şəkli.
- Monitorun modelini və tətbiqləri arasında CarPlay, ZLink, TLink və ya AutoKit olub-olmadığını öyrənmək (iPhone üçün).

**Yeni söhbətdə davam etmək üçün** bu qovluğu açıb yazın: «JURNAL.md-ni oxu, davam edək». Maşında problem
çıxıbsa, addımın nömrəsini, monitorun modelini və ekranının şəklini əlavə edin.

## Nə istənilib

- CarbitLink kimi proqram: Android Auto dəstəkləməyən monitorda telefonun menyusu və tətbiqləri açılsın.
- Tətbiqlər monitorda açılsın, telefonun ekranında yox (CarPlay / Android Auto kimi).
- Monitor Android-dir, mümkün olan başqa monitorlar da dəstəklənsin (brauzer, Miracast).
- Qoşulma: Wi-Fi, Bluetooth, USB kabel. Əvvəlcə Android telefonlar, iPhone sonra.
- Sınaq BlueStacks-da və əsl telefonda (Xiaomi 12T Pro, Android 15, HyperOS 3).

## Maşında: addım-addım

Maşın dayanmış olsun.

**Monitora qurmaq (bir dəfə)**

1. `APK/MonitorLink-Monitor.apk` faylını fleş karta köçürün, fleş kartı monitora taxın.
2. Monitorun fayl menecerində fayla toxunun, «Quraşdır» seçin. «Naməlum mənbə» yazsa, icazə verin.
3. Fleş kartı çıxarın, monitorda **MonitorLink Ekran**-ı açın.

**Telefonu hazırlamaq (kabellə)**

4. Monitorda «Kabelsiz işlətmə: bağlıdır» düyməsinə toxunub «Yandır» seçin.
5. Telefonun kilidini açın, data ötürən kabellə monitora taxın.
6. Monitor USB icazəsi soruşsa, «OK» edin (iki dəfə soruşa bilər).
7. Telefonda USB hata ayıklama icazəsi soruşulsa, «her zaman izin ver» işarələyib «İzin ver»ə toxunun. USB rejimi
   soruşulsa, heç nə seçməyin.
8. Monitorda «Telefon hazırdır» yazılanda kabeli çıxarın.

**Qoşmaq (Wi-Fi ilə)**

9. Telefonda Ayarlar → Kişisel bağlantı noktası → Taşınabilir bağlantı noktası: yandırın.
10. Monitorda «Wi-Fi ayarları» ilə telefonun şəbəkəsinə qoşulun, MonitorLink Ekran-a qayıdın.
11. Telefonda MonitorLink → «Wi-Fi ilə qoşul» → monitoru seçin.
12. Monitorda çıxan 6 rəqəmi telefona yazın (yalnız ilk dəfə).
13. Monitorda menyu açılacaq, istədiyiniz tətbiqə toxunun.

Sonrakı günlər yalnız 9–11. Telefon söndürülüb yandırılsa, 5–8 də təkrarlanır.

**Kabelsiz ikinci yol: monitorun brauzerindən (1.4)**

14. 4–8-ci addımlardan sonra telefonda «Telefona toxunmadan başlasın» ayarını yandırın, hotspotu açın.
15. Monitorun brauzerində telefonun göstərdiyi ünvanı açın, kodu yazın (ilk dəfə), «Başlat»a toxunun.
16. Sonrakı dəfələr telefona toxunmadan yalnız ünvan və «Başlat».

## Görülən işlər

**28.12.2026**
- İki tətbiq (telefon və monitor), ortaq protokol, brauzer rejimi və testlər yazıldı.
- BlueStacks-da menyu, tətbiqin monitorda açılması, toxunuş, «Geri», tam ekran və 6 rəqəmli kod sınandı.
- «Menyu» ilə eyni işi görən «Əsas» düyməsi ayrı ekran rejimində gizlədildi.
- Kod ayrıca yoxlamadan keçdi, tapılan xətalar 1.2 versiyasında düzəldildi.
- Əsl telefonda: ayrı ekran, toxunuş, sürüşdürmə, «Geri» və səs işlədi.
- Sınaqda səhvən Heetch AZ taksi tətbiqi açıldı və içində iki dəfə ekrana toxunuldu. Sifariş olunmadı.

**29.12.2026 (versiya 1.3)**
- Kilidli telefonda toxunuş: Xiaomi ekran sönülü olanda onu atırdı. Telefonda virtual toxunuş paneli yaradılır.
- Kilidli telefonda «Geri»: Xiaomi bu düyməni ləğv edirdi. İndi Android-in öz «geri» funksiyası çağırılır.
- Kabel çıxanda ayrı ekran dayanırdı, çünki telefon USB rejimini dəyişirdi. Monitora «Kabelsiz işlətmə» ayarı
  əlavə olundu: telefon əvvəlcə «yalnız şarj» rejiminə keçirilir və kabel çıxanda proqram dayanmır.
- Əsl Wi-Fi ilə kompüterin brauzerində menyu, görüntü və toxunuş işlədi.
- Təlimat (`OXU.md`) yeniləndi, kompüterdəki üç test dəsti tam keçdi.

**29.12.2026 (telefon 1.4)**
- Brauzer rejimi monitordan işə düşür: telefon arxa fonda gözləyir, monitorun brauzerində «Başlat»a toxunulur.
- Kod bir dəfə yazılır, brauzer yadda qalır (telefonda yalnız açarın hash-i saxlanır). Kod yalnız telefonda MonitorLink
  açıq olanda qəbul edilir və bir dəfə işləyir.
- Telefon tətbiqi bağlansa (məsələn, «son tətbiqlər»dən silinsə), köməkçi proses gözləməni bərpa edir.
- BlueStacks-da (Android 13) sınandı: kod, «Başlat», ekranı sönülü telefon, 60 saniyədən sonra gözləməyə qayıtma,
  «Dayandır», «unut», köməkçinin dayanması, tətbiqin məcburi bağlanması, başqa rejimə keçid və geri.

**31.12.2026 (paylaşma)**
- Samsung-da link 404 verdi, çünki repo gizli idi. İstifadəçinin qərarı ilə bu repo hamıya açıq edildi. Hər iki APK-nın
  birbaşa linki GitHub-a girmədən yoxlandı, fayllar tam yüklənir.
- Samsung quraşdırmanı bloklasa, səbəb Auto Blocker ola bilər: müvəqqəti söndürülür, qurandan sonra yenidən yandırılır.
- iPhone: APK qurulmur, Apple başqa tətbiqləri monitorda açmağa və onlara toxunmağa icazə vermir. iPhone 11 Pro üçün yol
  CarPlay-dir (monitorun öz tətbiqi və ya USB adapter). iPhone-un brauzeri yalnız «monitor» rolunda işlədilə bilər.

## Hələ sınanmayıb

- 1.4 əsl telefonda (Android 15, HyperOS) və əsl Wi-Fi ilə. HyperOS-un batareya qənaəti gözləməni dayandıra bilər.
- Samsung telefonlar və Safari brauzeri.
- Maşının öz monitoru.
- Telefonun monitorun USB girişindən hazırlanması. Əmrlər telefonda işləyib, amma kompüterdən göndərilib.
- Monitor tətbiqi ilə əsl Wi-Fi və Bluetooth qoşulması.
- Kabel çıxıq ikən görüntü. Wi-Fi ilə görüntü və kabelsiz işləməyə davam etmə ayrı-ayrılıqda yoxlanıb.
- Zənglər, mesajlar və səsli köməkçi (Aİ) monitordan. Gələn zəngin pəncərəsi telefonun ekranında çıxır.
- Başqa telefonlar, Android 10–14 və 16.

## Tərtibatçı üçün

- Repo hamıya açıqdır: jurnala, koda və commit-lərə şəxsi məlumat, parol və ya açar yazılmamalıdır.
- Qurmaq: `.\qur.ps1`, testlər: `.\qur.ps1 -Test`. JDK və SDK `D:\Android` qovluğundadır.
- `imza/monitorlink.keystore` itməməlidir: onsuz yeni versiya köhnənin üstünə qurulmur.
- Protokolun versiyası 2-dir, hər iki tətbiq birlikdə yenilənməlidir.
- Əsas yerlər: `ShellMain.java` (köməkçi, `goBack`), `TouchPad.java` (virtual panel), `CarDisplay.java` (ayrı ekran),
  `UsbPort.java` və `HelperStarter.java` (kabel, «Kabelsiz işlətmə»), `BrowserServer.java` (brauzer rejimi).
- BlueStacks-ın `HD-Adb`-si əsl telefonu USB-də görmür, Google-un platform-tools paketi lazımdır. O, müvəqqəti
  qovluqda idi, silinibsə, yenidən yüklənməlidir.
- Telefonda sınaq yalnız Ayarlar və Hesaplayıcı ilə aparılır, şəxsi tətbiqlər açılmır.

## Cihazlarda qalanlar

- **Telefon (Xiaomi):** son məlum versiya MonitorLink 1.3-dür. «USB hata ayıklama» və «Güvenlik ayarları» açıqdır, ayrı ekran üçün lazımdır.
- **BlueStacks:** Android 13 nüsxəsi (`Tiramisu64`, təxminən 2,4 GB) qalıb, lazım deyilsə, nüsxə menecerindən silinə
  bilər. Ayarlar əvvəlki halına qaytarılıb, sınaq tətbiqləri silinib.
