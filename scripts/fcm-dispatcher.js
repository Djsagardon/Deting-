#!/usr/bin/env node
/**
 * Mini Match — Spark-Plan-Compatible FCM HTTP v1 Push Dispatcher
 *
 * Why this exists:
 * Firebase Cloud Functions Gen 2 requires the paid Blaze plan. On the free Spark
 * plan, `fcm.googleapis.com` IS enabled, so any trusted server/worker (for example,
 * GitHub Actions using a repo secret or any free-tier Node host running with
 * LOOP_INTERVAL_MS) can read pending Firestore notifications and dispatch
 * HIGH-priority FCM HTTP v1 pushes so notifications arrive even when the Android
 * app is closed / swiped away on Infinix, Realme, POCO, and other Android devices.
 *
 * Zero external npm dependencies (uses Node.js 20+ built-in `crypto`, `fs`, `fetch`).
 * Zero secrets or raw FCM tokens logged.
 */

const crypto = require("node:crypto");
const fs = require("node:fs");

const DEFAULT_PROJECT_ID = process.env.FIREBASE_PROJECT_ID || "dating-buddy-b3581";
const DRY_RUN = String(process.env.DRY_RUN || "false").toLowerCase() === "true";
const FCM_SCOPE = "https://www.googleapis.com/auth/firebase.messaging";
const DATASTORE_SCOPE = "https://www.googleapis.com/auth/datastore";
const CALL_MAX_AGE_MS = 65_000;
const MAX_UNREAD_SCAN_LIMIT = 200;

function resolveChannelId(type) {
  switch (String(type || "").trim().toLowerCase()) {
    case "call":
    case "voice_call":
    case "video_call":
    case "call_cancel":
      return "bondly_calls_v2_channel";
    case "missed_call":
      return "bondly_missed_calls_channel";
    case "match":
    case "match_request":
    case "match_accepted":
    case "match_rejected":
      return "bondly_matches_channel";
    case "chat":
    case "message":
      return "bondly_messages_channel";
    case "admin_announcement":
      return "bondly_announcements_channel";
    case "system":
    case "safety":
    case "welcome":
    default:
      return "bondly_general_channel";
  }
}

function isCallNotificationType(type) {
  return ["call", "voice_call", "video_call"].includes(String(type || "").trim().toLowerCase());
}

function isAccountActive(accountStatus) {
  if (accountStatus === null || accountStatus === undefined) return true;
  const norm = String(accountStatus).trim().toLowerCase();
  return norm === "" || norm === "active";
}

function mergeUniqueFcmTokens(...lists) {
  const out = [];
  const seen = new Set();
  for (const list of lists) {
    if (!Array.isArray(list)) continue;
    for (const raw of list) {
      if (typeof raw !== "string") continue;
      const clean = raw.trim();
      if (clean.length > 0 && !seen.has(clean)) {
        seen.add(clean);
        out.push(clean);
      }
    }
  }
  return out;
}

function computeTokenFingerprint(token) {
  const clean = typeof token === "string" ? token.trim() : "";
  if (!clean) return "";
  return crypto.createHash("sha256").update(clean, "utf8").digest("hex").slice(0, 12);
}

function buildTokenSourceMap(primaryTokens, privateTokens) {
  const primarySet = new Set(mergeUniqueFcmTokens(primaryTokens));
  const privateSet = new Set(mergeUniqueFcmTokens(privateTokens));
  const all = mergeUniqueFcmTokens(primaryTokens, privateTokens);
  const sourceMap = new Map();
  for (const token of all) {
    const inPrimary = primarySet.has(token);
    const inPrivate = privateSet.has(token);
    sourceMap.set(token, inPrimary && inPrivate ? "both" : (inPrimary ? "primary" : "private"));
  }
  return sourceMap;
}

function resolveTokenFieldLabel(tokenSource) {
  switch (tokenSource) {
    case "primary":
      return "users/{uid}.fcmTokens";
    case "private":
      return "users/{uid}/private/account.fcmTokens";
    case "both":
      return "users/{uid}.fcmTokens + private/account.fcmTokens";
    default:
      return "unknown";
  }
}

/**
 * Builds privacy-safe token fingerprint diagnostics directly from registered Firestore tokens,
 * independent of notification eligibility, send attempts, or acceptedDiagnostics.
 * Never returns raw tokens or raw UIDs.
 */
function buildRegisteredTokenDiagnostics({
  userRef,
  tokens = [],
  sourceMap = new Map(),
  getTokenRef = null,
}) {
  if (!Array.isArray(tokens) || tokens.length === 0) return [];
  const cleanUserRef = String(userRef || "user#?").trim() || "user#?";
  const entries = [];
  for (const rawToken of tokens) {
    const tokenFingerprint = computeTokenFingerprint(rawToken);
    if (!tokenFingerprint) continue;
    const tokenSource = (sourceMap && typeof sourceMap.get === "function" ? sourceMap.get(rawToken) : null) || "unknown";
    const tokenRef = typeof getTokenRef === "function"
      ? getTokenRef(cleanUserRef, rawToken)
      : `tok#${entries.length + 1}`;
    entries.push({
      userRef: cleanUserRef,
      tokenRef,
      tokenFingerprint,
      tokenPresent: true,
      tokenSource,
      tokenField: resolveTokenFieldLabel(tokenSource),
    });
  }
  return entries;
}

function countRepeatedNotificationKeys(notifDocs) {
  if (!Array.isArray(notifDocs) || notifDocs.length === 0) {
    return { uniqueKeys: 0, repeatedPairs: 0 };
  }
  const seen = new Set();
  let repeatedPairs = 0;
  for (const doc of notifDocs) {
    const normType = String(doc?.data?.type || "system").trim().toLowerCase();
    const targetId = String(doc?.data?.callId || doc?.data?.targetId || "").trim();
    const key = `${normType}::${targetId}`;
    if (seen.has(key)) {
      repeatedPairs++;
    } else {
      seen.add(key);
    }
  }
  return { uniqueKeys: seen.size, repeatedPairs };
}

function fromFirestoreValue(val) {
  if (!val || typeof val !== "object") return undefined;
  if ("nullValue" in val) return null;
  if ("booleanValue" in val) return Boolean(val.booleanValue);
  if ("integerValue" in val) return Number(val.integerValue);
  if ("doubleValue" in val) return Number(val.doubleValue);
  if ("stringValue" in val) return String(val.stringValue);
  if ("timestampValue" in val) return new Date(val.timestampValue).getTime();
  if ("arrayValue" in val) {
    return (val.arrayValue.values || []).map(fromFirestoreValue);
  }
  if ("mapValue" in val) {
    const out = {};
    const fields = val.mapValue.fields || {};
    for (const [k, v] of Object.entries(fields)) {
      out[k] = fromFirestoreValue(v);
    }
    return out;
  }
  return undefined;
}

function parseFirestoreDoc(doc) {
  if (!doc || !doc.name) return null;
  const parts = doc.name.split("/");
  const data = {};
  for (const [k, v] of Object.entries(doc.fields || {})) {
    data[k] = fromFirestoreValue(v);
  }
  return {
    id: parts[parts.length - 1],
    name: doc.name,
    data,
  };
}

function toFirestoreValue(val) {
  if (val === null || val === undefined) return { nullValue: null };
  if (typeof val === "boolean") return { booleanValue: val };
  if (typeof val === "number" && Number.isInteger(val)) return { integerValue: String(val) };
  if (typeof val === "number") return { doubleValue: val };
  if (Array.isArray(val)) {
    return { arrayValue: { values: val.map(toFirestoreValue) } };
  }
  return { stringValue: String(val) };
}

function isCallNotificationFresh(createdAtMs, nowMs = Date.now(), maxAgeMs = CALL_MAX_AGE_MS) {
  if (typeof createdAtMs !== "number" || !Number.isFinite(createdAtMs) || createdAtMs <= 0) {
    return false;
  }
  const ageMs = nowMs - createdAtMs;
  return ageMs <= maxAgeMs;
}

function shouldDispatchCallDoc(callDoc, nowMs = Date.now(), alreadyDispatchedCallIds = new Set()) {
  if (!callDoc || !callDoc.data) return false;
  if (alreadyDispatchedCallIds.has(callDoc.id)) return false;
  const d = callDoc.data;
  if (String(d.status || "").trim().toLowerCase() !== "ringing") return false;
  if (d.callPushDispatched === true) return false;
  if (!isCallNotificationFresh(d.createdAt, nowMs)) return false;
  const receiverUid = String(d.receiverUid || "").trim();
  const callerUid = String(d.callerUid || "").trim();
  if (!receiverUid || receiverUid === callerUid) return false;
  return true;
}

/**
 * Evaluates all existing notification eligibility rules and returns both the boolean decision
 * and a safe, PII-free reason code explaining why a notification was excluded.
 */
function evaluateNotificationEligibility(recipientUid, notifDoc, nowMs = Date.now(), callContext = null) {
  if (!notifDoc || !notifDoc.data) return { eligible: false, reason: "missing_doc_or_data" };
  const d = notifDoc.data;
  if (d.pushDispatched === true) return { eligible: false, reason: "already_push_dispatched" };
  if (d.delivered === true) return { eligible: false, reason: "already_delivered" };
  if (d.read === true) return { eligible: false, reason: "already_read" };
  if (d.neverExpires !== true && typeof d.expiresAt === "number" && d.expiresAt <= nowMs) {
    return { eligible: false, reason: "expired" };
  }
  const normType = String(d.type || "system").trim().toLowerCase();
  if (d.senderId && String(d.senderId).trim() === recipientUid) {
    return { eligible: false, reason: "self_sender" };
  }
  if (normType === "match_request" && String(d.targetId || "").trim() === recipientUid) {
    return { eligible: false, reason: "self_match_request" };
  }
  if (isCallNotificationType(normType)) {
    const callId = String(d.callId || d.targetId || "").trim();
    if (!callId) return { eligible: false, reason: "call_missing_id" };
    const notifCreatedAt = typeof d.createdAt === "number" ? d.createdAt : undefined;
    if (notifCreatedAt !== undefined && !isCallNotificationFresh(notifCreatedAt, nowMs)) {
      return { eligible: false, reason: "call_notif_expired_or_missing_ts" };
    }
    if (callContext) {
      if (callContext.alreadyDispatchedCallIds && callContext.alreadyDispatchedCallIds.has(callId)) {
        return { eligible: false, reason: "call_already_dispatched_in_run" };
      }
      const callDoc = callContext.callDoc;
      if (!callDoc || !callDoc.data) return { eligible: false, reason: "call_doc_missing" };
      if (String(callDoc.data.status || "").trim().toLowerCase() !== "ringing") {
        return { eligible: false, reason: "call_not_ringing" };
      }
      if (callDoc.data.callPushDispatched === true) {
        return { eligible: false, reason: "call_already_push_dispatched" };
      }
      if (!isCallNotificationFresh(callDoc.data.createdAt, nowMs)) {
        return { eligible: false, reason: "call_doc_expired_or_missing_ts" };
      }
    } else if (!isCallNotificationFresh(notifCreatedAt, nowMs)) {
      return { eligible: false, reason: "call_notif_expired_or_missing_ts" };
    }
  }
  return { eligible: true, reason: "eligible" };
}

function shouldDispatchNotificationDoc(recipientUid, notifDoc, nowMs = Date.now(), callContext = null) {
  return evaluateNotificationEligibility(recipientUid, notifDoc, nowMs, callContext).eligible;
}

function buildFcmV1Message(token, recipientUid, payload = {}, nowMs = Date.now()) {
  const cleanType = String(payload.type || "system").trim().toLowerCase();
  const title = String(payload.title || (isCallNotificationType(cleanType) ? "Incoming Call" : "Mini Match")).slice(0, 160);
  const body = String(payload.body || payload.message || "").slice(0, 500);
  const notificationId = String(payload.notificationId || "");
  const targetId = String(payload.targetId || payload.callId || "");
  const senderName = String(payload.senderName || payload.callerName || "").slice(0, 100);
  const senderId = String(payload.senderId || payload.callerUid || "");

  // Keep call_cancel strictly data-only so it silently cancels ringing notifications.
  if (cleanType === "call_cancel") {
    return {
      message: {
        token,
        data: {
          type: cleanType,
          title,
          body: body || "Call ended",
          targetId,
          callId: String(payload.callId || targetId),
          callerUid: String(payload.callerUid || senderId),
          callerName: senderName || "Caller",
          callType: String(payload.callType || "voice"),
          senderName: senderName || "Caller",
          senderId,
          recipientUid: String(recipientUid),
          notificationId,
          createdAtMs: String(payload.createdAtMs || nowMs),
        },
        android: {
          priority: "HIGH",
          ttl: "45s",
        },
      },
    };
  }

  // For incoming voice/video calls, include BOTH notification + data + HIGH priority
  // with channel_id bondly_calls_v2_channel so Google Play Services displays and rings
  // even when Infinix XOS, Realme UI, or POCO HyperOS/MIUI killed the app process on swipe.
  if (isCallNotificationType(cleanType)) {
    const callId = String(payload.callId || targetId);
    const callTag = notificationId || (callId ? `call_${callId}` : "");
    const callAndroidNotification = {
      channel_id: resolveChannelId(cleanType),
      sound: "default",
      visibility: "PUBLIC",
      notification_priority: "PRIORITY_MAX",
      default_vibrate_timings: true,
    };
    if (callTag) {
      callAndroidNotification.tag = callTag.slice(0, 128);
    }
    return {
      message: {
        token,
        notification: {
          title,
          body: body || "Incoming call on Mini Match",
        },
        data: {
          type: cleanType,
          title,
          body: body || "Incoming call on Mini Match",
          targetId,
          callId,
          callerUid: String(payload.callerUid || senderId),
          callerName: senderName || "Caller",
          callerPhotoUrl: String(payload.callerPhotoUrl || "").slice(0, 1000),
          callType: String(payload.callType || (cleanType === "video_call" ? "video" : "voice")),
          senderName: senderName || "Caller",
          senderId,
          recipientUid: String(recipientUid),
          notificationId,
          createdAtMs: String(payload.createdAtMs || nowMs),
        },
        android: {
          priority: "HIGH",
          ttl: "45s",
          notification: callAndroidNotification,
        },
      },
    };
  }

  const highPriorityTypes = new Set([
    "match_request",
    "match_accepted",
    "match_rejected",
    "missed_call",
    "admin_announcement",
    "chat",
    "message",
    "safety",
  ]);
  const channelId = resolveChannelId(cleanType);
  const androidNotification = {
    channel_id: channelId,
    sound: "default",
    visibility: "PUBLIC",
    notification_priority: highPriorityTypes.has(cleanType) ? "PRIORITY_HIGH" : "PRIORITY_DEFAULT",
    default_vibrate_timings: true,
    default_light_settings: true,
  };
  if (notificationId) {
    androidNotification.tag = notificationId.slice(0, 128);
  }

  return {
    message: {
      token,
      notification: {
        title,
        body: body || "You have a new notification.",
      },
      data: {
        type: cleanType,
        title,
        body: body || "You have a new notification.",
        targetId,
        notificationId,
        senderName,
        senderId,
        recipientUid: String(recipientUid),
      },
      android: {
        priority: "HIGH",
        ttl: "86400s",
        notification: androidNotification,
      },
    },
  };
}

function isUnregisteredFcmError(statusCode, errorBody = {}) {
  const details = Array.isArray(errorBody?.error?.details) ? errorBody.error.details : [];
  // Remove only tokens explicitly rejected by FCM as UNREGISTERED; never prune valid tokens
  // on generic 404s, payload INVALID_ARGUMENT errors, sender mismatch, quota, or transient errors.
  return details.some((d) => d && d.errorCode === "UNREGISTERED");
}

function resolveFcmErrorCode(statusCode, errorBody = {}) {
  if (isUnregisteredFcmError(statusCode, errorBody)) return "UNREGISTERED";
  const details = Array.isArray(errorBody?.error?.details) ? errorBody.error.details : [];
  const detailCode = details.find((d) => d && d.errorCode)?.errorCode;
  return String(detailCode || errorBody?.error?.status || `HTTP_${statusCode}`);
}

function filterActiveTokens(tokens, staleSet) {
  if (!Array.isArray(tokens) || tokens.length === 0) return [];
  if (!staleSet || staleSet.size === 0) return [...tokens];
  return tokens.filter((t) => !staleSet.has(t));
}

function shouldKeepPushClaimedAfterAttempt(docSuccess, hadTransientFailure) {
  if (docSuccess > 0) return true;
  // Reset pushDispatched so transient FCM/network failures are retried on the next run.
  return !hadTransientFailure;
}

function base64UrlEncode(input) {
  return Buffer.from(input)
    .toString("base64")
    .replace(/\+/g, "-")
    .replace(/\//g, "_")
    .replace(/=+$/g, "");
}

async function getAccessToken(serviceAccount) {
  const nowSec = Math.floor(Date.now() / 1000);
  const header = base64UrlEncode(JSON.stringify({ alg: "RS256", typ: "JWT" }));
  const claim = base64UrlEncode(
    JSON.stringify({
      iss: serviceAccount.client_email,
      scope: `${DATASTORE_SCOPE} ${FCM_SCOPE}`,
      aud: "https://oauth2.googleapis.com/token",
      iat: nowSec,
      exp: nowSec + 3600,
    })
  );
  const signingInput = `${header}.${claim}`;
  const signer = crypto.createSign("RSA-SHA256");
  signer.update(signingInput);
  signer.end();
  const signature = base64UrlEncode(signer.sign(serviceAccount.private_key));
  const assertion = `${signingInput}.${signature}`;

  const res = await fetch("https://oauth2.googleapis.com/token", {
    method: "POST",
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({
      grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer",
      assertion,
    }),
  });
  if (!res.ok) {
    throw new Error(`OAuth token exchange failed with HTTP ${res.status}`);
  }
  const data = await res.json();
  if (!data.access_token) {
    throw new Error("OAuth token exchange returned empty access_token");
  }
  return data.access_token;
}

async function firestoreRequest(accessToken, url, options = {}) {
  const res = await fetch(url, {
    ...options,
    headers: {
      Authorization: `Bearer ${accessToken}`,
      "Content-Type": "application/json",
      ...(options.headers || {}),
    },
  });
  if (!res.ok) {
    const errText = await res.text().catch(() => "");
    throw new Error(`Firestore HTTP ${res.status}: ${errText.slice(0, 200)}`);
  }
  return res.json();
}

async function patchDocFields(accessToken, docName, fieldsMap) {
  const mask = Object.keys(fieldsMap)
    .map((k) => `updateMask.fieldPaths=${encodeURIComponent(k)}`)
    .join("&");
  const fields = {};
  for (const [k, v] of Object.entries(fieldsMap)) {
    fields[k] = toFirestoreValue(v);
  }
  const url = `https://firestore.googleapis.com/v1/${docName}?${mask}`;
  return firestoreRequest(accessToken, url, {
    method: "PATCH",
    body: JSON.stringify({ fields }),
  });
}

async function removeTokensAtomically(accessToken, projectId, docName, staleTokens) {
  if (!staleTokens || staleTokens.length === 0) return false;
  const commitUrl = `https://firestore.googleapis.com/v1/projects/${projectId}/databases/(default)/documents:commit`;
  await firestoreRequest(accessToken, commitUrl, {
    method: "POST",
    body: JSON.stringify({
      writes: [
        {
          transform: {
            document: docName,
            fieldTransforms: [
              {
                fieldPath: "fcmTokens",
                removeAllFromArray: {
                  values: staleTokens.map((t) => ({ stringValue: t })),
                },
              },
            ],
          },
          currentDocument: { exists: true },
        },
      ],
    }),
  });
  return true;
}

async function listActiveUsers(accessToken, projectId) {
  const users = [];
  let pageToken = "";
  const baseUrl = `https://firestore.googleapis.com/v1/projects/${projectId}/databases/(default)/documents/users`;
  do {
    const qs = pageToken ? `?pageSize=100&pageToken=${encodeURIComponent(pageToken)}` : "?pageSize=100";
    const data = await firestoreRequest(accessToken, `${baseUrl}${qs}`, { method: "GET" });
    for (const rawDoc of data.documents || []) {
      const parsed = parseFirestoreDoc(rawDoc);
      if (!parsed) continue;
      if (!isAccountActive(parsed.data.accountStatus)) continue;
      users.push(parsed);
    }
    pageToken = data.nextPageToken || "";
  } while (pageToken && users.length < 2000);
  return users;
}

async function fetchUserTokensWithSourcesByUid(accessToken, projectId, uid) {
  const baseUserUrl = `https://firestore.googleapis.com/v1/projects/${projectId}/databases/(default)/documents/users/${encodeURIComponent(uid)}`;
  let primaryTokens = [];
  let privateTokens = [];
  try {
    const rawUser = await firestoreRequest(accessToken, baseUserUrl, { method: "GET" });
    const parsedUser = parseFirestoreDoc(rawUser);
    if (parsedUser && isAccountActive(parsedUser.data.accountStatus)) {
      primaryTokens = parsedUser.data.fcmTokens || [];
    }
  } catch (_) {}
  try {
    const rawPriv = await firestoreRequest(accessToken, `${baseUserUrl}/private/account`, { method: "GET" });
    const parsedPriv = parseFirestoreDoc(rawPriv);
    if (parsedPriv) {
      privateTokens = parsedPriv.data.fcmTokens || [];
    }
  } catch (_) {}
  const cleanPrimary = mergeUniqueFcmTokens(primaryTokens);
  const cleanPrivate = mergeUniqueFcmTokens(privateTokens);
  return {
    tokens: mergeUniqueFcmTokens(cleanPrimary, cleanPrivate),
    primaryCount: cleanPrimary.length,
    privateCount: cleanPrivate.length,
    sourceMap: buildTokenSourceMap(cleanPrimary, cleanPrivate),
  };
}

async function fetchUserTokensByUid(accessToken, projectId, uid) {
  const info = await fetchUserTokensWithSourcesByUid(accessToken, projectId, uid);
  return info.tokens;
}

// Always merge BOTH primary users/{uid}.fcmTokens AND users/{uid}/private/account.fcmTokens
// so a stale token in the primary doc can never hide a fresher valid token in private/account.
async function getUserTokensWithSources(accessToken, projectId, userDoc) {
  const primaryTokens = userDoc.data.fcmTokens || [];
  let privateTokens = [];
  try {
    const privUrl = `https://firestore.googleapis.com/v1/projects/${projectId}/databases/(default)/documents/users/${encodeURIComponent(userDoc.id)}/private/account`;
    const rawPriv = await firestoreRequest(accessToken, privUrl, { method: "GET" });
    const parsedPriv = parseFirestoreDoc(rawPriv);
    if (parsedPriv) {
      privateTokens = parsedPriv.data.fcmTokens || [];
    }
  } catch (_) {
    // Missing private doc is expected for older accounts
  }
  const cleanPrimary = mergeUniqueFcmTokens(primaryTokens);
  const cleanPrivate = mergeUniqueFcmTokens(privateTokens);
  return {
    tokens: mergeUniqueFcmTokens(cleanPrimary, cleanPrivate),
    primaryCount: cleanPrimary.length,
    privateCount: cleanPrivate.length,
    sourceMap: buildTokenSourceMap(cleanPrimary, cleanPrivate),
  };
}

async function getUserTokens(accessToken, projectId, userDoc) {
  const info = await getUserTokensWithSources(accessToken, projectId, userDoc);
  return info.tokens;
}

async function queryUnreadNotifications(accessToken, projectId, uid) {
  const url = `https://firestore.googleapis.com/v1/projects/${projectId}/databases/(default)/documents/users/${encodeURIComponent(uid)}:runQuery`;
  try {
    // Order by createdAt DESC (automatic single-field index; no composite index required)
    // so new unread notifications are never buried behind 50 older unread documents.
    const rows = await firestoreRequest(accessToken, url, {
      method: "POST",
      body: JSON.stringify({
        structuredQuery: {
          from: [{ collectionId: "notifications" }],
          orderBy: [{ field: { fieldPath: "createdAt" }, direction: "DESCENDING" }],
          limit: MAX_UNREAD_SCAN_LIMIT,
        },
      }),
    });
    const docs = rows.map((r) => parseFirestoreDoc(r.document)).filter(Boolean);
    return docs.filter((doc) => doc.data.read !== true);
  } catch (_) {
    // Fallback for legacy documents missing createdAt
    const rows = await firestoreRequest(accessToken, url, {
      method: "POST",
      body: JSON.stringify({
        structuredQuery: {
          from: [{ collectionId: "notifications" }],
          where: {
            fieldFilter: {
              field: { fieldPath: "read" },
              op: "EQUAL",
              value: { booleanValue: false },
            },
          },
          limit: 50,
        },
      }),
    });
    return rows.map((r) => parseFirestoreDoc(r.document)).filter(Boolean);
  }
}

async function fetchCallDocById(accessToken, projectId, callId) {
  const cleanId = String(callId || "").trim();
  if (!cleanId) return null;
  const url = `https://firestore.googleapis.com/v1/projects/${projectId}/databases/(default)/documents/calls/${encodeURIComponent(cleanId)}`;
  try {
    const rawDoc = await firestoreRequest(accessToken, url, { method: "GET" });
    return parseFirestoreDoc(rawDoc);
  } catch (_) {
    return null;
  }
}

async function queryRingingCalls(accessToken, projectId) {
  const url = `https://firestore.googleapis.com/v1/projects/${projectId}/databases/(default)/documents:runQuery`;
  const rows = await firestoreRequest(accessToken, url, {
    method: "POST",
    body: JSON.stringify({
      structuredQuery: {
        from: [{ collectionId: "calls" }],
        where: {
          fieldFilter: {
            field: { fieldPath: "status" },
            op: "EQUAL",
            value: { stringValue: "ringing" },
          },
        },
        limit: 50,
      },
    }),
  });
  return rows.map((r) => parseFirestoreDoc(r.document)).filter(Boolean);
}

async function pruneStaleTokens(accessToken, projectId, uid, staleTokens) {
  if (!staleTokens || staleTokens.length === 0) {
    return {
      primaryPruned: false,
      privatePruned: false,
      primaryStatus: "skipped",
      privateStatus: "skipped",
      prunedAny: false,
      partiallyPruned: false,
    };
  }
  const userName = `projects/${projectId}/databases/(default)/documents/users/${encodeURIComponent(uid)}`;
  const privName = `${userName}/private/account`;
  const attempt = async (docName) => {
    try {
      const ok = await removeTokensAtomically(accessToken, projectId, docName, staleTokens);
      return { ok, status: ok ? "pruned" : "skipped" };
    } catch (err) {
      const msg = String(err?.message || "");
      const isMissing = msg.includes("HTTP 404") || msg.includes("NOT_FOUND") || msg.includes("FAILED_PRECONDITION");
      return { ok: false, status: isMissing ? "missing" : "error" };
    }
  };
  const primary = await attempt(userName);
  const priv = await attempt(privName);
  const partiallyPruned =
    (primary.ok && priv.status === "error") || (priv.ok && primary.status === "error");
  return {
    primaryPruned: primary.ok,
    privatePruned: priv.ok,
    primaryStatus: primary.status,
    privateStatus: priv.status,
    prunedAny: primary.ok || priv.ok,
    partiallyPruned,
  };
}

function extractFcmMessageId(responseJson) {
  const name = responseJson && typeof responseJson.name === "string" ? responseJson.name.trim() : "";
  return name.length > 0 ? name : "";
}

function classifyDispatchStatus({
  activeUsersScanned = 0,
  usersWithTokens = 0,
  pendingAttempts = 0,
  totalAccepted = 0,
  totalFailed = 0,
}) {
  if (totalAccepted > 0) return "accepted_by_fcm";
  if (pendingAttempts > 0 && totalFailed > 0) return "dispatch_failed";
  if (activeUsersScanned > 0 && usersWithTokens === 0) return "no_registered_tokens";
  return "idle_no_pending_notifications";
}

async function sendFcmV1(accessToken, projectId, body, validateOnly = false) {
  const url = `https://fcm.googleapis.com/v1/projects/${projectId}/messages:send`;
  const payload = validateOnly ? { ...body, validate_only: true } : body;
  try {
    const res = await fetch(url, {
      method: "POST",
      headers: {
        Authorization: `Bearer ${accessToken}`,
        "Content-Type": "application/json",
      },
      body: JSON.stringify(payload),
    });
    if (res.ok) {
      const okJson = await res.json().catch(() => ({}));
      return {
        ok: true,
        status: res.status,
        messageId: extractFcmMessageId(okJson),
        unregistered: false,
        transient: false,
      };
    }
    const errJson = await res.json().catch(() => ({}));
    const unregistered = isUnregisteredFcmError(res.status, errJson);
    const transient = !unregistered && (res.status === 429 || res.status >= 500);
    return {
      ok: false,
      status: res.status,
      messageId: "",
      unregistered,
      transient,
      errorCode: resolveFcmErrorCode(res.status, errJson),
    };
  } catch (_) {
    return { ok: false, status: 0, messageId: "", unregistered: false, transient: true, errorCode: "NETWORK_ERROR" };
  }
}

async function runOnce() {
  const saPath = process.env.GOOGLE_APPLICATION_CREDENTIALS;
  if (!saPath || !fs.existsSync(saPath)) {
    throw new Error("Missing GOOGLE_APPLICATION_CREDENTIALS pointing to a service account JSON file.");
  }
  const sa = JSON.parse(fs.readFileSync(saPath, "utf8"));
  if (sa.project_id !== DEFAULT_PROJECT_ID) {
    throw new Error(`Service account project_id '${sa.project_id}' does not match expected '${DEFAULT_PROJECT_ID}'.`);
  }

  const accessToken = await getAccessToken(sa);
  const nowMs = Date.now();
  const users = await listActiveUsers(accessToken, DEFAULT_PROJECT_ID);
  const userTokensMap = new Map();
  const callDocCache = new Map();
  const dispatchedCallIds = new Set();

  const getCachedCallDoc = async (callId) => {
    const cleanId = String(callId || "").trim();
    if (!cleanId) return null;
    if (callDocCache.has(cleanId)) return callDocCache.get(cleanId);
    const fetched = await fetchCallDocById(accessToken, DEFAULT_PROJECT_ID, cleanId);
    callDocCache.set(cleanId, fetched);
    return fetched;
  };

  let notifAccepted = 0;
  let notifFailed = 0;
  let notifRetriedLater = 0;
  let callsAccepted = 0;
  let callsFailed = 0;
  let staleCallsSkipped = 0;
  let tokensPruned = 0;
  const acceptedSampleMessageIds = [];
  const errorBreakdown = {};
  const userRefMap = new Map();
  const userSourceMaps = new Map();
  const tokenRefMap = new Map();
  const userDiagnostics = [];
  const registeredTokenDiagnostics = [];
  const eligibilityExclusionBreakdown = {};
  const acceptedDiagnostics = [];
  const failureDiagnostics = [];
  const pruneDiagnostics = {
    batchesAttempted: 0,
    primaryPrunedBatches: 0,
    privatePrunedBatches: 0,
    partialPruneBatches: 0,
    failedPruneBatches: 0,
  };
  const recordExclusionReason = (userMap, reason) => {
    const key = String(reason || "unknown");
    eligibilityExclusionBreakdown[key] = (eligibilityExclusionBreakdown[key] || 0) + 1;
    if (userMap) {
      userMap[key] = (userMap[key] || 0) + 1;
    }
  };

  const getUserRef = (uid) => {
    if (!userRefMap.has(uid)) userRefMap.set(uid, `user#${userRefMap.size + 1}`);
    return userRefMap.get(uid);
  };
  const getTokenRef = (userRef, token) => {
    const key = `${userRef}::${token}`;
    if (!tokenRefMap.has(key)) {
      let idx = 1;
      for (const existingKey of tokenRefMap.keys()) {
        if (existingKey.startsWith(`${userRef}::`)) idx++;
      }
      tokenRefMap.set(key, `tok#${idx}`);
    }
    return tokenRefMap.get(key);
  };
  const recordPruneResult = (pruneResult) => {
    pruneDiagnostics.batchesAttempted++;
    if (pruneResult.primaryPruned) pruneDiagnostics.primaryPrunedBatches++;
    if (pruneResult.privatePruned) pruneDiagnostics.privatePrunedBatches++;
    if (pruneResult.partiallyPruned) pruneDiagnostics.partialPruneBatches++;
    if (!pruneResult.prunedAny) pruneDiagnostics.failedPruneBatches++;
  };
  const recordAcceptedDiagnostic = (entry) => {
    if (acceptedDiagnostics.length < 25) {
      acceptedDiagnostics.push(entry);
    }
  };
  const recordFailureDiagnostic = (entry) => {
    if (failureDiagnostics.length < 25) {
      failureDiagnostics.push(entry);
    }
  };

  const recordErrorCode = (code) => {
    const key = String(code || "UNKNOWN");
    errorBreakdown[key] = (errorBreakdown[key] || 0) + 1;
  };

  for (const userDoc of users) {
    const tokenInfo = await getUserTokensWithSources(accessToken, DEFAULT_PROJECT_ID, userDoc);
    const tokens = tokenInfo.tokens;
    if (tokens.length === 0) continue;
    const userRef = getUserRef(userDoc.id);
    userTokensMap.set(userDoc.id, tokens);
    userSourceMaps.set(userDoc.id, tokenInfo.sourceMap);

    // Record registered token fingerprints independently of unread notifications or FCM sends.
    const userRegisteredTokens = buildRegisteredTokenDiagnostics({
      userRef,
      tokens,
      sourceMap: tokenInfo.sourceMap,
      getTokenRef,
    });
    for (const entry of userRegisteredTokens) {
      if (registeredTokenDiagnostics.length < 100) {
        registeredTokenDiagnostics.push(entry);
      }
    }

    const unread = await queryUnreadNotifications(accessToken, DEFAULT_PROJECT_ID, userDoc.id);
    const staleSet = new Set();
    const eligibleNotifs = [];
    const userExclusionReasons = {};
    let userAccepted = 0;
    let userFailed = 0;
    let userPrimaryStatus = "skipped";
    let userPrivateStatus = "skipped";

    for (const notifDoc of unread) {
      const normType = String(notifDoc?.data?.type || "system").trim().toLowerCase();
      const isCallNotif = isCallNotificationType(normType);
      const callId = isCallNotif ? String(notifDoc.data.callId || notifDoc.data.targetId || "").trim() : "";
      let matchedCallDoc = null;
      if (isCallNotif && callId) {
        if (notifDoc.data.pushDispatched === true || notifDoc.data.delivered === true || notifDoc.data.read === true) {
          const skipReason = notifDoc.data.pushDispatched === true
            ? "already_push_dispatched"
            : (notifDoc.data.delivered === true ? "already_delivered" : "already_read");
          recordExclusionReason(userExclusionReasons, skipReason);
          continue;
        }
        matchedCallDoc = await getCachedCallDoc(callId);
      }

      const callContext = isCallNotif
        ? { callDoc: matchedCallDoc, alreadyDispatchedCallIds: dispatchedCallIds }
        : null;
      const eligibility = evaluateNotificationEligibility(userDoc.id, notifDoc, nowMs, callContext);
      if (!eligibility.eligible) {
        recordExclusionReason(userExclusionReasons, eligibility.reason);
        if (isCallNotif && notifDoc.data.pushDispatched !== true && notifDoc.data.delivered !== true && notifDoc.data.read !== true) {
          staleCallsSkipped++;
          if (!DRY_RUN) {
            await patchDocFields(accessToken, notifDoc.name, { pushDispatched: true }).catch(() => {});
          }
        }
        continue;
      }

      eligibleNotifs.push(notifDoc);
      if (isCallNotif && callId) {
        dispatchedCallIds.add(callId);
      }

      if (!DRY_RUN) {
        await patchDocFields(accessToken, notifDoc.name, { pushDispatched: true });
        if (isCallNotif && matchedCallDoc) {
          await patchDocFields(accessToken, matchedCallDoc.name, { callPushDispatched: true });
          matchedCallDoc.data.callPushDispatched = true;
        }
      }
      let docSuccess = 0;
      let hadTransientFailure = false;
      const activeTokens = filterActiveTokens(tokens, staleSet);
      for (const token of activeTokens) {
        const msg = buildFcmV1Message(
          token,
          userDoc.id,
          {
            ...notifDoc.data,
            notificationId: notifDoc.id,
            createdAtMs: (matchedCallDoc && typeof matchedCallDoc.data.createdAt === "number")
              ? matchedCallDoc.data.createdAt
              : (typeof notifDoc.data.createdAt === "number" ? notifDoc.data.createdAt : nowMs),
          },
          nowMs
        );
        const res = await sendFcmV1(accessToken, DEFAULT_PROJECT_ID, msg, DRY_RUN);
        if (res.ok) {
          docSuccess++;
          userAccepted++;
          if (isCallNotif) callsAccepted++;
          else notifAccepted++;
          recordAcceptedDiagnostic({
            userRef,
            tokenRef: getTokenRef(userRef, token),
            tokenFingerprint: computeTokenFingerprint(token),
            tokenSource: tokenInfo.sourceMap.get(token) || "unknown",
            path: "notification",
            notifType: normType,
            httpStatus: res.status,
          });
          if (res.messageId && acceptedSampleMessageIds.length < 5) {
            acceptedSampleMessageIds.push(res.messageId);
          }
        } else {
          userFailed++;
          if (isCallNotif) callsFailed++;
          else notifFailed++;
          recordErrorCode(res.errorCode);
          recordFailureDiagnostic({
            userRef,
            tokenRef: getTokenRef(userRef, token),
            tokenFingerprint: computeTokenFingerprint(token),
            tokenSource: tokenInfo.sourceMap.get(token) || "unknown",
            path: "notification",
            notifType: normType,
            httpStatus: res.status,
            errorCode: res.errorCode,
            unregistered: res.unregistered,
            transient: res.transient,
          });
          if (res.unregistered) staleSet.add(token);
          if (res.transient) hadTransientFailure = true;
        }
      }
      if (!DRY_RUN) {
        const keepClaimed = shouldKeepPushClaimedAfterAttempt(docSuccess, hadTransientFailure);
        if (!keepClaimed) notifRetriedLater++;
        await patchDocFields(accessToken, notifDoc.name, {
          deliveryStatus: docSuccess > 0 ? "queued" : "saved",
          pushDispatched: keepClaimed,
        }).catch(() => {});
        if (isCallNotif && matchedCallDoc && !keepClaimed) {
          await patchDocFields(accessToken, matchedCallDoc.name, { callPushDispatched: false }).catch(() => {});
          matchedCallDoc.data.callPushDispatched = false;
        }
      }
    }

    if (staleSet.size > 0) {
      userTokensMap.set(userDoc.id, filterActiveTokens(tokens, staleSet));
      if (!DRY_RUN) {
        const pruneResult = await pruneStaleTokens(accessToken, DEFAULT_PROJECT_ID, userDoc.id, [...staleSet]);
        userPrimaryStatus = pruneResult.primaryStatus;
        userPrivateStatus = pruneResult.privateStatus;
        recordPruneResult(pruneResult);
        if (pruneResult.prunedAny) {
          tokensPruned += staleSet.size;
        }
      }
    }

    const dupStats = countRepeatedNotificationKeys(eligibleNotifs);
    userDiagnostics.push({
      userRef,
      primaryTokenCount: tokenInfo.primaryCount,
      privateTokenCount: tokenInfo.privateCount,
      mergedTokenCount: tokens.length,
      unreadScanned: unread.length,
      unreadEligible: eligibleNotifs.length,
      exclusionReasons: userExclusionReasons,
      uniqueTypeTargetKeys: dupStats.uniqueKeys,
      repeatedTypeTargetPairs: dupStats.repeatedPairs,
      accepted: userAccepted,
      failed: userFailed,
      staleTokensDetected: staleSet.size,
      primaryPruneStatus: userPrimaryStatus,
      privatePruneStatus: userPrivateStatus,
    });
  }

  // Dispatch any fresh ringing calls not yet claimed through either path
  const ringingCalls = await queryRingingCalls(accessToken, DEFAULT_PROJECT_ID);
  for (const callDoc of ringingCalls) {
    callDocCache.set(callDoc.id, callDoc);
    if (!shouldDispatchCallDoc(callDoc, nowMs, dispatchedCallIds)) continue;
    const d = callDoc.data || {};
    const createdAtMs = d.createdAt;
    const receiverUid = String(d.receiverUid || "").trim();
    let tokens;
    let sourceMap = userSourceMaps.get(receiverUid);
    if (userTokensMap.has(receiverUid)) {
      tokens = userTokensMap.get(receiverUid);
    } else {
      const tokenInfo = await fetchUserTokensWithSourcesByUid(accessToken, DEFAULT_PROJECT_ID, receiverUid);
      tokens = tokenInfo.tokens;
      sourceMap = tokenInfo.sourceMap;
      if (tokens.length > 0) {
        userTokensMap.set(receiverUid, tokens);
        userSourceMaps.set(receiverUid, sourceMap);
      }
    }
    if (!tokens || tokens.length === 0) continue;
    const receiverRef = getUserRef(receiverUid);

    dispatchedCallIds.add(callDoc.id);
    const callNotifName = `projects/${DEFAULT_PROJECT_ID}/databases/(default)/documents/users/${encodeURIComponent(receiverUid)}/notifications/${encodeURIComponent(`call_${callDoc.id}`)}`;
    if (!DRY_RUN) {
      await patchDocFields(accessToken, callDoc.name, { callPushDispatched: true });
      await patchDocFields(accessToken, callNotifName, { pushDispatched: true }).catch(() => {});
    }
    const isVideo = d.callType === "video";
    const callNotifType = isVideo ? "video_call" : "voice_call";
    const callerName = String(d.callerName || "Someone").trim() || "Someone";
    let callSuccess = 0;
    let callHadTransient = false;
    const staleCallTokens = [];
    for (const token of tokens) {
      const msg = buildFcmV1Message(
        token,
        receiverUid,
        {
          type: callNotifType,
          title: isVideo ? "Incoming Video Call" : "Incoming Voice Call",
          body: `${callerName} is calling you...`,
          targetId: callDoc.id,
          callId: callDoc.id,
          callerUid: d.callerUid || "",
          callerName,
          callerPhotoUrl: d.callerPhotoUrl || "",
          callType: isVideo ? "video" : "voice",
          notificationId: `call_${callDoc.id}`,
          createdAtMs,
        },
        nowMs
      );
      const res = await sendFcmV1(accessToken, DEFAULT_PROJECT_ID, msg, DRY_RUN);
      if (res.ok) {
        callsAccepted++;
        callSuccess++;
        recordAcceptedDiagnostic({
          userRef: receiverRef,
          tokenRef: getTokenRef(receiverRef, token),
          tokenFingerprint: computeTokenFingerprint(token),
          tokenSource: (sourceMap && sourceMap.get(token)) || "unknown",
          path: "ringing_call",
          notifType: callNotifType,
          httpStatus: res.status,
        });
        if (res.messageId && acceptedSampleMessageIds.length < 5) {
          acceptedSampleMessageIds.push(res.messageId);
        }
      } else {
        callsFailed++;
        recordErrorCode(res.errorCode);
        recordFailureDiagnostic({
          userRef: receiverRef,
          tokenRef: getTokenRef(receiverRef, token),
          tokenFingerprint: computeTokenFingerprint(token),
          tokenSource: (sourceMap && sourceMap.get(token)) || "unknown",
          path: "ringing_call",
          notifType: callNotifType,
          httpStatus: res.status,
          errorCode: res.errorCode,
          unregistered: res.unregistered,
          transient: res.transient,
        });
        if (res.unregistered) staleCallTokens.push(token);
        if (res.transient) callHadTransient = true;
      }
    }
    if (staleCallTokens.length > 0) {
      const staleCallSet = new Set(staleCallTokens);
      userTokensMap.set(receiverUid, filterActiveTokens(tokens, staleCallSet));
      if (!DRY_RUN) {
        const pruneResult = await pruneStaleTokens(accessToken, DEFAULT_PROJECT_ID, receiverUid, [...staleCallSet]);
        recordPruneResult(pruneResult);
        if (pruneResult.prunedAny) {
          tokensPruned += staleCallSet.size;
        }
      }
    }
    if (!DRY_RUN) {
      const keepClaimed = shouldKeepPushClaimedAfterAttempt(callSuccess, callHadTransient);
      if (!keepClaimed) {
        await patchDocFields(accessToken, callDoc.name, { callPushDispatched: false }).catch(() => {});
        await patchDocFields(accessToken, callNotifName, { pushDispatched: false }).catch(() => {});
      } else if (callSuccess > 0) {
        await patchDocFields(accessToken, callNotifName, { deliveryStatus: "queued", pushDispatched: true }).catch(() => {});
      }
    }
  }

  const totalAccepted = notifAccepted + callsAccepted;
  const totalFailed = notifFailed + callsFailed;
  const dispatchStatus = classifyDispatchStatus({
    activeUsersScanned: users.length,
    usersWithTokens: userTokensMap.size,
    pendingAttempts: totalAccepted + totalFailed,
    totalAccepted,
    totalFailed,
  });

  const summary = {
    projectId: DEFAULT_PROJECT_ID,
    dryRun: DRY_RUN,
    dispatchStatus,
    deliveryEvidenceNote:
      "FCM HTTP v1 acceptance confirms Google accepted the message; actual device tray display is only confirmed by the Android device.",
    activeUsersScanned: users.length,
    usersWithTokens: userTokensMap.size,
    notificationsAcceptedByFcm: notifAccepted,
    notificationsFailed: notifFailed,
    notificationsQueuedForRetry: notifRetriedLater,
    callsAcceptedByFcm: callsAccepted,
    callsFailed,
    staleCallsSkipped,
    staleTokensPruned: tokensPruned,
    acceptedSampleMessageIds,
    errorBreakdown,
    pruneDiagnostics,
    userDiagnostics,
    registeredTokenDiagnostics,
    eligibilityExclusionBreakdown,
    acceptedDiagnostics,
    failureDiagnostics,
  };
  console.log(JSON.stringify(summary));
  console.log(`pruneDiagnostics: ${JSON.stringify(summary.pruneDiagnostics)}`);
  console.log(`userDiagnostics: ${JSON.stringify(summary.userDiagnostics)}`);
  console.log(`registeredTokenDiagnostics: ${JSON.stringify(summary.registeredTokenDiagnostics)}`);
  console.log(`eligibilityExclusionBreakdown: ${JSON.stringify(summary.eligibilityExclusionBreakdown)}`);
  console.log(`acceptedDiagnostics: ${JSON.stringify(summary.acceptedDiagnostics)}`);
  console.log(`failureDiagnostics: ${JSON.stringify(summary.failureDiagnostics)}`);

  const stepSummaryPath = process.env.GITHUB_STEP_SUMMARY;
  if (stepSummaryPath) {
    try {
      fs.appendFileSync(stepSummaryPath, formatStepSummaryMarkdown(summary));
    } catch (summaryErr) {
      console.warn(`Could not append GITHUB_STEP_SUMMARY: ${summaryErr.message}`);
    }
  }

  return summary;
}

function formatStepSummaryMarkdown(summary) {
  const errorEntries = Object.entries(summary.errorBreakdown || {})
    .map(([code, count]) => `\`${code}\`: ${count}`)
    .join(", ");
  const pruneDiagnostics = summary.pruneDiagnostics || {
    batchesAttempted: 0,
    primaryPrunedBatches: 0,
    privatePrunedBatches: 0,
    partialPruneBatches: 0,
    failedPruneBatches: 0,
  };
  const userDiagnostics = Array.isArray(summary.userDiagnostics) ? summary.userDiagnostics : [];
  const registeredTokenDiagnostics = Array.isArray(summary.registeredTokenDiagnostics) ? summary.registeredTokenDiagnostics : [];
  const exclusionEntries = Object.entries(summary.eligibilityExclusionBreakdown || {});
  const acceptedDiagnostics = Array.isArray(summary.acceptedDiagnostics) ? summary.acceptedDiagnostics : [];
  const failureDiagnostics = Array.isArray(summary.failureDiagnostics) ? summary.failureDiagnostics : [];
  const sampleIds = Array.isArray(summary.acceptedSampleMessageIds) ? summary.acceptedSampleMessageIds : [];

  const mdLines = [
    "### Spark FCM Push Dispatcher Run",
    `- Status: **\`${summary.dispatchStatus}\`** (dryRun: \`${summary.dryRun}\`)`,
    `- Project: \`${summary.projectId}\``,
    `- Active users scanned: **${summary.activeUsersScanned}**`,
    `- Users with registered FCM tokens: **${summary.usersWithTokens}**`,
    `- Notifications accepted by FCM (NOT confirmed device display): **${summary.notificationsAcceptedByFcm}** (failed: ${summary.notificationsFailed}, retry queued: ${summary.notificationsQueuedForRetry})`,
    `- Incoming call pushes accepted by FCM: **${summary.callsAcceptedByFcm}** (failed: ${summary.callsFailed}, stale skipped: ${summary.staleCallsSkipped})`,
    `- Error breakdown (\`errorBreakdown\`): ${errorEntries || "none"}`,
    `- Sample FCM message IDs: ${sampleIds.length > 0 ? sampleIds.map((m) => `\`${m}\``).join(", ") : "none"}`,
    `- Note: ${summary.deliveryEvidenceNote}`,
    "",
    "#### Prune Diagnostics (`pruneDiagnostics`)",
    `- Stale tokens pruned atomically: **${summary.staleTokensPruned}** (batches attempted: ${pruneDiagnostics.batchesAttempted}, primary pruned: ${pruneDiagnostics.primaryPrunedBatches}, private pruned: ${pruneDiagnostics.privatePrunedBatches}, partial: ${pruneDiagnostics.partialPruneBatches}, failed: ${pruneDiagnostics.failedPruneBatches})`,
    "",
    "#### Per-User Token & Notification Diagnostics (`userDiagnostics`, Anonymized)",
  ];

  if (userDiagnostics.length > 0) {
    mdLines.push("| User | Primary/Private/Merged Tokens | Unread Scanned/Eligible | Repeated (type,target) | Accepted/Failed | Stale Detected | Primary/Private Prune |");
    mdLines.push("| --- | --- | --- | --- | --- | --- | --- |");
    for (const u of userDiagnostics) {
      mdLines.push(
        `| \`${u.userRef}\` | ${u.primaryTokenCount}/${u.privateTokenCount}/${u.mergedTokenCount} | ${u.unreadScanned}/${u.unreadEligible} | ${u.repeatedTypeTargetPairs} | ${u.accepted}/${u.failed} | ${u.staleTokensDetected} | ${u.primaryPruneStatus}/${u.privatePruneStatus} |`
      );
    }
  } else {
    mdLines.push("- No users with registered tokens were scanned.");
  }

  mdLines.push("", "#### Registered Token Diagnostics (`registeredTokenDiagnostics`, Temporary — Zero Tokens/UIDs Exposed)");
  if (registeredTokenDiagnostics.length > 0) {
    mdLines.push("| User | Token Slot | SHA-256 Fingerprint | Token Present | Token Source | Firestore Field |");
    mdLines.push("| --- | --- | --- | --- | --- | --- |");
    for (const r of registeredTokenDiagnostics) {
      mdLines.push(
        `| \`${r.userRef}\` | \`${r.tokenRef}\` | \`${r.tokenFingerprint || "unavailable"}\` | ${Boolean(r.tokenPresent)} | \`${r.tokenSource}\` | \`${r.tokenField || resolveTokenFieldLabel(r.tokenSource)}\` |`
      );
    }
  } else {
    mdLines.push("- No active users with registered FCM tokens.");
  }

  mdLines.push("", "#### Notification Eligibility Exclusions (`eligibilityExclusionBreakdown`, Zero Message Content)");
  if (exclusionEntries.length > 0) {
    mdLines.push("| Reason | Count |");
    mdLines.push("| --- | --- |");
    for (const [reason, count] of exclusionEntries) {
      mdLines.push(`| \`${reason}\` | ${count} |`);
    }
  } else {
    mdLines.push("- None.");
  }

  mdLines.push("", "#### Accepted Token Diagnostics (`acceptedDiagnostics`, Anonymized — Zero Tokens/UIDs Exposed)");
  if (acceptedDiagnostics.length > 0) {
    mdLines.push("| User | Token Slot | SHA-256 Fingerprint | Token Source | Path | Type | HTTP |");
    mdLines.push("| --- | --- | --- | --- | --- | --- | --- |");
    for (const a of acceptedDiagnostics) {
      mdLines.push(
        `| \`${a.userRef}\` | \`${a.tokenRef}\` | \`${a.tokenFingerprint || "unavailable"}\` | \`${a.tokenSource}\` | \`${a.path}\` | \`${a.notifType}\` | ${a.httpStatus} |`
      );
    }
  } else {
    mdLines.push("- None.");
  }

  mdLines.push("", "#### Failure Breakdown (`failureDiagnostics`, Anonymized — Zero Tokens/UIDs Exposed)");
  if (failureDiagnostics.length > 0) {
    mdLines.push("| User | Token Slot | SHA-256 Fingerprint | Token Source | Path | Type | HTTP | Error Code | Unregistered |");
    mdLines.push("| --- | --- | --- | --- | --- | --- | --- | --- | --- |");
    for (const f of failureDiagnostics) {
      mdLines.push(
        `| \`${f.userRef}\` | \`${f.tokenRef}\` | \`${f.tokenFingerprint || "unavailable"}\` | \`${f.tokenSource}\` | \`${f.path}\` | \`${f.notifType}\` | ${f.httpStatus} | \`${f.errorCode}\` | ${f.unregistered} |`
      );
    }
  } else {
    mdLines.push("- None.");
  }

  return mdLines.join("\n") + "\n";
}

async function run() {
  const loopMsRaw = Number(process.env.LOOP_INTERVAL_MS || "0");
  if (!Number.isFinite(loopMsRaw) || loopMsRaw <= 0) {
    const summary = await runOnce();
    if (summary.dispatchStatus === "dispatch_failed") {
      throw new Error("All attempted FCM HTTP v1 pushes failed (see errorBreakdown above).");
    }
    return;
  }
  const intervalMs = Math.max(2_000, Math.floor(loopMsRaw));
  console.log(`Starting Spark FCM dispatcher loop (interval=${intervalMs}ms, dryRun=${DRY_RUN})`);
  while (true) {
    try {
      await runOnce();
    } catch (err) {
      console.error(`FCM dispatcher loop tick failed: ${err.message}`);
    }
    await new Promise((resolve) => setTimeout(resolve, intervalMs));
  }
}

if (require.main === module) {
  run().catch((err) => {
    console.error(`FCM dispatcher failed: ${err.message}`);
    process.exit(1);
  });
}

module.exports = {
  CALL_MAX_AGE_MS,
  resolveChannelId,
  isCallNotificationType,
  isCallNotificationFresh,
  isAccountActive,
  mergeUniqueFcmTokens,
  computeTokenFingerprint,
  buildTokenSourceMap,
  resolveTokenFieldLabel,
  buildRegisteredTokenDiagnostics,
  countRepeatedNotificationKeys,
  filterActiveTokens,
  shouldDispatchCallDoc,
  evaluateNotificationEligibility,
  shouldDispatchNotificationDoc,
  shouldKeepPushClaimedAfterAttempt,
  buildFcmV1Message,
  isUnregisteredFcmError,
  resolveFcmErrorCode,
  extractFcmMessageId,
  classifyDispatchStatus,
  formatStepSummaryMarkdown,
  fromFirestoreValue,
  parseFirestoreDoc,
};
