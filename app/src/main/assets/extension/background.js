"use strict";

const NATIVE_APP = "idm_media_sniffer";
const MIN_VIDEO_BYTES = 50 * 1024; // Ignore tiny <50KB video stubs when Content-Length is known

// Cache request headers (Cookie, User-Agent, Referer) keyed by requestId
const pendingRequestHeaders = new Map();
// Deduplicate reported URLs for the current page
const seenUrls = new Set();

// Segment extensions to ignore (HLS/DASH chunks, subtitles, keys)
const IGNORED_SEGMENT_EXTENSIONS = [
  ".ts",
  ".m4s",
  ".m4a",
  ".cmfv",
  ".cmfa",
  ".vtt",
  ".srt",
  ".key",
  ".aac",
  ".jpg",
  ".jpeg",
  ".png",
  ".webp",
  ".gif",
  ".svg",
  ".css",
  ".js"
];

// Media extensions to capture
const MEDIA_EXTENSIONS = [
  ".mp4",
  ".webm",
  ".m3u8",
  ".mpd"
];

// Manifest / stream MIME types to capture
const STREAM_MIME_TYPES = [
  "application/vnd.apple.mpegurl",
  "application/x-mpegurl",
  "audio/mpegurl",
  "audio/x-mpegurl",
  "application/dash+xml"
];

function stripQueryAndHash(url) {
  try {
    const parsed = new URL(url);
    return parsed.pathname.toLowerCase();
  } catch (e) {
    return url.split("?")[0].split("#")[0].toLowerCase();
  }
}

function normalizeUrlForDedupe(url) {
  try {
    const parsed = new URL(url);
    parsed.hash = "";
    return parsed.toString();
  } catch (e) {
    return url.split("#")[0];
  }
}

function getHeaderValue(headers, name) {
  if (!Array.isArray(headers)) return "";
  const lower = name.toLowerCase();
  for (const header of headers) {
    if (header.name && header.name.toLowerCase() === lower) {
      return header.value || "";
    }
  }
  return "";
}

function isIgnoredSegment(pathname, contentType) {
  if (contentType === "video/mp2t" || contentType === "video/MP2T") {
    return true;
  }
  for (const ext of IGNORED_SEGMENT_EXTENSIONS) {
    if (pathname.endsWith(ext)) {
      return true;
    }
  }
  return false;
}

function isCapturableMedia(url, contentType, contentLength) {
  if (!url || (!url.startsWith("http://") && !url.startsWith("https://"))) {
    return false;
  }

  const pathname = stripQueryAndHash(url);
  const mime = (contentType || "").split(";")[0].trim().toLowerCase();

  // Always drop segment chunks (.ts, .m4s, video/mp2t, etc.)
  if (isIgnoredSegment(pathname, mime)) {
    return false;
  }

  // Always capture HLS (.m3u8) and DASH (.mpd) manifests regardless of Content-Length
  const isManifestMime = STREAM_MIME_TYPES.includes(mime);
  const isManifestExt = pathname.endsWith(".m3u8") || pathname.endsWith(".mpd");
  if (isManifestMime || isManifestExt) {
    return true;
  }

  // Capture video/* MIME types or .mp4 / .webm URLs
  const isVideoMime = mime.startsWith("video/");
  const isVideoExt = MEDIA_EXTENSIONS.some((ext) => pathname.endsWith(ext));

  if (!isVideoMime && !isVideoExt) {
    return false;
  }

  // Filter tiny probe/tracking video responses when size is known
  if (contentLength > 0 && contentLength < MIN_VIDEO_BYTES) {
    return false;
  }

  return true;
}

function cleanupRequestCache(requestId) {
  pendingRequestHeaders.delete(requestId);
  if (pendingRequestHeaders.size > 500) {
    const firstKey = pendingRequestHeaders.keys().next().value;
    if (firstKey !== undefined) {
      pendingRequestHeaders.delete(firstKey);
    }
  }
}

// Reset deduplication cache on main frame navigation
browser.webRequest.onBeforeRequest.addListener(
  (details) => {
    if (details.type === "main_frame") {
      seenUrls.clear();
    }
  },
  { urls: ["<all_urls>"], types: ["main_frame"] }
);

// Capture outgoing Cookie, User-Agent, and Referer headers for each request
browser.webRequest.onBeforeSendHeaders.addListener(
  (details) => {
    if (details.requestHeaders) {
      pendingRequestHeaders.set(details.requestId, {
        cookie: getHeaderValue(details.requestHeaders, "cookie"),
        userAgent: getHeaderValue(details.requestHeaders, "user-agent"),
        referer: getHeaderValue(details.requestHeaders, "referer")
      });
    }
  },
  { urls: ["<all_urls>"] },
  ["requestHeaders"]
);

function parseTotalContentLength(responseHeaders) {
  // For HTTP 206 Partial Content, Content-Range (e.g. "bytes 0-65535/52428800") holds the true total size
  const contentRange = getHeaderValue(responseHeaders, "content-range");
  if (contentRange) {
    const slashIdx = contentRange.lastIndexOf("/");
    if (slashIdx !== -1) {
      const totalStr = contentRange.slice(slashIdx + 1).trim();
      const total = parseInt(totalStr, 10);
      if (Number.isFinite(total) && total > 0) {
        return total;
      }
    }
  }
  const contentLengthRaw = getHeaderValue(responseHeaders, "content-length");
  const contentLength = contentLengthRaw ? parseInt(contentLengthRaw, 10) : -1;
  return Number.isFinite(contentLength) ? contentLength : -1;
}

// Inspect response headers to identify media streams
browser.webRequest.onHeadersReceived.addListener(
  (details) => {
    try {
      const reqMeta = pendingRequestHeaders.get(details.requestId) || {
        cookie: "",
        userAgent: "",
        referer: ""
      };
      cleanupRequestCache(details.requestId);

      // Skip failed or redirect responses (e.g. 302) so we capture the final media URL
      if (details.statusCode < 200 || details.statusCode >= 300) {
        return;
      }

      const contentType = getHeaderValue(details.responseHeaders, "content-type");
      const safeContentLength = parseTotalContentLength(details.responseHeaders);

      if (!isCapturableMedia(details.url, contentType, safeContentLength)) {
        return;
      }

      const dedupeKey = normalizeUrlForDedupe(details.url);
      if (seenUrls.has(dedupeKey)) {
        return;
      }
      seenUrls.add(dedupeKey);

      const payload = {
        type: "media_detected",
        url: details.url,
        contentType: contentType || "",
        contentLength: safeContentLength,
        cookie: reqMeta.cookie || "",
        userAgent: reqMeta.userAgent || navigator.userAgent || "",
        referer: reqMeta.referer || details.documentUrl || details.originUrl || "",
        pageUrl: details.documentUrl || details.originUrl || "",
        timestamp: Date.now()
      };

      browser.runtime.sendNativeMessage(NATIVE_APP, payload).catch((err) => {
        console.error("SwiftDM Media Sniffer sendNativeMessage error:", err);
      });
    } catch (e) {
      console.error("SwiftDM Media Sniffer error:", e);
    }
  },
  { urls: ["<all_urls>"] },
  ["responseHeaders"]
);

browser.webRequest.onErrorOccurred.addListener(
  (details) => cleanupRequestCache(details.requestId),
  { urls: ["<all_urls>"] }
);

// =========================================================================
// Live Cookie Bridge (2-Way Native Messaging Port for SwiftDM v1.1)
// Reads HttpOnly + Secure cookies directly from GeckoView's cookie store.
// =========================================================================

async function fetchCookiesForDomains(domains) {
  const dedup = new Map();
  const nowSec = Math.floor(Date.now() / 1000);

  for (const domain of domains) {
    if (!domain) continue;
    const queries = [{ domain }];
    // Also query partitioned storage when supported by Gecko
    queries.push({ domain, partitionKey: {} });

    for (const q of queries) {
      try {
        const list = await browser.cookies.getAll(q);
        if (!Array.isArray(list)) continue;
        for (const c of list) {
          if (!c || !c.name) continue;
          // Skip expired cookies
          if (!c.session && typeof c.expirationDate === "number" && c.expirationDate > 0 && c.expirationDate < nowSec) {
            continue;
          }
          const key = `${c.domain}|${c.path || "/"}|${c.name}`;
          if (!dedup.has(key)) {
            dedup.set(key, {
              domain: c.domain || domain,
              hostOnly: Boolean(c.hostOnly),
              path: c.path || "/",
              secure: Boolean(c.secure),
              httpOnly: Boolean(c.httpOnly),
              session: Boolean(c.session),
              expirationDate: typeof c.expirationDate === "number" ? Math.floor(c.expirationDate) : 0,
              name: c.name,
              value: c.value || "",
              storeId: c.storeId || "",
              firstPartyDomain: c.firstPartyDomain || "",
              partitionKey: c.partitionKey || null
            });
          }
        }
      } catch (e) {
        // Ignore unsupported query option (e.g. partitionKey on older Gecko)
      }
    }
  }
  return Array.from(dedup.values());
}

async function clearCookiesForDomains(domains) {
  let removedCount = 0;
  for (const domain of domains) {
    if (!domain) continue;
    const queries = [{ domain }, { domain, partitionKey: {} }];
    for (const q of queries) {
      try {
        const list = await browser.cookies.getAll(q);
        if (!Array.isArray(list)) continue;
        for (const c of list) {
          if (!c || !c.name || !c.domain) continue;
          const cleanHost = c.domain.startsWith(".") ? c.domain.slice(1) : c.domain;
          const scheme = c.secure ? "https://" : "http://";
          const path = c.path || "/";
          const removeDetails = {
            url: `${scheme}${cleanHost}${path}`,
            name: c.name
          };
          if (c.storeId) removeDetails.storeId = c.storeId;
          if (c.firstPartyDomain) removeDetails.firstPartyDomain = c.firstPartyDomain;
          if (c.partitionKey) removeDetails.partitionKey = c.partitionKey;
          try {
            const removed = await browser.cookies.remove(removeDetails);
            if (removed) removedCount++;
          } catch (_) {
            // Retry without optional attributes
            try {
              const fallback = await browser.cookies.remove({
                url: `${scheme}${cleanHost}${path}`,
                name: c.name
              });
              if (fallback) removedCount++;
            } catch (__) {}
          }
        }
      } catch (_) {}
    }
  }
  return removedCount;
}

let cookiePort = null;

function connectCookiePort() {
  try {
    cookiePort = browser.runtime.connectNative(NATIVE_APP);
    cookiePort.onMessage.addListener(async (msg) => {
      if (!msg || !msg.requestId) return;
      const requestId = msg.requestId;
      const action = msg.action || "";
      try {
        if (action === "get_cookies") {
          const domains = Array.isArray(msg.domains) ? msg.domains : [];
          const cookies = await fetchCookiesForDomains(domains);
          // Strip internal partitionKey object before returning clean JSON
          const cleanCookies = cookies.map((c) => ({
            domain: c.domain,
            hostOnly: c.hostOnly,
            path: c.path,
            secure: c.secure,
            httpOnly: c.httpOnly,
            session: c.session,
            expirationDate: c.expirationDate,
            name: c.name,
            value: c.value
          }));
          cookiePort.postMessage({
            requestId,
            ok: true,
            userAgent: navigator.userAgent || "",
            cookies: cleanCookies
          });
        } else if (action === "clear_cookies") {
          const domains = Array.isArray(msg.domains) ? msg.domains : [];
          const removedCount = await clearCookiesForDomains(domains);
          cookiePort.postMessage({
            requestId,
            ok: true,
            removedCount
          });
        } else {
          cookiePort.postMessage({
            requestId,
            ok: false,
            error: `Unknown action: ${action}`
          });
        }
      } catch (err) {
        try {
          cookiePort.postMessage({
            requestId,
            ok: false,
            error: String(err && err.message ? err.message : err)
          });
        } catch (_) {}
      }
    });

    cookiePort.onDisconnect.addListener(() => {
      cookiePort = null;
      setTimeout(connectCookiePort, 1500);
    });
  } catch (e) {
    console.error("SwiftDM Cookie Port connect error:", e);
    setTimeout(connectCookiePort, 2000);
  }
}

connectCookiePort();
