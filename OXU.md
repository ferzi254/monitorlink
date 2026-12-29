# MonitorLink

Telefonun tətbiq menyusunu və səsini maşın monitoruna çıxarır, monitordan toxunuşla idarə olunur.
Android Auto lazım deyil. İki rejimi var:

- **Ayrı ekran (CarPlay kimi):** tətbiq yalnız monitorda açılır, telefonun ekranı sərbəst qalır. Android 10+.
- **Telefonun ekranı:** ayrı ekran hazır olmayanda monitor telefonun öz ekranını göstərir.

| Fayl | Hara qurulur | Tələb |
|---|---|---|
| `APK/MonitorLink-Telefon.apk` | telefona | Android 7+ (səs üçün 10+, rəvan sürüşdürmə üçün 8+) |
| `APK/MonitorLink-Monitor.apk` | Android monitora | Android 5+ |

## Quraşdırma

**Telefon**
1. `MonitorLink-Telefon.apk` faylını telefona köçürüb açın, «naməlum mənbə» icazəsini verin.
2. Tətbiqdə «İcazəni aç» düyməsi ilə «MonitorLink – monitordan idarə» xidmətini işə salın. Android 13+
   «məhdud ayar» yazsa: Tətbiq məlumatı → ⋮ → «Məhdud ayarlara icazə ver», sonra yenidən yoxlayın.

**Android monitor** – iki yoldan biri:
- `MonitorLink-Monitor.apk` faylını fleş karta yazın, monitorun fayl menecerində açıb qurun.
- Fleş kartsız: monitoru telefonun hotspotuna qoşun, telefonda «Monitorun brauzerində aç» seçin, monitorun
  brauzerində göstərilən ünvanı açıb «tətbiqi bu monitora yüklə» keçidinə toxunun.

Yeni versiya çıxanda hər iki APK-nı birlikdə yeniləyin: fərqli versiyalar bir-birinə qoşulmaya bilər. (Telefon üçün
1.4 monitor üçün 1.3 ilə işləyir, monitorun tətbiqi dəyişməyib.)

**Başqa monitor** – heç nə qurulmur, aşağıdakı «Brauzer» və ya «Miracast» üsulundan istifadə edin.

## Ayrı ekranı hazırlamaq

1. Telefonda «Telefon haqqında» → «Yığma nömrəsi»nə 7 dəfə toxunun, sonra «Tərtibatçı seçimləri»ndə
   «USB sazlama»nı yandırın. Xiaomi, Redmi və POCO-da «USB sazlama (Təhlükəsizlik ayarları)» bəndini də
   yandırın (Mi hesabı istəyir) və sonra telefonu söndürüb yandırın, yoxsa toxunuş işləməyə bilər.
2. Android monitorda «MonitorLink Ekran» açıq ikən telefonu ona data kabeli ilə taxın.
3. Telefonda «USB sazlamaya icazə verilsin?» sualını «Həmişə icazə ver» seçərək təsdiqləyin.

Kabellə işlədəcəksinizsə, bu qədər. **Kabelsiz** (Wi-Fi, Bluetooth və ya brauzer) işlətmək üçün monitorda
«Kabelsiz işlətmə»ni yandırın, telefonu taxın və «Telefon hazırdır» yazılanda kabeli çıxarın. Bu ayar bağlı
olanda kabel çıxan kimi ayrı ekran dayanır.

Telefon söndürülüb yandırılandan, telefondakı tətbiq yenilənəndən və ya telefonda USB rejimi dəyişəndən
(məsələn, «Fayl ötürmə» seçiləndən) sonra kabeli bir dəfə yenidən taxmaq lazımdır.
Monitor Android deyilsə, bu addımı MonitorLink Ekran qurulmuş başqa Android cihazla (OTG kabellə) etmək olar.

## Qoşulma

| Üsul | Nə etmək lazımdır |
|---|---|
| Wi-Fi | Telefonda hotspotu açın, monitoru ona qoşun, telefonda «Wi-Fi ilə qoşul» |
| Bluetooth | Telefonu monitorla bir dəfə cütləşdirin, «Bluetooth ilə qoşul». Wi-Fi bağlantısını proqram özü qurur; alınmasa, görüntü sadələşdirilmiş şəkildə Bluetooth ilə gedir |
| USB kabel | Monitorda proqram açıq ikən telefonu data kabeli ilə taxın, hər iki tərəfdə icazəni təsdiqləyin |
| Brauzer | Monitor və telefon eyni Wi-Fi-da olmalıdır; telefonda «Monitorun brauzerində aç» seçin, monitorun brauzerində göstərilən ünvanı açıb kodu yazın |
| Miracast | Monitorda Miracast/EasyCast varsa: telefon menyunun ekran ötürmə ayarını açır |

### Monitorun brauzerindən işə salmaq (telefona toxunmadan)

Android 10+ və hazır **ayrı ekran** lazımdır (yuxarıdakı bölmə, «Kabelsiz işlətmə» yandırılmış halda).

1. Telefonda «Telefona toxunmadan başlasın» ayarını bir dəfə yandırın. Bildirişdə «Monitorun brauzeri gözlənilir»
   qalır, bu normaldır.
2. Monitoru telefonun hotspotuna qoşun, brauzerində telefonun göstərdiyi ünvanı (`http://…:8080`) açıb əlfəcinə əlavə edin.
3. İlk dəfə telefonda MonitorLink açıq ikən oradakı kodu monitorda yazın. Bu monitor yadda qalır.
4. Sonrakı dəfələr: hotspot açıq olsun, monitorda ünvanı açın, «Başlat»a toxunun. Telefon kilidli qala bilər.

- Səhifə bağlanandan bir dəqiqə sonra telefon özü gözləməyə qayıdır.
- Hotspot yenidən açılanda ünvan dəyişə bilər. Onda yeni ünvana telefonda baxın, kodu da yenidən yazmaq lazım gələcək.
- Kod yalnız telefonda MonitorLink açıq olanda (və bağlanandan sonra bir dəqiqə) qəbul edilir.
- «Tanınan monitorları unut» bütün monitorlardan kodu yenidən istəyir. Bildirişdəki «Söndür» gözləməni dayandırır.
- Telefon söndürülüb yandırılandan sonra ayrı ekranı kabellə hazırlayın, gözləmə onda özü başlayır.

Birinci qoşulmada monitorda 6 rəqəmli kod görünür, onu telefonda yazırsınız. Sonra kod istənmir.

## Məhdudiyyətlər

- Ayrı ekranda telefon kilidli və ekranı sönülü ola bilər: tətbiqlər, toxunuş və «Geri» monitorda işləyir
  (Xiaomi 12T Pro, Android 15-də sınanıb; Android 13 və köhnələrdə işləməyə bilər).
- «Telefonun ekranı» rejimində telefon kilidlənəndə Android ötürməni dayandıra bilər. Proqram ekranı açıq
  saxlayır; «Telefonun ekranını qaralt» ayarı enerjiyə qənaət edir.
- Ayrı ekranda səs üçün Android 12+ lazımdır, köhnələrdə səsi Bluetooth və ya AUX ilə verin. Gələn zəngin pəncərəsi
  telefonun ekranında çıxır. Bəzi tətbiqlər ayrı ekranda açılmaya bilər.
- Bank tətbiqləri və Netflix kimi qorunan videolar monitorda qara görünür. Bunu Android tələb edir.
- Bəzi musiqi tətbiqləri və zənglər səsin götürülməsinə icazə vermir. Onda telefonu monitora adi
  Bluetooth səsi ilə də qoşun. Brauzer rejimində səs ümumiyyətlə ötürülmür.
- iPhone hələ dəstəklənmir.
- Nə APK, nə brauzer, nə də Miracast/HDMI olan monitora qoşulmaq mümkün deyil.

## Tərtibatçı üçün

- `.\qur.ps1` hər iki APK-nı qurur (`D:\Android` içindəki JDK və SDK ilə), `.\qur.ps1 -Test` testləri işlədir.
- `imza/monitorlink.keystore` faylını itirməyin: onsuz yeni versiya köhnənin üstünə qurulmur.
- `ortaq/` – ortaq protokol, `telefon/` və `monitor/` – tətbiqlər, `test/` – kompüterdə işləyən testlər.
