[English](./acknowledgements_EN.md) | [中文](./acknowledgements.md) | [Türkçe](./acknowledgements_TR.md)

# Teşekkürler

NeriPlayer aşağıdaki açık kaynaklı projeleri kullanır veya referans alır. Geliştiricilerine ve katkıda bulunanlara teşekkür ederiz.

## Platform API'leri ve akış çözümleme

- [netease-cloud-music](https://github.com/chaunsin/netease-cloud-music): NetEase Cloud Music API'sinin Go uygulaması, API referansı
- [NeteaseCloudMusicApi](https://github.com/Binaryify/NeteaseCloudMusicApi) ve [api-enhanced](https://github.com/NeteaseCloudMusicApiEnhanced/api-enhanced): Node.js ile yazılmış NetEase Cloud Music API'si; QR ile oturum açma, kişisel radyo ve dinleme geçmişi bildirimi için referans
- [CurrentMusic](https://github.com/CurrentMusic-Team/CurrentMusic): kendi sunucunuzda barındırılan müzik oynatıcı, NetEase oynatma cihazının adlandırılması için referans
- [bilibili-API-collect](https://github.com/SocialSisterYi/bilibili-API-collect): topluluğun derlediği Bilibili API belgeleri
- [BilibiliSponsorBlock](https://github.com/hanydd/BilibiliSponsorBlock): Bilibili videoları için topluluğun işaretlediği bölümler, otomatik atlama için kullanılır
- [Metrolist](https://github.com/MetrolistGroup/Metrolist): üçüncü taraf YouTube Music istemcisi, akış seçimi ve paralel parçalı indirme için referans
- [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor): YouTube ses akışlarını çözümlemek için yedek yöntem
- [ejs](https://github.com/yt-dlp/ejs): yt-dlp'nin JavaScript sınama çözücüsü, YouTube oynatma adreslerini çözmek için kullanılır
- [OpenSubsonic](https://opensubsonic.github.io/) ve [Navidrome](https://github.com/navidrome/navidrome): kendi müzik sunucunuza bağlanma özelliğinin temel aldığı API belirtimi ve sunucu

## Şarkı sözleri

- [accompanist-lyrics-core](https://github.com/6xingyv/accompanist-lyrics-core): şarkı sözü ayrıştırma, dönüştürme ve dışa aktarma kitaplığı
- [accompanist-lyrics-ui](https://github.com/6xingyv/accompanist-lyrics-ui): Compose için karaoke şarkı sözü bileşeni
- [LDDC](https://github.com/chenmozhijin/LDDC): çok platformlu şarkı sözü indirme ve eşleştirme aracı, manuel eşleştirme deneyimi için referans
- [LRCLIB](https://github.com/tranxuanthang/lrclib): açık şarkı sözü veritabanı, seçilebilir şarkı sözü kaynağı
- [AMLL TTML DB](https://github.com/amll-dev/amll-ttml-db): topluluğun sürdürdüğü TTML şarkı sözü veritabanı, kelime düzeyinde zamanlamayı tamamlamak için kullanılır
- [Lyricon](https://github.com/tomakino/lyricon) ve [SuperLyricApi](https://github.com/HChenX/SuperLyricApi): geçerli şarkı sözünü durum çubuğu sözleri gibi harici uygulamalara iletir
- [HyperNotification](https://github.com/xzakota/HyperNotification): Xiaomi Super Island bildirimlerini oluşturur
- [Capsulyric](https://github.com/FrancoGiudans/Capsulyric) ve [InstallerX Revived](https://github.com/wxxsfxyzm/InstallerX-Revived): Super Island şarkı sözlerinde kullanılan Shizuku uyarlamasının port edildiği kaynaklar

## Oynatma ve ses

- [AndroidX Media3](https://github.com/androidx/media): oynatmanın çekirdeği; LAN Birlikte Dinle için aşamalı oynatma ve perdeyi koruyan hız düzeltmesi de sağlar
- [FFmpeg](https://github.com/FFmpeg/FFmpeg): Media3 uzantısı üzerinden FLAC ve ALAC için öncelikli kod çözücü, ayrıca APE için kod çözücü
- [libusb](https://github.com/libusb/libusb): USB özel çıkışı için cihaz erişimi
- [TagLib](https://github.com/taglib/taglib) ve [Kyant0/taglib](https://github.com/Kyant0/taglib): ses etiketlerini ve kapak resimlerini okuyup yazar; ikincisi Android sarmalayıcısıdır
- [ExecuTorch](https://github.com/pytorch/executorch): karaoke vokal ayırma ve söz hizalama modellerini cihaz üzerinde çalıştırır
- Standart model, [Free Music Archive](https://github.com/mdeff/fma) müzikleri ve [Mel-Band RoFormer Duality](https://huggingface.co/Aname-Tommy/Mel-Band-Roformer_Duality) ile üretilen vokal hedefleri kullanılarak eğitildi.
- Ultra modeli [musetric/mel-band-roformer-duality-student](https://huggingface.co/musetric/mel-band-roformer-duality-student) temel alınarak hazırlandı. Ayrıntılar için [model notlarına](https://github.com/cwuom/NeriPlayer/releases/tag/vocal-separation-v5) bakın.
- Uzamsal sesin çalgı tanıma ağı, Free Music Archive müzikleri ve [Demucs](https://github.com/facebookresearch/demucs) ile Mel-Band RoFormer Duality tarafından üretilen hedefler kullanılarak eğitildi. Ağırlıkları CC BY-SA 4.0 ile lisanslanmıştır.
- Uygulamada işlenen uzamsal ses, MIT Media Lab'den Bill Gardner ve Keith Martin'in [KEMAR yapay kafa ölçümlerine](https://sound.media.mit.edu/resources/KEMAR.html) dayanır. Yalnızca bunlardan hesaplanan zaman ve düzey farkları kullanılır.
- Söz hizalama modelleri [GTSinger](https://github.com/AaronZ345/GTSinger), [M4Singer](https://github.com/M4Singer/M4Singer), Free Music Archive müzikleri ve RWC, CSD, Common Voice Kantonca gibi diğer verilerle eğitildi; gerçek şarkıların eğitim hedefleri [ZIPA](https://github.com/lingjzhu/zipa) ile üretildi. Tüm kaynaklar [NOTICE](https://github.com/cwuom/NeriPlayer/releases/download/lyric-alignment-v3/nla-NOTICE.txt) dosyasında listelenir. Ağırlıklar CC BY-NC-SA 4.0 lisanslıdır ve ticari amaçla kullanılamaz.

## Ağ, Birlikte Dinle ve senkronizasyon

- [OkHttp](https://github.com/lysine-dev/okhttp): platform istekleri, indirmeler, senkronizasyon ve Birlikte Dinle için HTTP ve WebSocket istemcisi
- [BeatSync](https://github.com/freeman-jiang/beatsync): eşleştirilmiş prob algoritması LAN Birlikte Dinle saat senkronizasyonu için port edilmiştir; özgün uygulama Kotlin portunu doğrulamak için de kullanılır
- [Java-WebSocket](https://github.com/TooTallNate/Java-WebSocket): LAN Birlikte Dinle'de oda kontrol mesajları için oda sahibinin WebSocket sunucusu
- [NanoHTTPD](https://github.com/NanoHttpd/nanohttpd): LAN oda üyeleriyle ses paylaşan ve dinleme istatistiklerini MCP üzerinden sunan cihaz içi HTTP sunucusu
- [zstd-jni](https://github.com/luben/zstd-jni): senkronizasyon verilerini sıkıştırır
- [Brotli](https://github.com/google/brotli): NetEase Cloud Music API yanıtlarını açar

## Arayüz

- [HyperCeiler](https://github.com/ReChronoRain/HyperCeiler): **Now Playing** (Şu An Çalınıyor) ekranının ilk akışkan arka plan gölgelendiricisi için referans
- [Miuix](https://github.com/compose-miuix-ui/miuix): uyarlanan sürekli eğrilikli köşelerin ve sekme çubuğu hareketlerinin kaynağı
- [AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass): sekme çubuğu merceğinde uyarlanan kırılma ve dağılma gölgelendiricisinin kaynağı
- [MaterialKolor](https://github.com/jordond/MaterialKolor): bir çekirdek renkten Material 3 renk şeması üretir
- [Coil](https://github.com/coil-kt/coil): kapak resimlerini ve diğer görselleri yükler ve önbelleğe alır
- [ComposeReorderable](https://github.com/aclassen/ComposeReorderable) ve [Reorderable](https://github.com/Calvin-LL/Reorderable): listelerde sürükle bırak ile sıralama
- [commonmark-java](https://github.com/commonmark/commonmark-java): uygulama içi sürüm notlarındaki Markdown'ı ayrıştırır
- [QuickJS-ng](https://github.com/quickjs-ng/quickjs): mod betiklerini çalıştıran JavaScript motoru
- [LX Music](https://github.com/lyswhut/lx-music-mobile): modlar, özel kaynak betiklerinin arayüzünü destekler

## Sistem ve araçlar

- [Shizuku](https://github.com/RikkaApps/Shizuku): Xiaomi Super Island ve ColorOS kilit ekranı adası şarkı sözlerinin gerektirdiği erişimi sağlar
- [AndroidHiddenApiBypass](https://github.com/LSPosed/AndroidHiddenApiBypass): sistem şarkı sözü entegrasyonlarının gerektirdiği gizli API'lere erişir
- [ZXing](https://github.com/zxing/zxing): oturum açma için QR kodu üretir
- [TinyPinyin](https://github.com/promeG/TinyPinyin): Çince pinyin ile arama ve sıralama

AndroidX ve Kotlin gibi temel kitaplıklar için [sürüm kataloğuna](../gradle/libs.versions.toml) bakın. Doğrudan alınan veya uyarlanan kaynakların bir kısmı ve lisansları [THIRD_PARTY_LICENSES.md](../THIRD_PARTY_LICENSES.md) dosyasında listelenir.
