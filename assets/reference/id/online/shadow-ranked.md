# Peringkat Bayangan

**Peringkat Bayangan** adalah nama format berperingkat khusus yang menggabungkan empat hal:

1. **Format duplikat** — setiap permainan Peringkat Bayangan yang Anda mainkan adalah sebuah **tantangan** spesifik yang pernah dimainkan (dan/atau akan dimainkan) oleh pemain lain: tangan awal, dinding, dan kursi dijamin sama persis sehingga faktor keberuntungan ditekan seminimal mungkin. Hasil Anda tidak ditentukan oleh skor Anda melawan tiga pemain lain di meja, melainkan oleh perbandingan total skor Anda dengan total skor semua pemain lain yang memainkan tantangan yang sama dengan ubin dan kursi yang sama.
2. **Permainan melawan tiga bot** — pada setiap permainan Peringkat Bayangan, Anda bermain melawan tiga bot yang dipilih sesuai peringkat Anda (bot berjenjang yang sama dengan pengisi meja di permainan berperingkat Langsung). Ini menghilangkan keharusan menunggu pemain lain sedang daring.
3. **Perbandingan asinkron** — pemain tidak perlu daring pada waktu yang sama, dan setiap hasil dibandingkan satu sama lain sehingga memengaruhi peringkat kedua pemain.
4. **Kumpulan tantangan dinamis** — server menggunakan kembali tantangan terbuka di sekitar peringkat Anda jika tersedia, dan membuat tantangan baru jika belum ada. Setiap tantangan dibuka bagi pemain lain dan ditutup setelah diikuti **10 pemain manusia** atau setelah **30 hari**.

## Mengapa format ini ada

Permainan berperingkat langsung membutuhkan beberapa orang daring pada saat bersamaan, dan hal itu jarang terjadi. Membandingkan skor para pemain di satu meja juga memiliki masalah lain: Mahjong memadukan keterampilan dan keberuntungan, dan setiap kursi menerima ubin berbeda, sehingga perbandingan total skor di meja sering mencerminkan pembagian ubin sama besarnya dengan cara bermain. Menambah jumlah babak mengurangi pengaruh keberuntungan, tetapi tidak dapat menghilangkannya. Peringkat Bayangan menyelesaikan keduanya: memainkan tantangan yang sama hampir sepenuhnya menyingkirkan faktor keberuntungan dari perbandingan, dan Anda tidak perlu menunggu pemain lain.

## Cara kerja permainan

1. Buka **Main daring → Peringkat Bayangan** lalu masuk ke akun Anda.
2. Pilih durasi — **1 putaran** (4 babak) atau **2 putaran** (8 babak) — serta apakah **tangan tanpa pola** diizinkan. Lihat [Tangan Tanpa Pola](scoring-chicken-hand).
3. Tekan **Mulai permainan**. Server memberikan tantangan terbuka dengan jenis tersebut di sekitar peringkat Anda yang belum pernah Anda mainkan, atau membuat tantangan baru jika belum ada. Server memprioritaskan meja dengan peringkat terdekat dan tantangan yang sudah diselesaikan pemain lain, meskipun Anda juga bisa menjadi pemain manusia pertama pada sebuah tantangan. Anda tidak pernah bermain tanpa pembanding: satu hingga tiga bot acuan juga bermain di kursi Anda, sehingga bahkan sebagai pemain manusia pertama, hasil Anda langsung dibandingkan dengan total skor mereka.

Anda tidak memilih tantangannya dan tidak dapat melihat rinciannya terlebih dahulu. Setiap tantangan memiliki ID seperti [hl]7K3H-M9PQ[/], yang ditampilkan setelah Anda selesai bermain.

Temponya santai: **20 detik** per keputusan — baik pada giliran Anda maupun saat merespons buangan — ditambah cadangan **90 detik** setiap babak. Jika koneksi terputus, sambungkan kembali untuk melanjutkan permainan yang sama.

## Dengan siapa Anda dibandingkan

Sebuah tantangan ditetapkan sejak awal: dinding ubin yang sama, tangan awal yang sama di setiap babak, dan bot yang sama. Setiap kursi mengambil ubin dari tumpukannya sendiri di dinding. Ketika tumpukan suatu kursi habis, pengambilan dialihkan ke tumpukan terpanjang milik kursi lain, sehingga ubin berikutnya bergantung pada jalannya babak — ubinnya sama bagi semua orang, tetapi urutan pengambilannya tidak kaku sejak awal. Setiap pemain yang menjalani tantangan ini mendapatkan tangan awal dan kursi yang sama, sehingga perbedaan total skor sepenuhnya berasal dari cara bermain.

Setelah selesai, **total skor pertandingan** Anda dibandingkan dengan:

- **Bot acuan.** Pada setiap tantangan, **1 hingga 3 bot** dengan tingkat kemampuan berbeda di sekitar kekuatan meja ikut bermain di kursi Anda. Setiap bot memiliki peringkat tetap yang tidak pernah berubah, dan Anda tidak dapat melihat skor mereka sampai selesai bermain.
- **Setiap pemain yang menyelesaikan tantangan ini sebelum Anda.**
- **Setiap pemain yang menyelesaikannya setelah Anda.** Hasil mereka masuk di kemudian hari dan kembali memperbarui peringkat Anda.

Setiap perbandingan dihitung sebagai menang, kalah, atau seri (bila total skor sama persis). Satu tantangan menampung hingga **10 pemain manusia**, sehingga dapat memberi hingga **sembilan** pemain pembanding selain bot acuan.

## Peringkat

Setiap perbandingan mengubah peringkat Anda sebagaimana melawan satu lawan pada permainan langsung dengan durasi yang sama. Mengalahkan pemain berperingkat lebih tinggi memberi kenaikan lebih besar; kalah dari pemain berperingkat lebih rendah mengurangi peringkat lebih besar. Kedua pemain dalam satu perbandingan diperbarui peringkatnya berdasarkan peringkat masing-masing saat mereka bermain.

Sebagai contoh, mengalahkan lawan dengan peringkat setara (manusia atau bot) pada tantangan 1 putaran memberi sekitar **+2,67**. Pada tantangan 2 putaran, kemenangan yang sama memberi sekitar **+5,33**. Setiap bot acuan dan setiap pemain manusia lain dalam tantangan dihitung sebagai perbandingan terpisah.

Peringkat Bayangan menggunakan peringkat yang sama dengan permainan berperingkat langsung.

## Setelah selesai bermain

Tabel hasil menampilkan bot acuan dan semua pemain sebelumnya: skor mereka, peringkat mereka, serta seberapa besar tiap perbandingan mengubah peringkat Anda. Tekan **Perbandingan** untuk meninjau skor tiap pemain babak demi babak pada tantangan yang sama.

**Percobaan lalu** di tab Peringkat Bayangan membuka daftar semua tantangan yang pernah Anda mainkan: jumlah pemain sejauh ini dan total perubahan peringkat Anda darinya. Tantangan yang sudah selesai juga menampilkan skor bot acuan dan seluruh pemain yang telah menyelesaikannya sejauh ini, termasuk yang bermain setelah Anda — buka untuk melihat perbandingan babak demi babak.

Ketika seseorang memainkan salah satu tantangan Anda di kemudian hari, hasilnya ditampung dan dihimpun ke dalam **ringkasan** berikutnya: rangkuman semua hasil terbaru lengkap dengan tiap skor dan perubahan peringkat Anda. Anda dapat memilih seberapa sering ringkasan dikirim di **Pengaturan**, mulai dari **Setiap jam** hingga **Sekali sehari** (bawaan).

Ringkasan dikirim lewat satu saluran. Jika aplikasi sedang terbuka, ringkasan tampil langsung di dalam aplikasi; jika aplikasi tertutup dan Anda mengaktifkan email, ringkasan akan dikirim lewat email. Membuka aplikasi sebelum email yang menunggu sempat terkirim akan menampilkan ringkasan di aplikasi dan membatalkan pengiriman emailnya. Anda dapat mengaktifkan email di **Pengaturan**.

## Permainan adil

- **Satu percobaan per tantangan.** Begitu Anda memulai sebuah tantangan, tantangan itu langsung tercatat sudah dimainkan. Anda tidak dapat menerimanya lagi meskipun tidak menyelesaikannya.
- **Server membagikan ubin.** Perangkat Anda hanya menerima informasi yang memang boleh Anda lihat, sehingga ubin tersembunyi tidak dapat dibaca dari aplikasi.
- **Tantangan dibagikan secara tidak terduga.** Setelah seseorang diberi, memulai, atau menyelesaikan suatu tantangan, tidak ada pemain lain yang mendapatkannya selama dua jam, dan pemilihan di antara tantangan terbuka bersifat sebagian acak. Hal ini mempersulit upaya mengirim akun kedua lebih dulu untuk mempelajari tantangan.
