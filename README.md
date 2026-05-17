# LanCam

**Kamera Android → HTTP MJPEG → przeglądarka / OBS**

Aplikacja uruchamia na telefonie serwer HTTP, który streamuje obraz z kamery jako MJPEG.
Podgląd dostępny z dowolnego urządzenia w tej samej sieci WiFi.

---

## Funkcje

| Funkcja | Opis |
|---|---|
| Rozdzielczość | SD / HD / FHD / UHD |
| Proporcje | 1:1 · 16:9 · 9:16 · 4:3 · 3:4 |
| Obrót | 0° / 90° / 180° / 270° |
| Kamera | Tylna / Przednia |
| Jakość JPEG | 20–95% (suwak) |
| Port | 1024–9999 (domyślnie 8080) |
| Strona HTML | automatycznie serwowana pod `/` |
| OBS | dodaj źródło Przeglądarka lub VLC z URL `/stream` |

---

## Budowanie (Android Studio)

1. **Otwórz** folder `LanCam/` w Android Studio (Hedgehog+)
2. Poczekaj na synchronizację Gradle
3. **Run** na urządzeniu z Android 8.0+ (API 26)
4. Zatwierdź uprawnienia do kamery i powiadomień

### Wymagania

- Android Studio Hedgehog (2023.1.1) lub nowszy
- Android SDK 34
- JDK 17
- Urządzenie lub emulator z API 26+

---

## Endpointy serwera

| Ścieżka | Opis |
|---|---|
| `http://<IP>:<PORT>/` | Podgląd HTML z przyciskiem fullscreen i snapshot |
| `http://<IP>:<PORT>/stream` | Stream MJPEG – do OBS Browser Source |
| `http://<IP>:<PORT>/snapshot` | Pojedynczy JPEG (aktualna klatka) |

---

## Jak dodać do OBS

### Metoda A – Browser Source (zalecana)
1. Dodaj źródło → **Przeglądarka**
2. URL: `http://<IP>:8080/stream`
3. Szerokość/wysokość: dopasuj do wybranej rozdzielczości (np. 1280×720)
4. ✓ Shutdown source when not visible – odznacz (keeps stream active)

### Metoda B – VLC Video Source
1. Dodaj źródło → **VLC Video Source**
2. Dodaj plik → wklej URL MJPEG: `http://<IP>:8080/stream`

### Metoda C – Media Source
1. Dodaj źródło → **Media Source**
2. ✓ Odznacz "Local File"
3. Input: `http://<IP>:8080/stream`
4. Input Format: `mjpeg`

---

## Architektura

```
MainActivity (Compose UI)
    │
    ├─ CameraStreamService (ForegroundService)
    │       ├─ CameraX ImageAnalysis  →  YUV→JPEG konwersja
    │       └─ MjpegServer            →  wbudowany HTTP server
    │               ├─ GET /          →  HTML viewer
    │               ├─ GET /stream    →  multipart/x-mixed-replace
    │               └─ GET /snapshot  →  image/jpeg
    │
    └─ NetworkUtils  →  odczyt lokalnego IP (WifiManager)
```

---

## Znane ograniczenia

- **UHD (4K)** wymaga urządzenia ze wsparciem sprzętowym — na starszych telefonach
  CameraX automatycznie cofnie się do niższej rozdzielczości
- Na Androidzie 12+ `WifiManager.getConnectionInfo()` jest deprecated;
  aplikacja fallbackuje na iterację po interfejsach sieciowych
- Stream nie jest szyfrowany (HTTP, nie HTTPS) — tylko do użytku w sieci lokalnej
