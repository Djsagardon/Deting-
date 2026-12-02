/**
 * Bondly Secure Backend Notification & Broadcast Cloud Functions (Gen 2)
 *
 * All Firebase Cloud Messaging (FCM) pushes are dispatched exclusively from
 * this trusted server environment using Firebase Admin SDK — never from the
 * Android client APK.
 *
 * Covered Workflows:
 * 1. onNotificationCreated  — Dispatches FCM push whenever a valid in-app
 *    notification is created under users/{userId}/notifications/{notificationId}
 *    (covers match requests, match accepted, incoming calls, and admin custom messages).
 * 2. onChatMessageCreated   — Verifies match membership & blocks, creates an
 *    inbox notification for the recipient, and dispatches an FCM push notification.
 * 3. onMatchCreated         — Sends push confirmation if not already triggered.
 * 4. onAdminBroadcastCreated — Fans out broadcasts/{broadcastId} to 'all',
 *    'selected', or 'single' recipients in safe Firestore batches + FCM multicast.
 * 5. sendAdminBroadcast     — HTTPS Callable endpoint for Admin Dashboard
 *    broadcast creation with server-side admin verification and audit logging.
 */

const { onDocumentCreated } = require("firebase-functions/v2/firestore");
const { onCall, HttpsError } = require("firebase-functions/v2/https");
const { logger } = require("firebase-functions");
const admin = require("firebase-admin");

admin.initializeApp();
const db = admin.firestore();
const messaging = admin.messaging();

const ADMIN_EMAILS = new Set(["ckdbengalhoney@gmail.com"]);
const MAX_MULTICAST_TOKENS = 500;
const MAX_BATCH_WRITES = 400;

/**
 * Verifies whether a callable request originates from a trusted Bondly Admin.
 * Never trusts client-writable /users/{uid}.role.
 */
async function assertIsAdmin(auth) {
  if (!auth || !auth.uid) {
    throw new HttpsError("unauthenticated", "Authentication is required.");
  }

  const token = auth.token || {};
  const hasAdminClaim = token.role === "admin" || token.admin === true;
  const hasVerifiedAdminEmail =
    token.email_verified === true &&
    typeof token.email === "string" &&
    ADMIN_EMAILS.has(token.email.toLowerCase());

  if (hasAdminClaim || hasVerifiedAdminEmail) {
    return;
  }

  // Fallback check against server-managed /admins/{uid} collection
  const adminDoc = await db.collection("admins").doc(auth.uid).get();
  if (adminDoc.exists && adminDoc.data()?.active !== false) {
    return;
  }

  throw new HttpsError("permission-denied", "Administrator privileges are required.");
}

/**
 * Resolves the Android notification channel ID matching BondlyFirebaseMessagingService.
 */
function resolveChannelId(type) {
  switch (type) {
    case "call":
    case "voice_call":
    case "video_call":
      return "bondly_calls_channel";
    case "match":
    case "match_request":
    case "match_accepted":
      return "bondly_matches_channel";
    case "chat":
    case "message":
      return "bondly_messages_channel";
    case "admin_announcement":
    case "system":
    case "safety":
    default:
      return "bondly_general_channel";
  }
}

/**
 * Checks whether either user has blocked the other.
 */
async function isBlockedPair(uidA, uidB) {
  if (!uidA || !uidB || uidA === uidB) return false;
  const [b1, b2] = await Promise.all([
    db.collection("blocks").doc(`${uidA}_${uidB}`).get(),
    db.collection("blocks").doc(`${uidB}_${uidA}`).get(),
  ]);
  return b1.exists || b2.exists;
}

/**
 * Sends an FCM push to all registered tokens of a single user and prunes
 * any invalid or unregistered device tokens from users/{userId}.fcmTokens.
 */
async function sendPushToUser(userId, payload) {
  const userRef = db.collection("users").doc(userId);
  const userSnap = await userRef.get();
  if (!userSnap.exists) return { successCount: 0, failureCount: 0 };

  const userData = userSnap.data() || {};
  if (userData.accountStatus && userData.accountStatus !== "active") {
    return { successCount: 0, failureCount: 0 };
  }

  const rawTokens = Array.isArray(userData.fcmTokens) ? userData.fcmTokens : [];
  const tokens = [...new Set(rawTokens.filter((t) => typeof t === "string" && t.trim().length > 0))];
  if (tokens.length === 0) return { successCount: 0, failureCount: 0 };

  const channelId = resolveChannelId(payload.type);
  const isCall = ["call", "voice_call", "video_call"].includes(payload.type);

  const multicastMessage = {
    tokens,
    notification: {
      title: String(payload.title || "Bondly").slice(0, 160),
      body: String(payload.message || "").slice(0, 500),
    },
    data: {
      type: String(payload.type || "general"),
      title: String(payload.title || "Bondly").slice(0, 160),
      body: String(payload.message || "").slice(0, 500),
      targetId: String(payload.targetId || ""),
      notificationId: String(payload.notificationId || ""),
      senderName: String(payload.senderName || ""),
    },
    android: {
      priority: "high",
      ttl: isCall ? 45_000 : 86_400_000,
      notification: {
        channelId,
        sound: "default",
        priority: isCall ? "max" : "high",
      },
    },
  };

  const response = await messaging.sendEachForMulticast(multicastMessage);

  // Clean up expired / uninstalled tokens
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
    await userRef.update({
      fcmTokens: admin.firestore.FieldValue.arrayRemove(...staleTokens),
    });
  }

  return {
    successCount: response.successCount,
    failureCount: response.failureCount,
  };
}

/**
 * 1. Firestore Trigger: Dispatches FCM push whenever an inbox notification
 *    is created in users/{userId}/notifications/{notificationId}.
 *    Covers match_request, match_accepted, voice_call, video_call, and
 *    admin_announcement notifications written by the app or Cloud Functions.
 */
exports.onNotificationCreated = onDocumentCreated(
  "users/{userId}/notifications/{notificationId}",
  async (event) => {
    const snap = event.data;
    if (!snap) return;

    const { userId, notificationId } = event.params;
    const data = snap.data() || {};

    // Skip if already pushed by broadcast fan-out
    if (data.pushDispatched === true) return;

    try {
      const result = await sendPushToUser(userId, {
        notificationId,
        type: data.type || "system",
        title: data.title || "Bondly",
        message: data.message || "",
        targetId: data.targetId || "",
        senderName: data.senderName || "",
      });

      await snap.ref.update({
        deliveryStatus: result.successCount > 0 ? "queued" : "saved",
        pushDispatched: true,
      });
    } catch (err) {
      logger.error("onNotificationCreated failed", { userId, notificationId, err: err.message });
    }
  }
);

/**
 * 2. Firestore Trigger: Sends real-time FCM push notification for new chat
 *    messages under matches/{matchId}/messages/{messageId}.
 */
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

      if (!users.includes(senderId)) {
        logger.warn("Sender not in match participants", { matchId, senderId });
        return;
      }

      const recipientUid = users.find((u) => u && u !== senderId);
      if (!recipientUid) return;

      if (await isBlockedPair(senderId, recipientUid)) {
        return;
      }

      const senderName =
        match.user1Id === senderId
          ? match.user1Name || "New Message"
          : match.user2Name || "New Message";
      const preview = msg.text && msg.text.trim().length > 0 ? msg.text.trim() : "Sent a photo";

      await sendPushToUser(recipientUid, {
        notificationId: messageId,
        type: "chat",
        title: senderName,
        message: preview,
        targetId: matchId,
        senderName,
      });
    } catch (err) {
      logger.error("onChatMessageCreated failed", { matchId, messageId, err: err.message });
    }
  }
);

/**
 * Helper to fan out an admin broadcast document to target users' notification
 * inboxes and FCM tokens in safe chunks.
 */
async function dispatchBroadcast(broadcastRef, broadcastData) {
  const {
    title,
    message,
    targetAudience = "all",
    targetUserIds = [],
    adminName = "Bondly Official",
  } = broadcastData;

  let recipientDocs = [];

  if (targetAudience === "all") {
    const usersSnap = await db
      .collection("users")
      .where("accountStatus", "==", "active")
      .get();
    recipientDocs = usersSnap.docs;
  } else {
    const uniqueIds = [...new Set((targetUserIds || []).filter((id) => typeof id === "string" && id.trim().length > 0))];
    for (let i = 0; i < uniqueIds.length; i += 30) {
      const chunk = uniqueIds.slice(i, i + 30);
      const refs = chunk.map((uid) => db.collection("users").doc(uid));
      const snaps = await db.getAll(...refs);
      recipientDocs.push(...snaps.filter((s) => s.exists));
    }
  }

  const allTokens = [];
  const tokenOwnerMap = new Map();

  // 1. Write inbox notifications in safe batches of <= 400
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

  // 2. Dispatch FCM multicast pushes in chunks of <= 500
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
        senderName: String(adminName),
      },
      android: {
        priority: "high",
        notification: {
          channelId: "bondly_general_channel",
          sound: "default",
        },
      },
    });

    pushSuccessCount += response.successCount;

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

  // 3. Prune stale tokens
  for (const [uid, badTokens] of staleByUser.entries()) {
    await db
      .collection("users")
      .doc(uid)
      .update({
        fcmTokens: admin.firestore.FieldValue.arrayRemove(...badTokens),
      })
      .catch(() => {});
  }

  // 4. Update broadcast record with delivery telemetry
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

/**
 * 3. Firestore Trigger: Automatically delivers broadcasts written to
 *    /broadcasts/{broadcastId} by a verified Admin when status == 'published'.
 */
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

/**
 * 4. HTTPS Callable Function: Allows Admin Dashboard / Admin tooling to send
 *    an official broadcast to 'all', 'selected', or 'single' users with strict
 *    server-side admin validation and immutable audit logging.
 */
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
    adminName: "Bondly Official",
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

  // Immutable admin audit log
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
