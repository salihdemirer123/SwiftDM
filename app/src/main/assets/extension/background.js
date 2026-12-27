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
        console.error("IDM Media Sniffer sendNativeMessage error:", err);
      });
    } catch (e) {
      console.error("IDM Media Sniffer error:", e);
    }
  },
  { urls: ["<all_urls>"] },
  ["responseHeaders"]
);

browser.webRequest.onErrorOccurred.addListener(
  (details) => cleanupRequestCache(details.requestId),
  { urls: ["<all_urls>"] }
);
