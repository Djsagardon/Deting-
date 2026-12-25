/**
 * Bondly Secure Backend Cloud Functions (Gen 2)
 *
 * Trusted server-side logic for:
 * 1. Permanent Member ID allocation (transactional uniqueness, uppercase BD prefix)
 * 2. Member ID Search & Sanitized Public Profile projection (zero private phone/token leakage)
 * 3. Smart Discover Profile Rotation (strict male<->female filtering, 10/day Asia/Kolkata limit,
 *    7-day new-user boost, impression history, indexed paginated queries)
 * 4. Transactional Match Request System (mutual match, 48h rejection cooldown, sender notification)
 * 5. Server-Enforced Daily Message Quota (20/day Asia/Kolkata, atomic, zero client bypass)
 * 6. Server-Enforced Daily Voice/Video Call Quota Foundation (1 connected call/day combined,
 *    idempotent, Asia/Kolkata reset, zero client bypass)
 * 7. Trusted Admin Verification, Server Count Aggregations & Broadcast Fan-Out
 * 8. FCM Push Dispatch Triggers (onNotificationCreated, onChatMessageCreated, onAdminBroadcastCreated)
 */

const { onDocumentCreated, onDocumentUpdated, onDocumentWritten } = require("firebase-functions/v2/firestore");
const { onCall, HttpsError } = require("firebase-functions/v2/https");
const { logger } = require("firebase-functions");
const admin = require("firebase-admin");
const crypto = require("crypto");

if (!admin.apps.length) {
  admin.initializeApp();
}

const db = admin.firestore();
const messaging = admin.messaging();

const ADMIN_EMAILS = new Set(["ckdbengalhoney@gmail.com"]);
const MAX_MULTICAST_TOKENS = 500;
const MAX_BATCH_WRITES = 400;

const DAILY_MESSAGE_LIMIT = 20;
const DAILY_CALL_LIMIT = 1;
const DAILY_DISCOVER_IMPRESSION_LIMIT = 10;
const REJECTION_COOLDOWN_MS = 48 * 60 * 60 * 1000; // Exactly 48 hours
const NOTIFICATION_EXPIRATION_MS = 48 * 60 * 60 * 1000; // Exactly 48 hours
const NEW_USER_BOOST_WINDOW_MS = 7 * 24 * 60 * 60 * 1000; // First 7 days
const MEMBER_ID_REGEX = /^BD[0-9]{6,8}$/;
const DECLINED_REQUEST_MESSAGE = "Your match request was declined by the user.";
const WELCOME_NOTIFICATION_TITLE = "Welcome to Mini Match!";
const WELCOME_NOTIFICATION_MESSAGE =
  "Welcome to Mini Match! Your journey starts here. Complete your profile and discover new connections.";

function buildNotificationLifecycleFields(type, actionStatus = "", nowMs = Date.now()) {
  const normalizedType = String(type || "system").trim().toLowerCase();
  const normalizedAction = String(actionStatus || "").trim().toLowerCase();
  if (normalizedType === "match" || normalizedType === "match_accepted") {
    return { neverExpires: true };
  }
  if (normalizedType === "match_request" && (!normalizedAction || normalizedAction === "pending")) {
    return { neverExpires: false };
  }
  return {
    neverExpires: false,
    expiresAt: admin.firestore.Timestamp.fromMillis(nowMs + NOTIFICATION_EXPIRATION_MS),
  };
}

// =============================================================================
// PURE HELPERS (Exported under _helpers for deterministic unit testing)
// =============================================================================

/**
 * Returns the current calendar date string (YYYY-MM-DD) in Asia/Kolkata (IST, UTC+05:30).
 */
function getAsiaKolkataDateKey(date = new Date()) {
  const formatter = new Intl.DateTimeFormat("en-CA", {
    timeZone: "Asia/Kolkata",
    year: "numeric",
    month: "2-digit",
    day: "2-digit",
  });
  return formatter.format(date);
}

/**
 * Normalizes raw gender strings strictly into "male", "female", "other", or null (blank/missing/unknown).
 * Blank, missing, or unknown values are NEVER mapped to "other".
 */
function normalizeGenderCategory(raw) {
  if (typeof raw !== "string") return null;
  const g = raw.trim().toLowerCase();
  if (g === "male" || g === "man" || g === "men" || g === "m") return "male";
  if (g === "female" || g === "woman" || g === "women" || g === "f") return "female";
  if (g === "other" || g === "non-binary" || g === "nonbinary" || g === "non binary") return "other";
  return null;
}

const FEMALE_GENDER_VALUES = ["Woman", "Female", "Women", "woman", "female"];
const MALE_GENDER_VALUES = ["Man", "Male", "Men", "man", "male"];
const OTHER_GENDER_VALUES = ["Other", "other", "Non-binary", "non-binary", "Nonbinary", "nonbinary"];

/**
 * Returns the Firestore gender strings eligible for discovery by a caller with `callerGender`
 * and optional `callerPreference`.
 * - Explicit "Women" -> Female profiles
 * - Explicit "Men" -> Male profiles
 * - Explicit "Everyone"/"Anyone"/"All" -> Male + Female + Other profiles
 * - Blank/missing preference -> preserves legacy default (Male->Female+Other, Female->Male+Other, Other->All)
 * - Blank/missing/unknown gender -> []
 */
function getTargetGenderValues(callerGender, callerPreference = "") {
  const cat = normalizeGenderCategory(callerGender);
  if (!cat) return [];
  const pref = typeof callerPreference === "string" ? callerPreference.trim().toLowerCase() : "";
  if (pref === "women" || pref === "woman" || pref === "female") {
    return [...FEMALE_GENDER_VALUES];
  }
  if (pref === "men" || pref === "man" || pref === "male") {
    return [...MALE_GENDER_VALUES];
  }
  if (pref === "everyone" || pref === "anyone" || pref === "all") {
    return [...MALE_GENDER_VALUES, ...FEMALE_GENDER_VALUES, ...OTHER_GENDER_VALUES];
  }
  if (cat === "male") return [...FEMALE_GENDER_VALUES, ...OTHER_GENDER_VALUES];
  if (cat === "female") return [...MALE_GENDER_VALUES, ...OTHER_GENDER_VALUES];
  if (cat === "other") return [...MALE_GENDER_VALUES, ...FEMALE_GENDER_VALUES, ...OTHER_GENDER_VALUES];
  return [];
}

/**
 * Resolves the effective permanent Member ID from a raw Firestore user document.
 */
function resolveEffectiveMemberId(raw = {}) {
  const candidates = [
    raw.memberId,
    raw.publicUserId,
    raw.member_id,
    raw.public_user_id,
    raw.bondlyId,
  ];
  for (const c of candidates) {
    if (typeof c === "string" && c.trim().length > 0) {
      const trimmed = c.trim();
      if (/^bd[0-9]{4,10}$/i.test(trimmed)) {
        return trimmed.toUpperCase();
      }
      return trimmed;
    }
  }
  return "";
}

/**
 * Extracts photo URLs safely across current & legacy schemas.
 */
function extractPhotoUrls(raw = {}) {
  const listFields = [
    raw.profilePhotoUrls,
    raw.photoUrls,
    raw.photos,
    raw.profilePhotos,
    raw.images,
  ];
  for (const arr of listFields) {
    if (Array.isArray(arr)) {
      const cleaned = arr
        .filter((u) => typeof u === "string" && u.trim().length > 0)
        .map((u) => u.trim());
      if (cleaned.length > 0) return cleaned.slice(0, 5);
    }
  }
  const single = raw.photoUrl || raw.profilePhotoUrl || raw.avatarUrl;
  if (typeof single === "string" && single.trim().length > 0) {
    return [single.trim()];
  }
  return [];
}

/**
 * Converts a Firestore Timestamp, Date, or epoch number to milliseconds.
 */
function toEpochMillis(ts) {
  if (!ts) return 0;
  if (typeof ts.toMillis === "function") return ts.toMillis();
  if (ts instanceof Date) return ts.getTime();
  if (typeof ts._seconds === "number") return ts._seconds * 1000;
  if (typeof ts.seconds === "number") return ts.seconds * 1000;
  if (typeof ts === "number") return ts > 10_000_000_000 ? ts : ts * 1000;
  return 0;
}

/**
 * Strips ALL private/confidential fields (phone numbers, DOB, FCM tokens, email)
 * and builds an approved public profile object safe for Discover, Search, and Public Profile views.
 */
function sanitizePublicProfile(uid, raw = {}) {
  const memberId = resolveEffectiveMemberId(raw);
  const photoUrls = extractPhotoUrls(raw);
  const showOnlineStatus = raw.showOnlineStatus !== false;
  const lastActiveMs = toEpochMillis(raw.lastActiveAt);
  const isRecentlyActive = lastActiveMs > 0 && Date.now() - lastActiveMs < 90_000;
  const visibleOnline = showOnlineStatus && raw.isOnline === true && isRecentlyActive;

  const isCompleted =
    raw.profileCompleted === true ||
    (raw.profileCompleted === undefined &&
      Boolean(raw.displayName) &&
      normalizeGenderCategory(raw.gender) !== null &&
      Number(raw.age || 0) >= 18 &&
      memberId.length > 0 &&
      photoUrls.length >= 5);

  const sanitized = {
    userId: String(raw.userId || uid),
    memberId,
    publicUserId: memberId,
    displayName: String(raw.displayName || raw.name || raw.fullName || "").trim(),
    age: Number(raw.age || 0),
    bio: String(raw.bio || raw.about || "").trim(),
    gender: String(raw.gender || "").trim(),
    interests: Array.isArray(raw.interests)
      ? raw.interests.filter((x) => typeof x === "string" && x.trim().length > 0).slice(0, 30)
      : [],
    city: String(raw.city || "").trim(),
    state: String(raw.state || "").trim(),
    profilePhotoUrls: photoUrls,
    photoUrl: photoUrls[0] || "",
    totalPhotoCount: photoUrls.length,
    datingPreference: String(raw.datingPreference || "Anyone"),
    profileCompleted: Boolean(isCompleted),
    verificationStatus: String(raw.verificationStatus || "unverified"),
    accountStatus: String(raw.accountStatus || "active"),
    showOnlineStatus,
    isOnline: visibleOnline,
    userLevel: Math.max(1, Number(raw.userLevel || 1)),
    role: raw.role === "admin" ? "admin" : "user",
    createdAtMillis: toEpochMillis(raw.createdAt),
    lastActiveAtMillis: lastActiveMs,
  };

  return sanitized;
}

/**
 * Generates normalized Member ID search candidates for exact/case-insensitive lookups.
 */
function normalizeMemberIdCandidates(rawInput) {
  const raw = String(rawInput || "").trim();
  if (!raw) return [];
  const upper = raw.toUpperCase();
  const candidates = new Set([upper, raw]);

  if (upper.startsWith("BD")) {
    const digits = upper.slice(2).replace(/[^0-9]/g, "");
    if (digits.length > 0) {
      candidates.add(`BD${digits}`);
      candidates.add(`BD-${digits}`);
      candidates.add(digits);
    }
  } else if (/^[0-9]{4,10}$/.test(upper)) {
    candidates.add(`BD${upper}`);
    candidates.add(`BD-${upper}`);
    candidates.add(`BND-${upper}`);
  } else {
    const stripped = upper.replace(/^(BONDLY-|BND-|@)/, "").trim();
    if (stripped.length > 0) {
      candidates.add(stripped);
      candidates.add(`BD${stripped}`);
      candidates.add(`BND-${stripped}`);
    }
  }
  return Array.from(candidates);
}

/**
 * Smart Discover Rotation Algorithm:
 * - Deduplicates candidates by userId.
 * - Excludes profiles already shown today or in `sessionExcludeSet`.
 * - Gives genuinely new users (created within last 7 days) a fair ~40% initial discovery boost.
 * - Mixes boosted new unseen users and regular unseen users fairly.
 * - Falls back to oldest previously-seen eligible profiles only after unseen profiles are exhausted.
 */
function selectDiscoverBatch({
  candidates,
  historyMap,
  alreadyShownTodaySet,
  sessionExcludeSet = new Set(),
  limit = DAILY_DISCOVER_IMPRESSION_LIMIT,
  nowMs = Date.now(),
}) {
  if (!Array.isArray(candidates) || candidates.length === 0 || limit <= 0) {
    return [];
  }

  const deduped = new Map();
  for (const c of candidates) {
    if (!c || !c.userId) continue;
    if (alreadyShownTodaySet.has(c.userId) || sessionExcludeSet.has(c.userId)) continue;
    if (!deduped.has(c.userId)) {
      deduped.set(c.userId, c);
    }
  }

  const unseenBoostedNew = [];
  const unseenRegular = [];
  const previouslySeen = [];

  for (const profile of deduped.values()) {
    const hist = historyMap.get(profile.userId);
    const createdMs = profile.createdAtMillis || toEpochMillis(profile.createdAt);
    const isNewUserBoost = createdMs > 0 && nowMs - createdMs <= NEW_USER_BOOST_WINDOW_MS;

    if (!hist || (hist.shownCount || 0) === 0) {
      if (isNewUserBoost) {
        unseenBoostedNew.push(profile);
      } else {
        unseenRegular.push(profile);
      }
    } else {
      previouslySeen.push({
        profile,
        lastShownMs: hist.lastShownMs || 0,
        shownCount: hist.shownCount || 1,
        isNewUserBoost,
      });
    }
  }

  // Deterministic-but-fair ordering: newest boosted users first, regular unseen sorted by recent activity
  unseenBoostedNew.sort((a, b) => (b.createdAtMillis || 0) - (a.createdAtMillis || 0));
  unseenRegular.sort((a, b) => (b.lastActiveAtMillis || 0) - (a.lastActiveAtMillis || 0));

  // Previously seen: prioritize least-recently-shown and fewest-impressions
  previouslySeen.sort((a, b) => {
    if (a.shownCount !== b.shownCount) return a.shownCount - b.shownCount;
    return a.lastShownMs - b.lastShownMs;
  });

  const selected = [];
  const selectedIds = new Set();

  // Target up to 40% of batch from boosted new unseen users (min 1 if available)
  const boostCap = Math.max(1, Math.floor(limit * 0.4));
  let bIdx = 0;
  let rIdx = 0;

  // Fair interleaving: alternate boosted new users & regular unseen users
  while (selected.length < limit && (bIdx < unseenBoostedNew.length || rIdx < unseenRegular.length)) {
    if (bIdx < unseenBoostedNew.length && bIdx < boostCap) {
      const candidate = unseenBoostedNew[bIdx++];
      if (!selectedIds.has(candidate.userId)) {
        selected.push(candidate);
        selectedIds.add(candidate.userId);
      }
    }
    if (selected.length < limit && rIdx < unseenRegular.length) {
      const candidate = unseenRegular[rIdx++];
      if (!selectedIds.has(candidate.userId)) {
        selected.push(candidate);
        selectedIds.add(candidate.userId);
      }
    }
    // If regular unseen is exhausted, drain remaining boosted unseen
    if (rIdx >= unseenRegular.length && bIdx >= boostCap && bIdx < unseenBoostedNew.length && selected.length < limit) {
      const candidate = unseenBoostedNew[bIdx++];
      if (!selectedIds.has(candidate.userId)) {
        selected.push(candidate);
        selectedIds.add(candidate.userId);
      }
    }
  }

  // Fallback to oldest previously seen eligible profiles if unseen pool < limit
  for (const entry of previouslySeen) {
    if (selected.length >= limit) break;
    if (!selectedIds.has(entry.profile.userId)) {
      selected.push(entry.profile);
      selectedIds.add(entry.profile.userId);
    }
  }

  return selected;
}

function sortedMatchId(uidA, uidB) {
  return uidA < uidB ? `${uidA}_${uidB}` : `${uidB}_${uidA}`;
}

// =============================================================================
// TRUSTED AUTH & ADMIN VERIFICATION
// =============================================================================

/**
 * Returns true if the caller is a trusted Bondly Admin.
 * NEVER trusts client-writable /users/{uid}.role.
 */
async function isTrustedAdmin(auth) {
  if (!auth || !auth.uid) return false;

  const token = auth.token || {};
  const hasAdminClaim = token.role === "admin" || token.admin === true;
  const hasVerifiedAdminEmail =
    token.email_verified === true &&
    typeof token.email === "string" &&
    ADMIN_EMAILS.has(token.email.toLowerCase());

  if (hasAdminClaim || hasVerifiedAdminEmail) {
    return true;
  }

  const adminDoc = await db.collection("admins").doc(auth.uid).get();
  return adminDoc.exists && adminDoc.data()?.active !== false;
}

async function assertIsAdmin(auth) {
  if (!auth || !auth.uid) {
    throw new HttpsError("unauthenticated", "Authentication is required.");
  }
  const ok = await isTrustedAdmin(auth);
  if (!ok) {
    throw new HttpsError("permission-denied", "Administrator privileges are required.");
  }
}

function assertAuthenticated(request) {
  if (!request.auth || !request.auth.uid) {
    throw new HttpsError("unauthenticated", "Authentication is required.");
  }
  return request.auth.uid;
}

async function isBlockedPair(uidA, uidB) {
  if (!uidA || !uidB || uidA === uidB) return false;
  const [b1, b2] = await Promise.all([
    db.collection("blocks").doc(`${uidA}_${uidB}`).get(),
    db.collection("blocks").doc(`${uidB}_${uidA}`).get(),
  ]);
  return b1.exists || b2.exists;
}

/**
 * Syncs approved public profile fields to /public_profiles/{uid} and /public_user_index/{memberId}
 * with ZERO private fields (no phone numbers, DOB, email, or FCM tokens).
 */
async function syncPublicProjection(uid, rawUserData) {
  if (!uid || !rawUserData) return null;
  const pub = sanitizePublicProfile(uid, rawUserData);

  const publicProfileDoc = {
    userId: pub.userId,
    memberId: pub.memberId,
    publicUserId: pub.publicUserId,
    displayName: pub.displayName,
    age: pub.age,
    bio: pub.bio,
    gender: pub.gender,
    interests: pub.interests,
    city: pub.city,
    state: pub.state,
    profilePhotoUrls: pub.profilePhotoUrls,
    photoUrl: pub.photoUrl,
    totalPhotoCount: pub.totalPhotoCount,
    datingPreference: pub.datingPreference,
    profileCompleted: pub.profileCompleted,
    verificationStatus: pub.verificationStatus,
    accountStatus: pub.accountStatus,
    showOnlineStatus: pub.showOnlineStatus,
    isOnline: rawUserData.isOnline === true,
    userLevel: pub.userLevel,
    role: pub.role,
    createdAt: rawUserData.createdAt || admin.firestore.FieldValue.serverTimestamp(),
    updatedAt: admin.firestore.FieldValue.serverTimestamp(),
    lastActiveAt: rawUserData.lastActiveAt || admin.firestore.FieldValue.serverTimestamp(),
  };

  const batch = db.batch();
  batch.set(db.collection("public_profiles").doc(uid), publicProfileDoc, { merge: true });

  if (pub.memberId) {
    const indexKey = pub.memberId.trim().toUpperCase();
    batch.set(
      db.collection("public_user_index").doc(indexKey),
      {
        memberId: pub.memberId,
        publicUserId: pub.memberId,
        userId: pub.userId,
        displayName: pub.displayName,
        city: pub.city,
        state: pub.state,
        bio: pub.bio,
        interests: pub.interests,
        gender: pub.gender,
        age: pub.age,
        photoUrl: pub.photoUrl,
        isOnline: rawUserData.isOnline === true,
        showOnlineStatus: pub.showOnlineStatus,
        profileCompleted: pub.profileCompleted,
        lastActiveAt: rawUserData.lastActiveAt || admin.firestore.FieldValue.serverTimestamp(),
      },
      { merge: true }
    );
  }

  await batch.commit();
  return pub;
}

// =============================================================================
// 1. MEMBER ID SYSTEM (Permanent, Uppercase BD + Digits, Transactional)
// =============================================================================

function generateMemberIdCandidate(attempt = 0) {
  const digits =
    attempt < 10
      ? crypto.randomInt(100000, 1000000)
      : attempt < 18
        ? crypto.randomInt(1000000, 10000000)
        : crypto.randomInt(10000000, 100000000);
  return `BD${digits}`;
}

exports.allocateMemberId = onCall(async (request) => {
  const uid = assertAuthenticated(request);
  const userRef = db.collection("users").doc(uid);

  // Fast path: preserve existing valid Member ID forever without regeneration
  const existingSnap = await userRef.get();
  if (existingSnap.exists) {
    const existingData = existingSnap.data() || {};
    const existingId = resolveEffectiveMemberId(existingData);
    if (existingId.length > 0) {
      const normalized = /^bd[0-9]{4,10}$/i.test(existingId) ? existingId.toUpperCase() : existingId;
      // Ensure reservation & user fields stay synced non-destructively
      if (MEMBER_ID_REGEX.test(normalized)) {
        const resRef = db.collection("member_ids").doc(normalized);
        const resSnap = await resRef.get();
        if (!resSnap.exists) {
          await resRef.set({
            memberId: normalized,
            userId: uid,
            createdAt: admin.firestore.FieldValue.serverTimestamp(),
          });
        }
        if (existingData.memberId !== normalized || existingData.publicUserId !== normalized) {
          await userRef.set(
            {
              userId: uid,
              memberId: normalized,
              publicUserId: normalized,
              updatedAt: admin.firestore.FieldValue.serverTimestamp(),
            },
            { merge: true }
          );
        }
      }
      return { memberId: normalized, alreadyExisted: true };
    }
  }

  // Transactional allocation: cryptographically secure random 6-digit candidates, expanding to 7-8 digits on dense collisions
  for (let attempt = 0; attempt < 25; attempt++) {
    const candidate = generateMemberIdCandidate(attempt);

    const allocated = await db.runTransaction(async (tx) => {
      const uSnap = await tx.get(userRef);
      if (uSnap.exists) {
        const already = resolveEffectiveMemberId(uSnap.data() || {});
        if (already.length > 0) {
          return { memberId: already, alreadyExisted: true };
        }
      }

      const idRef = db.collection("member_ids").doc(candidate);
      const indexRef = db.collection("public_user_index").doc(candidate);
      const [idSnap, idxSnap] = await Promise.all([tx.get(idRef), tx.get(indexRef)]);

      if (idSnap.exists || idxSnap.exists) {
        return null; // Collision — retry with a fresh candidate
      }

      const nowTs = admin.firestore.FieldValue.serverTimestamp();
      tx.set(idRef, {
        memberId: candidate,
        userId: uid,
        createdAt: nowTs,
      });
      const userPayload = {
        userId: uid,
        memberId: candidate,
        publicUserId: candidate,
        updatedAt: nowTs,
      };
      if (!uSnap.exists) {
        userPayload.role = "user";
        userPayload.accountStatus = "active";
        userPayload.profileCompleted = false;
        userPayload.createdAt = nowTs;
      }
      tx.set(userRef, userPayload, { merge: true });
      tx.set(
        indexRef,
        {
          memberId: candidate,
          publicUserId: candidate,
          userId: uid,
        },
        { merge: true }
      );
      tx.set(
        db.collection("public_profiles").doc(uid),
        {
          userId: uid,
          memberId: candidate,
          publicUserId: candidate,
          updatedAt: nowTs,
        },
        { merge: true }
      );

      return { memberId: candidate, alreadyExisted: false };
    });

    if (allocated) {
      return allocated;
    }
  }

  throw new HttpsError("resource-exhausted", "Unable to allocate a unique Member ID. Please retry.");
});

// =============================================================================
// 2. MEMBER ID SEARCH & PUBLIC PROFILE PROJECTION (Zero Private Data)
// =============================================================================

exports.searchMemberById = onCall(async (request) => {
  const callerUid = assertAuthenticated(request);
  const rawQuery = String(request.data?.query || request.data?.memberId || "").trim();
  if (!rawQuery) {
    throw new HttpsError("invalid-argument", "Please enter a Member ID.");
  }

  const callerIsAdmin = await isTrustedAdmin(request.auth);
  const candidates = normalizeMemberIdCandidates(rawQuery);

  let foundUid = null;
  let foundRaw = null;

  // 1. Direct member_ids registry lookup
  for (const key of candidates) {
    const regSnap = await db.collection("member_ids").doc(key).get();
    if (regSnap.exists && regSnap.data()?.userId) {
      foundUid = regSnap.data().userId;
      break;
    }
  }

  // 2. Direct public_user_index lookup
  if (!foundUid) {
    for (const key of candidates) {
      const idxSnap = await db.collection("public_user_index").doc(key).get();
      if (idxSnap.exists && idxSnap.data()?.userId) {
        foundUid = idxSnap.data().userId;
        break;
      }
    }
  }

  // 3. Indexed query on public_profiles by memberId / publicUserId
  if (!foundUid) {
    for (const field of ["memberId", "publicUserId"]) {
      const qSnap = await db
        .collection("public_profiles")
        .where(field, "in", candidates.slice(0, 10))
        .limit(1)
        .get();
      if (!qSnap.empty) {
        foundUid = qSnap.docs[0].id;
        foundRaw = qSnap.docs[0].data();
        break;
      }
    }
  }

  // 4. Legacy fallback query on users (Admin SDK reads server-side, returns ONLY sanitized public fields!)
  if (!foundUid) {
    for (const field of ["memberId", "publicUserId"]) {
      const qSnap = await db
        .collection("users")
        .where(field, "in", candidates.slice(0, 10))
        .limit(1)
        .get();
      if (!qSnap.empty) {
        foundUid = qSnap.docs[0].id;
        foundRaw = qSnap.docs[0].data();
        // Self-heal public projection for legacy user
        await syncPublicProjection(foundUid, foundRaw).catch(() => {});
        break;
      }
    }
  }

  // 5. Admin-only extended lookup by Firebase UID or exact displayName
  if (!foundUid && callerIsAdmin) {
    const byUidSnap = await db.collection("users").doc(rawQuery).get();
    if (byUidSnap.exists) {
      foundUid = byUidSnap.id;
      foundRaw = byUidSnap.data();
    } else {
      const byNameSnap = await db
        .collection("users")
        .where("displayName", "==", rawQuery)
        .limit(1)
        .get();
      if (!byNameSnap.empty) {
        foundUid = byNameSnap.docs[0].id;
        foundRaw = byNameSnap.docs[0].data();
      }
    }
  }

  if (!foundUid) {
    return { found: false, isSelf: false, profile: null };
  }

  // Prevent regular users from searching their own Member ID
  if (!callerIsAdmin && foundUid === callerUid) {
    return {
      found: false,
      isSelf: true,
      profile: null,
      message: "You cannot search for your own Member ID.",
    };
  }

  // Fetch authoritative source doc if not loaded yet
  if (!foundRaw) {
    const pubSnap = await db.collection("public_profiles").doc(foundUid).get();
    if (pubSnap.exists) {
      foundRaw = pubSnap.data();
    } else {
      const userSnap = await db.collection("users").doc(foundUid).get();
      if (userSnap.exists) {
        foundRaw = userSnap.data();
        await syncPublicProjection(foundUid, foundRaw).catch(() => {});
      }
    }
  }

  if (!foundRaw) {
    return { found: false, isSelf: false, profile: null };
  }

  const sanitized = sanitizePublicProfile(foundUid, foundRaw);

  // Exclude disabled/banned/suspended or blocked users for non-admin searchers
  if (!callerIsAdmin) {
    if (sanitized.accountStatus !== "active") {
      return { found: false, isSelf: false, profile: null };
    }
    if (await isBlockedPair(callerUid, foundUid)) {
      return { found: false, isSelf: false, profile: null };
    }
  }

  // Relationship metadata for UI action state
  const mId = sortedMatchId(callerUid, foundUid);
  const [matchSnap, sentReqSnap, recvReqSnap] = await Promise.all([
    db.collection("matches").doc(mId).get(),
    db.collection("match_requests").doc(`${callerUid}_${foundUid}`).get(),
    db.collection("match_requests").doc(`${foundUid}_${callerUid}`).get(),
  ]);

  return {
    found: true,
    isSelf: false,
    profile: sanitized,
    relationship: {
      isMatched: matchSnap.exists,
      matchId: matchSnap.exists ? mId : "",
      sentRequestStatus: sentReqSnap.exists ? sentReqSnap.data()?.status || "" : "",
      receivedRequestStatus: recvReqSnap.exists ? recvReqSnap.data()?.status || "" : "",
    },
  };
});

exports.getPublicProfile = onCall(async (request) => {
  const callerUid = assertAuthenticated(request);
  const targetUid = String(request.data?.targetUid || "").trim();
  if (!targetUid) {
    throw new HttpsError("invalid-argument", "targetUid is required.");
  }

  const callerIsAdmin = await isTrustedAdmin(request.auth);
  if (!callerIsAdmin && targetUid !== callerUid && (await isBlockedPair(callerUid, targetUid))) {
    throw new HttpsError("permission-denied", "Profile is unavailable.");
  }

  let raw = null;
  const pubSnap = await db.collection("public_profiles").doc(targetUid).get();
  if (pubSnap.exists) {
    raw = pubSnap.data();
  } else {
    const userSnap = await db.collection("users").doc(targetUid).get();
    if (userSnap.exists) {
      raw = userSnap.data();
      await syncPublicProjection(targetUid, raw).catch(() => {});
    }
  }

  if (!raw) {
    throw new HttpsError("not-found", "Profile not found.");
  }

  return { profile: sanitizePublicProfile(targetUid, raw) };
});

// =============================================================================
// 3. SMART DISCOVER PROFILE ROTATION (10/day IST, Gender-Locked, 7-day Boost)
// =============================================================================

exports.getDiscoverRecommendations = onCall(async (request) => {
  const callerUid = assertAuthenticated(request);
  const callerIsAdmin = await isTrustedAdmin(request.auth);
  const excludeIdsInput = Array.isArray(request.data?.excludeIds)
    ? request.data.excludeIds.filter((x) => typeof x === "string" && x.length > 0).slice(0, 50)
    : [];
  const requestedCount = Math.min(
    DAILY_DISCOVER_IMPRESSION_LIMIT,
    Math.max(1, Number(request.data?.batchSize || DAILY_DISCOVER_IMPRESSION_LIMIT))
  );

  // 1. Read caller's authoritative profile from Firestore (NEVER trust client-supplied gender!)
  const callerSnap = await db.collection("users").doc(callerUid).get();
  if (!callerSnap.exists) {
    throw new HttpsError("failed-precondition", "Complete your profile to use Discover.");
  }
  const callerData = callerSnap.data() || {};
  if (callerData.accountStatus && callerData.accountStatus !== "active") {
    throw new HttpsError("permission-denied", "Account is not active.");
  }

  // Server-side gender enforcement (Male -> Female+Other, Female -> Male+Other, Other -> consistent policy)
  const targetGenders = getTargetGenderValues(callerData.gender, callerData.datingPreference);
  if (targetGenders.length === 0) {
    return {
      profiles: [],
      remainingDailyImpressions: 0,
      dailyLimit: DAILY_DISCOVER_IMPRESSION_LIMIT,
      usedToday: 0,
      limitReached: false,
      dateKey: getAsiaKolkataDateKey(),
      isUnlimited: callerIsAdmin,
      message: "Please select Male, Female, or Non-binary in your profile to discover compatible members.",
    };
  }

  const nowMs = Date.now();
  const dateKey = getAsiaKolkataDateKey(new Date(nowMs));
  const usageRef = db.collection("users").doc(callerUid).collection("daily_usage").doc(dateKey);
  const usageSnap = await usageRef.get();
  const usageData = usageSnap.exists ? usageSnap.data() || {} : {};
  const usedToday = Number(usageData.discoverImpressionsCount || 0);
  const shownTodayArray = Array.isArray(usageData.discoverShownIds) ? usageData.discoverShownIds : [];
  const alreadyShownTodaySet = new Set(shownTodayArray);

  if (!callerIsAdmin && usedToday >= DAILY_DISCOVER_IMPRESSION_LIMIT) {
    return {
      profiles: [],
      remainingDailyImpressions: 0,
      dailyLimit: DAILY_DISCOVER_IMPRESSION_LIMIT,
      usedToday,
      limitReached: true,
      dateKey,
      isUnlimited: false,
      message: `You have viewed all ${DAILY_DISCOVER_IMPRESSION_LIMIT} new recommendations for today. Fresh profiles unlock at 12:00 AM IST.`,
    };
  }

  const remainingQuota = callerIsAdmin
    ? requestedCount
    : Math.min(requestedCount, DAILY_DISCOVER_IMPRESSION_LIMIT - usedToday);

  // 2. Build exclusion set (self, 48h active rejections, both-direction blocks, matches, pending/accepted requests, likes)
  const excluded = new Set([callerUid, ...excludeIdsInput]);

  const [
    rejectionsSnap,
    blockedByMeSnap,
    blockedMeSnap,
    matchesSnap,
    sentReqSnap,
    recvReqSnap,
    likesSnap,
    historySnap,
  ] = await Promise.all([
    db.collection("rejections").where("rejectorUid", "==", callerUid).get(),
    db.collection("blocks").where("blockerUid", "==", callerUid).get(),
    db.collection("blocks").where("blockedUid", "==", callerUid).get(),
    db.collection("matches").where("users", "array-contains", callerUid).get(),
    db.collection("match_requests").where("senderId", "==", callerUid).get(),
    db.collection("match_requests").where("receiverId", "==", callerUid).get(),
    db.collection("likes").where("fromUserId", "==", callerUid).get(),
    db
      .collection("users")
      .doc(callerUid)
      .collection("discover_history")
      .orderBy("lastShownAt", "desc")
      .limit(300)
      .get(),
  ]);

  rejectionsSnap.forEach((doc) => {
    const d = doc.data() || {};
    const expMs = toEpochMillis(d.expiresAt);
    if (d.rejectedUid && expMs > nowMs) {
      excluded.add(d.rejectedUid);
    }
  });
  blockedByMeSnap.forEach((doc) => {
    if (doc.data()?.blockedUid) excluded.add(doc.data().blockedUid);
  });
  blockedMeSnap.forEach((doc) => {
    if (doc.data()?.blockerUid) excluded.add(doc.data().blockerUid);
  });
  matchesSnap.forEach((doc) => {
    const d = doc.data() || {};
    const other = d.user1Id === callerUid ? d.user2Id : d.user1Id;
    if (other) excluded.add(other);
  });
  sentReqSnap.forEach((doc) => {
    const d = doc.data() || {};
    if (d.receiverId && (d.status === "pending" || d.status === "accepted")) {
      excluded.add(d.receiverId);
    }
  });
  recvReqSnap.forEach((doc) => {
    const d = doc.data() || {};
    if (d.senderId && (d.status === "pending" || d.status === "accepted")) {
      excluded.add(d.senderId);
    }
  });
  likesSnap.forEach((doc) => {
    if (doc.data()?.toUserId) excluded.add(doc.data().toUserId);
  });

  const historyMap = new Map();
  historySnap.forEach((doc) => {
    const d = doc.data() || {};
    historyMap.set(doc.id, {
      shownCount: Number(d.shownCount || 1),
      lastShownMs: toEpochMillis(d.lastShownAt),
    });
  });

  // 3. Paginated indexed queries (up to 3 pages of 60 docs — never downloads entire collection!)
  const eligibleCandidates = [];
  const seenCandidateIds = new Set();

  async function scanCollection(collectionName) {
    let cursor = null;
    let useSimplePagination = false;
    for (let page = 0; page < 3 && eligibleCandidates.length < remainingQuota * 4; page++) {
      let snap;
      if (!useSimplePagination) {
        try {
          let q = db
            .collection(collectionName)
            .where("accountStatus", "==", "active")
            .where("profileCompleted", "==", true)
            .where("gender", "in", targetGenders)
            .orderBy("createdAt", "desc")
            .limit(60);
          if (cursor) {
            q = q.startAfter(cursor);
          }
          snap = await q.get();
        } catch (indexErr) {
          logger.warn(`Discover indexed query fallback on ${collectionName}:`, indexErr?.message || indexErr);
          useSimplePagination = true;
          cursor = null;
        }
      }

      if (useSimplePagination) {
        let q = db
          .collection(collectionName)
          .where("profileCompleted", "==", true)
          .limit(60);
        if (cursor) {
          q = q.startAfter(cursor);
        }
        snap = await q.get();
      }

      if (!snap || snap.empty) break;

      for (const doc of snap.docs) {
        const uid = doc.id;
        if (excluded.has(uid) || seenCandidateIds.has(uid)) continue;
        const raw = doc.data() || {};
        if (raw.accountStatus && String(raw.accountStatus).toLowerCase() !== "active") continue;
        const pub = sanitizePublicProfile(uid, raw);
        if (
          pub.profileCompleted &&
          pub.profilePhotoUrls.length >= 1 &&
          pub.displayName.length > 0 &&
          pub.age >= 18 &&
          normalizeGenderCategory(pub.gender) !== null &&
          targetGenders.some((g) => g.toLowerCase() === pub.gender.toLowerCase())
        ) {
          seenCandidateIds.add(uid);
          eligibleCandidates.push(pub);
        }
      }

      cursor = snap.docs[snap.docs.length - 1];
      if (snap.docs.length < 60) break;
    }
  }

  // Primary: query sanitized public_profiles
  await scanCollection("public_profiles");

  // Legacy safety net: if public_profiles doesn't have enough yet (pre-migration users), scan indexed users
  if (eligibleCandidates.length < remainingQuota) {
    await scanCollection("users");
  }

  // 4. Smart rotation selection (7-day new-user boost + fair mix + deduplication)
  let selected = selectDiscoverBatch({
    candidates: eligibleCandidates,
    historyMap,
    alreadyShownTodaySet,
    sessionExcludeSet: new Set(excludeIdsInput),
    limit: remainingQuota,
    nowMs,
  });

  // If the eligible pool is small and all eligible un-acted users were already seen earlier today,
  // allow returning those remaining eligible un-acted candidates without double-charging quota.
  if (selected.length === 0 && eligibleCandidates.length > 0) {
    selected = selectDiscoverBatch({
      candidates: eligibleCandidates,
      historyMap,
      alreadyShownTodaySet: new Set(),
      sessionExcludeSet: new Set(),
      limit: remainingQuota,
      nowMs,
    });
  }

  // 5. Record impressions atomically in daily_usage & discover_history (only count newly shown IDs)
  const newlyShownIds = selected
    .map((p) => p.userId)
    .filter((id) => !alreadyShownTodaySet.has(id));
  if (newlyShownIds.length > 0) {
    const nowTs = admin.firestore.FieldValue.serverTimestamp();
    const batch = db.batch();

    batch.set(
      usageRef,
      {
        dateKey,
        discoverImpressionsCount: admin.firestore.FieldValue.increment(newlyShownIds.length),
        discoverShownIds: admin.firestore.FieldValue.arrayUnion(...newlyShownIds),
        updatedAt: nowTs,
      },
      { merge: true }
    );

    for (const p of selected) {
      if (!newlyShownIds.includes(p.userId)) continue;
      const hRef = db.collection("users").doc(callerUid).collection("discover_history").doc(p.userId);
      const prev = historyMap.get(p.userId);
      const historyPayload = {
        targetUid: p.userId,
        shownCount: (prev?.shownCount || 0) + 1,
        lastShownAt: nowTs,
        lastDateKey: dateKey,
      };
      if (!prev) {
        historyPayload.firstShownAt = nowTs;
      }
      batch.set(hRef, historyPayload, { merge: true });
    }

    await batch.commit();
  }

  const newUsedToday = usedToday + newlyShownIds.length;
  const remainingAfter = callerIsAdmin
    ? DAILY_DISCOVER_IMPRESSION_LIMIT
    : Math.max(0, DAILY_DISCOVER_IMPRESSION_LIMIT - newUsedToday);

  return {
    profiles: selected,
    remainingDailyImpressions: remainingAfter,
    dailyLimit: DAILY_DISCOVER_IMPRESSION_LIMIT,
    usedToday: newUsedToday,
    limitReached: !callerIsAdmin && remainingAfter <= 0,
    dateKey,
    isUnlimited: callerIsAdmin,
    message:
      selected.length === 0
        ? "No new compatible profiles are available right now. Check back later or refresh."
        : "",
  };
});

// =============================================================================
// 4. TRANSACTIONAL MATCH REQUEST SYSTEM (Accept / Reject / 48h Cooldown)
// =============================================================================

exports.sendMatchRequest = onCall(async (request) => {
  const myUid = assertAuthenticated(request);
  const targetUid = String(request.data?.targetUid || "").trim();
  const likeType = ["like", "superlike", "super_like"].includes(request.data?.type)
    ? request.data.type
    : "like";

  if (!targetUid || targetUid === myUid) {
    throw new HttpsError("invalid-argument", "Cannot send a match request to yourself.");
  }

  if (await isBlockedPair(myUid, targetUid)) {
    throw new HttpsError("permission-denied", "Cannot interact with this user.");
  }

  const matchId = sortedMatchId(myUid, targetUid);
  const reqId = `${myUid}_${targetUid}`;
  const reverseReqId = `${targetUid}_${myUid}`;

  const result = await db.runTransaction(async (tx) => {
    const myUserRef = db.collection("users").doc(myUid);
    const targetUserRef = db.collection("users").doc(targetUid);
    const matchRef = db.collection("matches").doc(matchId);
    const reqRef = db.collection("match_requests").doc(reqId);
    const reverseReqRef = db.collection("match_requests").doc(reverseReqId);
    const reverseLikeRef = db.collection("likes").doc(reverseReqId);

    const [mySnap, targetSnap, matchSnap, reqSnap, reverseReqSnap, reverseLikeSnap] =
      await Promise.all([
        tx.get(myUserRef),
        tx.get(targetUserRef),
        tx.get(matchRef),
        tx.get(reqRef),
        tx.get(reverseReqRef),
        tx.get(reverseLikeRef),
      ]);

    if (!mySnap.exists) {
      throw new HttpsError("failed-precondition", "Your profile is not found.");
    }
    if (!targetSnap.exists) {
      throw new HttpsError("not-found", "Target user not found.");
    }
    const myData = mySnap.data() || {};
    const targetData = targetSnap.data() || {};
    if (myData.accountStatus && myData.accountStatus !== "active") {
      throw new HttpsError("permission-denied", "Your account is not active.");
    }
    if (targetData.accountStatus && targetData.accountStatus !== "active") {
      throw new HttpsError("failed-precondition", "This user is unavailable.");
    }

    if (matchSnap.exists) {
      throw new HttpsError("already-exists", `You are already matched with ${targetData.displayName || "this user"}.`);
    }

    if (reqSnap.exists && reqSnap.data()?.status === "pending") {
      throw new HttpsError("already-exists", "Match request is already pending.");
    }

    const nowTs = admin.firestore.FieldValue.serverTimestamp();
    const myPhotos = extractPhotoUrls(myData);
    const targetPhotos = extractPhotoUrls(targetData);
    const myName = String(myData.displayName || "Someone").trim();
    const targetName = String(targetData.displayName || "Member").trim();

    const myMemberId = String(myData.memberId || myData.publicUserId || "").trim();
    const targetMemberId = String(targetData.memberId || targetData.publicUserId || "").trim();

    const isMutual =
      (reverseReqSnap.exists && reverseReqSnap.data()?.status === "pending") ||
      reverseLikeSnap.exists;

    if (isMutual) {
      // Create ONE unique mutual match atomically
      tx.set(matchRef, {
        id: matchId,
        user1Id: myUid < targetUid ? myUid : targetUid,
        user2Id: myUid < targetUid ? targetUid : myUid,
        user1Name: myUid < targetUid ? myName : targetName,
        user2Name: myUid < targetUid ? targetName : myName,
        user1Photo: myUid < targetUid ? myPhotos[0] || "" : targetPhotos[0] || "",
        user2Photo: myUid < targetUid ? targetPhotos[0] || "" : myPhotos[0] || "",
        user1MemberId: myUid < targetUid ? myMemberId : targetMemberId,
        user2MemberId: myUid < targetUid ? targetMemberId : myMemberId,
        users: myUid < targetUid ? [myUid, targetUid] : [targetUid, myUid],
        lastMessage: "",
        lastMessageSenderId: "",
        unreadCounts: { [myUid]: 0, [targetUid]: 0 },
        lastMessageTimestamp: nowTs,
        createdAt: nowTs,
      });

      if (reverseReqSnap.exists) {
        tx.update(reverseReqRef, { status: "accepted", updatedAt: nowTs });
      }
      tx.set(reqRef, {
        id: reqId,
        senderId: myUid,
        receiverId: targetUid,
        senderName: myName,
        senderPhotoUrl: myPhotos[0] || "",
        senderAge: Number(myData.age || 0),
        senderCity: String(myData.city || ""),
        senderBio: String(myData.bio || ""),
        status: "accepted",
        createdAt: nowTs,
        updatedAt: nowTs,
      });

      const n1Ref = db.collection("users").doc(targetUid).collection("notifications").doc();
      tx.set(n1Ref, {
        id: n1Ref.id,
        userId: targetUid,
        title: "New Match!",
        message: `${myName} matched with you! Start a conversation now.`,
        type: "match_accepted",
        targetId: matchId,
        senderName: myName,
        senderPhotoUrl: myPhotos[0] || "",
        read: false,
        delivered: false,
        deliveryStatus: "saved",
        ...buildNotificationLifecycleFields("match_accepted"),
        createdAt: nowTs,
      });

      const n2Ref = db.collection("users").doc(myUid).collection("notifications").doc();
      tx.set(n2Ref, {
        id: n2Ref.id,
        userId: myUid,
        title: "New Match!",
        message: `You matched with ${targetName}! Start a conversation now.`,
        type: "match_accepted",
        targetId: matchId,
        senderName: targetName,
        senderPhotoUrl: targetPhotos[0] || "",
        read: false,
        delivered: false,
        deliveryStatus: "saved",
        ...buildNotificationLifecycleFields("match_accepted"),
        createdAt: nowTs,
      });

      return { isMutual: true, matchId };
    }

    // Create pending match request + like + recipient notification
    tx.set(reqRef, {
      id: reqId,
      senderId: myUid,
      receiverId: targetUid,
      senderName: myName,
      senderPhotoUrl: myPhotos[0] || "",
      senderAge: Number(myData.age || 0),
      senderCity: String(myData.city || ""),
      senderBio: String(myData.bio || ""),
      status: "pending",
      createdAt: nowTs,
      updatedAt: nowTs,
    });

    tx.set(db.collection("likes").doc(reqId), {
      id: reqId,
      fromUserId: myUid,
      toUserId: targetUid,
      type: likeType,
      createdAt: nowTs,
    });

    const notifRef = db.collection("users").doc(targetUid).collection("notifications").doc();
    tx.set(notifRef, {
      id: notifRef.id,
      userId: targetUid,
      title: "New Match Request",
      message: `${myName} sent you a match request.`,
      type: "match_request",
      targetId: myUid,
      senderName: myName,
      senderPhotoUrl: myPhotos[0] || "",
      read: false,
      delivered: false,
      deliveryStatus: "saved",
      actionStatus: "pending",
      ...buildNotificationLifecycleFields("match_request", "pending"),
      createdAt: nowTs,
    });

    return { isMutual: false, matchId: "" };
  });

  return result;
});

exports.respondToMatchRequest = onCall(async (request) => {
  const myUid = assertAuthenticated(request);
  const senderUid = String(request.data?.senderUid || "").trim();
  const action = String(request.data?.action || "").trim().toLowerCase();
  const notificationId = String(request.data?.notificationId || "").trim();

  if (!senderUid || senderUid === myUid) {
    throw new HttpsError("invalid-argument", "Valid senderUid is required.");
  }
  if (action !== "accept" && action !== "reject") {
    throw new HttpsError("invalid-argument", "Action must be 'accept' or 'reject'.");
  }

  const reqId = `${senderUid}_${myUid}`;
  const reverseReqId = `${myUid}_${senderUid}`;
  const matchId = sortedMatchId(myUid, senderUid);

  if (action === "accept" && (await isBlockedPair(myUid, senderUid))) {
    throw new HttpsError("permission-denied", "Cannot accept request from a blocked user.");
  }

  const response = await db.runTransaction(async (tx) => {
    const reqRef = db.collection("match_requests").doc(reqId);
    const reverseReqRef = db.collection("match_requests").doc(reverseReqId);
    const matchRef = db.collection("matches").doc(matchId);
    const myUserRef = db.collection("users").doc(myUid);
    const senderUserRef = db.collection("users").doc(senderUid);

    const [reqSnap, reverseReqSnap, matchSnap, mySnap, senderSnap] = await Promise.all([
      tx.get(reqRef),
      tx.get(reverseReqRef),
      tx.get(matchRef),
      tx.get(myUserRef),
      tx.get(senderUserRef),
    ]);

    if (!reqSnap.exists) {
      throw new HttpsError("not-found", "Match request not found.");
    }
    const reqData = reqSnap.data() || {};
    if (reqData.receiverId !== myUid) {
      throw new HttpsError("permission-denied", "You can only respond to requests sent to you.");
    }
    if (reqData.status !== "pending") {
      if (action === "accept" && reqData.status === "accepted" && matchSnap.exists) {
        return { status: "accepted", matchId };
      }
      throw new HttpsError("failed-precondition", `Match request was already ${reqData.status}.`);
    }

    const nowMs = Date.now();
    const nowTs = admin.firestore.FieldValue.serverTimestamp();
    const myData = mySnap.exists ? mySnap.data() || {} : {};
    const senderData = senderSnap.exists ? senderSnap.data() || {} : {};
    const myName = String(myData.displayName || "Member").trim();
    const senderName = String(senderData.displayName || reqData.senderName || "Member").trim();
    const myPhoto = extractPhotoUrls(myData)[0] || "";
    const senderPhoto = extractPhotoUrls(senderData)[0] || String(reqData.senderPhotoUrl || "");
    const myMemberId = String(myData.memberId || myData.publicUserId || "").trim();
    const senderMemberId = String(senderData.memberId || senderData.publicUserId || "").trim();

    if (action === "accept") {
      if (!matchSnap.exists) {
        const u1 = myUid < senderUid ? myUid : senderUid;
        const u2 = myUid < senderUid ? senderUid : myUid;
        tx.set(matchRef, {
          id: matchId,
          user1Id: u1,
          user2Id: u2,
          user1Name: u1 === myUid ? myName : senderName,
          user2Name: u2 === myUid ? myName : senderName,
          user1Photo: u1 === myUid ? myPhoto : senderPhoto,
          user2Photo: u2 === myUid ? myPhoto : senderPhoto,
          user1MemberId: u1 === myUid ? myMemberId : senderMemberId,
          user2MemberId: u2 === myUid ? myMemberId : senderMemberId,
          users: [u1, u2],
          lastMessage: "",
          lastMessageSenderId: "",
          unreadCounts: { [myUid]: 0, [senderUid]: 0 },
          lastMessageTimestamp: nowTs,
          createdAt: nowTs,
        });
      }

      tx.update(reqRef, { status: "accepted", updatedAt: nowTs });
      if (reverseReqSnap.exists) {
        tx.update(reverseReqRef, { status: "accepted", updatedAt: nowTs });
      }

      if (notificationId) {
        const notifRef = db.collection("users").doc(myUid).collection("notifications").doc(notificationId);
        tx.set(
          notifRef,
          { read: true, deliveryStatus: "read", actionStatus: "accepted", readAt: nowTs },
          { merge: true }
        );
      }

      // Notify BOTH users about the mutual match (permanent, never expires)
      const senderNotifRef = db.collection("users").doc(senderUid).collection("notifications").doc();
      tx.set(senderNotifRef, {
        id: senderNotifRef.id,
        userId: senderUid,
        title: "Match Accepted!",
        message: `${myName} accepted your match request! Start a conversation now.`,
        type: "match_accepted",
        targetId: matchId,
        senderName: myName,
        senderPhotoUrl: myPhoto,
        read: false,
        delivered: false,
        deliveryStatus: "saved",
        ...buildNotificationLifecycleFields("match_accepted", "", nowMs),
        createdAt: nowTs,
      });

      const receiverNotifRef = db.collection("users").doc(myUid).collection("notifications").doc();
      tx.set(receiverNotifRef, {
        id: receiverNotifRef.id,
        userId: myUid,
        title: "New Match!",
        message: `You and ${senderName} are now matched! Start a conversation.`,
        type: "match_accepted",
        targetId: matchId,
        senderName,
        senderPhotoUrl: senderPhoto,
        read: false,
        delivered: false,
        deliveryStatus: "saved",
        ...buildNotificationLifecycleFields("match_accepted", "", nowMs),
        createdAt: nowTs,
      });

      return { status: "accepted", matchId };
    }

    // REJECT: Do NOT create match, hide sender for exactly 48 hours, notify sender
    tx.update(reqRef, { status: "rejected", updatedAt: nowTs });

    const rejectionDocId = `${myUid}_${senderUid}`;
    const expiresAt = admin.firestore.Timestamp.fromMillis(nowMs + REJECTION_COOLDOWN_MS);
    tx.set(db.collection("rejections").doc(rejectionDocId), {
      id: rejectionDocId,
      rejectorUid: myUid,
      rejectedUid: senderUid,
      rejectedAt: nowTs,
      expiresAt,
    });

    if (notificationId) {
      const notifRef = db.collection("users").doc(myUid).collection("notifications").doc(notificationId);
      tx.set(
        notifRef,
        { read: true, deliveryStatus: "read", actionStatus: "rejected", readAt: nowTs },
        { merge: true }
      );
    }

    const declineNotifRef = db.collection("users").doc(senderUid).collection("notifications").doc();
    tx.set(declineNotifRef, {
      id: declineNotifRef.id,
      userId: senderUid,
      title: "Match Request Declined",
      message: DECLINED_REQUEST_MESSAGE,
      type: "match_rejected",
      targetId: myUid,
      senderName: myName,
      senderPhotoUrl: myPhoto,
      read: false,
      delivered: false,
      deliveryStatus: "saved",
      ...buildNotificationLifecycleFields("match_rejected", "", nowMs),
      createdAt: nowTs,
    });

    return { status: "rejected", expiresAtMillis: nowMs + REJECTION_COOLDOWN_MS };
  });

  // Reconcile any remaining pending match_request notifications from senderUid (e.g. if acted on from profile screen)
  try {
    const pendingNotifsSnap = await db
      .collection("users")
      .doc(myUid)
      .collection("notifications")
      .where("type", "==", "match_request")
      .where("targetId", "==", senderUid)
      .get();
    if (!pendingNotifsSnap.empty) {
      const cleanupBatch = db.batch();
      const targetStatus = action === "accept" ? "accepted" : "rejected";
      const nowTs = admin.firestore.FieldValue.serverTimestamp();
      let dirty = false;
      pendingNotifsSnap.forEach((doc) => {
        const d = doc.data() || {};
        if (d.actionStatus !== targetStatus || d.read !== true) {
          cleanupBatch.set(
            doc.ref,
            { read: true, deliveryStatus: "read", actionStatus: targetStatus, readAt: nowTs },
            { merge: true }
          );
          dirty = true;
        }
      });
      if (dirty) {
        await cleanupBatch.commit();
      }
    }
  } catch (cleanupErr) {
    logger.warn("respondToMatchRequest notification reconciliation warning:", cleanupErr?.message || cleanupErr);
  }

  return response;
});

// =============================================================================
// 5. SERVER-ENFORCED DAILY MESSAGE QUOTA (20/day Asia/Kolkata, Atomic)
// =============================================================================

exports.sendChatMessage = onCall(async (request) => {
  const myUid = assertAuthenticated(request);
  const matchId = String(request.data?.matchId || "").trim();
  const text = String(request.data?.text || "").trim();
  const imageUrl = String(request.data?.imageUrl || "").trim();

  if (!matchId) {
    throw new HttpsError("invalid-argument", "matchId is required.");
  }
  if (!text && !imageUrl) {
    throw new HttpsError("invalid-argument", "Message cannot be empty.");
  }
  if (text.length > 4000) {
    throw new HttpsError("invalid-argument", "Message exceeds maximum length of 4000 characters.");
  }
  if (imageUrl.length > 1500) {
    throw new HttpsError("invalid-argument", "Image URL exceeds maximum length.");
  }

  const callerIsAdmin = await isTrustedAdmin(request.auth);
  const dateKey = getAsiaKolkataDateKey();

  const matchRef = db.collection("matches").doc(matchId);
  const userRef = db.collection("users").doc(myUid);
  const usageRef = db.collection("users").doc(myUid).collection("daily_usage").doc(dateKey);

  // Verify user account & match before transaction
  const [userSnap, matchSnapPre] = await Promise.all([userRef.get(), matchRef.get()]);
  if (!callerIsAdmin && userSnap.exists && userSnap.data()?.accountStatus && userSnap.data().accountStatus !== "active") {
    throw new HttpsError("permission-denied", "Your account is suspended or banned.");
  }
  if (!matchSnapPre.exists) {
    throw new HttpsError("not-found", "Conversation not found.");
  }
  const matchPre = matchSnapPre.data() || {};
  const participants = Array.isArray(matchPre.users)
    ? matchPre.users
    : [matchPre.user1Id, matchPre.user2Id].filter(Boolean);

  if (!callerIsAdmin && !participants.includes(myUid)) {
    throw new HttpsError("permission-denied", "You are not a participant in this conversation.");
  }

  const recipientUid = participants.find((u) => u && u !== myUid) || "";
  if (!callerIsAdmin && recipientUid && (await isBlockedPair(myUid, recipientUid))) {
    throw new HttpsError("permission-denied", "Messaging is unavailable because this user is blocked.");
  }

  // Atomic transaction: verify quota + create message + update match + increment quota.
  // If any step fails, quota is NOT incremented.
  const txResult = await db.runTransaction(async (tx) => {
    const [usageSnap, freshMatchSnap] = await Promise.all([tx.get(usageRef), tx.get(matchRef)]);
    if (!freshMatchSnap.exists) {
      throw new HttpsError("not-found", "Conversation no longer exists.");
    }

    const currentSent = usageSnap.exists ? Number(usageSnap.data()?.messagesSent || 0) : 0;
    if (!callerIsAdmin && currentSent >= DAILY_MESSAGE_LIMIT) {
      throw new HttpsError(
        "resource-exhausted",
        `Daily message limit reached (${DAILY_MESSAGE_LIMIT}/${DAILY_MESSAGE_LIMIT}). Your quota resets at 12:00 AM IST.`
      );
    }

    const msgRef = matchRef.collection("messages").doc();
    const nowTs = admin.firestore.FieldValue.serverTimestamp();
    const nowMs = Date.now();

    tx.set(msgRef, {
      id: msgRef.id,
      matchId,
      senderId: myUid,
      text,
      imageUrl,
      status: "sent",
      deletedForEveryone: false,
      deletedFor: [],
      localTimestamp: nowMs,
      createdAt: nowTs,
    });

    const matchUpdate = {
      lastMessage: text.length > 0 ? text : "Photo",
      lastMessageSenderId: myUid,
      lastMessageTimestamp: nowTs,
    };
    if (recipientUid) {
      matchUpdate[`unreadCounts.${recipientUid}`] = admin.firestore.FieldValue.increment(1);
    }
    tx.update(matchRef, matchUpdate);

    const newCount = currentSent + 1;
    tx.set(
      usageRef,
      {
        dateKey,
        messagesSent: newCount,
        updatedAt: nowTs,
      },
      { merge: true }
    );

    return {
      messageId: msgRef.id,
      messagesSentToday: newCount,
      dailyLimit: DAILY_MESSAGE_LIMIT,
      remainingMessages: callerIsAdmin ? DAILY_MESSAGE_LIMIT : Math.max(0, DAILY_MESSAGE_LIMIT - newCount),
      isUnlimited: callerIsAdmin,
      dateKey,
    };
  });

  return txResult;
});

// =============================================================================
// 6. DAILY VOICE/VIDEO CALL QUOTA FOUNDATION (1 Connected Call/Day Combined, IST)
// =============================================================================

exports.checkDailyCallEligibility = onCall(async (request) => {
  const myUid = assertAuthenticated(request);
  const callerIsAdmin = await isTrustedAdmin(request.auth);
  const dateKey = getAsiaKolkataDateKey();

  if (callerIsAdmin) {
    return {
      allowed: true,
      connectedCallsToday: 0,
      dailyLimit: DAILY_CALL_LIMIT,
      remainingCalls: DAILY_CALL_LIMIT,
      isUnlimited: true,
      dateKey,
      reason: "",
    };
  }

  const usageSnap = await db.collection("users").doc(myUid).collection("daily_usage").doc(dateKey).get();
  const connectedCallsToday = usageSnap.exists ? Number(usageSnap.data()?.connectedCallsCount || 0) : 0;
  const allowed = connectedCallsToday < DAILY_CALL_LIMIT;

  return {
    allowed,
    connectedCallsToday,
    dailyLimit: DAILY_CALL_LIMIT,
    remainingCalls: Math.max(0, DAILY_CALL_LIMIT - connectedCallsToday),
    isUnlimited: false,
    dateKey,
    reason: allowed
      ? ""
      : "Daily call limit reached (1 connected voice or video call per day). Your quota resets at 12:00 AM IST.",
  };
});

/**
 * Records consumption of the combined daily voice/video call quota ONLY when a call
 * is genuinely CONNECTED. Ringing, unanswered, rejected, cancelled, missed, busy,
 * timeout, and failed calls NEVER consume the quota. Idempotent per callId.
 */
exports.recordConnectedCallQuota = onCall(async (request) => {
  const myUid = assertAuthenticated(request);
  const callId = String(request.data?.callId || "").trim();
  if (!callId) {
    throw new HttpsError("invalid-argument", "callId is required.");
  }

  const callRef = db.collection("calls").doc(callId);
  const dateKey = getAsiaKolkataDateKey();

  const preCallSnap = await callRef.get();
  if (!preCallSnap.exists) {
    throw new HttpsError("not-found", "Call session not found.");
  }
  const preCall = preCallSnap.data() || {};
  if (myUid !== preCall.callerUid && myUid !== preCall.receiverUid) {
    throw new HttpsError("permission-denied", "Only call participants can confirm connection.");
  }

  // Check whether the initiating caller is an exempt admin
  const callerUid = preCall.callerUid;
  const callerIsAdmin =
    (callerUid === myUid && (await isTrustedAdmin(request.auth))) ||
    (await db
      .collection("admins")
      .doc(callerUid)
      .get()
      .then((s) => s.exists && s.data()?.active !== false));

  const usageRef = db.collection("users").doc(callerUid).collection("daily_usage").doc(dateKey);

  const result = await db.runTransaction(async (tx) => {
    const [callSnap, usageSnap] = await Promise.all([tx.get(callRef), tx.get(usageRef)]);
    if (!callSnap.exists) {
      throw new HttpsError("not-found", "Call session not found.");
    }
    const callData = callSnap.data() || {};

    // Strictly reject non-connected states (ringing, rejected, missed, cancelled, busy, timeout, failed)
    if (!["active", "accepted"].includes(callData.status)) {
      throw new HttpsError(
        "failed-precondition",
        `Call in status '${callData.status}' is not connected and cannot consume quota.`
      );
    }

    const usageData = usageSnap.exists ? usageSnap.data() || {} : {};
    const countedIds = Array.isArray(usageData.countedCallIds) ? usageData.countedCallIds : [];
    const currentConnectedCount = Number(usageData.connectedCallsCount || 0);

    // Idempotency guard: prevent duplicate counting for the exact same callId
    if (callData.quotaConsumed === true || countedIds.includes(callId)) {
      return {
        recorded: true,
        alreadyCounted: true,
        connectedCallsToday: currentConnectedCount,
        dailyLimit: DAILY_CALL_LIMIT,
        remainingCalls: callerIsAdmin ? DAILY_CALL_LIMIT : Math.max(0, DAILY_CALL_LIMIT - currentConnectedCount),
        isUnlimited: callerIsAdmin,
        dateKey: callData.quotaConsumedDateKey || dateKey,
      };
    }

    if (!callerIsAdmin && currentConnectedCount >= DAILY_CALL_LIMIT) {
      throw new HttpsError(
        "resource-exhausted",
        "Daily call limit reached (1 connected voice or video call per day). Resets at 12:00 AM IST."
      );
    }

    const nowTs = admin.firestore.FieldValue.serverTimestamp();
    const newCount = currentConnectedCount + 1;

    tx.update(callRef, {
      quotaConsumed: true,
      quotaConsumedDateKey: dateKey,
      callConnected: true,
      connectedAt: nowTs,
    });

    tx.set(
      usageRef,
      {
        dateKey,
        connectedCallsCount: newCount,
        countedCallIds: admin.firestore.FieldValue.arrayUnion(callId),
        lastConnectedCallId: callId,
        lastConnectedCallType: callData.callType || "voice",
        updatedAt: nowTs,
      },
      { merge: true }
    );

    return {
      recorded: true,
      alreadyCounted: false,
      connectedCallsToday: newCount,
      dailyLimit: DAILY_CALL_LIMIT,
      remainingCalls: callerIsAdmin ? DAILY_CALL_LIMIT : Math.max(0, DAILY_CALL_LIMIT - newCount),
      isUnlimited: callerIsAdmin,
      dateKey,
    };
  });

  return result;
});

// =============================================================================
// 7. TRUSTED ADMIN VERIFICATION, STATS AGGREGATION & LEGACY BACKFILL
// =============================================================================

exports.verifyAdminAccess = onCall(async (request) => {
  if (!request.auth || !request.auth.uid) {
    return { isAdmin: false };
  }
  const ok = await isTrustedAdmin(request.auth);
  return { isAdmin: ok };
});

exports.getAdminDashboardStats = onCall(async (request) => {
  await assertIsAdmin(request.auth);

  const [
    totalUsersAgg,
    activeUsersAgg,
    completedUsersAgg,
    maleUsersAgg,
    femaleUsersAgg,
    matchesAgg,
    reportsAgg,
    activeCallsAgg,
  ] = await Promise.all([
    db.collection("users").count().get(),
    db.collection("users").where("accountStatus", "==", "active").count().get(),
    db.collection("users").where("profileCompleted", "==", true).count().get(),
    db.collection("users").where("gender", "in", ["Man", "Male", "Men"]).count().get(),
    db.collection("users").where("gender", "in", ["Woman", "Female", "Women"]).count().get(),
    db.collection("matches").count().get(),
    db.collection("reports").where("status", "==", "pending").count().get(),
    db.collection("calls").where("status", "in", ["ringing", "active"]).count().get(),
  ]);

  const totalUsers = totalUsersAgg.data().count;
  const completedProfiles = completedUsersAgg.data().count;

  return {
    totalUsers,
    activeUsers: activeUsersAgg.data().count,
    completedProfiles,
    incompleteProfiles: Math.max(0, totalUsers - completedProfiles),
    maleCount: maleUsersAgg.data().count,
    femaleCount: femaleUsersAgg.data().count,
    matchesCount: matchesAgg.data().count,
    pendingReportsCount: reportsAgg.data().count,
    activeCallsCount: activeCallsAgg.data().count,
  };
});

/**
 * Admin-only paginated backfill for legacy pre-update users -> public_profiles, public_user_index, member_ids.
 */
exports.backfillPublicProfiles = onCall(async (request) => {
  await assertIsAdmin(request.auth);
  const pageSize = Math.min(200, Math.max(10, Number(request.data?.pageSize || 100)));
  const startAfterUid = typeof request.data?.startAfterUid === "string" ? request.data.startAfterUid : "";

  let q = db.collection("users").orderBy(admin.firestore.FieldPath.documentId()).limit(pageSize);
  if (startAfterUid) {
    q = q.startAfter(startAfterUid);
  }

  const snap = await q.get();
  let synced = 0;
  for (const doc of snap.docs) {
    await syncPublicProjection(doc.id, doc.data() || {});
    synced++;
  }

  const lastDocId = snap.docs.length > 0 ? snap.docs[snap.docs.length - 1].id : "";
  return {
    syncedCount: synced,
    hasMore: snap.docs.length === pageSize,
    lastDocId,
  };
});

/**
 * Automatic Trigger: Keeps /public_profiles/{uid} & /public_user_index/{memberId}
 * synchronized with approved public fields ONLY whenever /users/{uid} is created or updated.
 */
exports.onUserDocumentWritten = onDocumentWritten("users/{userId}", async (event) => {
  const { userId } = event.params;
  const beforeSnap = event.data?.before;
  const afterSnap = event.data?.after;

  if (!afterSnap || !afterSnap.exists) {
    // User deleted -> remove public profile
    await db.collection("public_profiles").doc(userId).delete().catch(() => {});
    return;
  }

  const beforeData = beforeSnap && beforeSnap.exists ? beforeSnap.data() || {} : null;
  const afterData = afterSnap.data() || {};

  try {
    await syncPublicProjection(userId, afterData);
  } catch (err) {
    logger.error("onUserDocumentWritten sync failed", { userId, err: err.message });
  }

  // Deliver the one-time Welcome notification ONLY when a brand-new account completes onboarding
  const isNewlyCompletedAccount =
    afterData.profileCompleted === true &&
    afterData.welcomeNotificationSent !== true &&
    (!beforeData || beforeData.profileCompleted !== true);

  if (isNewlyCompletedAccount) {
    const welcomeId = `welcome_${userId}`;
    const userRef = db.collection("users").doc(userId);
    const welcomeRef = userRef.collection("notifications").doc(welcomeId);
    try {
      await db.runTransaction(async (tx) => {
        const [uSnap, wSnap] = await Promise.all([tx.get(userRef), tx.get(welcomeRef)]);
        const latestUser = uSnap.exists ? uSnap.data() || {} : {};
        if (latestUser.welcomeNotificationSent === true || wSnap.exists) {
          if (latestUser.welcomeNotificationSent !== true) {
            tx.set(userRef, { welcomeNotificationSent: true }, { merge: true });
          }
          return;
        }
        const nowTs = admin.firestore.FieldValue.serverTimestamp();
        tx.set(welcomeRef, {
          id: welcomeId,
          userId,
          title: WELCOME_NOTIFICATION_TITLE,
          message: WELCOME_NOTIFICATION_MESSAGE,
          type: "welcome",
          targetId: userId,
          senderName: "Mini Match",
          senderPhotoUrl: "",
          read: false,
          delivered: false,
          deliveryStatus: "saved",
          ...buildNotificationLifecycleFields("welcome"),
          createdAt: nowTs,
        });
        tx.set(userRef, { welcomeNotificationSent: true }, { merge: true });
      });
    } catch (err) {
      logger.error("onUserDocumentWritten welcome notification failed", { userId, err: err.message });
    }
  }
});

// =============================================================================
// 8. FCM PUSH NOTIFICATIONS & ADMIN BROADCAST FAN-OUT (Preserved + Enhanced)
// =============================================================================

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

const FOREGROUND_STALE_WINDOW_MS = 75 * 1000;

function isCallNotificationType(type) {
  return ["call", "voice_call", "video_call"].includes(String(type || "").trim().toLowerCase());
}

function isUserActivelyInForeground(userData = {}, nowMs = Date.now()) {
  if (!userData || userData.appState !== "foreground" || userData.isOnline !== true) {
    return false;
  }
  const lastActiveMs = toEpochMillis(userData.lastActiveAt);
  if (!lastActiveMs) return false;
  return nowMs - lastActiveMs >= 0 && nowMs - lastActiveMs < FOREGROUND_STALE_WINDOW_MS;
}

function shouldSuppressPushForForegroundUser(userData = {}, payload = {}, nowMs = Date.now()) {
  const normType = String(payload.type || "").trim().toLowerCase();
  if (isCallNotificationType(normType) || normType === "call_cancel") {
    return false;
  }
  if (!isUserActivelyInForeground(userData, nowMs)) {
    return false;
  }
  if ((normType === "chat" || normType === "message") && payload.targetId) {
    return String(userData.activeChatMatchId || "").trim() === String(payload.targetId || "").trim();
  }
  return false;
}

function buildOrdinaryAndroidPushConfig(payload = {}) {
  const channelId = resolveChannelId(payload.type);
  const notificationConfig = {
    channelId,
    sound: "default",
    visibility: "public",
    priority: [
      "match_request",
      "match_accepted",
      "match_rejected",
      "missed_call",
      "admin_announcement",
      "chat",
      "message",
      "safety",
    ].includes(String(payload.type || "").trim().toLowerCase())
      ? "high"
      : "default",
  };
  if (payload.notificationId) {
    notificationConfig.tag = String(payload.notificationId).slice(0, 128);
  }
  return {
    priority: "high",
    ttl: 86_400_000,
    notification: notificationConfig,
  };
}

function buildCallDataOnlyMulticastMessage(tokens, payload = {}) {
  return {
    tokens,
    data: {
      type: String(payload.type || "voice_call"),
      title: String(payload.title || "Incoming Call").slice(0, 160),
      body: String(payload.body || payload.message || "Incoming call on Mini Match").slice(0, 500),
      targetId: String(payload.targetId || payload.callId || ""),
      callId: String(payload.callId || payload.targetId || ""),
      callerUid: String(payload.callerUid || ""),
      callerName: String(payload.callerName || payload.senderName || "Caller").slice(0, 100),
      callerPhotoUrl: String(payload.callerPhotoUrl || "").slice(0, 1000),
      callType: String(payload.callType || (payload.type === "video_call" ? "video" : "voice")),
      senderName: String(payload.senderName || payload.callerName || "Caller").slice(0, 100),
      senderId: String(payload.senderId || payload.callerUid || ""),
      recipientUid: String(payload.recipientUid || ""),
      notificationId: String(payload.notificationId || ""),
      createdAtMs: String(payload.createdAtMs || Date.now()),
    },
    android: {
      priority: "high",
      ttl: 45_000,
    },
  };
}

function summarizeFcmErrors(response) {
  if (!response || !Array.isArray(response.responses)) return [];
  const codes = new Set();
  for (const res of response.responses) {
    if (!res.success && res.error?.code) {
      codes.add(String(res.error.code));
    }
  }
  return Array.from(codes);
}

async function removeStaleTokensForUser(userRef, staleTokens) {
  if (!staleTokens || staleTokens.length === 0) return;
  await userRef
    .update({
      fcmTokens: admin.firestore.FieldValue.arrayRemove(...staleTokens),
    })
    .catch(() => {});
  await userRef
    .collection("private")
    .doc("account")
    .update({
      fcmTokens: admin.firestore.FieldValue.arrayRemove(...staleTokens),
    })
    .catch(() => {});
}

async function pruneInvalidTokens(userRef, tokens, response) {
  const staleTokens = [];
  response.responses.forEach((res, idx) => {
    if (!res.success) {
      const code = res.error?.code || "";
      if (
        code === "messaging/registration-token-not-registered" ||
        code === "messaging/invalid-registration-token"
      ) {
        staleTokens.push(tokens[idx]);
      }
    }
  });
  if (staleTokens.length > 0) {
    await removeStaleTokensForUser(userRef, staleTokens);
    logger.info("Pruned stale FCM tokens", { uid: userRef.id, prunedCount: staleTokens.length });
  }
}

function mergeUniqueFcmTokens(primaryTokens, fallbackTokens) {
  const out = [];
  const seen = new Set();
  for (const list of [primaryTokens, fallbackTokens]) {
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

async function collectUserFcmTokens(userRef, userData = {}) {
  let tokens = mergeUniqueFcmTokens(userData.fcmTokens, []);
  if (tokens.length > 0) return tokens;
  try {
    const privateSnap = await userRef.collection("private").doc("account").get();
    if (privateSnap.exists) {
      tokens = mergeUniqueFcmTokens(tokens, privateSnap.data()?.fcmTokens);
    }
  } catch (_) {}
  return tokens;
}

async function sendCallDataPush(recipientUid, payload) {
  const userRef = db.collection("users").doc(recipientUid);
  const userSnap = await userRef.get();
  if (!userSnap.exists) return { successCount: 0, failureCount: 0 };

  const userData = userSnap.data() || {};
  if (userData.accountStatus && userData.accountStatus !== "active") {
    return { successCount: 0, failureCount: 0 };
  }

  const tokens = await collectUserFcmTokens(userRef, userData);
  if (tokens.length === 0) {
    logger.info("Call push skipped: recipient has no registered FCM tokens", {
      recipientUid,
      callId: payload.callId || payload.targetId || "",
      type: payload.type || "",
    });
    return { successCount: 0, failureCount: 0 };
  }

  let totalSuccess = 0;
  let totalFailure = 0;
  const allErrorCodes = new Set();

  for (let i = 0; i < tokens.length; i += MAX_MULTICAST_TOKENS) {
    const tokenChunk = tokens.slice(i, i + MAX_MULTICAST_TOKENS);
    const multicastMessage = buildCallDataOnlyMulticastMessage(tokenChunk, {
      ...payload,
      recipientUid,
    });
    const response = await messaging.sendEachForMulticast(multicastMessage);
    totalSuccess += response.successCount;
    totalFailure += response.failureCount;
    summarizeFcmErrors(response).forEach((c) => allErrorCodes.add(c));
    await pruneInvalidTokens(userRef, tokenChunk, response);
  }

  logger.info("Call FCM dispatch result", {
    recipientUid,
    callId: payload.callId || payload.targetId || "",
    type: payload.type || "",
    tokenCount: tokens.length,
    successCount: totalSuccess,
    failureCount: totalFailure,
    errorCodes: Array.from(allErrorCodes),
  });

  return {
    successCount: totalSuccess,
    failureCount: totalFailure,
  };
}

async function sendPushToUser(userId, payload) {
  const cleanRecipientUid = String(userId || "").trim();
  const cleanSenderId = String(payload.senderId || "").trim();
  if (!cleanRecipientUid || (cleanSenderId && cleanSenderId === cleanRecipientUid)) {
    return { successCount: 0, failureCount: 0, suppressedForeground: false };
  }

  const userRef = db.collection("users").doc(cleanRecipientUid);
  const userSnap = await userRef.get();
  if (!userSnap.exists) return { successCount: 0, failureCount: 0, suppressedForeground: false };

  const userData = userSnap.data() || {};
  if (userData.accountStatus && userData.accountStatus !== "active") {
    return { successCount: 0, failureCount: 0, suppressedForeground: false };
  }

  const tokens = await collectUserFcmTokens(userRef, userData);
  if (tokens.length === 0) {
    logger.info("Ordinary push skipped: recipient has no registered FCM tokens", {
      recipientUid: cleanRecipientUid,
      type: payload.type || "general",
      notificationId: payload.notificationId || "",
    });
    return { successCount: 0, failureCount: 0, suppressedForeground: false };
  }

  if (isCallNotificationType(payload.type)) {
    const callRes = await sendCallDataPush(cleanRecipientUid, {
      ...payload,
      callId: payload.callId || payload.targetId,
      callType: payload.type === "video_call" ? "video" : "voice",
      callerName: payload.senderName,
    });
    return { ...callRes, suppressedForeground: false };
  }

  // Note: Android automatically routes FCM messages with a `notification` block
  // to onMessageReceived() when the app is in foreground (where ForegroundNotificationPolicy
  // suppresses duplicate tray banners), while showing it automatically if backgrounded/swiped away.
  let totalSuccess = 0;
  let totalFailure = 0;
  const allErrorCodes = new Set();

  for (let i = 0; i < tokens.length; i += MAX_MULTICAST_TOKENS) {
    const tokenChunk = tokens.slice(i, i + MAX_MULTICAST_TOKENS);
    const multicastMessage = {
      tokens: tokenChunk,
      notification: {
        title: String(payload.title || "Mini Match").slice(0, 160),
        body: String(payload.message || "").slice(0, 500),
      },
      data: {
        type: String(payload.type || "general"),
        title: String(payload.title || "Mini Match").slice(0, 160),
        body: String(payload.message || "").slice(0, 500),
        targetId: String(payload.targetId || ""),
        notificationId: String(payload.notificationId || ""),
        senderName: String(payload.senderName || ""),
        senderId: cleanSenderId,
        recipientUid: cleanRecipientUid,
      },
      android: buildOrdinaryAndroidPushConfig(payload),
    };

    const response = await messaging.sendEachForMulticast(multicastMessage);
    totalSuccess += response.successCount;
    totalFailure += response.failureCount;
    summarizeFcmErrors(response).forEach((c) => allErrorCodes.add(c));
    await pruneInvalidTokens(userRef, tokenChunk, response);
  }

  logger.info("Ordinary FCM dispatch result", {
    recipientUid: cleanRecipientUid,
    type: payload.type || "general",
    notificationId: payload.notificationId || "",
    tokenCount: tokens.length,
    successCount: totalSuccess,
    failureCount: totalFailure,
    errorCodes: Array.from(allErrorCodes),
  });

  return {
    successCount: totalSuccess,
    failureCount: totalFailure,
    suppressedForeground: false,
  };
}

exports.onCallSessionCreated = onDocumentCreated(
  "calls/{callId}",
  async (event) => {
    const snap = event.data;
    if (!snap) return;

    const { callId } = event.params;
    const callData = snap.data() || {};
    const callerUid = String(callData.callerUid || "").trim();
    const receiverUid = String(callData.receiverUid || "").trim();
    if (!callerUid || !receiverUid || callerUid === receiverUid) return;
    if (callData.status && callData.status !== "ringing") return;
    if (await isBlockedPair(callerUid, receiverUid)) return;

    try {
      const shouldDispatch = await db.runTransaction(async (tx) => {
        const freshSnap = await tx.get(snap.ref);
        if (!freshSnap.exists) return false;
        const fresh = freshSnap.data() || {};
        if (fresh.callPushDispatched === true || fresh.status !== "ringing") {
          return false;
        }
        tx.update(snap.ref, { callPushDispatched: true });
        return true;
      });
      if (!shouldDispatch) return;

      const isVideo = callData.callType === "video";
      const notifId = `call_${callId}`;
      const callerName = String(callData.callerName || "Someone").trim() || "Someone";
      const title = isVideo ? "Incoming Video Call" : "Incoming Voice Call";
      const body = `${callerName} is calling you...`;
      const notifType = isVideo ? "video_call" : "voice_call";

      const notifRef = db.collection("users").doc(receiverUid).collection("notifications").doc(notifId);
      const pushRes = await sendCallDataPush(receiverUid, {
        type: notifType,
        title,
        body,
        targetId: callId,
        callId,
        callerUid,
        callerName,
        callerPhotoUrl: String(callData.callerPhotoUrl || ""),
        callType: isVideo ? "video" : "voice",
        notificationId: notifId,
      });

      await db.runTransaction(async (tx) => {
        const existingNotif = await tx.get(notifRef);
        if (!existingNotif.exists) {
          tx.set(notifRef, {
            id: notifId,
            userId: receiverUid,
            title,
            message: body,
            type: notifType,
            targetId: callId,
            senderName: callerName,
            senderPhotoUrl: String(callData.callerPhotoUrl || ""),
            read: false,
            delivered: false,
            deliveryStatus: pushRes.successCount > 0 ? "queued" : "saved",
            pushDispatched: true,
            ...buildNotificationLifecycleFields(notifType),
            createdAt: admin.firestore.FieldValue.serverTimestamp(),
          });
        } else {
          tx.set(
            notifRef,
            {
              pushDispatched: true,
              deliveryStatus: pushRes.successCount > 0 ? "queued" : (existingNotif.data()?.deliveryStatus || "saved"),
            },
            { merge: true }
          );
        }
      });
    } catch (err) {
      logger.error("onCallSessionCreated failed", { callId, err: err.message });
    }
  }
);

exports.onCallSessionUpdated = onDocumentUpdated(
  "calls/{callId}",
  async (event) => {
    const before = event.data?.before?.data();
    const after = event.data?.after?.data();
    if (!before || !after) return;

    const { callId } = event.params;
    if (before.status === "ringing" && after.status !== "ringing") {
      const receiverUid = String(after.receiverUid || "").trim();
      const callerUid = String(after.callerUid || "").trim();
      if (!receiverUid) return;

      try {
        await sendCallDataPush(receiverUid, {
          type: "call_cancel",
          title: "Call Ended",
          body: "Call status changed",
          targetId: callId,
          callId,
          callerUid,
          callType: after.callType === "video" ? "video" : "voice",
          notificationId: `cancel_${callId}`,
        });

        const notifRef = db.collection("users").doc(receiverUid).collection("notifications").doc(`call_${callId}`);
        const notifSnap = await notifRef.get();
        if (notifSnap.exists) {
          await notifRef.set(
            {
              read: true,
              delivered: true,
              deliveryStatus: "read",
              readAt: admin.firestore.FieldValue.serverTimestamp(),
            },
            { merge: true }
          );
        }

        // Send idempotent missed_call notification when an unanswered ringing call expires
        if (after.status === "missed" || after.status === "timeout") {
          const missedNotifId = `missed_call_${callId}`;
          const missedNotifRef = db
            .collection("users")
            .doc(receiverUid)
            .collection("notifications")
            .doc(missedNotifId);
          const isVideo = after.callType === "video";
          const callerName = String(after.callerName || "Someone").trim() || "Someone";
          const missedTitle = isVideo ? "Missed Video Call" : "Missed Voice Call";
          const missedBody = `You missed a ${isVideo ? "video" : "voice"} call from ${callerName}.`;

          const shouldSendMissedPush = await db.runTransaction(async (tx) => {
            const existing = await tx.get(missedNotifRef);
            if (existing.exists && existing.data()?.pushDispatched === true) {
              return false;
            }
            if (!existing.exists) {
              tx.set(missedNotifRef, {
                id: missedNotifId,
                userId: receiverUid,
                title: missedTitle,
                message: missedBody,
                type: "missed_call",
                targetId: callId,
                senderName: callerName,
                senderPhotoUrl: String(after.callerPhotoUrl || ""),
                read: false,
                delivered: false,
                deliveryStatus: "saved",
                pushDispatched: true,
                ...buildNotificationLifecycleFields("missed_call"),
                createdAt: admin.firestore.FieldValue.serverTimestamp(),
              });
            } else {
              tx.set(missedNotifRef, { pushDispatched: true }, { merge: true });
            }
            return true;
          });

          if (shouldSendMissedPush) {
            const pushRes = await sendPushToUser(receiverUid, {
              notificationId: missedNotifId,
              type: "missed_call",
              title: missedTitle,
              message: missedBody,
              targetId: callId,
              senderName: callerName,
              senderId: callerUid,
            });
            if (pushRes.successCount > 0) {
              await missedNotifRef.set({ deliveryStatus: "queued" }, { merge: true }).catch(() => {});
            }
          }
        }
      } catch (err) {
        logger.error("onCallSessionUpdated cancel/missed push failed", { callId, err: err.message });
      }
    }
  }
);

exports.onNotificationCreated = onDocumentCreated(
  "users/{userId}/notifications/{notificationId}",
  async (event) => {
    const snap = event.data;
    if (!snap) return;

    const { userId, notificationId } = event.params;
    const data = snap.data() || {};
    const normType = String(data.type || "system").trim().toLowerCase();

    // Prevent self-sender pushes
    if (
      (data.senderId && String(data.senderId).trim() === userId) ||
      (normType === "match_request" && String(data.targetId || "").trim() === userId)
    ) {
      await snap.ref.update({ pushDispatched: true }).catch(() => {});
      return;
    }

    try {
      // Avoid double call push if onCallSessionCreated owns/already claimed this call
      if (isCallNotificationType(normType) && data.targetId) {
        const callRef = db.collection("calls").doc(String(data.targetId).trim());
        const claimedByNotification = await db.runTransaction(async (tx) => {
          const callSnap = await tx.get(callRef);
          if (!callSnap.exists) return true;
          const callData = callSnap.data() || {};
          if (callData.callPushDispatched === true || callData.status !== "ringing") {
            return false;
          }
          tx.update(callRef, { callPushDispatched: true });
          return true;
        });
        if (!claimedByNotification) {
          await snap.ref.update({ pushDispatched: true }).catch(() => {});
          return;
        }
      }

      // Atomically claim pushDispatched BEFORE calling Admin SDK so concurrent triggers
      // (e.g. onChatMessageCreated + onNotificationCreated) never send duplicate pushes.
      const shouldDispatch = await db.runTransaction(async (tx) => {
        const freshSnap = await tx.get(snap.ref);
        if (!freshSnap.exists) return false;
        const fresh = freshSnap.data() || {};
        if (fresh.pushDispatched === true) {
          return false;
        }
        tx.update(snap.ref, { pushDispatched: true });
        return true;
      });
      if (!shouldDispatch) return;

      const result = await sendPushToUser(userId, {
        notificationId,
        type: data.type || "system",
        title: data.title || "Mini Match",
        message: data.message || "",
        targetId: data.targetId || "",
        senderName: data.senderName || "",
        senderId: data.senderId || "",
      });

      const updateFields = {
        deliveryStatus: result.successCount > 0 ? "queued" : "saved",
        pushDispatched: true,
      };
      const lifecycle = buildNotificationLifecycleFields(data.type, data.actionStatus);
      if (lifecycle.neverExpires === true && data.neverExpires !== true) {
        updateFields.neverExpires = true;
      } else if (lifecycle.expiresAt && !data.expiresAt && data.neverExpires !== true) {
        updateFields.expiresAt = lifecycle.expiresAt;
        updateFields.neverExpires = false;
      }

      await snap.ref.update(updateFields);
    } catch (err) {
      logger.error("onNotificationCreated failed", { userId, notificationId, err: err.message });
    }
  }
);

exports.onChatMessageCreated = onDocumentCreated(
  "matches/{matchId}/messages/{messageId}",
  async (event) => {
    const snap = event.data;
    if (!snap) return;

    const { matchId, messageId } = event.params;
    const msg = snap.data() || {};
    const senderId = msg.senderId;
    if (!senderId) return;

    try {
      const matchSnap = await db.collection("matches").doc(matchId).get();
      if (!matchSnap.exists) return;

      const match = matchSnap.data() || {};
      const users = Array.isArray(match.users)
        ? match.users
        : [match.user1Id, match.user2Id].filter(Boolean);

      if (!users.includes(senderId)) return;

      const recipientUid = users.find((u) => u && u !== senderId);
      if (!recipientUid || recipientUid === senderId) return;

      if (await isBlockedPair(senderId, recipientUid)) return;

      const senderName =
        match.user1Id === senderId
          ? match.user1Name || "New Message"
          : match.user2Name || "New Message";
      const senderPhoto =
        match.user1Id === senderId
          ? match.user1Photo || ""
          : match.user2Photo || "";
      const preview = msg.text && msg.text.trim().length > 0 ? msg.text.trim() : "Sent a photo";

      const notifId = `chat_${messageId}`;
      const notifRef = db.collection("users").doc(recipientUid).collection("notifications").doc(notifId);

      // Persist durable offline inbox record idempotently (pre-marked pushDispatched so onNotificationCreated won't duplicate)
      const shouldSendPush = await db.runTransaction(async (tx) => {
        const existing = await tx.get(notifRef);
        if (existing.exists) {
          const exData = existing.data() || {};
          if (exData.pushDispatched === true) return false;
          tx.set(notifRef, { pushDispatched: true }, { merge: true });
          return true;
        }
        tx.set(notifRef, {
          id: notifId,
          userId: recipientUid,
          title: String(senderName).slice(0, 120),
          message: String(preview).slice(0, 240),
          type: "chat",
          targetId: matchId,
          senderName: String(senderName).slice(0, 100),
          senderPhotoUrl: String(senderPhoto).slice(0, 1000),
          read: false,
          delivered: false,
          deliveryStatus: "saved",
          pushDispatched: true,
          ...buildNotificationLifecycleFields("chat"),
          createdAt: admin.firestore.FieldValue.serverTimestamp(),
        });
        return true;
      });

      if (!shouldSendPush) return;

      const pushRes = await sendPushToUser(recipientUid, {
        notificationId: notifId,
        type: "chat",
        title: senderName,
        message: preview,
        targetId: matchId,
        senderName,
        senderId,
      });

      if (pushRes.successCount > 0) {
        await notifRef.set({ deliveryStatus: "queued" }, { merge: true }).catch(() => {});
      }
    } catch (err) {
      logger.error("onChatMessageCreated failed", { matchId, messageId, err: err.message });
    }
  }
);

async function dispatchBroadcast(broadcastRef, broadcastData) {
  const {
    title,
    message,
    targetAudience = "all",
    targetUserIds = [],
    adminName = "Mini Match Official",
  } = broadcastData;

  let recipientDocs = [];

  if (targetAudience === "all") {
    const usersSnap = await db.collection("users").where("accountStatus", "==", "active").get();
    recipientDocs = usersSnap.docs;
  } else {
    const uniqueIds = [
      ...new Set((targetUserIds || []).filter((id) => typeof id === "string" && id.trim().length > 0)),
    ];
    for (let i = 0; i < uniqueIds.length; i += 30) {
      const chunk = uniqueIds.slice(i, i + 30);
      const refs = chunk.map((uid) => db.collection("users").doc(uid));
      const snaps = await db.getAll(...refs);
      recipientDocs.push(...snaps.filter((s) => s.exists));
    }
  }

  const allTokens = [];
  const tokenOwnerMap = new Map();

  for (let i = 0; i < recipientDocs.length; i += MAX_BATCH_WRITES) {
    const slice = recipientDocs.slice(i, i + MAX_BATCH_WRITES);
    const batch = db.batch();

    for (const userDoc of slice) {
      const uid = userDoc.id;
      const userData = userDoc.data() || {};
      const notifRef = db.collection("users").doc(uid).collection("notifications").doc();

      batch.set(notifRef, {
        id: notifRef.id,
        userId: uid,
        title,
        message,
        type: "admin_announcement",
        targetId: broadcastRef.id,
        senderName: adminName,
        senderPhotoUrl: "",
        read: false,
        delivered: false,
        deliveryStatus: "queued",
        pushDispatched: true,
        ...buildNotificationLifecycleFields("admin_announcement"),
        createdAt: admin.firestore.FieldValue.serverTimestamp(),
      });

      const tokens = Array.isArray(userData.fcmTokens) ? userData.fcmTokens : [];
      for (const token of tokens) {
        if (typeof token === "string" && token.trim().length > 0 && !tokenOwnerMap.has(token)) {
          tokenOwnerMap.set(token, uid);
          allTokens.push(token);
        }
      }
    }

    await batch.commit();
  }

  let pushSuccessCount = 0;
  const staleByUser = new Map();

  for (let i = 0; i < allTokens.length; i += MAX_MULTICAST_TOKENS) {
    const tokenChunk = allTokens.slice(i, i + MAX_MULTICAST_TOKENS);
    const response = await messaging.sendEachForMulticast({
      tokens: tokenChunk,
      notification: {
        title: String(title).slice(0, 160),
        body: String(message).slice(0, 500),
      },
      data: {
        type: "admin_announcement",
        title: String(title).slice(0, 160),
        body: String(message).slice(0, 500),
        targetId: broadcastRef.id,
        notificationId: String(broadcastRef.id),
        senderName: String(adminName),
      },
      android: {
        priority: "high",
        ttl: 86_400_000,
        notification: {
          channelId: "bondly_announcements_channel",
          sound: "default",
          visibility: "public",
          priority: "high",
          tag: String(broadcastRef.id).slice(0, 128),
        },
      },
    });

    pushSuccessCount += response.successCount;
    logger.info("Broadcast FCM chunk result", {
      broadcastId: broadcastRef.id,
      chunkSize: tokenChunk.length,
      successCount: response.successCount,
      failureCount: response.failureCount,
      errorCodes: summarizeFcmErrors(response),
    });

    response.responses.forEach((res, idx) => {
      if (!res.success) {
        const code = res.error?.code || "";
        if (
          code === "messaging/registration-token-not-registered" ||
          code === "messaging/invalid-registration-token"
        ) {
          const badToken = tokenChunk[idx];
          const ownerUid = tokenOwnerMap.get(badToken);
          if (ownerUid) {
            if (!staleByUser.has(ownerUid)) staleByUser.set(ownerUid, []);
            staleByUser.get(ownerUid).push(badToken);
          }
        }
      }
    });
  }

  for (const [uid, badTokens] of staleByUser.entries()) {
    await removeStaleTokensForUser(db.collection("users").doc(uid), badTokens);
  }

  await broadcastRef.update({
    status: "sent",
    recipientCount: recipientDocs.length,
    pushSuccessCount,
    sentAt: admin.firestore.FieldValue.serverTimestamp(),
  });

  return {
    recipientCount: recipientDocs.length,
    pushSuccessCount,
  };
}

exports.onAdminBroadcastCreated = onDocumentCreated(
  "broadcasts/{broadcastId}",
  async (event) => {
    const snap = event.data;
    if (!snap) return;

    const data = snap.data() || {};
    if (data.status && data.status !== "published") return;

    try {
      await dispatchBroadcast(snap.ref, data);
    } catch (err) {
      logger.error("onAdminBroadcastCreated failed", {
        broadcastId: event.params.broadcastId,
        err: err.message,
      });
    }
  }
);

exports.sendAdminBroadcast = onCall(async (request) => {
  await assertIsAdmin(request.auth);

  const {
    title,
    message,
    targetAudience = "all",
    targetUserIds = [],
  } = request.data || {};

  if (typeof title !== "string" || title.trim().length === 0 || title.length > 160) {
    throw new HttpsError("invalid-argument", "Title must be 1 to 160 characters.");
  }
  if (typeof message !== "string" || message.trim().length === 0 || message.length > 4000) {
    throw new HttpsError("invalid-argument", "Message must be 1 to 4000 characters.");
  }
  if (!["all", "selected", "single"].includes(targetAudience)) {
    throw new HttpsError("invalid-argument", "targetAudience must be 'all', 'selected', or 'single'.");
  }
  if (
    targetAudience !== "all" &&
    (!Array.isArray(targetUserIds) || targetUserIds.length === 0 || targetUserIds.length > 500)
  ) {
    throw new HttpsError("invalid-argument", "Provide 1 to 500 targetUserIds for targeted broadcasts.");
  }

  const broadcastRef = db.collection("broadcasts").doc();
  const payload = {
    broadcastId: broadcastRef.id,
    adminUid: request.auth.uid,
    adminName: "Mini Match Official",
    title: title.trim(),
    message: message.trim(),
    targetAudience,
    targetUserIds: targetAudience === "all" ? [] : targetUserIds,
    status: "sending",
    recipientCount: 0,
    pushSuccessCount: 0,
    createdAt: admin.firestore.FieldValue.serverTimestamp(),
  };

  await broadcastRef.set(payload);
  const stats = await dispatchBroadcast(broadcastRef, payload);

  const auditRef = db.collection("admin_audit_logs").doc();
  await auditRef.set({
    logId: auditRef.id,
    adminUid: request.auth.uid,
    adminEmail: request.auth.token?.email || "",
    action: "SEND_ADMIN_BROADCAST",
    targetUserId: targetAudience === "single" ? targetUserIds[0] : targetAudience,
    details: `Broadcast "${payload.title}" sent to ${stats.recipientCount} users (${stats.pushSuccessCount} pushes).`,
    createdAt: admin.firestore.FieldValue.serverTimestamp(),
  });

  return {
    broadcastId: broadcastRef.id,
    recipientCount: stats.recipientCount,
    pushSuccessCount: stats.pushSuccessCount,
  };
});

// Export pure helpers for unit testing
exports._helpers = {
  DAILY_MESSAGE_LIMIT,
  DAILY_CALL_LIMIT,
  DAILY_DISCOVER_IMPRESSION_LIMIT,
  REJECTION_COOLDOWN_MS,
  NEW_USER_BOOST_WINDOW_MS,
  FOREGROUND_STALE_WINDOW_MS,
  DECLINED_REQUEST_MESSAGE,
  getAsiaKolkataDateKey,
  normalizeGenderCategory,
  getTargetGenderValues,
  resolveEffectiveMemberId,
  generateMemberIdCandidate,
  sanitizePublicProfile,
  normalizeMemberIdCandidates,
  selectDiscoverBatch,
  sortedMatchId,
  resolveChannelId,
  isCallNotificationType,
  isUserActivelyInForeground,
  shouldSuppressPushForForegroundUser,
  buildOrdinaryAndroidPushConfig,
  buildCallDataOnlyMulticastMessage,
  mergeUniqueFcmTokens,
};
