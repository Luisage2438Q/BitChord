# Guía fácil: Cómo activar las Notas de Instagram en BitGuapito 🎵

Esta función es **experimental** y permite que lo que escuchas en **BitGuapito** aparezca automáticamente en tus **Notas de Instagram** (usando tu cuenta de Spotify como puente en un servidor gratuito en la nube).

> **Importante:** Cada persona necesita montar su **propio servidor gratuito en Render** con sus **propias claves de Spotify** (es 100% privado y gratis).

---

## Lo que necesitas antes de empezar

1. Una cuenta de **Spotify Premium** *(si no tienes, puedes usar una cuenta nueva con meses gratis de referido; solo tendrás que repetir los pasos de Spotify cuando se acabe)*.
2. Vincular tu cuenta de Spotify con tu Instagram (**Instagram → Notas → Música / Compartir desde Spotify**).
3. En la app oficial de **Spotify**, ir a **Configuración → Reproducción** y **DESACTIVAR "Reproducción automática" (Autoplay)**. *(Muy importante para que no se salte canciones solo).*
4. Crear una cuenta gratuita en [Render.com](https://render.com) (puedes entrar con GitHub o Google).
5. Crear una cuenta gratuita en [cron-job.org](https://cron-job.org) (para mantener despierto tu servidor de Render).
6. Una computadora (Windows/Mac/Linux) **solo para sacar 1 archivo de sesión una única vez** (después ya no la necesitas prendida nunca).

---

## Paso 1: Crear tu playlist privada de 1 canción en Spotify

1. Abre **Spotify** (en tu teléfono o PC).
2. Crea una **playlist nueva** (ponle el nombre que quieras, por ejemplo: `BitGuapito Bridge`).
3. Ponla en **Privada** (opcional, pero recomendado).
4. Dale en **Compartir → Copiar enlace**.
   - El enlace se ve así: `https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M?si=...`
   - Tu **`SPOTIFY_PLAYLIST_ID`** es solo el código que va entre `/playlist/` y `?si=` (en ese ejemplo: `37i9dQZF1DXcBWIGoYBM5M`). Guárdalo en tus notas.

---

## Paso 2: Crear tu App en Spotify Developers (Client ID y Client Secret)

1. Entra a [developer.spotify.com/dashboard](https://developer.spotify.com/dashboard) e inicia sesión con tu cuenta de Spotify.
2. Toca **Create app**:
   - **App name:** `BitGuapito Bridge`
   - **App description:** `Puente personal para BitGuapito`
   - **Redirect URI:** pon exactamente esto y dale **Add**:
     ```text
     http://127.0.0.1:8888/callback
     ```
   - Marca **Web API**, acepta los términos y dale **Save**.
3. Entra a **Settings** de tu app y guarda en tus notas:
   - **`SPOTIFY_CLIENT_ID`**
   - **`SPOTIFY_CLIENT_SECRET`** *(toca "View client secret")*

---

## Paso 3: Sacar tu `SPOTIFY_REFRESH_TOKEN`

Este es el paso más delicado, pero se hace una sola vez:

1. Copia este enlace y reemplaza `TU_CLIENT_ID` por tu **Client ID** del Paso 2, luego ábrelo en tu navegador:
   ```text
   https://accounts.spotify.com/authorize?response_type=code&client_id=TU_CLIENT_ID&scope=user-read-playback-state%20user-modify-playback-state%20playlist-modify-private%20playlist-modify-public&redirect_uri=http%3A%2F%2F127.0.0.1%3A8888%2Fcallback
   ```
2. Acepta los permisos de Spotify.
3. El navegador te va a mandar a una página que dice *"No se puede acceder a este sitio"* — **¡eso es normal!**
4. Mira la barra de direcciones arriba, se verá así:
   ```text
   http://127.0.0.1:8888/callback?code=AQA8d9s8f7...
   ```
   Copia **solo** lo que viene después de `code=`.
5. Abre **Termux** (en Android) o una terminal (en PC) y ejecuta este comando pegando tus 3 datos cuando te los pida:
   ```bash
   read -p "CLIENT_ID: " CID
   read -p "CLIENT_SECRET: " CSEC
   read -p "CODE: " CODE
   curl -s -X POST "https://accounts.spotify.com/api/token" \
     -H "Content-Type: application/x-www-form-urlencoded" \
     -u "${CID}:${CSEC}" \
     -d "grant_type=authorization_code" \
     -d "code=${CODE}" \
     -d "redirect_uri=http://127.0.0.1:8888/callback"
   ```
6. En la respuesta busca `"refresh_token":"..."` y guarda ese texto largo como tu **`SPOTIFY_REFRESH_TOKEN`**.

---

## Paso 4: Sacar tu sesión `LIBRESPOT_CREDENTIALS_B64` (1 sola vez en PC)

Para que Spotify crea que tienes un dispositivo conectado 24/7 en la nube, necesitamos iniciar sesión una sola vez en tu PC:

1. Descarga **`librespot`** para Windows/Mac/Linux (o compílalo) y ejecútalo en la terminal de tu PC:
   ```bash
   librespot --name "BitGuapito Cloud" --cache ./cache --enable-oauth --backend pipe
   ```
2. Te va a mostrar un enlace de `accounts.spotify.com/authorize...` en la terminal. Ábrelo en tu navegador, inicia sesión y acepta.
3. Cuando termine, se habrá creado el archivo `./cache/credentials.json`.
4. Conviértelo a Base64 (una sola línea sin espacios):
   - **En Windows (PowerShell):**
     ```powershell
     [Convert]::ToBase64String([IO.File]::ReadAllBytes(".\cache\credentials.json")) | Set-Clipboard
     ```
   - **En Mac / Linux:**
     ```bash
     base64 -w 0 ./cache/credentials.json
     ```
5. Guarda ese texto como tu **`LIBRESPOT_CREDENTIALS_B64`**. *(Ya puedes cerrar la terminal y apagar la PC para siempre).*

---

## Paso 5: Subir tu servidor gratis a Render

1. Entra a [render.com](https://render.com) → **New + → Web Service**.
2. Conecta el repositorio público:
   ```text
   https://github.com/Luisage2438Q/BitGuapito
   ```
3. Configura estos campos:
   - **Branch:** `feat/harmonic-queue-sort`
   - **Root Directory:** `server/ig-notes-bridge`
   - **Runtime:** `Docker`
   - **Instance Type:** `Free`
4. En **Environment Variables**, agrega estas **7 variables** *(usa solo letras y números normales en tus contraseñas, sin `ñ` ni acentos)*:
   - `SPOTIFY_CLIENT_ID` → tu Client ID del Paso 2
   - `SPOTIFY_CLIENT_SECRET` → tu Client Secret del Paso 2
   - `SPOTIFY_REFRESH_TOKEN` → tu Refresh Token del Paso 3
   - `SPOTIFY_PLAYLIST_ID` → tu ID de playlist del Paso 1
   - `LIBRESPOT_CREDENTIALS_B64` → el Base64 del Paso 4
   - `BRIDGE_TOKEN` → inventa una contraseña segura (solo letras/números)
   - `SPOTIFY_DEVICE_NAME` → `BitGuapito Cloud`
5. Dale **Create Web Service** y espera ~3–5 minutos a que diga **Live**.
6. Copia la URL que te da Render (ej. `https://tu-puente.onrender.com`).

---

## Paso 6: Evitar que Render se duerma (cron-job.org)

Render gratis se duerme tras 15 minutos sin tráfico. Para evitarlo:

1. Entra a [cron-job.org](https://cron-job.org) → **Create Cronjob**.
2. **URL:** `https://tu-puente.onrender.com/health` *(cambia por tu URL real de Render)*.
3. **Schedule:** Every **10 minutes**.
4. Dale **Create** y listo — tu puente se quedará despierto todo el día.

---

## Paso 7: Conectar BitGuapito

1. Abre **BitGuapito → Ajustes → Cuentas e Integraciones → Puente de Notas de Instagram**.
2. Pega tu **URL de Render** (`https://tu-puente.onrender.com`) y tu **`BRIDGE_TOKEN`**.
3. Toca **Guardar**, luego **Probar conexión** (debe decir `OK (HTTP 200)`).
4. Activa el interruptor del puente.
5. Reproduce una canción en BitGuapito y en ~10–30 segundos aparecerá en tus **Notas de Instagram** 🎧

---

## Solución rápida de problemas

- **No cambia la canción o se salta varias en Spotify:** revisa que hayas **desactivado "Reproducción automática" (Autoplay)** en Spotify y que `SPOTIFY_PLAYLIST_ID` sea una playlist **creada por ti**.
- **Error `HTTP 401`:** revisa que tu `BRIDGE_TOKEN` en BitGuapito sea idéntico al de Render y no tenga `ñ`, acentos ni espacios.
- **No aparece nada en Instagram:** verifica que tu cuenta de Spotify esté vinculada en Instagram y que sea la misma cuenta con la que sacaste el `SPOTIFY_REFRESH_TOKEN`.
