import http from "node:http";

const PORT = Number(process.env.PORT || 8787);
const CLIENT_ID = (process.env.SPOTIFY_CLIENT_ID || "").trim();
const CLIENT_SECRET = (process.env.SPOTIFY_CLIENT_SECRET || "").trim();
const BRIDGE_TOKEN = (process.env.BRIDGE_TOKEN || "").trim();
const ADMIN_TOKEN = (process.env.ADMIN_TOKEN || "").trim();
const DEFAULT_REFRESH_TOKEN = (process.env.SPOTIFY_REFRESH_TOKEN || "").trim();
const DEFAULT_DEVICE_NAME = (process.env.SPOTIFY_DEVICE_NAME || "BitGuapito Cloud").trim();
const DEFAULT_PLAYLIST_ID = (process.env.SPOTIFY_PLAYLIST_ID || "").trim();

/**
 * Optional multi-user map via USERS_JSON env var:
 * {
 *   "token-user-1": { "refreshToken": "...", "deviceName": "BitGuapito User 1", "playlistId": "..." },
 *   "token-user-2": { "refreshToken": "...", "deviceName": "BitGuapito User 2", "playlistId": "..." }
 * }
 */
let usersByToken = {};
if (process.env.USERS_JSON) {
  try {
    usersByToken = JSON.parse(process.env.USERS_JSON);
  } catch (err) {
    console.error("Invalid USERS_JSON:", err.message);
  }
}

const tokenCache = new Map(); // refreshToken -> { accessToken, expiresAt }
const trackUriCache = new Map(); // "artist|title" -> uri | null

function sendJson(res, status, body) {
  const data = JSON.stringify(body);
  res.writeHead(status, {
    "Content-Type": "application/json; charset=utf-8",
    "Content-Length": Buffer.byteLength(data),
  });
  res.end(data);
}

function resolveUser(req) {
  const auth = req.headers.authorization || "";
  const bearer = auth.startsWith("Bearer ") ? auth.slice(7).trim() : "";

  if (Object.keys(usersByToken).length > 0) {
    if (!bearer || !usersByToken[bearer]) {
      console.warn("[sync] 401 reason=unknown_user_token");
      return null;
    }
    return {
      refreshToken: usersByToken[bearer].refreshToken,
      deviceName: usersByToken[bearer].deviceName || DEFAULT_DEVICE_NAME,
      playlistId: (usersByToken[bearer].playlistId || "").trim(),
    };
  }

  if (BRIDGE_TOKEN && bearer !== BRIDGE_TOKEN) {
    console.warn(`[sync] 401 reason=${bearer ? "bridge_token_mismatch" : "missing_bearer_header"}`);
    return null;
  }
  if (!DEFAULT_REFRESH_TOKEN) {
    console.warn("[sync] 401 reason=missing_SPOTIFY_REFRESH_TOKEN");
    return null;
  }
  return {
    refreshToken: DEFAULT_REFRESH_TOKEN,
    deviceName: DEFAULT_DEVICE_NAME,
    playlistId: DEFAULT_PLAYLIST_ID,
  };
}

async function getAccessToken(refreshToken) {
  const cached = tokenCache.get(refreshToken);
  if (cached && cached.expiresAt > Date.now() + 30_000) {
    return cached.accessToken;
  }

  const basic = Buffer.from(`${CLIENT_ID}:${CLIENT_SECRET}`).toString("base64");
  const resp = await fetch("https://accounts.spotify.com/api/token", {
    method: "POST",
    headers: {
      Authorization: `Basic ${basic}`,
      "Content-Type": "application/x-www-form-urlencoded",
    },
    body: new URLSearchParams({
      grant_type: "refresh_token",
      refresh_token: refreshToken,
    }),
  });

  if (!resp.ok) {
    const text = await resp.text();
    throw new Error(`Spotify token refresh failed (${resp.status}): ${text}`);
  }

  const json = await resp.json();
  tokenCache.set(refreshToken, {
    accessToken: json.access_token,
    expiresAt: Date.now() + json.expires_in * 1000,
  });
  return json.access_token;
}

// librespot caches the current playlist context in memory when context_uri stays identical.
// Alternating between primary playlist A and an auto-created private playlist B forces
// librespot to reload the new 1-track playlist from Spotify on every single song change.
const secondaryPlaylistCache = new Map(); // primaryId -> secondaryId
const playlistToggle = new Map(); // primaryId -> boolean (false=A, true=B)

async function getSecondaryPlaylistId(accessToken, primaryId) {
  if (secondaryPlaylistCache.has(primaryId)) {
    return secondaryPlaylistCache.get(primaryId);
  }
  const NAME = "BitGuapito Bridge B";
  try {
    const listResp = await fetch("https://api.spotify.com/v1/me/playlists?limit=50", {
      headers: { Authorization: `Bearer ${accessToken}` },
    });
    if (listResp.ok) {
      const listData = await listResp.json();
      const existing = (listData.items || []).find((p) => p?.name === NAME && p?.id && p.id !== primaryId);
      if (existing) {
        secondaryPlaylistCache.set(primaryId, existing.id);
        console.log(`[sync] reusing secondary playlist "${NAME}" (${existing.id})`);
        return existing.id;
      }
    }
    const createResp = await fetch("https://api.spotify.com/v1/me/playlists", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${accessToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify({
        name: NAME,
        public: false,
        description: "Auto-managed alternate slot for BitGuapito IG Notes Bridge",
      }),
    });
    if (createResp.ok) {
      const created = await createResp.json();
      if (created?.id) {
        secondaryPlaylistCache.set(primaryId, created.id);
        console.log(`[sync] created secondary playlist "${NAME}" (${created.id})`);
        return created.id;
      }
    } else {
      const errText = await createResp.text().catch(() => "");
      console.warn(`[sync] could not create secondary playlist (${createResp.status}): ${errText}`);
    }
  } catch (err) {
    console.warn(`[sync] secondary playlist lookup failed: ${err?.message || err}`);
  }
  return null;
}

async function findDeviceId(accessToken, deviceName) {
  const resp = await fetch("https://api.spotify.com/v1/me/player/devices", {
    headers: { Authorization: `Bearer ${accessToken}` },
  });
  if (!resp.ok) return null;
  const json = await resp.json();
  const devices = Array.isArray(json.devices) ? json.devices : [];
  const exact = devices.find(
    (d) => d.name && d.name.toLowerCase() === deviceName.toLowerCase(),
  );
  return (exact || devices.find((d) => d.is_active) || devices[0])?.id || null;
}

function primaryArtistOf(artist) {
  return artist
    .split(/\s*(?:,|&|\by\b|\bx\b|\bfeat\.?\b|\bft\.?\b|•)\s*/i)[0]
    .trim();
}

function norm(str) {
  return str
    .toLowerCase()
    .normalize("NFD")
    .replace(/[\u0300-\u036f]/g, "")
    .replace(/[^a-z0-9\s]/g, " ")
    .replace(/\s+/g, " ")
    .trim();
}

async function searchSpotify(accessToken, query, limit = 5) {
  const q = encodeURIComponent(query.trim());
  const resp = await fetch(
    `https://api.spotify.com/v1/search?type=track&limit=${limit}&q=${q}`,
    { headers: { Authorization: `Bearer ${accessToken}` } },
  );
  if (!resp.ok) return [];
  const json = await resp.json();
  return Array.isArray(json?.tracks?.items) ? json.tracks.items : [];
}

async function findTrack(accessToken, artist, title) {
  const key = `${artist}|${title}`.toLowerCase();
  if (trackUriCache.has(key)) return trackUriCache.get(key);

  const cleanTitle = title.replace(/\s*[\(\[]?(?:official\s*(?:video|audio|visualizer)|video\s*oficial|letra|lyrics)[\)\]]?/gi, "").trim();
  const leadArtist = primaryArtistOf(artist);

  let items = [];
  if (leadArtist) {
    items = await searchSpotify(accessToken, `track:"${cleanTitle}" artist:"${leadArtist}"`, 5);
  }
  if (items.length === 0) {
    items = await searchSpotify(accessToken, `${cleanTitle} ${leadArtist || artist}`, 5);
  }

  const wantTitle = norm(cleanTitle);
  const wantArtist = norm(leadArtist || artist);
  const best =
    items.find((it) => norm(it.name || "") === wantTitle && (!wantArtist || (it.artists || []).some((a) => norm(a.name || "").includes(wantArtist)))) ||
    items.find((it) => norm(it.name || "").includes(wantTitle)) ||
    items[0];

  const result = best?.uri ? { uri: best.uri, albumUri: best.album?.uri || null, matchedName: best.name } : null;
  if (trackUriCache.size > 500) trackUriCache.clear();
  trackUriCache.set(key, result);
  return result;
}

async function readBody(req) {
  const chunks = [];
  for await (const chunk of req) chunks.push(chunk);
  if (chunks.length === 0) return {};
  return JSON.parse(Buffer.concat(chunks).toString("utf-8"));
}

const server = http.createServer(async (req, res) => {
  if (req.method === "GET" && req.url === "/health") {
    return sendJson(res, 200, { ok: true, service: "bitguapito-ig-notes-bridge" });
  }

  if (req.method === "GET" && req.url === "/admin/status") {
    const auth = req.headers.authorization || "";
    const bearer = auth.startsWith("Bearer ") ? auth.slice(7).trim() : "";
    if (!ADMIN_TOKEN || bearer !== ADMIN_TOKEN) {
      return sendJson(res, 401, { error: "Unauthorized" });
    }
    return sendJson(res, 200, {
      ok: true,
      role: "admin",
      uptimeSec: Math.floor(process.uptime()),
      deviceName: DEFAULT_DEVICE_NAME,
      cachedTracks: trackUriCache.size,
      hasSpotifyConfig: Boolean(CLIENT_ID && CLIENT_SECRET && (DEFAULT_REFRESH_TOKEN || Object.keys(usersByToken).length)),
      librespotConfigured: Boolean(process.env.LIBRESPOT_CREDENTIALS_B64),
    });
  }

  if (req.method !== "POST" || !req.url?.startsWith("/sync")) {
    return sendJson(res, 404, { error: "Not found" });
  }

  const user = resolveUser(req);
  if (!user) {
    console.warn("[sync] 401 unauthorized or missing refresh token");
    return sendJson(res, 401, { error: "Unauthorized or missing refresh token" });
  }

  let body;
  try {
    body = await readBody(req);
  } catch {
    console.warn("[sync] 400 invalid JSON");
    return sendJson(res, 400, { error: "Invalid JSON" });
  }

  if (body.event === "ping") {
    console.log("[sync] ping -> 200 OK");
    return sendJson(res, 200, { ok: true, pong: true });
  }

  if (body.event !== "now_playing") {
    console.log(`[sync] ignored event=${body.event}`);
    return sendJson(res, 200, { ok: true, ignored: true });
  }

  try {
    const accessToken = await getAccessToken(user.refreshToken);

    if (!body.isPlaying) {
      const pauseResp = await fetch("https://api.spotify.com/v1/me/player/pause", {
        method: "PUT",
        headers: { Authorization: `Bearer ${accessToken}` },
      });
      console.log(`[sync] pause -> spotify status=${pauseResp.status}`);
      return sendJson(res, 200, { ok: true, action: "pause" });
    }

    const title = String(body.title || "").trim();
    const artist = String(body.artist || "").trim();
    if (!title) {
      console.warn("[sync] 400 missing title");
      return sendJson(res, 400, { error: "Missing title" });
    }

    const track = await findTrack(accessToken, artist, title);
    if (!track) {
      console.log(`[sync] not_found: ${artist} - ${title}`);
      return sendJson(res, 200, { ok: true, action: "not_found" });
    }

    const deviceId = await findDeviceId(accessToken, user.deviceName);
    if (!deviceId) {
      console.warn(`[sync] 503 no active Spotify Connect device (wanted="${user.deviceName}") for ${artist} - ${title}`);
      return sendJson(res, 503, { error: "No active Spotify Connect device (check librespot)" });
    }

    const playUrl = `https://api.spotify.com/v1/me/player/play?device_id=${encodeURIComponent(deviceId)}`;
    let playPayload;
    if (user.playlistId) {
      const cleanPlaylistId = user.playlistId
        .replace(/^spotify:playlist:/i, "")
        .replace(/^https?:\/\/open\.spotify\.com\/playlist\//i, "")
        .split("?")[0]
        .trim();
      const secondaryId = await getSecondaryPlaylistId(accessToken, cleanPlaylistId);
      const useB = Boolean(secondaryId) && !playlistToggle.get(cleanPlaylistId);
      playlistToggle.set(cleanPlaylistId, useB);
      const activePlaylistId = useB ? secondaryId : cleanPlaylistId;

      let replaceResp = await fetch(
        `https://api.spotify.com/v1/playlists/${encodeURIComponent(activePlaylistId)}/items`,
        {
          method: "PUT",
          headers: {
            Authorization: `Bearer ${accessToken}`,
            "Content-Type": "application/json",
          },
          body: JSON.stringify({ uris: [track.uri] }),
        },
      );
      if (replaceResp.status === 404) {
        replaceResp = await fetch(
          `https://api.spotify.com/v1/playlists/${encodeURIComponent(activePlaylistId)}/tracks`,
          {
            method: "PUT",
            headers: {
              Authorization: `Bearer ${accessToken}`,
              "Content-Type": "application/json",
            },
            body: JSON.stringify({ uris: [track.uri] }),
          },
        );
      }
      if (replaceResp.ok) {
        // Give Spotify Connect a brief moment to see the new playlist snapshot.
        await new Promise((r) => setTimeout(r, 350));
        playPayload = {
          context_uri: `spotify:playlist:${activePlaylistId}`,
          position_ms: Math.max(0, Number(body.positionMs || 0)),
        };
      } else {
        const errText = await replaceResp.text().catch(() => "");
        console.warn(`[sync] playlist replace failed (${replaceResp.status}): ${errText}; falling back to album context`);
      }
    }
    const usingPlaylist = Boolean(playPayload);
    if (!playPayload) {
      playPayload = track.albumUri
        ? {
            context_uri: track.albumUri,
            offset: { uri: track.uri },
            position_ms: Math.max(0, Number(body.positionMs || 0)),
          }
        : {
            uris: [track.uri],
            position_ms: Math.max(0, Number(body.positionMs || 0)),
          };
    }

    // With a 1-track playlist, keep repeat=off (queue naturally ends after 1 track);
    // with album fallback, keep repeat=track to avoid skipping across the album.
    const repeatState = usingPlaylist ? "off" : "track";
    await fetch(`https://api.spotify.com/v1/me/player/repeat?state=${repeatState}&device_id=${encodeURIComponent(deviceId)}`, {
      method: "PUT",
      headers: { Authorization: `Bearer ${accessToken}` },
    }).catch(() => {});

    const sendPlay = (payload) =>
      fetch(playUrl, {
        method: "PUT",
        headers: {
          Authorization: `Bearer ${accessToken}`,
          "Content-Type": "application/json",
        },
        body: JSON.stringify(payload),
      });

    let playResp = await sendPlay(playPayload);
    if (!playResp.ok && usingPlaylist && (playResp.status === 400 || playResp.status === 404)) {
      // Spotify Connect playlist snapshot can take ~1s to propagate; retry once.
      await new Promise((r) => setTimeout(r, 800));
      playResp = await sendPlay(playPayload);
    }

    if (!playResp.ok && playResp.status !== 204) {
      const text = await playResp.text();
      console.error(`[sync] 502 spotify play failed (${playResp.status}) for ${artist} - ${title}: ${text}`);
      return sendJson(res, 502, { error: `Spotify play failed (${playResp.status})`, detail: text });
    }

    console.log(`[sync] play 200 OK: ${artist} - ${title} -> ${track.matchedName || track.uri} (${track.uri})`);
    return sendJson(res, 200, { ok: true, action: "play", uri: track.uri });
  } catch (err) {
    console.error("[sync] 500 error:", err.message);
    return sendJson(res, 500, { error: err.message });
  }
});

server.listen(PORT, () => {
  console.log(`BitGuapito IG Notes Bridge listening on :${PORT}`);
});
