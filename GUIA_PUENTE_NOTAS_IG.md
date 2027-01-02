# Guía fácil: Cómo activar las Notas de Instagram en BitGuapito 🎵

Esta función es **experimental** y permite que la canción que escuchas en **BitGuapito** aparezca automáticamente en tus **Notas de Instagram** (usando tu cuenta de Spotify como puente en un servidor gratuito en la nube).

> **Importante:** Cada persona necesita montar su **propio servidor gratuito en Render** con sus **propias claves de Spotify**. Es gratis, privado y solo se configura una vez.

---

## Lo que necesitas antes de empezar

1. Una cuenta de **Spotify Premium** *(si no tienes, puedes usar una cuenta nueva con meses gratis de referido; solo tendrás que repetir los pasos de Spotify cuando se termine el periodo gratis)*.
2. Tener vinculada tu cuenta de Spotify con tu Instagram (**Instagram → Notas → Música / Compartir desde Spotify**).
3. En la app oficial de **Spotify**, ir a **Configuración → Reproducción** y **DESACTIVAR "Reproducción automática" (Autoplay)**. *(Muy importante para que Spotify no se salte canciones solo).*
4. Crear una cuenta gratuita en [Render.com](https://render.com) (puedes entrar con GitHub o Google).
5. Crear una cuenta gratuita en [cron-job.org](https://cron-job.org) (para que tu servidor gratuito no se duerma).
6. Una computadora (Windows/Mac/Linux) **solo por 5 minutos para sacar un archivo de sesión una única vez** (después ya no la necesitas prendida nunca).

---

## Paso 1: Crear tu playlist privada de 1 canción en Spotify

1. Abre **Spotify** (en tu teléfono o PC).
2. Crea una **playlist nueva** (ponle el nombre que quieras, por ejemplo: `BitGuapito Bridge`).
3. Ponla en **Privada** (opcional, pero recomendado).
4. Toca **Compartir → Copiar enlace**.
   - El enlace se ve así: `https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M?si=...`
   - Tu **`SPOTIFY_PLAYLIST_ID`** es **solo** el código entre `/playlist/` y `?si=` (en el ejemplo: `37i9dQZF1DXcBWIGoYBM5M`). Guárdalo en tus notas.

---

## Paso 2: Crear tu App en Spotify Developers (Client ID y Client Secret)

1. Entra a [developer.spotify.com/dashboard](https://developer.spotify.com/dashboard) e inicia sesión con tu cuenta de Spotify.
2. Toca **Create app**:
   - **App name:** `BitGuapito Bridge`
   - **App description:** `Puente personal para BitGuapito`
   - **Redirect URI:** pega exactamente esto y toca **Add**:
     ```text
     http://127.0.0.1:8888/callback
     ```
   - Marca la casilla **Web API**, acepta los términos y toca **Save**.
3. Entra a **Settings** de tu app y guarda en tus notas:
   - **`SPOTIFY_CLIENT_ID`**
   - **`SPOTIFY_CLIENT_SECRET`** *(toca "View client secret" para verlo)*

---

## Paso 3: Sacar tu `SPOTIFY_REFRESH_TOKEN` (modo interactivo)

Este código le da permiso permanente a tu servidor para actualizar tu canción en Spotify:

1. Copia este enlace, cambia `TU_CLIENT_ID` por tu **Client ID** del Paso 2 y ábrelo en tu navegador:
   ```text
   https://accounts.spotify.com/authorize?response_type=code&client_id=TU_CLIENT_ID&scope=user-read-playback-state%20user-modify-playback-state%20playlist-modify-private%20playlist-modify-public&redirect_uri=http%3A%2F%2F127.0.0.1%3A8888%2Fcallback
   ```
2. Acepta los permisos de Spotify.
3. El navegador te mostrará una página de error (*"No se puede acceder a este sitio"*) — **¡es normal!**
4. Copia el enlace de la barra de direcciones; se verá así:
   ```text
   http://127.0.0.1:8888/callback?code=AQA8d9s8f7...
   ```
   Quédate **solo** con el código largo que viene después de `code=`.
5. Abre **Termux** (en Android) o una terminal (en PC) y pega este comando interactivo (te irá pidiendo cada dato uno por uno):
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
6. En el texto que te responde, busca `"refresh_token":"..."` y guarda ese texto largo como tu **`SPOTIFY_REFRESH_TOKEN`**.

---

## Paso 4: Sacar tu sesión de Spotify en 1 archivo y pasarla a texto (Base64)

Para que Spotify crea que tienes un dispositivo encendido 24/7 en la nube, vamos a iniciar sesión **una sola vez** desde tu PC para generar un archivo llamado `credentials.json`, y luego convertirlo a un texto largo (**Base64**) para poder pegarlo en Render.

### 4.1 Generar `credentials.json` (solo 1 vez)
1. Descarga **`librespot`** para Windows desde [github.com/librespot-org/librespot/releases](https://github.com/librespot-org/librespot/releases) *(o ábrelo donde lo tengas guardado)* y descomprime `librespot.exe` en una carpeta fácil, por ejemplo en tu Escritorio dentro de una carpeta llamada `puente`.
2. Abre esa carpeta, haz clic en la barra de dirección arriba, escribe `powershell` y presiona **Enter** *(se abrirá una ventana azul/negra justo en esa carpeta)*.
3. Pega este comando y presiona **Enter**:
   ```powershell
   .\librespot.exe --name "BitGuapito Cloud" --cache .\cache --enable-oauth --backend pipe
   ```
4. En la ventana te aparecerá un enlace largo que empieza con `https://accounts.spotify.com/authorize?...`.
5. **Copia ese enlace y ábrelo en tu navegador** (Chrome/Edge) en esa misma PC, inicia sesión en tu cuenta de Spotify y dale **Aceptar**.
6. Cuando el navegador te redirija, la ventana de PowerShell dirá que ya se conectó y creará automáticamente el archivo `.\cache\credentials.json`.
7. Presiona **Ctrl + C** para cerrar `librespot`.

### 4.2 Convertir `credentials.json` a texto (Base64)
Render no te deja subir archivos sueltos, solo texto. El comando de abajo convierte tu archivo `credentials.json` en un texto de una sola línea y **lo copia automáticamente a tu portapapeles**:

- **En Windows (en esa misma ventana de PowerShell):**
  ```powershell
  [Convert]::ToBase64String([IO.File]::ReadAllBytes(".\cache\credentials.json")) | Set-Clipboard
  ```
  *(No imprime nada en pantalla, pero ya quedó copiado; solo pega con **Ctrl + V** en tus notas o directo en Render como **`LIBRESPOT_CREDENTIALS_B64`**).*

- **En Mac / Linux:**
  ```bash
  base64 -w 0 ./cache/credentials.json
  ```
  *(Copia todo el texto que sale en pantalla como **`LIBRESPOT_CREDENTIALS_B64`**).*

> ¡Listo! Ya puedes cerrar tu PC para siempre; a partir de aquí todo corre en la nube.

---

## Paso 5: Subir tu servidor gratis a Render

1. Entra a [render.com](https://render.com) → **New + → Web Service**.
2. Pega el enlace del repositorio público:
   ```text
   https://github.com/Luisage2438Q/BitGuapito
   ```
3. Configura exactamente estos campos:
   - **Branch:** `feat/harmonic-queue-sort`
   - **Root Directory:** `server/ig-notes-bridge`
   - **Runtime:** `Docker`
   - **Instance Type:** `Free`
4. En **Environment Variables**, agrega estas **7 variables** *(usa solo letras y números normales en tu contraseña, sin `ñ`, sin acentos ni espacios)*:
   - `SPOTIFY_CLIENT_ID` → tu Client ID del Paso 2
   - `SPOTIFY_CLIENT_SECRET` → tu Client Secret del Paso 2
   - `SPOTIFY_REFRESH_TOKEN` → tu Refresh Token del Paso 3
   - `SPOTIFY_PLAYLIST_ID` → tu ID de playlist del Paso 1
   - `LIBRESPOT_CREDENTIALS_B64` → el texto Base64 que copiaste en el Paso 4
   - `BRIDGE_TOKEN` → inventa una contraseña segura (ej. `MiClave2027`, solo letras y números)
   - `SPOTIFY_DEVICE_NAME` → `BitGuapito Cloud`
5. Toca **Create Web Service** y espera ~3–5 minutos hasta que arriba diga **Live** en verde.
6. Copia la URL de tu servidor que te da Render (ej. `https://tu-puente.onrender.com`).

---

## Paso 6: Evitar que Render se duerma (cron-job.org)

Render gratuito se duerme tras 15 minutos sin visitas. Para mantenerlo despierto todo el día:

1. Entra a [cron-job.org](https://cron-job.org) → **Create Cronjob**.
2. **URL:** `https://tu-puente.onrender.com/health` *(cambia por tu URL real de Render)*.
3. **Schedule:** Every **10 minutes**.
4. Dale **Create** y listo.

---

## Paso 7: Cómo activar y poner en línea el puente en BitGuapito

Ya con tu servidor **Live** en Render, solo falta conectarlo y encenderlo dentro de la app:

1. Abre **BitGuapito** y entra a **Ajustes** (el engrane).
2. Entra a **Cuentas e Integraciones**.
3. Baja hasta la sección **Experimental** y toca el texto **"Puente de Notas de Instagram"** *(todavía no muevas el interruptor de la derecha)*.
4. Se abrirá la ventana de configuración:
   - En **URL del servidor**, pega tu enlace de Render (ejemplo: `https://tu-puente.onrender.com` — **sin** `/health` al final).
   - En **Token**, pega exactamente la misma contraseña que pusiste en `BRIDGE_TOKEN` en Render.
5. Toca **Guardar**.
6. Vuelve a tocar **"Puente de Notas de Instagram"** y presiona **Probar conexión**.
   - Si todo está bien, te saldrá **`OK (HTTP 200)`**.
7. Cierra la ventana y ahora sí **enciende el interruptor (switch)** de la derecha en **"Puente de Notas de Instagram"** para ponerlo en línea.
8. ¡Listo! Reproduce cualquier canción en BitGuapito y en ~10–30 segundos aparecerá automáticamente en tus **Notas de Instagram** 🎧

---

## Solución rápida de problemas

- **No cambia la canción o se salta varias en Spotify:** revisa que hayas **desactivado "Reproducción automática" (Autoplay)** en Spotify y que `SPOTIFY_PLAYLIST_ID` sea una playlist **creada por ti**.
- **Error `HTTP 401` al probar conexión:** revisa que tu `BRIDGE_TOKEN` en BitGuapito sea idéntico al de Render y no tenga `ñ`, acentos ni espacios.
- **No aparece nada en Instagram:** verifica que en Instagram ya tengas vinculada tu cuenta de Spotify en Notas y que sea la misma cuenta con la que hiciste los pasos 1–4.
