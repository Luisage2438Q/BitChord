<div align="center">

<br/>

<img src="Logo.png" alt="Ícono de BitGuapito" width="180" />

# BitGuapito

### El Gilberto es un Guapito y el Diego es Chico Fiel

*Desarrollada por Luis Castañeda (Alias "El Proyectado")*

<br/>

[![Última versión](https://img.shields.io/github/v/release/Luisage2438Q/BitGuapito?style=for-the-badge&label=Descarga&labelColor=0d1117)](https://github.com/Luisage2438Q/BitGuapito/releases/tag/latest)
[![Licencia](https://img.shields.io/github/license/Luisage2438Q/BitGuapito?style=for-the-badge&label=Licencia&labelColor=0d1117)](LICENSE)
[![Idioma](https://img.shields.io/badge/Idioma-Espa%C3%B1ol-e63946?style=for-the-badge&labelColor=0d1117)](#novedades)

<br/>

[**Descargar**](#descargar) · [**Novedades vs BitChord**](#novedades) · [**Base y créditos**](#creditos) · [**Aviso legal**](#aviso)

</div>

> [!IMPORTANT]
> BitGuapito es una edición personalizada y enfocada en el idioma español basada en [BitChord](https://github.com/TeamBitChord/BitChord). No está afiliada, respaldada ni conectada con YouTube ni Google. Úsala bajo tu propio criterio.

---

<h2 id="descargar">📥 Descargar</h2>

Los enlaces son **públicos y fijos**: siempre descargan la última compilación disponible (sin iniciar sesión y sin descomprimir nada).

| Archivo | Cuándo usarlo | Enlace |
| --- | --- | --- |
| **`app-dev-arm64-v8a-release.apk`** | **Recomendado** (optimizado con R8, casi todos los Android actuales) | [Descargar APK arm64](https://github.com/Luisage2438Q/BitGuapito/releases/download/latest/app-dev-arm64-v8a-release.apk) |
| **`app-dev-universal-release.apk`** | Alternativa compatible con cualquier arquitectura | [Descargar APK universal](https://github.com/Luisage2438Q/BitGuapito/releases/download/latest/app-dev-universal-release.apk) |
| **Página de la versión** | Ver todos los archivos del último release | [Ir a Releases](https://github.com/Luisage2438Q/BitGuapito/releases/tag/latest) |

> **Nota de instalación:** Activa *"Instalar apps desconocidas"* en tu navegador o gestor de archivos. Si vienes de `v1.16.2` (`com.dev.bitchord`), instala **`v1.17`** primero **sin desinstalar la anterior** para migrar tus ajustes e historial Replay automáticamente.

---

<h2 id="novedades">✨ Qué trae BitGuapito frente a BitChord</h2>

BitGuapito conserva el motor de reproducción, las letras sincronizadas y el diseño de BitChord, pero suma identidad propia, mejoras de audio/Automix y funciones exclusivas pensadas para nuestra experiencia en español:

- **Identidad propia y paquete oficial (`com.camellitos.bitguapito`):** rebrand completo a **BitGuapito** con silueta minimalista del camello blanco sobre negro en iconos adaptativos, barra de notificaciones, pantalla de bloqueo, pósters de Replay, tarjetas de Letras e Inicio.
- **Automix 2.5:** ordenamiento armónico por BPM + tonalidad Camelot con análisis por lotes, presets de transición (`Auto`, `Fade`, `Superposición` y **`Club / Full FX`** de 16 compases), recorte vocal `MID`, cola con reverb/echo cálida, ReplayGain en FLAC y botón **Reiniciar mezcla** en el resumen de mezcla.
- **Puente de Notas de Instagram (experimental):** disponible en **Cuentas e Integraciones** para mostrar automáticamente en tus Notas de Instagram lo que escuchas en BitGuapito usando tu cuenta de Spotify en un servidor gratuito de Render. Consulta la [guía paso a paso aquí](GUIA_PUENTE_NOTAS_IG.md).
- **Respaldos en Google Drive y locales mejorados:** copia de seguridad en la nube con Google Drive (`drive.appdata`) y opción para incluir tu cookie `sp_dc` de Spotify en respaldos locales (con importación automática).
- **Tuning de Audio (BitNick-Her / Golden Tuning):** *"Utiliza una curva de ecualización personalizada por «mi tata we», para disfrutar mejor el contenido (Solo en BitGuapito)"*, con preamp automático y limitador suave a -0.3 dBFS.
- **Actualizador In-App y enfoque en español:** notificaciones de nuevas versiones directo desde GitHub Releases, textos principales escritos naturalmente en español, letras con brillo más sensible y correcciones de interfaz.
- **Escuchar juntos (próximamente):** soporte para servidor propio de fiestas sincronizadas en desarrollo (`v2.0`).

---

<h2 id="creditos">🛠️ Créditos y proyecto base</h2>

- **BitGuapito:** Desarrollada por **Luis Castañeda (Alias "El Proyectado")**.
- **Proyecto original:** Basado en **[TeamBitChord/BitChord](https://github.com/TeamBitChord/BitChord)**, software libre bajo licencia GPLv3. Gracias a su equipo y a los proveedores de letras y proyectos comunitarios que hacen posible la base original:
  - Animación de letras: [binimum/am-lyrics](https://github.com/binimum/am-lyrics)
  - Proveedores de letras: [lrc.red](https://lrc.red), [BiniLyrics](https://github.com/binimum), [BetterLyrics](https://github.com/better-lyrics/better-lyrics), [LyricsPlus](https://github.com/ibratabian17/YouLyPlus), [SimpMusic](https://github.com/maxrave-dev/SimpMusic), [Unison](https://unison.boidu.dev), [Megalobiz](https://www.megalobiz.com), [KuGou](https://www.kugou.com), [LRCLIB](https://lrclib.net) y [Genius](https://genius.com).
  - Salida USB bit-perfect de referencia: [Mornye](https://github.com/mornyeapp/Mornye).

---

<h2 id="aviso">⚖️ Aviso legal y licencia</h2>

BitGuapito es un reproductor y cliente de terceros independiente. **No** está asociado con Google LLC, YouTube Music, Deezer, Spotify ni ninguna otra plataforma comercial.

- **Sin alojamiento de música:** la app no aloja, sube ni distribuye archivos con derechos de autor.
- **Uso personal:** pensada para uso personal y educativo; cada usuario es responsable del cumplimiento de las leyes locales y términos de servicio.
- **Licencia:** este proyecto se distribuye bajo la **GNU General Public License v3.0 (GPLv3)**. Consulta el archivo [LICENSE](LICENSE) para más detalles.
