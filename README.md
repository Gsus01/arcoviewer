<img src="assets/icon.svg" width="64" height="64" alt="ArcoViewer">

# ArcoViewer

Visor y anotador de partituras PDF multiplataforma para **Android** y **Windows (ARM64 y x64)** construido con **Kotlin Multiplatform + Compose Multiplatform**.

## Arquitectura de módulos

- **`:shared`** — Lógica compartida (`commonMain` / `jvmCommonMain`), pantallas Compose (`LibraryScreen`, `ScoreViewerScreen`, `ProgramOrderPopup`), Room KMP, sincronización bidireccional con Google Drive, formato portable de anotaciones `.arco` v2 fusionable entre dispositivos (`DocumentAnnotations`), y motores Desktop (`desktopMain`):
  - **PDF**: Apache PDFBox 3 + JBIG2/JPEG2000 (100% JVM, sin bloqueos de archivo en Windows).
  - **Tinta y símbolos musicales**: Canvas vectorial Skia + fuente Bravura (`Bravura.otf`) + inferencia CNN en Kotlin puro sobre `music_symbols.tflite` (sin DLLs nativas).
  - **SQLite**: Room KMP sobre `sqlite-jdbc` (binarios nativos Windows x64 y ARM64 incluidos).
  - **Google Drive OAuth**: PKCE + servidor loopback `127.0.0.1` + cifrado DPAPI de Windows mediante JNA (`win32-x86-64` y `win32-aarch64`).
- **`:app`** — Aplicación Android nativa (conserva Jetpack Ink, `PdfRenderer`, LiteRT y Play Services Auth).
- **`:desktopApp`** — Aplicación de escritorio (Compose Desktop JVM + empaquetado `jpackage` para Windows ARM64 y x64).

## Compilación y pruebas

### Requisitos
- **JDK 17** (para empaquetar Windows ARM64 o x64, la arquitectura del JDK debe coincidir con `-PdesktopArch`).
- **Android SDK** (solo para tareas de `:app`).

### Ejecutar en escritorio (Windows ARM64 o x64)

Por defecto `-PdesktopArch=current` detecta automáticamente la arquitectura del equipo (`arm64` o `x64`):

```powershell
# Ejecutar directamente desde Gradle
.\gradlew.bat :desktopApp:run

# Compilar verificando arquitectura explícita (x64 o arm64)
.\gradlew.bat :desktopApp:compileKotlin -PdesktopArch=arm64
.\gradlew.bat :desktopApp:compileKotlin -PdesktopArch=x64
```

### Empaquetar para distribución (Windows ARM64 y x64)

```powershell
# Carpeta portable autocontenida (ArcoViewer.exe + runtime jlink)
.\gradlew.bat :desktopApp:createDistributable -PdesktopArch=arm64
# o en un equipo/JDK x64:
.\gradlew.bat :desktopApp:createDistributable -PdesktopArch=x64

# Instalador MSI (requiere WiX Toolset; también se genera en GitHub Actions para x64 y ARM64)
.\gradlew.bat :desktopApp:packageMsi -PdesktopArch=arm64
.\gradlew.bat :desktopApp:packageMsi -PdesktopArch=x64
```

El workflow [`.github/workflows/build-desktop.yml`](.github/workflows/build-desktop.yml) compila y publica automáticamente los paquetes portables `.zip` y los instaladores `.msi` tanto para **Windows x64** (`windows-latest`) como para **Windows ARM64** (`windows-11-arm`).

### Android y suite de tests

```powershell
.\gradlew.bat :shared:desktopTest :shared:testAndroidHostTest :app:assembleDebug :app:assembleRelease
```

## Cómo se guardan y sincronizan las anotaciones

- Cada trazo se escribe en disco al levantar el lápiz (`AnnotationWriter`) y la partitura queda marcada como pendiente hasta que Drive confirma que tiene exactamente lo que se envió.
- Antes de subir se descarga y **fusiona** lo que haya en Drive: ningún dispositivo pisa lo que ha dibujado otro, y lo borrado se recuerda para que no reaparezca.
- Los PDF editables llevan las anotaciones dibujadas en la propia página (la app de Google Drive en Android no muestra las anotaciones `/Ink`), en flujos marcados que ArcoViewer sabe quitar, más el estado exacto para fusionar. Los de solo lectura o protegidos se copian en el espacio privado de la app en Drive.
- La biblioteca avisa de las partituras con anotaciones sin subir y del motivo.
- Las versiones ≤ 0.5.2 no conocen este formato: conviene actualizar **todos** los dispositivos a la vez.

## Google Drive en escritorio

Las compilaciones oficiales/CI de escritorio incluyen ya las credenciales OAuth del cliente *Desktop app* inyectadas en tiempo de compilación: basta con pulsar **Conectar Drive** para que se abra el navegador e iniciar sesión con tu cuenta de Google. Los tokens de sesión se guardan cifrados por usuario mediante **Windows DPAPI**.

Si compilas desde el código fuente por tu cuenta sin credenciales embebidas, puedes configurarlas de tres formas (en orden de prioridad):

1. Variables de entorno `ARCO_GOOGLE_CLIENT_ID` y `ARCO_GOOGLE_CLIENT_SECRET` (tanto en compilación como en ejecución),
2. Propiedades en `local.properties` (`arco.google.clientId` y `arco.google.clientSecret`, ignorado por git) para embeberlas al compilar, o
3. Importar el JSON `client_secret_*.json` (tipo *Desktop app*) desde el diálogo de respaldo en la app (`%LOCALAPPDATA%\ArcoViewer\oauth_client.json`).

## Atajos de teclado y pedales en escritorio

| Acción | Atajo |
| --- | --- |
| Página siguiente / avanzar vista | `PageDown`, `→`, `↓`, `Espacio` (compatible con pedales Bluetooth/USB) |
| Página anterior / retroceder vista | `PageUp`, `←`, `↑` |
| Lápiz / Subrayador / Goma | `P` / `H` / `E` |
| Alternar modo dibujo con ratón / arrastre | `D` (o botón de mano en la barra; clic derecho/central siempre arrastra) |
| Deshacer / Rehacer | `Ctrl+Z` / `Ctrl+Y` |
| Zoom + / Zoom − / Restablecer zoom | `Ctrl++` / `Ctrl+-` / `Ctrl+0` (o `Ctrl + rueda`) |
| Pantalla completa | `F11` |
| Ocultar barra / Volver | `Esc` |
