[English](./user-guide_EN.md) | [中文](./user-guide.md) | [Türkçe](./user-guide_TR.md)

# Kullanım kılavuzu

İndirme ve ilk adımlar için [ana sayfa](../README_TR.md) yeterlidir. Bu sayfa her özelliği sınırları, bilinen sorunları ve gizlilik notlarıyla birlikte ayrıntılı olarak açıklar.

- [Kurulum ve diğer sürümler](#kurulum-ve-diğer-sürümler)
- [Özellikler](#özellikler)
- [Platform desteği](#platform-desteği)
- [Müzik sunucusuna bağlanma](#müzik-sunucusuna-bağlanma)
- [Modları kullanma](#modları-kullanma)
- [Senkronizasyon](#senkronizasyon)
- [Birlikte Dinle dağıtımı](#birlikte-dinle-dağıtımı)
- [Bilinen sorunlar](#bilinen-sorunlar)
- [Gizlilik](#gizlilik)
- [Hata bildirimi](#hata-bildirimi)

> 💡 **Üç bağımsız özellik**
>
> - **Müzik sunucuları**: Kendi Navidrome / OpenSubsonic kütüphanenizi bağlayın.
> - **Birlikte Dinle**: Oynatma durumunu cihazlar arasında gerçek zamanlı olarak senkronize edin.
> - **GitHub / WebDAV senkronizasyonu**: Ses dosyaları veya müzik sunucusu profilleri ve kimlik bilgileri olmadan çalma listelerini, istatistikleri ve diğer meta verileri senkronize edin.

## Kurulum ve diğer sürümler

### a. Kararlı sürümü indirin (önerilen)

Cihaz mimarinize uygun APK'yı [en son kararlı sürümden](https://github.com/cwuom/NeriPlayer/releases/latest) indirin.

| APK Mimarisi (ABI) | Hedef Cihazlar |
| :--- | :--- |
| `arm64-v8a` | Çoğu modern telefon ve tablet (önerilen) |
| `armeabi-v7a` | Eski 32-bit ARM cihazlar |
| `x86` / `x86_64` | Masaüstü emülatörleri, Intel cihazlar veya Chromebook'lar |

> [!IMPORTANT]
> Bir grup özellik tamamlanıp testlerden geçtikten sonra kararlı sürümleri manuel olarak yayınlıyoruz. Yine de bazı sorunlar gözden kaçabilir.

### b. Nightly ön sürümünü indirin

[GitHub Releases](https://github.com/cwuom/NeriPlayer/releases) üzerinde **Nightly** olarak işaretlenmiş bir ön sürüm seçin. Her Nightly, yukarıda listelenen dört mimarinin her biri için imzalı bir APK içerir. CI, varsayılan daldaki en son commit'i her gün 22:00'de (UTC+8) kontrol eder ve commit başına en fazla bir Nightly yayınlar. Yalnızca en son Nightly saklanır.

Bir Nightly ön sürümünde sorunla karşılaşırsanız, [her zaman bildirebilirsiniz](https://github.com/cwuom/NeriPlayer/issues/new?template=bug-report.yml). İnceleyebilmemiz için derleme sürümünü ve sorunu yeniden oluşturma adımlarını ekleyin.

### c. CI derlemesi indirin

1. [Android CI](https://github.com/cwuom/NeriPlayer/actions/workflows/android_ci.yml) sayfasına gidin, en son başarılı derlemeden Artifacts dosyasını indirin ve ayıklayın.
2. Veya [NeriPlayer CI Builds](https://t.me/neriplayer_ci) kanalını ziyaret edin.

> master dalındaki CI varsayılan olarak bir `arm64-v8a` APK yükler.

**iPhone ve iPad**: kararlı sürümler ve Nightly sürümleri iOS önizlemesini de içerir; dosyanın adında `iOS-preview` geçer ve `.ipa` ile biter. En yeni değişiklikler için `neri-ios-preview` dosyasını [iOS preview](https://github.com/cwuom/NeriPlayer/actions/workflows/ios_ipa.yml) sayfasından indirin: Build IPA adımının çalıştığı en son çalıştırmayı açın ve sayfanın altındaki Artifacts bölümüne bakın. iOS uygulamasını değiştirmeyen commit'ler Build IPA adımını atlar, bu yüzden o çalıştırmalarda dosya bulunmaz. Önizleme henüz yeterince test edilmemiştir ve yüklemek için kendi Apple kimliğinizle imzalamanız gerekir. [Adımlar burada](../README_TR.md#iphone-ve-ipad-önizleme).

### d. Yerel derleme

1. Depoyu klonlayın ve alt modülleri başlatın:
   ```bash
   git clone --recursive https://github.com/cwuom/NeriPlayer.git
   cd NeriPlayer
   ```
2. JDK 17'yi yükleyin ve projeyi en son kararlı Android Studio ile açın.
3. `:playback:runtime` JVM testlerini veya tam modül kapısını çalıştırmak için Gradle'ın bulabileceği bir JDK 21 de gerekir (üretim bayt kodu yine 17'yi hedefler).
4. Debug APK'yı derleyin ve yükleyin:
   ```bash
   ./gradlew :app:assembleDebug
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```
5. İlk açılışta sorumluluk reddini okuyun ve başlangıç adımlarını tamamlayın. Bildirim ve yerel müzik izinleri yalnızca siz izin verdikten sonra istenir.
6. Hata ayıklama araçları için **Ayarlar** içinde **sürüm numarası** alanına 7 kez dokunun.

**Debug derlemeleri hakkında**

- Yalnızca test amaçlıdır; performans ve boyut Release derlemelerinden farklıdır.
- `moe.ouom.neriplayer.debug` paket adını, turuncu bir başlatıcı simgesini ve `DEBUG` ad sonekini kullanırlar ve Release derlemeleriyle yan yana bulunabilirler.
- Debug'dan paylaşılan davetler `neriplayer-debug://` kullanır; normal davet bağlantıları da katılmak için yapıştırılabilir.
- Başlangıç adımlarından sonra bir Debug derlemesi uyarısı görünür. Onaylandıktan sonra gizli kalır; uygulama verilerini temizlemek veya yeniden yüklemek uyarıyı tekrar gösterir.

Android Studio'dan çalıştırmak için `app` çalıştırma yapılandırmasını ve Build Variants içinde `:app` için `debug` varyantını seçin.
Uygulama kimliği yapılandırmasını değiştirdikten veya dal değiştirdikten sonra **Sync Project with Gradle Files** komutunu çalıştırın. Aksi takdirde IDE önbelleğe alınmış başlatma paketini koruyabilir ve yüklü Release derlemesini başlatabilir.

Release derlemesi ve imzalama ayrıntıları için [CONTRIBUTING_EN.md](../CONTRIBUTING_EN.md#release-build) belgesine bakın.

---

## Özellikler

### 🎧 Oynatma ve ses kalitesi

- **Çok kaynaklı ve yerel oynatma**: NetEase Cloud Music, Bilibili, YouTube Music ve yerel sesler tek bir kuyruğu paylaşır.
- **Özelleştirilebilir alt araç çubuğu**: Ayarlar'da araç çubuğunu ("toolbar") aratın; Now Playing ve şarkı sözleri ekranları için bir ila altı düğme seçin ve tutamaçları sürükleyerek sıralayın. Gizlenen işlemler "More" menüsünde kalır. Telefonda sözler için sola, kapağa dönmek için sağa kaydırın.
- **Klasik plak stili**: Ayarlar'daki Now Playing sayfasında "Klasik plak" stilini seçin. Kapak dönen bir plağa dönüşür. Şarkı değiştirmek için plağı kaydırın, sözler için dokunun, kapağı açmak için basılı tutun. Alt sırada yalnızca çalma modu, önceki, çal, sonraki ve sıra kalır; diğer işlemler "More" menüsündedir.

  ![Klasik plak stili: çalarken, sonraki şarkıya kaydırırken ve sonraki şarkıda](images/player-vinyl.webp)

- **Oynatma yedeği (fallback)**: NetEase önce kaliteyi düşürür; Bilibili yedeği açıkken adaylar başlık, sanatçı ve süreye göre eşleştirilir ve tekrarlanan hatalar atlanır.
- **YouTube Music uyumluluğu**: Geçerli kimlik çerezleri korunur ve döndürülür; önbelleğe alınmış bir `player.js` veya oynatma adayı başarısız olursa, oynatma EJS / HLS'ye geri döner.
- **Ses efektleri**: Yerleşik ön ayarlara sahip kendi DSP'si, 10 bantlı ekolayzer, AutoEQ içe aktarma, parça bazlı ses yüksekliği dengeleme (her şarkıyı hatırlar, ReplayGain etiketlerini okur, kaynağa göre ofset) ve 32-bit yüksek çözünürlüklü çıktı. Kapatıldığında tümü atlanır.
- **Karaoke**: Oynatıcıdaki tek dokunuş, şarkıyı cihaz üzerinde vokal ve altyapı olarak ayırır; ikisinin sesi ayrı ayrı ayarlanabilir. Şarkı çalarken çalışır, cihaza uygun performans modunu önerir; iş parçacığı, örtüşme, önden işleme ve CPU sınırı elle de ayarlanabilir. Yeni Snapdragon amiral gemilerinde Ultra model panelden NPU veya GPU üzerinde de çalıştırılabilir. Dimensity 9300, 9400 ve 9500 kendi NPU’sunu kullanabilir; ilk kullanımda telefonda birkaç dakikalık hazırlık yapılır, bu sırada özgün şarkı çalar. GPU ve Dimensity NPU deneyseldir: Otomatik seçenek onları kullanmaz, hata olursa CPU devreye girer. İlk kullanımda model ve çalışma zamanı [GitHub Releases](https://github.com/cwuom/NeriPlayer/releases/tag/vocal-separation-v4) üzerinden indirilir (Standart model yaklaşık 30 MB, Ultra model yaklaşık 110 MB, NPU ve GPU için ortak Ultra sürümü yaklaşık 210 MB; dosyadan içe aktarma da mümkündür). Sonrasında çevrimdışı çalışır ve hiçbir ses yüklenmez.
- **USB özel çıktısı** UAC1.0 ve uyumlu UAC2.0 Type I PCM DAC'leri destekler. USB takıldığında verilen tepki kapatılabilir. Bit-perfect modu, kodu çözülmüş PCM biçimini kullanmaya çalışır ve yazılımsal ses düzeyi ayarını ve efektleri devre dışı bırakır. Ayarlar ekranı biçim dönüşümlerini ve DAC örnekleme hızının doğrulanıp doğrulanmadığını gösterir. Örneklerin uçtan uca aynı kaldığı doğrulanmaz.
- **DLNA / UPnP yayını**: **Şimdi Çalıyor** çıktı sayfasından yerel ağ (LAN) oynatıcılarını tarayın veya manuel olarak ekleyin; kayıpsız FLAC doğrudan aktarımı, WAV uyumluluk yedeği ve uyarlanabilir doğrudan akış desteğiyle.
- **Arka planda oynatma**: Uygulama değiştirdiğinizde veya NeriPlayer'ı Son Kullanılanlar'dan kaydırıp kapattığınızda müzik ön plan medya servisi üzerinden çalmaya devam eder.
- **Yüzen pencere ile canlı tutma**: Sistemin arka plan oynatmayı dondurmasını zorlaştıran isteğe bağlı görünmez 1 piksellik pencere.
- **Oynatma davranışı**: Yumuşak giriş/çıkış (fade in/out), çapraz geçiş (crossfade), Bluetooth bağlantısı kesildiğinde duraklatma, diğer uygulamalarla ses karıştırma ve ses odağı politikası. Açılışta kalınan konum ve oynatma modu geri yüklenir.
- **Bilibili atlama**: SponsorBlock otomatik atlama ve özel aralıklar; varsayılan olarak kapalıdır ve Birlikte Dinle sırasında etkin değildir.
- **Nakarat algılama**: İlerleme çubuğu ana nakaratta kabarır, diğer doruk noktaları daha alçak tepeciklerle gösterilir; renkleri ve biçimi şarkının ruh haline göre değişir. Başından çalmak için herhangi birine dokunun. Varsayılan olarak NetEase Cloud Music etiketleri esas alınır, cihaz içi analiz bunları tamamlar ve düzeltir; yalnızca cihaz içi analiz de seçilebilir. İndirilen şarkılar cihaz şarj olurken arka planda analiz edilir.

### 🎤 Şarkı Sözleri

- **Satır ve kelime düzeyi**: Vurgulama, çeviri, transliterasyon, zaman kaydırma (offset), dokunarak atlama ve tam ekran şarkı sözleri ile LRC / YRC / TTML desteği.
- **Otomatik kelime zamanlaması**: Yalnızca satır zamanı olan veya hiç zaman bilgisi bulunmayan Çince (Kantonca dahil), İngilizce ve Japonca sözlerde uygulama şarkıyı cihaz üzerinde dinleyip her kelimenin söylendiği anı ekleyebilir. Varsayılan olarak kapalıdır. İlk açılışta [GitHub Releases](https://github.com/cwuom/NeriPlayer/releases/tag/lyric-alignment-v3) üzerinden yaklaşık 9 MB model, karaoke kurulu değilse ayrıca yaklaşık 4 MB çalışma zamanı indirilir; bu dosyalar kaydedilip cihazdan içe de aktarılabilir. Sonrasında çevrimdışı çalışır ve hiçbir ses yüklenmez.
- **Şarkı sözü zamanını her zaman kalibre et**: Otomatik kelime zamanlaması altında açıldığında, kendi kelime zamanı olan sözler de vokalle karşılaştırılır. Fark tek bir sabit kaymayla açıklanıyorsa sözler yalnızca kaydırılır; aksi halde her kelimenin zamanı yeniden hesaplanır. Özgün zamanlara istendiği an dönülebilir.
- **Satır aralığı**: **Ayarlar → Şarkı sözleri → Sözler ve yazı tipleri** bölümünden %50–%200 arasında ayarlanır. Oynatıcı sayfası, tam ekran sözler ve yüzen sözlerde birlikte geçerlidir; yazı boyutu değişmez. Yan ada görünümünün yerleşimi sabittir ve bundan etkilenmez.
- **CC altyazı sözleri**: Bilibili şarkıları, parça seçimi ve otomatik oluşturulan yedek ile videonun CC altyazılarını kullanabilir.
- **Basitleştirilmiş/Geleneksel Çince dönüşümü**: Çince sözleri sistem dilinizin yazısıyla gösterir (uygulama dili olarak Basitleştirilmiş veya Geleneksel Çince seçtiyseniz onunla); Tayvan ve Hong Kong için ayrı biçimler kullanır ve karakterleri sözcüğe göre seçer (头发 → 頭髮, 以后 → 以後). Sözlerin gösterildiği her yerde geçerlidir ve Japonca sözlerdeki kanjilere dokunmaz. Yalnızca görünüm değişir; kaydedilen, indirilen ve düzenlenen sözler özgün kalır, söz kartları ve kopyalanan metin ise ekrandakiyle aynıdır. Varsayılan olarak kapalıdır; sistem dilleri arasında Çince yoksa gösterilmez.
- **Kaynaklar ve düzenleme**: Otomatik kaynak tercihi (NetEase Cloud Music / Kugou / QQ Music / LRCLIB / AMLL), ayrıca manuel eşleştirme ve düzenleme.
- **Harici çıktı**: Yüzen şarkı sözleri, durum çubuğu sözleri, SuperLyric, Lyricon, Bluetooth sözleri ve araç ekranı.
- **ColorOS kilit ekranı sözleri**: Deneyseldir; Root veya Shizuku gerektirir ve ROM desteğine bağlıdır.

### 🎙️ Şarkı tanıma

**Keşfet** sayfasının sağ üstündeki mikrofon simgesine dokunun. Üç dinleme yolu vardır:

- **Mikrofon**: çevrenizde çalan şarkıyı dinler. NeriPlayer çalıyorsa duraklatılır, dinleme bitince devam eder. Birlikte Dinle odasında duraklatılmaz, yoksa bütün oda dururdu.
- **Diğer uygulamalar**: telefondaki başka bir uygulamanın sesini dinler, Android 10 ve üzeri gerekir. Sistem ekran paylaşımı için sorar; görüntü değil, yalnızca ses kullanılır. İzin verdikten sonra diğer uygulamaya geçip şarkıyı çalın, sonuç bildirimle gelir. Bazı uygulamalar seslerinin kaydedilmesine izin vermez, o zaman mikrofonu kullanın.
- **Dosya**: bir ses veya video dosyası seçin. Yalnızca ilk dakikası kullanılır.

Uygulama 6 saniyelik sesten sonra sorar, cevap kesin değilse 9 ve 15 saniyeye kadar dinlemeyi sürdürür. Sonuçlar güven derecesine göre sıralanır. Birine dokununca o sürüm çalan şarkının yerini alır, kuyruktaki diğer şarkılar korunur.

Tanıma hizmeti şimdilik NetEase Cloud Music'tir ve oturum açmak gerekmez. Kısa sürede çok fazla deneme yapılırsa hizmet bir süre reddeder, bir dakika bekleyin. Mırıldanma, canlı yorumlar ve çok gürültülü yerler çoğunlukla tanınmaz.

### 🗂️ Kütüphane ve yerel yönetim

- **NetEase çalma listelerine ekleme**: Bir NetEase şarkısı çalarken sağ üstteki üç nokta menüsünü açın, “NetEase listesine ekle” seçeneğini seçin ve çalma listelerinizden birini belirleyin.
  - Oturum açma ve ağ bağlantısı gerektirir.
  - Şarkı Bilibili'ye veya yerel sese geçtiğinde ve NetEase'ten indirilen şarkılarda da kullanılabilir.
- **Kategoriye göre gezinme**: Yerel, favoriler, NetEase Cloud Music, YouTube Music ve Bilibili girişleri. YouTube Music tamamen devre dışı bırakılabilir ve Bilibili müzikleri yalnızca ana sayfadan gizlenebilir.
- **NetEase podcast'leri**: Varsayılan olarak kapalıdır. Ana sayfada, kitaplıkta ve aramada görünmeleri için **Ana sayfa ve kitaplık → Başlangıç ve giriş** altında **NetEase podcast'leri** seçeneğini açın. Keşfet sayfasında **NetEase podcast'leri** seçeneğine geçerek oturum açmadan kategorilere göz atabilir, podcast ve bölüm arayabilirsiniz. Kitaplıktaki **NetEase podcast'leri** sekmesi, oturum açılan hesabın takip ettiklerini gösterir ve kaç yeni bölüm olduğunu belirtir. Uzunluğu ne olursa olsun bir bölüm kaldığınız yerden devam eder ve listede nerede kaldığınız yazar. Oynatıcı bunu bildirir; baştan dinlemek için **Baştan çal**'a dokunun. Bu davranış, oynatma ayarlarındaki **Oynatma konumunu hatırla** seçeneğine bağlıdır. Bölümler diğer şarkılar gibi çalınır, indirilir ve çalma listelerine eklenir. Abone olmak veya abonelikten çıkmak NetEase hesabını da değiştirir. Hangi yenilikleri gördüğünüz yalnızca bu cihazda tutulur.
- **Son çalınan**: Çalma listesi, albüm, sanatçı veya podcast en son çaldığınız şarkıda açılır ve o satır işaretlenir; uzun seslerde ve podcast'lerde nerede kaldığınız yazar. Şarkı zaten görünüyorsa veya listeyi kendiniz kaydırdıysanız liste yerinde kalır.
- **Ana sayfa keşfi**: Yerel ana sayfa listeleri, günlük seçimleri, radar çalma listelerini ve NetEase podcast'lerini gösterir. İstemediğiniz bölümleri **Ana sayfa ve kitaplık** altında kapatabilirsiniz. Uluslararası ana sayfada hangi tür YouTube Music önerilerinin görüneceğini seçmek için **Ana sayfa ve kitaplık → Size özel öneriler** bölümünü açın ve parçaları, çalma listelerini, albümleri veya sanatçıları açıp kapatın. Her ana sayfa kendi düzenini korur.
- **Arama**: NetEase Cloud Music, Bilibili ve YouTube Music'te sayfalama özellikli platform bazlı arama.
- **Şarkı sözüyle arama**: Kitaplık → Yerel → Çalma listeleri altındaki arama kutusuna bir söz yazın. Önce cihazda kayıtlı sözler aranır; hiçbir şey bulunamazsa söz NetEase Cloud Music'e, gerekirse QQ Music'e gönderilir ve dönen şarkı adları çalma listelerinizde aranır. Çevrimdışı modda ve “Yalnızca cihazdaki müzik” açıkken hiçbir şey gönderilmez.
- **Bağlantı tanıma**: NetEase Cloud Music, Bilibili ve YouTube Music içeriklerini çözümlemek için başlık veya kısa bağlantı içeren bir paylaşım metni yapıştırın.
- **İçe aktarma ve toplu kapak görseli**: Paylaşım içe aktarma ve klasör tarama, ayrıca yerel şarkılar için tek dokunuşla toplu şarkı sözü ve kapak görseli eşleştirme ve gömme.
- **Toplu şarkı bilgisi tamamlama**: Yalnızca yerel çalma listelerinde kullanılabilir. Üst çubuktaki parıltı simgesine dokunun veya birden fazla şarkı seçip diğer seçenekler menüsünden “Şarkı bilgilerini düzenle”yi seçin. Bu araç Bilibili video başlıklarından şarkıyı tanıyıp şarkı adını, sanatçıyı, kapağı, sözleri ve çeviriyi tamamlar. İstenirse vokali dinleyerek uygun sözleri seçer ve kelime zamanı üretir. Sonuçlar kaydedilmeden önce tek tek denetlenebilir, özgün başlık ve kapak geri getirilebilir. Buluttaki bir çalma listesindeki şarkılar için bu özelliği kullanmak istiyorsanız önce şarkıları yerel bir çalma listesine ekleyin. Eşleştirme sürerken şarkılar kaydedilebilir, denetlenecek ve diğerleri olarak ayrılır; aynı anda işlenen şarkı sayısı değiştirilebilir.
- **Yerel sanatçılar ve çalma listeleri**: Sıralama, blok ekleme ve silme işlemleri için geri alma özelliğiyle görünen sanatçıya göre gruplandırılır.
- **Birden çok şarkıyla işlem yapma**: Çalma listesi, albüm, podcast, çalma geçmişi, indirme yöneticisi veya müzik sunucusunda bir şarkıya uzun basıp şarkıları seçin. Altta bir çubuk açılır.
  - **Sırada çal** ve **Kuyruğa ekle** hepsini tek seferde ekler. Sayfadaki sıra korunur, kuyrukta zaten bulunan şarkılar yeni yerine taşınır, çalan şarkı yerinde kalır.
  - Üstteki simgeler şarkıları favorilere veya bir çalma listesine ekler ve indirir; değiştirilebilen listelerde silmek veya çıkarmak da mümkündür. Zaten favorilerde olan şarkılar atlanır ve bildirimden geri alınabilir. Yalnızca yerel dosyalar seçiliyse indirme görünmez.
- Çalma listelerini albüme veya parça numarasına göre sıralarken ve yerel albümleri gruplandırırken `Netease`, `网易云-` ve `QQ-` gibi kaynak ön ekleri dikkate alınmaz. Özgün albüm bilgileri korunur.
- NetEase'den indirilen şarkıların parça numarası, disk numarası ve albüm sanatçısı dosyaya yazılır; böylece yerel albüm özgün sırasını korur ve düetler aynı albümde kalır. Bu bilgileri içermeyen eski indirmeler, yerel kitaplık açıldığında şarkı kimliğiyle NetEase Cloud Music'te bir kez aranır. Sonuç yalnızca cihazda saklanır, dosyalar değiştirilmez. Çevrimdışı modda ve “Yalnızca cihazdaki müzik” açıkken arama yapılmaz.
- **Şarkı ansiklopedisi**: Türler, dil, BPM, katkıda bulunanlar, yorum önizlemeleri, benzer şarkılar ve ilgili çalma listeleri.

### ⬇️ İndirmeler, önbellek ve depolama

- **Uygulama içi indirmeler**: Devam ettirme ve başlangıç kurtarma özellikli çok platformlu ses indirme, varsayılan olarak 6 eşzamanlı indirme (1–8 arası ayarlanabilir).
- **Özel dizin**: SAF dizini ve dosya adı şablonları; değiştirdiğinizde mevcut indirmeler taşınır.
- **Önbellek sınırı**: Ses önbelleği varsayılan olarak 1 GB ile sınırlandırılmıştır.
- **Son çalınan şarkıları sakla**: 0–1000 parça kaydırıcısı son çalınan şarkıları korur; geçerli parça her zaman korunur.
- **Yerel içe aktarma önbelleği**: **Ayarlar → Depolama ve önbellek → Önbelleği temizle**, artık referansı kalmayan çıkarılmış kapakları ve geçici tarama dizinlerini kaldırır.
- **Kapak saklama**: Geçmiş, istatistikler veya diğer kayıtlar tarafından hala kullanılan kapaklar saklanır; geçerli oturumda kullanılan kapaklar bir sonraki soğuk başlangıçtan sonra yeniden değerlendirilir.

### 🔄 Senkronizasyon, istatistikler ve yedekleme

- **GitHub / WebDAV senkronizasyonu**: Çalma listeleri, favoriler, son çalınanlar, silme kayıtları ve oynatma istatistikleri kendi sahip olduğunuz uzak sunucularda saklanır.
- **Oynatma istatistikleri**: Parça, sanatçı ve albüm sıralamalarını, dinleme günlerini ve hafta içi gün ve saate göre dinlemeleri keşfedin. Güne, haftaya, aya, yıla veya özel bir tarih aralığına göre göz atın. Senkronizasyon etkinken kaydedilen saatlik toplamlar cihazlar arasında kullanılabilir. Her dinleme aralığının kesin başlangıç ve bitiş zamanları yalnızca onu kaydeden cihazda kalır.
- **Müzik ruh halleri** bir şarkıda birden fazla olabilir. Cihazdaki analiz, sesin yanı sıra Çince, Japonca, İngilizce ve Korece şarkı sözlerindeki yaygın ifadeleri de değerlendirir. Şarkı sözleri yoksa başlık yalnızca yardımcı bir ipucu sağlar. Oynatma istatistikleri ruh hallerini, türleri ve etiketleri dinleme süresine göre özetler. Eşitleme açıkken tanınan ruh halleri, etiketler ve tempo dinleme istatistikleriyle birlikte diğer cihazlara taşınır; şarkıların yeniden analiz edilmesi gerekmez. Doruk noktalarının yeri yine her cihazda ayrı bulunur.
- **Trafik istatistikleri**: Wi-Fi, mobil ve dolaşım olarak ayrılır.
- **Yedekleme ve geri yükleme**: Çalma listesi JSON içe ve dışa aktarma.
- **Yapılandırma dışa aktarma**: Varsayılan olarak oturum açma durumunu hariç tutar; isteğe bağlı olarak kimlik doğrulama dahil edilerek şifrelenebilir.

### 🎨 Arayüz ve kişiselleştirme

- **İki arayüz stili**: Material You ve sıvı cam (liquid glass) efektini destekleyen önizleme **Sade** stili.
- **Tema ve görünüm**: Dinamik renk, özel arka plan, şarkı sözü yazı tipi boyutu ve arayüz ölçeklendirmesi (telefonlarda 0.6–1.2x, araç modunda 0.6–1.5x).
- **Akışkan arka plan**: Oynatıcı sayfasında sese tepki veren, kapak renkli bir `RuntimeShader` arka planı (Android 13+).
- **Masaüstü ve araç**: Üç widget boyutu, başlatıcı kısayolları ve Bluetooth araç meta verileri.
- **Büyük ekranlar**: Tablet yatay modunda tam bir şarkı sözü sütunu sabitlenir; telefon yatay modunda kapak ve şarkı sözleri arasında geçiş yapılır.
- **TV ve TV kutuları**: Android TV, Google TV ve projektörlerde uygulama ayrı bir TV arayüzüne geçer; yön, OK ve geri tuşlarıyla her yere ulaşılır. Uygulama açıldığında oynat düğmesi seçilidir, tek basışla müzik başlar. Sol ve sağ tuşlar üstteki sayfaları değiştirir. Bir şarkının diğer işlemleri için OK tuşunu basılı tutun veya menü tuşuna basın. GitHub ve WebDAV eşitlemesi de ayarlardadır; belirteç veya sunucu adresi gibi uzun metinler için “Telefonda doldur” seçeneğini seçip kodu tarayarak telefonunuzda yazabilirsiniz (iki cihaz aynı ağda olmalıdır). Kumandayla gezinirken çalan kısa tuş sesi, ayarların Arayüz bölümünden kapatılabilir.
- **Android araç ekranları**: Araçlar için ayrı bir arayüz vardır. Oynatıcı hep görünür, düğmeler ve yazılar daha büyüktür; tek dokunuşla şarkı değişir, sözler veya liste açılır. Yön tuşları ve düğme de çalışır.
- **Sürüş modu**: Araç arayüzünde sekme çubuğunun sağ ucundaki küçük araba simgesine dokunun. Yalnızca büyük düğmeli oynatıcı ve tek dokunuşla başlayan listeler kalır; ünitede ses tanıma varsa istediğiniz şarkının adını söyleyebilirsiniz. Sözler, ayarlar, oturum açma ve yazı yazma kaldırılır; park ettikten sonra “Çık” ile tam arayüze dönersiniz. Uygulama bıraktığınız gibi açılır. Kendisi Android çalıştıran araçlar hareket halindeyken bu modu kendiliğinden açar. Sonradan takılan ünitelerin çoğu aracın hareket ettiğini bildirmez, orada kendiniz açın.

  ![Yatay ve dikey ekranda sürüş modu](images/car-driving-mode.webp)

- **TV ve araçta modlar**: Ayarların Modlar bölümünden kurulur ve yönetilir; LX Music kaynak betikleri de buradan kurulur. “Telefondan gönder” seçeneğini seçip kodu tarayın, ardından telefonunuzda dosyayı seçin veya bağlantıyı yapıştırın (iki cihaz aynı ağda olmalıdır). Kurulumdan önce izinler yine tek tek gösterilir. Modların Ana Sayfa ve Keşfet için eklediği düğmeler büyük ekranda Ana Sayfa ve Ara sayfalarında bir sıra olarak görünür; Kitaplık için ekledikleri sayfaların her biri orada ayrı bir bölüm olur.
- **Arayüzü değiştirme**: Uygulama telefon, TV veya araç arayüzünü kendisi seçer. Yanlış seçerse tema ve görünüm ayarlarındaki Arayüz seçeneğinden, TV ve araç arayüzünde ise ayarların Arayüz bölümünden değiştirebilirsiniz.

### 👥 Birlikte Dinle

- **Birleşik giriş**: **Şimdi Çalıyor → Diğer → Birlikte Dinle** altındaki kaydırılabilir sekmeleri kullanarak **Bulut** ve **Yerel ağ** arasında geçiş yapın. Tablet mini oynatıcısı ve **Ayarlar** aynı gruplamayı kullanır.
- **Odalar**: Gerçek zamanlı WebSocket senkronizasyonuyla bir oda oluşturun veya katılın.
- **Katılma**: İlk katılımda davet anahtarı gerekir; yeniden bağlanmalarda üye anahtarı kullanılır.
- **Senkronize durum**: Sunucu / dinleyici rolleri, tekrarlama ve karıştırma modları, saat kayması düzeltmesi ve sunucu çevrimdışı kurtarma.
- **Oynatma adayları**: Sunucu en fazla 3 aday paylaşabilir; dinleyiciler bunları önce kendi kalite politikalarıyla çözümler.

- **Yerel Ağ (LAN) Birlikte Dinle**, aynı Wi-Fi ağındaki cihazların odaları keşfetmesine veya adresle katılmasına olanak tanır. Odaları oynatıcıdaki hoparlör düğmesinden, **Şimdi Çalıyor → Diğer** bölümünden veya **Ayarlar → Birlikte Dinle** menüsünden yönetin. Sunucu sesi, kapak görselini ve şarkı sözlerini paylaşabilir. Üyeler varsayılan olarak oynatabilir ve duraklatabilir. **İlerleme** izni hem parça atlamayı hem de sarmayı kontrol eder ve varsayılan olarak etkindir. Üyeler oda ses düzeyini görebilir ve kendi cihazlarının ses düzeyini ve zamanlama kaymasını ayarlayabilirler. Sunucu ses kontrolü izni verirse, üyeler tüm cihazları birlikte ayarlamak için oda ses düzeyi kaydırıcısını sürükleyebilir veya yalnızca sunucu cihazın ses düzeyini değiştirebilirler. İzin ayarları sunucu cihazda kaydedilir. LAN odaları bulut odalarından ayrı çalışır ve şu anda USB özel çıktısını desteklemez. Bkz. [modül dokümantasyonu](../modules/ltwlan/README.md).

### 🧩 Modlar

- **Bir dosya, bir mod**: **Ayarlar → Modlar** sayfasında `.zip` veya `.js` dosyasını depolamadan veya bağlantıdan kurun. Bir anahtarla açılır, istediğiniz an kapatılır veya kaldırılır.
- **On biri hazır gelir**: LX Music kaynakları, bayramlar, kar, dökülen yapraklar, çiseleyen yağmur, ateş böcekleri, havai fişek, dilek fenerleri, kutup ışığı, yıldızlı gökyüzü ve kapak dalgası.
- **Neleri değiştirebilir**:
  - İçerik: müzik kaynakları, şarkı sözleri, arama sonuçları, sıra, şarkı bilgileri, çalma listeleri, ana sayfa önerileri veya ana sayfanın tamamı.
  - Görünüm: dinamik arka plan, efektler, şarkı değişirken kapağın hareketi, simgeler, tema rengi ve uygulama metinleri.
  - Kullanım: dokunma hareketleri, titreşim, ses düzeyi, bas ve yankı gibi ses işlemleri.
  - Arayüz: menü ögeleri, iletişim kutuları, ekranın altındaki kısa mesajlar, kendi sayfaları, üst çubukta düğmeler ve sekmeler; ana sayfada, listelerde ve oynatıcıda kartlar.
- **Çalma listeleri ve hesaplar**: izin verirseniz mod yerel listelerinizi okuyup değiştirebilir, dinleme geçmişinizi ve indirmelerinizi görebilir, NetEase Cloud Music, Bilibili ve YouTube Music hesaplarınızdaki listeleri kullanabilir. Oturum bilgilerinizi asla alamaz.
- **İzinler**: kurulumdan önce tek tek listelenir, sonradan değiştirilebilir. Fazlasını isteyen güncelleme önce sorar, modun yaptıkları **Etkinlik** bölümünde yazar.
- **Kendiniz yazın**: yeni mod için adım adım rehber, tamamlama, denetim ve deneme çalıştırması olan bir düzenleyici, yapay zekâ uygulamaları için bağlantı. Bir modun birkaç dosyası olabilir ve tek bir ZIP olarak paylaşılır.

Kullanımı ve dikkat edilecekler: [Modları kullanma](#modları-kullanma).

### 🛟 Kararlılık ve tanılama

- **Çevrimdışı mod**: Ağ durumunu algılar ve çevrimdışıyken yalnızca yerel dosyaları ve önbelleği kullanır.
- **Güvenli mod**: Bir JVM / Native çökmesi veya sistem ANR'sinden sonra günlükleri dışa aktarmak için güvenli moda girin.
- **Geliştirici modu**: Hata ayıklama problarını ve günlük görüntüleyiciyi etkinleştirmek için sürüm numarasına 7 kez dokunun. TV ve araç arayüzlerini telefonda da gösterebilir.

---

## Platform desteği

### NetEase Cloud Music

- Oturum açma, arama, küratörlü çalma listeleri, albümler, bulut depolama, oynatma, indirmeler, şarkı sözleri ve meta veri tamamlama.
- İzin eksik olduğunda oynatma yedeği (fallback); yerel favoriler "My Favorites" ile senkronize edilebilir.
- Sanatçı sayfaları, şarkı ansiklopedisi ve sanatçı takibi.
- Yorumlar popüler / en yeni / önerilen sıralamayı, iç içe yanıtları ve kopyalamayı destekler; oturum açmış kullanıcılar beğenebilir, gönderi paylaşabilir ve yanıtlayabilir.
- Platform kurallarına ve hesap izinlerine tabidir.

### Bilibili

- Web ve QR ile oturum açma, video arama, oluşturulan ve abone olunan favoriler ve koleksiyonlar.
- Çok parçalı videolar ses olarak oynatılır ve indirilir.
- Ana sayfa Popüler ve Orijinal müzik listelerini ve popüler müzik videolarını gösterir.
- Bağlantı tanıma, seçilen parçayı korur ve `season_id` üzerinden koleksiyon bağlamını geri yükler.
- Yorumlar popüler / en yeni sıralamayı ve iç içe yanıtları destekler; oturum açmış kullanıcılar etkileşime girebilir.
- Ses odaklıdır; tam video akışı yoktur.

### YouTube Music

- Uygulama, Çin anakarasında olup olmadığınızı SIM kartınıza, sistem dilinize ve saat diliminize bakarak belirler. Bölgeyi **Ayarlar → Dil ve içerik → Bölge** altında kendiniz de seçebilirsiniz. **Uluslararası** seçiliyken **Ana sayfa** YouTube Music önerilerini gösterir; NetEase ve Bilibili, siz oturum açana kadar arka planda kalır. **Keşfet**; şarkıları, videoları, sanatçıları, albümleri, öne çıkan çalma listelerini ve topluluk çalma listelerini destekler.
- Uygulama dilini istediğiniz zaman değiştirebilirsiniz. Bölge **Uluslararası** olarak seçiliyken aynı sayfada içerik dilinizi ve bölgenizi seçin. **İçerik ve keşif** altında çalma listelerinin nasıl önerileceğini ve müstehcen içeriklerin veya müzik videolarının gizlenip gizlenmeyeceğini seçin. Uluslararası ana ekrandaki dünya simgesi bu sayfayı açar. Sistem bölgesi Çin anakarasına ayarlı cihazlar, içerik dili için varsayılan olarak Basitleştirilmiş Çince ve içerik bölgesi için Japonya'yı kullanır.
- Uygun oturum açılmış oturumlar otomatik olarak yenilenir. Hesap ayarları yenileme durumunu gösterir. Ağ ayarları HTTP ve SOCKS5 proxy'leri ile DNS over HTTPS (DoH) destekler.
- İçerik erişimi platform kurallarına ve hesap izinlerine tabidir.

### Kendi Barındırdığınız Müzik Sunucusu (Navidrome / OpenSubsonic)

- Albümlere, şarkılara ve sanatçılara göz atın ve arama yapın; bir sanatçının albümlerini görüntüleyin.
- Mevcut oynatıcıyı, kapak görsellerini ve şarkı sözlerini kullanır.
- Yerel favorileri (isteğe bağlı olarak sunucuyla eşitlenir), orijinal dosya çevrimdışı indirmelerini ve sunucunuzdaki çalma listeleri ile puanları düzenlemeyi destekler.
- Sınırlı testlere sahip önizleme aşamasındadır; Birlikte Dinle ve profil taşıma henüz bağlanmamıştır.

### QQ Music

- **Şimdi Çalıyor** meta verisi ve şarkı sözü tamamlama.
- Oturum açma, oynatma veya kütüphane sayfaları yoktur.

### Modlardan gelen kaynaklar

- Kurduğunuz veya yazdığınız kaynak Keşfet, Kitaplık ve aramada görünür. Hesap gerekiyorsa **Ayarlar → Hesaplar** bölümünden oturum açın.
- Kaynak kendi listelerine şarkı eklemeyi destekliyorsa oynatıcıdaki **Çalma listesine ekle** penceresinin üstünde ayrı bir grubu olur; oradan bir liste seçin veya yenisini oluşturun. Birden çok şarkı için önce şarkıları seçin, sonra menüyü kullanın.
- Neyin aranıp çalınabileceğine ve listelerinin değiştirilip değiştirilemeyeceğine her mod kendisi karar verir. Uygulama hiçbir kaynak içermez ve önermez, bkz. [Modları kullanma](#modları-kullanma).

### Yerel Sesler

- Paylaş / aç ile içe aktarma, cihaz ve klasör tarama ve oynatma.
- Sanatçı gruplama, paylaşım ve çalma listesi yönetimi.
- **Yeni şarkıları NetEase’e ekle**. Otomatik eşitlemede kendi NetEase listeniz için bu seçeneği açın. Yalnızca bu cihazda yeni eklenen NetEase şarkıları gönderilir. Ortak şarkılar NetEase’den kaldırıldığında başka bir kaynakta yoksa yerel listeden de kaldırılır. Yerel silme NetEase’i etkilemez. Eşitlemeyi veya kaynağı kapatmak ya da bağlantıyı kesmek bekleyen eklemeleri iptal eder.

Çevrimiçiyken, hangi bölümün çalınacağını seçmek için **My Favorites** (Favorilerim) içindeki veya yerel bir çalma listesindeki masaüstünden senkronize edilmiş çok parçalı bir Bilibili videosuna dokunun.

---

## Müzik sunucusuna bağlanma

> [!WARNING]
> Sınırlı testlere sahip önizleme sürümüdür. Uyumluluk ve kararlılık sunucuya, kütüphaneye ve ağa göre değişiklik gösterir. Birlikte Dinle ve profil taşıma henüz bağlanmamıştır.

1. **Ayarlar → Hesaplar → Müzik sunucuları** altında bir ad, adres, kullanıcı adı ve parola girin, ardından bağlantı kontrolü geçtikten sonra kaydedin.
2. `https://music.example.com:4533/navidrome/` gibi sunucunun temel adresini kullanın. Bağlantı noktaları ve ters proxy alt yolları sorunsuz çalışır; `/app/` ve `/rest/` kısımlarını eklemeyin.
3. **Kitaplık → Müzik sunucuları** bölümünü açın, bir profil seçin ve albümlere, şarkılara, sanatçılara, çalma listelerine, favorilere ve türlere göz atın veya arama yapın. Bir sanatçıyı açtığınızda albümleri, sunucu biliyorsa biyografisi, popüler şarkıları ve benzer sanatçılar görünür. Çalma listeleri kendi listelerinizi ve diğer kullanıcıların sizinle paylaştıklarını içerir; favoriler sunucuda yıldızlanan şarkı, albüm ve sanatçılardır; albüm ve sanatçılar kendi sayfalarından favorilere eklenebilir. Şarkı menüsündeki “Benzer şarkıları çal”, o şarkıyla başlar ve sunucunun seçtiği benzer şarkılarla sürer; bunun için sunucunun Last.fm gibi bir hizmete bağlı olması gerekir.
4. Kategorileri değiştirmek arama sorgunuzu korur; bir albümün içinde arama yapmak yalnızca o albümü filtreler.
5. Bir şarkıyı çalın veya favorilere, kuyruğa ya da bir çalma listesine ekleyin. Listeye ekleme ekranında uygulamadaki listeler ve şarkının sunucusunda değiştirebildiğiniz listeler görünür. Çalma listeleri kategorisinde sunucuda yeni liste oluşturabilir, listenin sağ üstündeki menüden adını değiştirebilir, paylaşabilir veya silebilir, şarkıları seçip kaldırabilirsiniz. Şarkı menüsündeki puan sunucuda saklanır. Bu değişiklikler hemen sunucuya yazılır ve diğer istemcilerde de görünür. Favoriler varsayılan olarak yalnızca uygulamada kalır. Favoriler kategorisinde veya **Ayarlar → Hesaplar** altında müzik sunucusu favori eşitlemesini açarsanız favorileriniz ile sunucuda yıldızlanan şarkılar aynı kalır: ilk eşitleme iki listeyi birleştirir, sonrasında bir taraftaki değişiklik diğerini de değiştirir.
6. Şarkı sözleri önce sunucunun yapılandırılmış şarkı sözlerinden, ardından standart şarkı sözü uç noktasından gelir.
7. Bir şarkıya uzun basın veya birkaç şarkı seçin, ardından **Download to local** (Yerele indir) seçeneğini seçin. Sunucu izin veriyorsa dosyalar orijinal biçimini korur; indirme yöneticisinde ilerleme ve yeniden denemeler yer alır.
8. Tamamlanan indirmeler **Yerel müzik → İndirildi** altında görünür ve çevrimdışı olarak veya profili kaldırdıktan sonra bile çalınabilir kalır.

**Nasıl çalışır**

- **Dizin önbelleği**: Bir profili açmak tam albüm, şarkı ve sanatçı dizinlerini yükler ve önbelleğe alır. Aramalar yerel dizinleri kullanır ve önbellek 24 saat boyunca yeniden kullanılır.
- **Manuel yenileme**: Kütüphane değişikliklerinden sonra yenileyin; başarısız bir yenileme mevcut dizinleri korur.
- **Medya yükleme**: Önbellek yalnızca meta verileri tutar. Kapak görselleri isteğe bağlı olarak yüklenir ve sesler oynatma veya indirme sırasında getirilir.
- **Sanatçı görselleri**: Önce sunucu görselleri, aksi takdirde sanatçının kapağı olan son şarkısının kapağı kullanılır.
- **Kimlik bilgileri**: Profiller ve parolalar şifrelenmiş yerel depolamada tutulur ve senkronizasyonla taşınmaz.
- **Düzenleme**: Yalnızca ad ve parola değiştirilebilir. Yeni bir adres veya kullanıcı adı yeni bir profil gerektirir ve mevcut çalma listesi girişleri taşınmaz.
- **Kapak görseli senkronizasyonu**: Kapaklar kimlik doğrulama parametreleri olmadan uç nokta URL'leri olarak senkronize edilir; özel sunucular yine de oturum açma gerektirir.
- **Birden fazla cihaz**: Aynı adres ve kullanıcı adına sahip başka bir Android cihaz bu kapakları yükleyebilir. Masaüstü istemcileri şimdilik yalnızca URL'leri saklar.

Protokol ve istemci davranışı için [API sözleşmesine](./music-server-api.md) (Çince) bakın.

---

## Modları kullanma

Mod, tek bir `.zip` veya `.js` dosyasıdır. Müzik kaynağı ekleyebilir, arka planı ve simgeleri değiştirebilir, görsel efekt ekleyebilir, şarkı sözlerini veya uygulama metinlerini düzenleyebilir, hatta ana sayfanın yerine geçebilir. Yeri: **Ayarlar → Modlar**.

**Uygulamayla gelen modlar**

LX Music sources ve Festivals açık, diğerleri kapalı gelir, istediğinizi açarsınız:

- **LX Music sources**: LX Music için yazılmış özel kaynak betiklerini dosyadan veya bağlantıdan içe aktarır. Uygulama hiçbir kaynak betiği içermez ve önermez
- **Festivals**: bayram günlerinde gezinme simgeleri değişir, ana sayfa başlığının yanına küçük bir süs gelir. **Always show** ayarıyla bir bayramın görünümünü bütün yıl kullanabilirsiniz
- **Snowfall, Aurora** ve diğerleri: oynatıcı sayfasına efekt veya farklı bir arka plan ekler; miktarı ve rengi ayarlanır

**Başkasının yazdığı modu kurma**

1. **Dosyadan** veya **Bağlantıdan** seçin.
2. Açılan sayfada istediği her izin, erişebileceği her site ve ZIP ise içindeki dosyalar yazar. Vermek istemediklerinizi kapatın.
3. Kurun. İzinleri daha sonra modun sayfasından değiştirebilir, modu kapatabilir veya kaldırabilirsiniz. Kaldırınca kaydettiği veriler, ayarları ve oturumu da silinir; listelerinizdeki şarkıları kalır ama artık çalınamaz.

Bir güncelleme yeni izin isterse önce size sorulur.

Bir modu kullanırken kapalı bir izne ihtiyaç duyarsa uygulama size sorar. İki kez reddettikten sonra **Bir daha sorma** seçeneği de çıkar. Yeniden sorulmasını isterseniz modun sayfasında **Yeniden sor** düğmesine dokunun.

**Bir moda güvenip güvenmemek**

- Yalnızca görünümü değiştiren bir modun ağ iznine ihtiyacı yoktur
- "Her web sitesine erişebilir", modun aldığı bilgiyi herhangi bir yere gönderebileceği anlamına gelir. LX betikleri yapıları gereği bunu ister, yalnızca güvendiklerinizi ekleyin
- Modlar diğer platformlardaki oturum bilgilerinizi göremez ve telefonunuzdaki dosyaları okuyamaz. Ayrıntılar: [güvenlik notları](./mod/security_EN.md) (İngilizce)
- Bir modun yüklendikten sonra ne yaptığını görmek için sayfasındaki **Etkinlik** bölümünü açın: bağlandığı siteler, değiştirdiği çalma listeleri ve reddedilen istekler zaman sırasıyla listelenir

**Sık görülen izinler ne anlama gelir**

Efekt, simge ve tema rengi gibi yalnızca görünümü değiştiren izinleri rahatça verebilirsiniz. Aşağıdakiler içeriğinize veya hesaplarınıza dokunur, dikkatle bakın. Diğerleri izin istenirken açıklanır:

| İzin | Neye olanak tanır | Ne zaman verilir |
|---|---|---|
| İnternet erişimi | Listelenen sitelere erişir. "Her web sitesine erişebilir" yazıyorsa her yere bağlanabilir | Kaynak ve senkronizasyon gibi ağ gerektiren işler için |
| Hesapta oturum açma | Oturum açma formuna yazdığınız hesap adı ve parola moda verilir | Yalnızca güvendiğiniz bir yazara, hangi platformda oturum açtığınızı bilerek |
| Dinleme geçmişinizi okuma | Neyi, hangi gün, ne kadar dinlediğinizi görür | İstatistik modlarına. Ağ izni de varsa bunları dışarı gönderip göndermeyeceğini düşünün |
| Platform hesaplarınızı görme, platform hesaplarınızı değiştirme | NetEase Cloud Music, Bilibili ve YouTube Music listelerinizi okur veya değiştirir | Listeleri platformlar arasında eşitlemek için. Oturum bilgilerinizi alamaz, şarkı çıkarmadan önce her seferinde sorar |
| Çalma listelerinizi değiştirme | Liste oluşturur, yeniden adlandırır, sıralar, şarkı ekler ve çıkarır | Liste düzenleyen modlara. Liste silmeden önce her zaman sorulur |
| Arayüz metinlerini değiştirme | Düğme adları dahil uygulama metinlerini değiştirir | Çeviri modlarına. Mod yönetimi ve izin sayfaları etkilenmez |
| Ana sayfayı devralma | Ana sayfada kendi sayfasını gösterir veya bölümlerin sırasını belirler | Farklı bir ana sayfa istediğinizde. Uygulamanın kendi ana sayfasına başlık çubuğundan ve ayarlardan dönülür, ana sayfa ayarlarınız korunur |
| Port açma, yerel ağ için port | Telefondaki diğer uygulamalar veya aynı Wi-Fi ağındaki cihazlar modu kullanabilir | Web'den kumanda veya kısayollar için, yalnızca güvendiğiniz ağlarda |

**Bir mod ana sayfayı devraldığında**

Ana sayfayı devralma izni olan bir mod orada kendi sayfasını gösterebilir. Ayarlardaki ana sayfa seçenekleri o sırada soluk görünür; üstte hangi modun yönettiği yazar, altta o modun kendi ayarları listelenir. Uygulamanın kendi ana sayfasına aynı yerden dönebilirsiniz. Modu kapatmak, kaldırmak veya izni geri almak da aynı sonucu verir ve eski ayarlarınız yerinde durur. Yalnızca sırayı değiştiren modlar bu seçenekleri kapatmaz.

**Bir kaynak şarkının çalınamadığını söylediğinde**

Bazı kaynaklar nedenini yazar: yalnızca önizleme vardır, üyelik gerekir veya şarkı bölgenizde sunulmaz. Yanında oturum açtıran veya açıklamayı gösteren bir düğme olabilir. Önizleme olarak işaretlenen şarkı, tam şarkı olarak önbelleğe alınmaz. Bu metinleri mod yazar, uygulama yalnızca gösterir.

**Kaynakları sıralama**

Keşfet sayfasında bir kaynak sekmesine uzun basıp sürükleyin. Mod kaynakları da kendi aralarında aynı şekilde sıralanır. Keşfet her zaman ilk sıradaki kaynakla açılır.

**Kaynak kodunu düzenleme**

Her modun sayfasından kodu açılıp düzenlenebilir, kaydedince hemen geçerli olur. Uygulamayla gelen modlar ilk hâline döndürülebilir. Kendi modunuzu yazmak için **Yeni mod** düğmesine dokunun, uygulama adım adım yol gösterir. Ayrıntılar için [telefonda mod yazma](./mod/editor_EN.md) ve [geliştirici belgelerine](./mod/README_EN.md) bakın (İngilizce).

**Bir sorun çıkarsa**

Üç kez hata veren mod kapatılır, nedeni sayfasında yazar. Uygulama açılamazsa güvenli mod gelir ve oradan bütün modlar tek düğmeyle kapatılır.

---

## Senkronizasyon

NeriPlayer, meta verileri **kendi** GitHub deponuza veya bir WebDAV uzak dosyasına senkronize edebilir. Uygulama içinden oluşturulan depolar varsayılan olarak gizlidir ve mevcut bir depoyu da bağlayabilirsiniz.

**Senkronize edilen nesneler**: yerel çalma listeleri, favori çalma listeleri, son çalınanlar, son çalınan silme kayıtları ve oynatma istatistikleri.

### Kullanım

1. **Ayarlar** içinde **Yedekleme ve geri yükleme** bölümünü açın.
2. GitHub için `repo` kapsamına sahip bir Personal Access Token oluşturun.
3. Belirteci doğrulayın, ardından varsayılan gizli depoyu oluşturun veya mevcut bir depoyu bağlayın.
4. Otomatik senkronizasyonu etkinleştirin veya **Şimdi senkronize et** seçeneğine dokunun.

Yeni kurulumlar doğrudan V5 kullanır. Güncellemeden sonra bir iletişim kutusu tüm cihazların güncellendiğini onaylamanızı ister ve onaylayana kadar senkronizasyon duraklatılır. Önce senkronizasyona katılan her cihazı güncelleyin, ardından adresi taşımak için onaylayın ve hemen senkronize edin.

### Davranış

- 🔒 **Kimlik bilgileri**: GitHub belirteci ve WebDAV parolası `Android Keystore + EncryptedSharedPreferences` içinde saklanır.
- ⚠️ **Aktarım**: Düz HTTP adresleri bir şifresiz metin (cleartext) uyarısı gösterir.
- 🔄 **Zamanlama**: Bir değişiklik 5 saniye sonra senkronize edilir, ayrıca saatlik periyodik senkronizasyon yapılır.
- 🔀 **Birleştirme**: Çalma listeleri, geçmiş, istatistikler ve silme kayıtları üç yönlü birleştirme (three-way merge) kullanır. Bu, gerçek zamanlı itme değil, arka planda iki yönlü senkronizasyondur.
- 📦 **Uzak biçim**: V5, ZSTD parçalarını artımlı olarak yükler ve her şarkı sözünü bir kez saklar.
- 🧷 **Yazma koruması**: Güçlü ETag koşullu yazmaları tercih edilir; Nutstore ve benzeri hizmetler bunun yerine bildirim parmak izlerini kontrol eder.
- 🔓 **Şifreleme**: Uzak dosyalar uçtan uca şifrelenmez.

---

## Birlikte Dinle dağıtımı

NeriPlayer, Birlikte Dinle özelliğini içerir. Kendi sunucunuzu dağıtabilir veya başka biri tarafından dağıtılan bir sunucuyu kullanabilirsiniz.

- Depo içi sunucu kaynağı: `np-submodule/NeriPlayer-LTW`
- Herkese açık dağıtım şablonu: [TheSmallHanCat/NeriPlayer-LTW](https://github.com/TheSmallHanCat/NeriPlayer-LTW)

Sunucu **Cloudflare Workers** ve **Durable Objects** üzerinde çalışır ve WebSocket üzerinden gerçek zamanlı olarak senkronize olur.

### Cloudflare Workers'a tek tıkla dağıtım

[![Deploy to Cloudflare](https://deploy.workers.cloudflare.com/button)](https://deploy.workers.cloudflare.com/?url=https://github.com/TheSmallHanCat/NeriPlayer-LTW)

Uygulamanın **Ayarlar** bölümünde sunucu adresini belirleyebilir, kullanılabilirliği test edebilir ve yerel Birlikte Dinle kimliğini sıfırlayabilirsiniz.

- Oda kimlikleri 6 okunabilir karakterden oluşur.
- Takma adlar 1–24 karakterdir: Çince, Latin harfleri ve rakamlar.
- İlk katılımda davet bağlantısındaki anahtar kullanılmalıdır.
- Bulut odaları çevrimiçi parçaları destekler. LAN odaları yerel sesleri de destekler.

Tam protokol, olay modeli ve dağıtım ayrıntıları için [np-submodule/NeriPlayer-LTW/README.md](https://github.com/TheSmallHanCat/NeriPlayer-LTW#readme) dosyasına bakın.

---

## Bilinen sorunlar

### Ağ

- Üçüncü taraf platformlar için bölünmüş tünelleme (split-tunneling) kuralları kullanın; genel bir proxy bazı API'lerin beklenmeyen veriler döndürmesine neden olabilir.

### İndirmeler

- İndirmeler sistem indirme servisi yerine uygulama içi yöneticiyi kullanır. Uygulamanın arka plan yaşam döngüsü sınırları dahilinde devam ettirme ve başlangıç kurtarmayı desteklerler.
- Manuel iptal, kontrol noktalarını ve kısmi dosyaları temizler; yalnızca ağ politikası duraklatmaları ve kurtarılabilir hatalar devam ettirme durumunu korur.
- Özel bir SAF dizinine dışarıdan erişmek daha kolaydır, ancak tarama, taşıma ve yazma işlemleri uygulamanın özel dizininden daha yavaştır.

### USB özel çıktısı

- Uyumlu bir DAC ve ön plan servisi gerektirir. Ekran kapalıyken oynatma durursa, **Ayarlar** içinde istendiği gibi pil ve arka plan kısıtlamalarını kaldırın.
- UAC2 eşzamansız modu tek bir açık geri bildirim uç noktası ve desteklenen bir saat topolojisi gerektirir; örtülü geri bildirim ve doğrulanamayan topolojiler desteklenmez.
- Sistem ses çıktısını kullanmak için USB özel modunu kapatın.
- Telefon ve DAC uyumluluğu gerçek cihaz kontrolleri gerektirir.

### Ses çıktısı

- 32-bit yüksek çözünürlüklü çıktı; ses yüksekliği dengelemeyi, kanal dengesini, ses görselleştirmeyi ve uygulama içi oynatma hızını atlar. Bu özelliklere ihtiyacınız olduğunda kapatın.
- Şarkı ilerliyor ama ses gelmiyorsa oynatma sayfasındaki Diğer seçenekler menüsünde "Ses gelmiyor mu?" öğesine dokunarak uyumlu oynatmaya geçin: AAC, MP3, Opus ve Vorbis kodunu telefonun çözücüsü yerine uygulama çözer, bu biraz daha fazla pil kullanabilir. Ayarlar → Çalma bölümünden de açıp kapatabilirsiniz.
- Karaoke, arm64 işlemci ve yaklaşık 3 GB veya daha fazla bellek gerektirir. 44,1 / 48 / 88,2 / 96 / 176,4 / 192 kHz mono ve stereo sesi destekler, diğer biçimlerde özgün kayıt çalınır. Altyapıda bir miktar vokal kalabilir; sonuç şarkıdan şarkıya değişir.
- LSE desteği olmayan eski ARM64 cihazlarda güncellemeden sonra karaoke veya otomatik kelime zamanlaması bölümünde İndir'e bir kez dokunarak ortak [uyumlu çalışma zamanını](https://github.com/cwuom/NeriPlayer/releases/download/vocal-separation-v4/nvs-runtime-executorch-1.5.1-arm64-v8a-baseline.zip) (yaklaşık 2,8 MB) indirin. Aynı sürümdeki yüklü modeller korunur. Çevrimdışı içe aktarırken bu ZIP dosyasını karaoke dosyalarıyla veya şarkı sözlerinin çevrimdışı paketiyle birlikte seçin.
- Otomatik kelime zamanlaması 64 bit işlemci gerektirir. Yalnızca 15 dakikaya kadar olan şarkılar işlenir. Tamamen önbelleğe alınmamış çevrimiçi şarkılar en düşük kalitede bir kez daha yüklenir ve dinlendikten sonra silinir. Tarifeli ağlarda bu yapılmaz ve şarkının önce tamamen önbelleğe alınması gerekir; aynısı müzik sunucularındaki şarkılar ve birlikte dinleme odasından aktarılan sesler için de geçerlidir. Kantonca sözler Mandarin okunuşuyla eşleştirildiği için doğruluk daha düşüktür. Eşleşmeyen satırlar satır düzeyinde kalır.
- DLNA / UPnP yayını, telefonun ve oynatıcının aynı yerel ağda (LAN) olmasını gerektirir; yayın sırasında kod çözme uzak oynatıcıda gerçekleştiğinden yerel DSP efektleri, karaoke ve oynatma hızı atlanır.

### Bluetooth araç

- AVRCP'de şarkı sözü alanı bulunmadığından araç şarkı sözleri parça başlığı alanı üzerinden gönderilir. Yenileme hızı ve kapak görseli telefon işletim sistemine ve araç ünitesine bağlıdır.
- Android Auto standart araç içi arayüzünü kullanır.
- Android Automotive OS için ayrı bir derleme yoktur; aynı paket kurulur ve kitaplığa aracın medya merkezinden de ulaşılır. Üçüncü taraf uygulamaların kurulup kurulamayacağını araç üreticisi belirler; şimdiye kadar yalnızca resmî öykünücüde denendi.

### Şarkı Sözleri

- Transliterasyon, platform yanıtında veya gömülü etiketlerde transliterasyon verisi gerektirir.
- Oluşturulan şarkı sözü kartları uygulama önbellek dizininde tutulur ve önbellek temizlenerek silinebilir.
- ColorOS kilit ekranı sözleri deneyseldir, üretici desteğinin yanı sıra Root / Shizuku gerektirir ve sistem güncellemelerinden sonra yeniden kontrol edilmelidir.

### Platform kapsamı

- Bilibili tam bir video keşif akışına değil, arama, favoriler, koleksiyonlar ve ses oynatmaya odaklanır.
- QQ Music yalnızca **Şimdi Çalıyor** meta verisi ve şarkı sözü tamamlama için kullanılır.

### Senkronizasyon ve dışa aktarma

- Uzak senkronizasyon dosyaları uçtan uca şifrelenmez.
- Yapılandırma dışa aktarmaları varsayılan olarak oturum açma durumunu hariç tutar. Kimlik doğrulama bilgilerini dahil ederseniz bir parola belirleyin ve güvende tutun; parola dışa aktarma dosyasında saklanmaz ve kurtarılamaz.
- Eşzamanlı güncellemeler aynı dalı çatalladığında bir çakışma bildirilir ve uzak commit'ler asla zorla üzerine yazılmaz.

### Diğer

- Uzun ses konum belleği hiçbir zaman sizin ayarladığınız başlangıç konumunu geçersiz kılmaz ve üçüncü taraf platform geçmişine geri yazılmaz.
- Dinleme geçmişi senkronizasyonu (varsayılan olarak kapalıdır) **Ayarlar → Hesaplar** bölümünden platform başına açılır. Bir NetEase şarkısı 30 saniye sonra veya bittiğinde dinleme kayıtlarına ve sıralamalara sayılır; Bilibili oynatma ilerlemesini alır ve hesapta Bilibili geçmişi duraklatılmışken hiçbir şey gönderilmez. Başarısız bildirimler oynatmayı asla etkilemez ve yeniden denenmez.
- Bilibili SponsorBlock herkese açık bir API'yi sorgular ve Birlikte Dinle odalarında devre dışıdır.

---

## Gizlilik

- Herkese açık bulut medya dağıtım hizmeti yoktur ve reklam, üçüncü taraf analiz veya çökme bildirimi SDK'ları bulunmaz.
- Senkronizasyon hedefini siz seçer ve sahip olursunuz; kişisel medya verileri asla bakımcı tarafından kontrol edilen bir platformda toplanmaz.
- Önbellek, indirmeler, yerel çalma listeleri, geçmiş, oynatma istatistikleri, ayarlar ve kimlik doğrulama verileri cihazda saklanır.
- Çalma listeleri, favoriler, geçmiş ve oynatma istatistikleri gibi meta veriler yalnızca GitHub veya WebDAV senkronizasyonunu etkinleştirdiğinizde senkronize edilir.
- Ses önbelleği, indirilen dosyalar, çerezler ve oynatma belirteçleri asla geliştiriciye yüklenmez.
- Kitaplıkta sözle arama cihazda sonuç bulamazsa yazdığınız metin, hesabınız olmadan NetEase Cloud Music'e ve QQ Music'e gönderilir. Çevrimdışı modda ve “Yalnızca cihazdaki müzik” açıkken gönderilmez.
- Şarkı tanıma yalnızca siz başlattıktan sonra kayıt yapar. Kayıt iş bitince atılır ve hiçbir zaman dosyaya yazılmaz. NetEase Cloud Music'e yalnızca kayıttan hesaplanan ses parmak izi, hesabınız olmadan gönderilir.
- Oynatma geçmişi ve istatistikler varsayılan olarak üçüncü taraf platformlara gönderilmez. Yalnızca **Ayarlar → Hesaplar** bölümünden dinleme geçmişi senkronizasyonunu etkinleştirdikten sonra şarkı / video kimlikleri, dinleme süresi ve oynatma ilerlemesi hesabınız altında NetEase Cloud Music veya Bilibili'ye gönderilir.
- Yapılandırma dışa aktarmaları varsayılan olarak oturum açma durumunu hariç tutar; dahil edilmesi kimlik doğrulama ve senkronizasyon bilgilerini dışa aktarır, bu nedenle bir parola belirleyin ve gizli tutun.
- Android sistem bulut yedeklemesi ve cihaz aktarımı varsayılan olarak devre dışıdır.
- Üçüncü taraf platformlardaki erişim günlükleri ve risk kontrol politikaları o platformların kendi gizlilik politikaları kapsamında ele alınır.

---

## Hata bildirimi

- Önce geliştirici modunu etkinleştirin (**Ayarlar** içinde **sürüm numarası** alanına 7 kez dokunun). Bu işlem düz dosya günlüğünü açar ve çökme günlükleri ayrı olarak kaydedilir.
- İşletim sistemi sürümü, cihaz modeli, uygulama sürümü, yeniden oluşturma adımları ve ilgili günlüklerle bir [issue](https://github.com/cwuom/NeriPlayer/issues) açın.
- iOS önizlemesi için [bu formu](https://github.com/cwuom/NeriPlayer/issues/new?template=ios-bug-report.yml) kullanın. Günlük **Ayarlar → Genel → Çalışma günlükleri** altındadır; uygulamayı kapatmadan önce dışa aktarıp ekleyin.
- Windows'ta günlükleri filtreleme: `adb logcat | findstr NeriPlayer`
- Linux / macOS'ta günlükleri filtreleme: `adb logcat | grep NeriPlayer`
