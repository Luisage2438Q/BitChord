# BitGuapito — Puente Spotify → Notas de Instagram

Servidor ligero (sin dependencias externas) para recibir el `POST /sync` desde **BitGuapito `v1.17`**, buscar la canción en Spotify API y reproducirla (muteada) en un cliente `librespot` en la nube para que aparezca en tus Notas de Instagram.

> **Seguridad:** nunca compartas tu `CLIENT_SECRET`, `REFRESH_TOKEN` ni tu archivo `.env`.

## 1. Configurar Redirect URI en Spotify
En tu app de [Spotify Developer Dashboard](https://developer.spotify.com/dashboard) → **Settings** → **Redirect URIs**, agrega:
```text
http://127.0.0.1:8888/callback
```
y guarda.

## 2. Obtener tu `SPOTIFY_REFRESH_TOKEN` (una sola vez)
Abre esta URL en tu navegador (reemplaza `TU_CLIENT_ID`):
```text
https://accounts.spotify.com/authorize?response_type=code&client_id=TU_CLIENT_ID&scope=user-read-playback-state%20user-modify-playback-state&redirect_uri=http%3A%2F%2F127.0.0.1%3A8888%2Fcallback
```
Acepta el permiso. El navegador intentará abrir `http://127.0.0.1:8888/callback?code=...` (no importa que no cargue la página): copia el valor de `code=...` de la barra de direcciones.

Luego intercámbialo por tu `refresh_token`:
```bash
curl -X POST https://accounts.spotify.com/api/token \
  -u "TU_CLIENT_ID:TU_CLIENT_SECRET" \
  -d "grant_type=authorization_code" \
  -d "code=EL_CODE_QUE_COPIASTE" \
  -d "redirect_uri=http://127.0.0.1:8888/callback"
```
Copia el campo `refresh_token` de la respuesta.

## 3. Levantar en tu VPS o PC con Docker
```bash
cd server/ig-notes-bridge
cp .env.example .env
# Edita .env con tus llaves y un BRIDGE_TOKEN largo
docker compose up -d --build
```

## 4. Conectar en BitGuapito (`v1.17`)
1. Ve a **Ajustes → Varios → Experimental → Puente Notas de Instagram**.
2. Pega tu URL (ej. `https://tu-dominio.com/sync` o `http://IP:8787/sync`).
3. Pega tu `BRIDGE_TOKEN`.
4. Toca **Probar conexión** (debe mostrar `Conectado (HTTP 200)`).
5. Activa el switch.

## 4. Desplegar en Render Free (sin PC encendida)
1. En [Render](https://dashboard.render.com/), crea un **New → Web Service** (o **Blueprint** usando `server/ig-notes-bridge/render.yaml`).
2. Conecta tu repo **`Luisage2438Q/BitGuapito`** y apunta el **Root Directory** a `server/ig-notes-bridge` (Runtime: **Docker**, Plan: **Free**).
3. En **Environment**, agrega tus variables (nunca las subas al repo):
   - `SPOTIFY_CLIENT_ID`
   - `SPOTIFY_CLIENT_SECRET`
   - `SPOTIFY_REFRESH_TOKEN`
   - `BRIDGE_TOKEN` (un token largo inventado por ti)
   - `ADMIN_TOKEN` (otro token distinto para validar `/admin/status` desde el panel Admin futuro)
4. **Evitar que se duerma:** en [cron-job.org](https://cron-job.org/) o UptimeRobot, crea un ping `GET` cada **10 minutos** a:
   ```text
   https://TU-SERVICIO.onrender.com/health
   ```
5. En **BitGuapito**, usa `https://TU-SERVICIO.onrender.com/sync` + tu `BRIDGE_TOKEN` y toca **Probar conexión**.

> **Nota:** en Render Free este contenedor deja listo el webhook y el endpoint `/admin/status`. Para que Spotify API reproduzca sin abrir la app en tu cel, hace falta un dispositivo Spotify Connect activo (`librespot` o tu teléfono/PC con Spotify abierto).

## Modo multi-usuario (opcional, para 2–5 compas)
Define la variable `USERS_JSON` en `.env`:
```json
{
  "token-compa-1": { "refreshToken": "...", "deviceName": "BitGuapito Compa 1" },
  "token-compa-2": { "refreshToken": "...", "deviceName": "BitGuapito Compa 2" }
}
```
y levanta un contenedor `librespot` adicional por usuario con su propio `--name`.
