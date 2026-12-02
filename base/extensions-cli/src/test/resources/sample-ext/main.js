// Answers where a song is from api.example.com, and why not when it cannot (feature "results").
var results = danyfy.features && danyfy.features.indexOf('results') >= 0;

danyfy.provide('audio-source', function (track) {
  danyfy.storage.set('lastTitle', track.title);
  var n = danyfy.storage.get('asked') || 0;
  danyfy.storage.set('asked', n + 1);
  var r = danyfy.http.get('https://api.example.com/find?title=' + encodeURIComponent(track.title), { timeout: 15000 });
  if (r.status === 429 && results) return { outcome: 'rate-limited', retryAfterMs: 1000 * Number(r.headers['retry-after'] || r.headers['Retry-After'] || 60) };
  if (r.status === 401 && results) return { outcome: 'sign-in', detail: 'Sign in again' };
  if (r.status >= 500 && results) return { outcome: 'server-down' };
  if (!r.ok) return null;
  return { url: r.json().url, mimeType: 'audio/flac' };
});
