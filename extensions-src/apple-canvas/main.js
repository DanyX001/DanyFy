// Apple Music Canvas Extension for DanyFy (io.danyfy.applecanvas) v1.0.4
// Queries Apple Music's catalog API (amp-api.music.apple.com) with other-versions & base-edition
// fallback to resolve Motion Artwork (Square 1:1 / Portrait 3:4) cleanly inside the 10s budget,
// falling back to iTunes search + parallel Apple Music HTML checks if needed.

var APPLE_UA = 'Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36';
var CACHE_KEY = 'apple_canvas_cache_v5';
var TOKEN_KEY = 'apple_amp_token_v1';
var MAX_CACHE_ENTRIES = 160;
var HIT_TTL_MS = 7 * 24 * 60 * 60 * 1000;
var MISS_TTL_MS = 60 * 60 * 1000;
var TOKEN_SAFETY_MS = 60 * 60 * 1000;
var FALLBACK_TOKEN_TTL_MS = 24 * 60 * 60 * 1000;

var memCache = null;
var memToken = null;

function parseToggle(val, fallback) {
  if (val === undefined || val === null) return fallback;
  if (val === false || val === 'false' || val === '0' || val === 0) return false;
  if (val === true || val === 'true' || val === '1' || val === 1) return true;
  return Boolean(val);
}

function readConfig() {
  var enabled = parseToggle(myspoti.settings.get('enabled'), true);
  var format = myspoti.settings.get('format') || 'square';
  var quality = myspoti.settings.get('quality') || 'balanced';
  if (format !== 'tall' && format !== 'square') format = 'square';
  if (quality !== 'saver' && quality !== 'balanced' && quality !== 'high') quality = 'balanced';
  return {
    enabled: enabled,
    format: String(format),
    quality: String(quality)
  };
}

function cleanStr(s) {
  return typeof s === 'string' ? s.trim() : '';
}

function primaryArtist(track) {
  if (track && Array.isArray(track.artists) && track.artists.length > 0) {
    var first = cleanStr(track.artists[0]);
    if (first) return first;
  }
  var artist = cleanStr(track && track.artist);
  if (!artist) return '';
  var commaIdx = artist.indexOf(',');
  if (commaIdx > 0) {
    var head = artist.slice(0, commaIdx).trim();
    if (head) return head;
  }
  return artist;
}

function stripNoise(text) {
  if (!text) return '';
  var out = String(text);
  out = out.replace(/\s*\((?:feat\.?|ft\.?|with|deluxe|expanded|remaster(?:ed)?|anniversary|explicit|clean|bonus track|special edition|alternate world|extended|spilled)[^)]*\)/gi, ' ');
  out = out.replace(/\s*\[(?:explicit|clean|deluxe|remastered|bonus|feat\.?|ft\.?)[^\]]*\]/gi, ' ');
  out = out.replace(/\s+-\s+(?:remaster(?:ed)?|deluxe|expanded|single|ep).*$/gi, ' ');
  return out.replace(/\s+/g, ' ').trim();
}

function stripBaseEdition(album) {
  var base = stripNoise(album);
  if (!base) return '';
  // Strip edition subtitles such as "SOS Deluxe: LANA", "Album: Complete Edition", or "Album - Deluxe Edition".
  base = base.replace(/\s+(?:deluxe|complete|platinum|collector'?s?|anniversary|standard|extended|reissue|spilled)\b.*$/gi, ' ');
  base = base.replace(/\s*[-:]\s*(?:deluxe|the\s+anthology|lana|complete\s+edition|special\s+edition|anniversary\s+edition|extended\s+edition|reissue|spilled).*$/gi, ' ');
  return base.replace(/\s+/g, ' ').trim();
}

function normalizeCmp(text) {
  if (!text) return '';
  var out = stripNoise(text).toLowerCase();
  // Preserve all non-Latin letters (Cyrillic, CJK, Arabic, etc.) while normalizing punctuation.
  out = out.replace(/[!"#$%&'()*+,\-.\/:;<=>?@\[\\\]^_`{|}~¡¿«»“”‘’—–·•…、。！？「」『』【】（）]+/g, ' ');
  return out.replace(/\s+/g, ' ').trim();
}

function tokenMatchScore(queryNorm, candNorm) {
  if (!queryNorm || !candNorm) return 0;
  if (queryNorm === candNorm) return 100;
  if (candNorm.indexOf(queryNorm) === 0 || queryNorm.indexOf(candNorm) === 0) return 82;
  if (candNorm.indexOf(queryNorm) !== -1 || queryNorm.indexOf(candNorm) !== -1) return 68;
  var qTokens = queryNorm.split(' ');
  var hits = 0;
  var total = 0;
  var i;
  for (i = 0; i < qTokens.length; i++) {
    if (!qTokens[i]) continue;
    total++;
    if (candNorm.indexOf(qTokens[i]) !== -1) hits++;
  }
  return Math.round((hits * 50) / Math.max(1, total));
}

function isBadCoverVersion(nameLower, queryLower) {
  var badWords = ['karaoke', 'tribute', 'made famous', 'in the style of', '8-bit', 'lullaby', 'piano covers', 'instrumental cover'];
  var i;
  for (i = 0; i < badWords.length; i++) {
    if (nameLower.indexOf(badWords[i]) !== -1 && queryLower.indexOf(badWords[i]) === -1) {
      return true;
    }
  }
  return false;
}

function loadCache() {
  if (memCache) return memCache;
  try {
    if (myspoti.storage.get('apple_canvas_cache_v1')) myspoti.storage.remove('apple_canvas_cache_v1');
    if (myspoti.storage.get('apple_canvas_cache_v2')) myspoti.storage.remove('apple_canvas_cache_v2');
    var raw = myspoti.storage.get(CACHE_KEY);
    if (raw) {
      var parsed = JSON.parse(raw);
      if (parsed && typeof parsed === 'object') {
        memCache = parsed;
        return memCache;
      }
    }
  } catch (e) {
    /* ignore malformed cache */
  }
  memCache = {};
  return memCache;
}

function saveCache(cache) {
  memCache = cache;
  try {
    var keys = Object.keys(cache);
    if (keys.length > MAX_CACHE_ENTRIES) {
      keys.sort(function (a, b) {
        return (cache[a] && cache[a].ts ? cache[a].ts : 0) - (cache[b] && cache[b].ts ? cache[b].ts : 0);
      });
      var drop = keys.length - MAX_CACHE_ENTRIES;
      var i;
      for (i = 0; i < drop; i++) {
        delete cache[keys[i]];
      }
    }
    myspoti.storage.set(CACHE_KEY, JSON.stringify(cache));
  } catch (e) {
    /* ignore storage write errors */
  }
}

function clearCache() {
  memCache = {};
  try {
    myspoti.storage.remove('apple_canvas_cache_v1');
    myspoti.storage.remove('apple_canvas_cache_v2');
    myspoti.storage.remove('apple_canvas_cache_v3');
    myspoti.storage.remove('apple_canvas_cache_v4');
    myspoti.storage.remove(CACHE_KEY);
  } catch (e) {
    /* ignore */
  }
}

function decodeBase64Url(input) {
  if (!input) return '';
  var str = String(input).replace(/-/g, '+').replace(/_/g, '/');
  while (str.length % 4 !== 0) str += '=';
  var chars = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
  var out = '';
  var i = 0;
  while (i < str.length) {
    var c1 = chars.indexOf(str.charAt(i++));
    var c2 = chars.indexOf(str.charAt(i++));
    var c3 = chars.indexOf(str.charAt(i++));
    var c4 = chars.indexOf(str.charAt(i++));
    if (c1 === -1 || c2 === -1) break;
    var b1 = (c1 << 2) | (c2 >> 4);
    out += String.fromCharCode(b1);
    if (c3 !== -1 && c3 < 64) {
      var b2 = ((c2 & 15) << 4) | (c3 >> 2);
      out += String.fromCharCode(b2);
      if (c4 !== -1 && c4 < 64) {
        var b3 = ((c3 & 3) << 6) | c4;
        out += String.fromCharCode(b3);
      }
    }
  }
  return out;
}

function jwtExpiryMs(jwt) {
  try {
    var parts = String(jwt || '').split('.');
    if (parts.length < 2) return 0;
    var payload = JSON.parse(decodeBase64Url(parts[1]));
    if (payload && typeof payload.exp === 'number') {
      return payload.exp * 1000;
    }
  } catch (e) {
    /* ignore malformed jwt */
  }
  return 0;
}

function safeHttp(url, headers, timeoutMs) {
  var currentUrl = url;
  var hops = 0;
  while (hops < 4) {
    try {
      var res = myspoti.http.get(currentUrl, {
        headers: headers || { 'User-Agent': APPLE_UA },
        timeout: timeoutMs || 3500
      });
      if (!res) return { ok: false, status: 0, body: null };
      if (res.error) return { ok: false, status: res.status || 0, body: null };
      if (res.status >= 300 && res.status < 400 && res.headers && res.headers.location) {
        currentUrl = resolveRelativeUrl(currentUrl, res.headers.location);
        hops++;
        continue;
      }
      return {
        ok: Boolean(res.ok && typeof res.body === 'string'),
        status: res.status || 0,
        body: typeof res.body === 'string' ? res.body : null
      };
    } catch (e) {
      return { ok: false, status: 0, body: null };
    }
  }
  return { ok: false, status: 0, body: null };
}

function safeHttpGet(url, headers, timeoutMs) {
  var res = safeHttp(url, headers, timeoutMs);
  return res.ok ? res.body : null;
}

function extractBundleUrl(pageHtml, baseUrl) {
  if (!pageHtml || typeof pageHtml !== 'string') return null;
  var markers = [
    '/assets/index~',
    '/assets/index.',
    '/assets/index-',
    'https://music.apple.com/assets/index~',
    'https://music.apple.com/assets/index.'
  ];
  var m, pos, idx, qStart, quoteChar, qEnd, raw;
  for (m = 0; m < markers.length; m++) {
    pos = 0;
    while (pos < pageHtml.length) {
      idx = pageHtml.indexOf(markers[m], pos);
      if (idx === -1) break;
      qStart = pageHtml.lastIndexOf('"', idx);
      quoteChar = '"';
      var sq = pageHtml.lastIndexOf("'", idx);
      if (sq > qStart) {
        qStart = sq;
        quoteChar = "'";
      }
      if (qStart !== -1 && (idx - qStart) <= 80) {
        qEnd = pageHtml.indexOf(quoteChar, idx);
        if (qEnd !== -1 && (qEnd - qStart) <= 300) {
          raw = pageHtml.slice(qStart + 1, qEnd);
          if (raw.indexOf('.js') !== -1 && raw.indexOf('legacy') === -1) {
            return resolveRelativeUrl(baseUrl, raw);
          }
        }
      }
      pos = idx + markers[m].length;
    }
  }
  return null;
}

function getAmpToken(forceRefresh) {
  var now = Date.now();
  if (!forceRefresh) {
    if (memToken && memToken.token && (!memToken.expMs || now < memToken.expMs - TOKEN_SAFETY_MS)) {
      return memToken.token;
    }
    try {
      var raw = myspoti.storage.get(TOKEN_KEY);
      if (raw) {
        var parsed = JSON.parse(raw);
        if (parsed && parsed.token && (!parsed.expMs || now < parsed.expMs - TOKEN_SAFETY_MS)) {
          memToken = parsed;
          return parsed.token;
        }
      }
    } catch (e) {
      /* ignore corrupt stored token */
    }
  }

  try {
    var seedPages = [
      'https://music.apple.com/us/search',
      'https://music.apple.com/us/browse'
    ];
    var jsUrl = null;
    var p;
    for (p = 0; p < seedPages.length && !jsUrl; p++) {
      var pageHtml = safeHttpGet(seedPages[p], {
        'User-Agent': APPLE_UA,
        'Accept': 'text/html,application/xhtml+xml'
      }, 2800);
      if (pageHtml) {
        jsUrl = extractBundleUrl(pageHtml, seedPages[p]);
      }
    }
    if (!jsUrl) return null;

    var jsBody = safeHttpGet(jsUrl, { 'User-Agent': APPLE_UA }, 3200);
    if (!jsBody) return null;

    var tokMatch = null;
    var jPos = 0;
    while (jPos !== -1 && jPos < jsBody.length) {
      var jIdx = jsBody.indexOf('eyJ', jPos);
      if (jIdx === -1) break;
      var tokSlice = jsBody.slice(jIdx, jIdx + 800);
      tokMatch = tokSlice.match(/^eyJ[A-Za-z0-9_-]{20,}\.[A-Za-z0-9_-]{20,}\.[A-Za-z0-9_-]{20,}/);
      if (tokMatch && tokMatch[0]) break;
      jPos = jIdx + 3;
    }
    if (!tokMatch || !tokMatch[0]) return null;

    var token = tokMatch[0];
    var expMs = jwtExpiryMs(token) || (now + FALLBACK_TOKEN_TTL_MS);
    memToken = { token: token, expMs: expMs, ts: now };
    try {
      myspoti.storage.set(TOKEN_KEY, JSON.stringify(memToken));
    } catch (e) {
      /* ignore storage failure */
    }
    return token;
  } catch (e) {
    return null;
  }
}

function clearAmpToken() {
  memToken = null;
  try {
    myspoti.storage.remove(TOKEN_KEY);
  } catch (e) {
    /* ignore */
  }
}

function storefrontsForLocale() {
  var list = ['us'];
  try {
    var loc = String(myspoti.locale || '').trim().toLowerCase();
    var parts = loc.split(/[-_]/);
    var region = parts.length > 1 ? parts[1] : parts[0];
    var map = {
      en: 'gb', uk: 'gb', gb: 'gb',
      ro: 'ro', md: 'ro', ru: 'ru', ua: 'ua',
      de: 'de', at: 'at', ch: 'ch',
      fr: 'fr', es: 'es', it: 'it',
      pt: 'pt', br: 'br', mx: 'mx', ar: 'ar',
      jp: 'jp', ja: 'jp', kr: 'kr', ko: 'kr',
      nl: 'nl', pl: 'pl', se: 'se', sv: 'se',
      no: 'no', nb: 'no', tr: 'tr', au: 'au', ca: 'ca', in: 'in'
    };
    var sf = (region && map[region]) || (region && region.length === 2 ? region : '');
    if (sf && list.indexOf(sf) === -1) list.push(sf);
  } catch (e) {
    /* keep ['us'] */
  }
  return list;
}

function mastersFromEditorialVideo(ev) {
  if (!ev || typeof ev !== 'object') return null;
  function urlOf(k) {
    var slot = ev[k];
    var u = slot && typeof slot.video === 'string' ? slot.video : '';
    return u && u.indexOf('http') === 0 ? unescapeUrl(u) : null;
  }
  var tall = urlOf('motionDetailTall') || urlOf('motionTallVideo3x4') || urlOf('motionTallVideo');
  var square = urlOf('motionDetailSquare') || urlOf('motionSquareVideo1x1') || urlOf('motionSquareVideo');
  if (!tall && !square) return null;
  return { tall: tall || null, square: square || null };
}

function ampHeaders(token) {
  return {
    'User-Agent': APPLE_UA,
    'Authorization': 'Bearer ' + token,
    'Origin': 'https://music.apple.com',
    'Accept': 'application/json'
  };
}

function ampGetJson(url, token, timeoutMs) {
  var res = safeHttp(url, ampHeaders(token), timeoutMs || 2600);
  if (res.status === 401 || res.status === 403) {
    return { authFailed: true, data: null };
  }
  if (!res.ok || !res.body) return { authFailed: false, data: null };
  try {
    return { authFailed: false, data: JSON.parse(res.body) };
  } catch (e) {
    return { authFailed: false, data: null };
  }
}

function scoreAmpAlbum(attrs, qArtistNorm, qAlbumNorm, qBaseNorm) {
  if (!attrs) return null;
  var rAlbum = normalizeCmp(attrs.name || '');
  var rArtist = normalizeCmp(attrs.artistName || '');
  if (!rAlbum) return null;
  var cmpQuery = qAlbumNorm || qBaseNorm;
  if (isBadCoverVersion(rAlbum + ' ' + rArtist, cmpQuery + ' ' + qArtistNorm)) return null;
  var artScore = qArtistNorm ? tokenMatchScore(qArtistNorm, rArtist) : 40;
  if (qArtistNorm && artScore < 30) return null;
  var aScore = qAlbumNorm ? tokenMatchScore(qAlbumNorm, rAlbum) : 0;
  var bScore = qBaseNorm && qBaseNorm !== qAlbumNorm ? tokenMatchScore(qBaseNorm, rAlbum) : 0;
  var bestAlbScore = Math.max(aScore, bScore);
  if (bestAlbScore < 45) return null;
  var ev = mastersFromEditorialVideo(attrs.editorialVideo);
  var exactBoost = aScore === 100 ? 25 : 0;
  var evBoost = ev ? 120 : 0;
  return {
    score: bestAlbScore * 2 + artScore + exactBoost + evBoost,
    artScore: artScore,
    albScore: bestAlbScore,
    masters: ev
  };
}

function resolveFromAmpApi(artist, album, title) {
  var qArtistNorm = normalizeCmp(artist);
  var qAlbumNorm = normalizeCmp(album);
  var qBaseNorm = normalizeCmp(stripBaseEdition(album));
  var qTitleNorm = normalizeCmp(title);
  if (!qArtistNorm && !qAlbumNorm && !qTitleNorm) return { checked: false, authFailed: false, masters: null };

  var token = getAmpToken(false);
  if (!token) return { checked: false, authFailed: false, masters: null };

  var storefronts = storefrontsForLocale();
  var termPrimary = qAlbumNorm
    ? cleanStr((artist ? artist + ' ' : '') + (qBaseNorm && qBaseNorm.length >= 2 && stripBaseEdition(album) !== stripNoise(album) ? stripBaseEdition(album) : stripNoise(album)))
    : cleanStr((artist ? artist + ' ' : '') + stripNoise(title));

  var requests = [];
  var sfMeta = [];
  var i;
  for (i = 0; i < storefronts.length && requests.length < 2; i++) {
    var sf = storefronts[i];
    requests.push({
      url: 'https://amp-api.music.apple.com/v1/catalog/' + sf + '/search?' + myspoti.query({
        term: termPrimary,
        types: 'albums,songs',
        limit: '10',
        extend: 'editorialVideo'
      }),
      headers: ampHeaders(token),
      timeout: 2600
    });
    sfMeta.push(sf);
  }
  if (qAlbumNorm && stripBaseEdition(album) !== stripNoise(album) && cleanStr(stripNoise(album)) !== '') {
    // Also query exact album title alongside base edition in case the edition itself has its own motion artwork.
    requests.push({
      url: 'https://amp-api.music.apple.com/v1/catalog/us/search?' + myspoti.query({
        term: cleanStr((artist ? artist + ' ' : '') + stripNoise(album)),
        types: 'albums',
        limit: '8',
        extend: 'editorialVideo'
      }),
      headers: ampHeaders(token),
      timeout: 2600
    });
    sfMeta.push('us');
  }

  var searchRes = null;
  try {
    searchRes = requests.length === 1 ? [safeHttp(requests[0].url, requests[0].headers, requests[0].timeout)] : myspoti.http.all(requests);
  } catch (e) {
    return { checked: false, authFailed: false, masters: null };
  }

  var anyOk = false;
  var authFailed = false;
  var albumChecks = [];
  var bestDirect = null;
  var fallbackSingles = [];
  var seenIds = {};

  for (i = 0; i < searchRes.length; i++) {
    var sr = searchRes[i];
    if (!sr) continue;
    if (sr.status === 401 || sr.status === 403) { authFailed = true; continue; }
    if (!sr.ok || typeof sr.body !== 'string') continue;
    anyOk = true;
    var parsed;
    try { parsed = JSON.parse(sr.body); } catch (e) { continue; }
    var sfTag = sfMeta[i] || 'us';
    var results = parsed && parsed.results;
    if (!results) continue;

    var albs = (results.albums && results.albums.data) || [];
    var k;
    for (k = 0; k < albs.length; k++) {
      var a = albs[k];
      if (!a || !a.id || !a.attributes) continue;
      var sc = scoreAmpAlbum(a.attributes, qArtistNorm, qAlbumNorm, qBaseNorm);
      if (sc) {
        if (sc.masters && (!bestDirect || sc.score > bestDirect.score)) {
          bestDirect = { score: sc.score, masters: sc.masters };
        }
        if (!seenIds[sfTag + ':' + a.id] && albumChecks.length < 3) {
          seenIds[sfTag + ':' + a.id] = true;
          albumChecks.push({ sf: sfTag, id: String(a.id), score: sc.score });
        }
      }
    }

    var songs = (results.songs && results.songs.data) || [];
    if (qTitleNorm) {
      for (k = 0; k < songs.length; k++) {
        var s = songs[k];
        var sa = s && s.attributes;
        if (!sa) continue;
        var sTrack = normalizeCmp(sa.name || '');
        var sArt = normalizeCmp(sa.artistName || '');
        if (isBadCoverVersion(sTrack + ' ' + sArt, qTitleNorm + ' ' + qArtistNorm)) continue;
        var tSc = tokenMatchScore(qTitleNorm, sTrack);
        var aSc = qArtistNorm ? tokenMatchScore(qArtistNorm, sArt) : 40;
        if (tSc < 55 || (qArtistNorm && aSc < 30)) continue;
        var sAlbNorm = normalizeCmp(sa.albumName || '');
        var sev = mastersFromEditorialVideo(sa.editorialVideo);
        if (sev) {
          fallbackSingles.push({ score: tSc * 2 + aSc, masters: sev });
        }
        var relAlbums = s.relationships && s.relationships.albums && s.relationships.albums.data;
        var relId = relAlbums && relAlbums[0] && relAlbums[0].id ? String(relAlbums[0].id) : '';
        if (relId && !seenIds[sfTag + ':' + relId] && albumChecks.length < 3) {
          var relScore = tSc + aSc + (qAlbumNorm ? tokenMatchScore(qAlbumNorm, sAlbNorm) : 0);
          seenIds[sfTag + ':' + relId] = true;
          albumChecks.push({ sf: sfTag, id: relId, score: relScore });
        }
      }
    }
  }

  if (authFailed && !anyOk) return { checked: false, authFailed: true, masters: null };
  if (bestDirect && bestDirect.masters) return { checked: true, authFailed: false, masters: bestDirect.masters };

  // Inspect matched album editions + `views=other-versions` in parallel (catches Clean vs Explicit, Atmos duplicates, etc.).
  albumChecks.sort(function (x, y) { return y.score - x.score; });
  var ovReqs = [];
  for (i = 0; i < albumChecks.length && ovReqs.length < 3; i++) {
    var chk = albumChecks[i];
    ovReqs.push({
      url: 'https://amp-api.music.apple.com/v1/catalog/' + chk.sf + '/albums/' + encodeURIComponent(chk.id) + '?extend=editorialVideo&views=other-versions',
      headers: ampHeaders(token),
      timeout: 2400
    });
  }
  if (ovReqs.length > 0) {
    var ovRes = [];
    try {
      ovRes = ovReqs.length === 1 ? [safeHttp(ovReqs[0].url, ovReqs[0].headers, ovReqs[0].timeout)] : myspoti.http.all(ovReqs);
    } catch (e) {
      ovRes = [];
    }
    for (i = 0; i < ovRes.length; i++) {
      var ov = ovRes[i];
      if (!ov || !ov.ok || typeof ov.body !== 'string') continue;
      anyOk = true;
      var ovParsed;
      try { ovParsed = JSON.parse(ov.body); } catch (e) { continue; }
      var ovData = ovParsed && ovParsed.data && ovParsed.data[0];
      if (!ovData) continue;
      var rootEv = mastersFromEditorialVideo(ovData.attributes && ovData.attributes.editorialVideo);
      if (rootEv) return { checked: true, authFailed: false, masters: rootEv };
      var others = (ovData.views && ovData.views['other-versions'] && ovData.views['other-versions'].data) || [];
      var m;
      for (m = 0; m < others.length; m++) {
        var o = others[m];
        var oev = mastersFromEditorialVideo(o && o.attributes && o.attributes.editorialVideo);
        if (oev) return { checked: true, authFailed: false, masters: oev };
      }
    }
  }

  if (fallbackSingles.length > 0) {
    fallbackSingles.sort(function (x, y) { return y.score - x.score; });
    return { checked: true, authFailed: false, masters: fallbackSingles[0].masters };
  }

  return { checked: anyOk, authFailed: false, masters: null };
}

function stripTrackParam(viewUrl) {
  if (!viewUrl || typeof viewUrl !== 'string') return '';
  var idx = viewUrl.indexOf('?');
  return idx >= 0 ? viewUrl.slice(0, idx) : viewUrl;
}

function withEnglishLocale(url) {
  if (!url) return '';
  if (url.indexOf('l=') !== -1) return url;
  return url + (url.indexOf('?') === -1 ? '?l=en' : '&l=en');
}

function findItunesCandidates(artist, album, title) {
  var candidates = [];
  var seenUrls = {};
  var qArtistNorm = normalizeCmp(artist);
  var qAlbumNorm = normalizeCmp(album);
  var qBaseNorm = normalizeCmp(stripBaseEdition(album));
  var qTitleNorm = normalizeCmp(title);

  function addUrl(url, score) {
    var clean = stripTrackParam(url);
    if (!clean || clean.indexOf('https://music.apple.com/') !== 0) return;
    if (seenUrls[clean]) return;
    seenUrls[clean] = true;
    candidates.push({ url: clean, score: score });
  }

  if (qAlbumNorm || qBaseNorm) {
    var albumTerm = cleanStr(artist + ' ' + stripNoise(album));
    var albumSearchUrl = 'https://itunes.apple.com/search?' + myspoti.query({
      term: albumTerm,
      entity: 'album',
      limit: '10',
      country: 'us'
    });
    var albumBody = safeHttpGet(albumSearchUrl, { 'User-Agent': APPLE_UA }, 2500);
    if (albumBody) {
      try {
        var parsedAlbums = JSON.parse(albumBody);
        var rows = (parsedAlbums && parsedAlbums.results) || [];
        var scored = [];
        var i;
        for (i = 0; i < rows.length; i++) {
          var row = rows[i];
          if (!row || !row.collectionViewUrl) continue;
          var rAlbum = normalizeCmp(row.collectionName || '');
          var rArtist = normalizeCmp(row.artistName || '');
          if (isBadCoverVersion(rAlbum + ' ' + rArtist, (qAlbumNorm || qBaseNorm) + ' ' + qArtistNorm)) continue;
          var aScore = Math.max(tokenMatchScore(qAlbumNorm, rAlbum), tokenMatchScore(qBaseNorm, rAlbum));
          var artScore = qArtistNorm ? tokenMatchScore(qArtistNorm, rArtist) : 40;
          if (qArtistNorm && artScore < 25) continue;
          if (aScore < 30) continue;
          scored.push({ url: row.collectionViewUrl, score: aScore * 2 + artScore });
        }
        scored.sort(function (x, y) { return y.score - x.score; });
        for (i = 0; i < scored.length && candidates.length < 3; i++) {
          addUrl(scored[i].url, scored[i].score);
        }
      } catch (e) {
        /* ignore */
      }
    }
  }

  if (candidates.length === 0 && qTitleNorm) {
    var songTerm = cleanStr(artist + ' ' + stripNoise(title));
    var songSearchUrl = 'https://itunes.apple.com/search?' + myspoti.query({
      term: songTerm,
      entity: 'song',
      limit: '8',
      country: 'us'
    });
    var songBody = safeHttpGet(songSearchUrl, { 'User-Agent': APPLE_UA }, 2500);
    if (songBody) {
      try {
        var parsedSongs = JSON.parse(songBody);
        var sRows = (parsedSongs && parsedSongs.results) || [];
        var sScored = [];
        var j;
        for (j = 0; j < sRows.length; j++) {
          var sRow = sRows[j];
          var view = (sRow && (sRow.collectionViewUrl || sRow.trackViewUrl)) || '';
          if (!view) continue;
          var rTrack = normalizeCmp(sRow.trackName || '');
          var rSArtist = normalizeCmp(sRow.artistName || '');
          if (isBadCoverVersion(rTrack + ' ' + rSArtist, qTitleNorm + ' ' + qArtistNorm)) continue;
          var tScore = tokenMatchScore(qTitleNorm, rTrack);
          var saScore = qArtistNorm ? tokenMatchScore(qArtistNorm, rSArtist) : 40;
          if (qArtistNorm && saScore < 25) continue;
          if (tScore < 35) continue;
          var bonus = qAlbumNorm ? tokenMatchScore(qAlbumNorm, normalizeCmp(sRow.collectionName || '')) : 0;
          sScored.push({ url: view, score: tScore * 2 + saScore + bonus });
        }
        sScored.sort(function (x, y) { return y.score - x.score; });
        for (j = 0; j < sScored.length && candidates.length < 3; j++) {
          addUrl(sScored[j].url, sScored[j].score);
        }
      } catch (e) {
        /* ignore */
      }
    }
  }

  return candidates;
}

function unescapeUrl(u) {
  return u.replace(/\\u002F/gi, '/').replace(/\\\//g, '/');
}

function extractVideoField(html, fieldName) {
  var marker = '"' + fieldName + '"';
  var start = 0;
  while (true) {
    var idx = html.indexOf(marker, start);
    if (idx === -1) return null;
    var slice = html.slice(idx, idx + 2600);
    if (slice.indexOf('"video"') !== -1) {
      var m = slice.match(/"video"\s*:\s*"(https?:[^"]+?\.m3u8[^"]*)"/i);
      if (m && m[1]) {
        return unescapeUrl(m[1]);
      }
    }
    start = idx + marker.length;
  }
}

function extractMastersFromHtml(html) {
  if (!html) return null;
  var tall = extractVideoField(html, 'tallVideoArtwork') ||
    extractVideoField(html, 'motionDetailTall') ||
    extractVideoField(html, 'motionTallVideo3x4');
  var square = extractVideoField(html, 'videoArtwork') ||
    extractVideoField(html, 'motionDetailSquare') ||
    extractVideoField(html, 'motionSquareVideo1x1');
  if (!tall && !square) return { tall: null, square: null };
  return { tall: tall, square: square };
}

function resolveViaHtmlFallback(artist, album, title) {
  var candidates = findItunesCandidates(artist, album, title);
  if (candidates.length === 0) return { checked: false, masters: null };
  var reqs = [];
  var i;
  for (i = 0; i < candidates.length && i < 3; i++) {
    reqs.push({
      url: withEnglishLocale(candidates[i].url),
      headers: { 'User-Agent': APPLE_UA, 'Accept': 'text/html,application/xhtml+xml' },
      timeout: 3000
    });
  }
  var answers = [];
  try {
    answers = reqs.length === 1 ? [safeHttp(reqs[0].url, reqs[0].headers, reqs[0].timeout)] : myspoti.http.all(reqs);
  } catch (e) {
    return { checked: false, masters: null };
  }
  var checkedOk = false;
  for (i = 0; i < answers.length; i++) {
    var ans = answers[i];
    if (!ans || !ans.ok || typeof ans.body !== 'string') continue;
    checkedOk = true;
    var masters = extractMastersFromHtml(ans.body);
    if (masters && (masters.tall || masters.square)) {
      return { checked: true, masters: masters };
    }
  }
  return { checked: checkedOk, masters: null };
}

function resolveRelativeUrl(baseUrl, rel) {
  if (!rel) return '';
  if (rel.indexOf('https://') === 0 || rel.indexOf('http://') === 0) return rel;
  if (rel.indexOf('//') === 0) return 'https:' + rel;
  if (rel.charAt(0) === '/') {
    var protoEnd = baseUrl.indexOf('://');
    if (protoEnd !== -1) {
      var hostEnd = baseUrl.indexOf('/', protoEnd + 3);
      var origin = hostEnd === -1 ? baseUrl : baseUrl.slice(0, hostEnd);
      return origin + rel;
    }
  }
  var slash = baseUrl.lastIndexOf('/');
  return slash === -1 ? rel : baseUrl.slice(0, slash + 1) + rel;
}

function pickVariantUrl(masterUrl, masterBody, quality) {
  var lines = masterBody.split(/\r?\n/);
  var variants = [];
  var i;
  for (i = 0; i < lines.length; i++) {
    var line = lines[i].trim();
    if (line.indexOf('#EXT-X-STREAM-INF:') !== 0) continue;
    var nextUrl = '';
    var j = i + 1;
    while (j < lines.length) {
      var cand = lines[j].trim();
      if (cand && cand.charAt(0) !== '#') {
        nextUrl = cand;
        break;
      }
      j++;
    }
    if (!nextUrl) continue;

    var resMatch = line.match(/RESOLUTION=(\d+)x(\d+)/i);
    var width = resMatch ? parseInt(resMatch[1], 10) : 0;
    var height = resMatch ? parseInt(resMatch[2], 10) : 0;
    var bwMatch = line.match(/(?:AVERAGE-)?BANDWIDTH=(\d+)/i);
    var bw = bwMatch ? parseInt(bwMatch[1], 10) : 99999999;
    var codecsMatch = line.match(/CODECS="([^"]+)"/i);
    var codecs = codecsMatch ? codecsMatch[1].toLowerCase() : '';
    var isAvc = codecs.indexOf('avc1') !== -1;
    var isHevc = codecs.indexOf('hvc1') !== -1 || codecs.indexOf('hev1') !== -1;

    variants.push({
      url: resolveRelativeUrl(masterUrl, nextUrl),
      width: width,
      height: height,
      bw: bw,
      isAvc: isAvc,
      isHevc: isHevc
    });
  }

  if (variants.length === 0) return null;

  var pool = variants.filter(function (v) { return v.isAvc; });
  if (pool.length === 0) pool = variants.filter(function (v) { return !v.isHevc; });
  if (pool.length === 0) pool = variants;

  var targetH = 580;
  var maxH = 720;
  var maxBw = 1600000;
  var targetBw = 1150000;
  if (quality === 'saver') {
    targetH = 486;
    maxH = 600;
    maxBw = 900000;
    targetBw = 750000;
  } else if (quality === 'high') {
    targetH = 886;
    maxH = 1080;
    maxBw = 3200000;
    targetBw = 2400000;
  }

  var bounded = pool.filter(function (v) { return v.height > 0 && v.height <= maxH && v.bw <= maxBw; });
  if (bounded.length > 0) {
    bounded.sort(function (a, b) {
      var da = Math.abs((a.height || targetH) - targetH);
      var db = Math.abs((b.height || targetH) - targetH);
      if (da !== db) return da - db;
      return Math.abs(a.bw - targetBw) - Math.abs(b.bw - targetBw);
    });
    return bounded[0].url;
  }

  var withinBw = pool.filter(function (v) { return v.bw <= maxBw; });
  var fallback = withinBw.length > 0 ? withinBw : pool;
  fallback.sort(function (a, b) {
    if (a.bw !== b.bw) return a.bw - b.bw;
    return Math.abs((a.height || targetH) - targetH) - Math.abs((b.height || targetH) - targetH);
  });

  return fallback[0].url;
}

function resolveStreamUrl(masterUrl, quality) {
  var masterBody = safeHttpGet(masterUrl, { 'User-Agent': APPLE_UA }, 2500);
  if (!masterBody) return masterUrl;
  var variantUrl = pickVariantUrl(masterUrl, masterBody, quality);
  return variantUrl || masterUrl;
}

myspoti.provide('canvas', function (track) {
  var cfg = readConfig();
  if (!cfg.enabled) return null;

  var artist = primaryArtist(track);
  var album = cleanStr(track && track.album);
  var title = cleanStr(track && track.title);
  if (!artist && !album && !title) return null;

  var keyAlbum = normalizeCmp(album);
  var keyArtist = normalizeCmp(artist);
  var keyTitle = normalizeCmp(title);
  var cKey = keyAlbum ? ('alb:' + keyArtist + '|' + keyAlbum) : ('trk:' + keyArtist + '|' + keyTitle);
  var variantKey = cfg.format + ':' + cfg.quality;
  var now = Date.now();

  var cache = loadCache();
  var entry = cache[cKey];
  if (entry) {
    if (entry.none && (now - (entry.ts || 0)) < MISS_TTL_MS) {
      return null;
    }
    if (!entry.none && (now - (entry.ts || 0)) < HIT_TTL_MS) {
      if (entry.variants && entry.variants[variantKey]) {
        return { url: entry.variants[variantKey], type: 'VIDEO_LOOPING' };
      }
      var cachedMaster = cfg.format === 'square' ? (entry.square || entry.tall) : (entry.tall || entry.square);
      if (cachedMaster) {
        var resolvedCached = resolveStreamUrl(cachedMaster, cfg.quality);
        if (!entry.variants) entry.variants = {};
        entry.variants[variantKey] = resolvedCached;
        entry.ts = now;
        saveCache(cache);
        return { url: resolvedCached, type: 'VIDEO_LOOPING' };
      }
    }
  }

  var masters = null;
  var checkedOk = false;

  var amp = resolveFromAmpApi(artist, album, title);
  if (amp.authFailed) {
    clearAmpToken();
    getAmpToken(true);
    amp = resolveFromAmpApi(artist, album, title);
  }
  if (amp.checked) checkedOk = true;
  if (amp.masters) masters = amp.masters;

  if (!masters) {
    var htmlTry = resolveViaHtmlFallback(artist, album, title);
    if (htmlTry.checked) checkedOk = true;
    if (htmlTry.masters) masters = htmlTry.masters;
  }

  if (!masters) {
    if (checkedOk) {
      cache[cKey] = { none: true, ts: now };
      saveCache(cache);
    }
    return null;
  }

  var chosenMaster = cfg.format === 'square' ? (masters.square || masters.tall) : (masters.tall || masters.square);
  if (!chosenMaster) return null;

  var finalUrl = resolveStreamUrl(chosenMaster, cfg.quality);
  var storedVariants = {};
  storedVariants[variantKey] = finalUrl;
  cache[cKey] = {
    tall: masters.tall || null,
    square: masters.square || null,
    variants: storedVariants,
    ts: now
  };
  saveCache(cache);

  return {
    url: finalUrl,
    type: 'VIDEO_LOOPING'
  };
});

myspoti.on('setting', function (ev) {
  if (ev && ev.key === 'clear_cache' && ev.pressed) {
    clearCache();
    clearAmpToken();
    myspoti.notify('Apple Music Canvas cache cleared');
  }
});
