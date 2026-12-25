const { test } = require("node:test");
const assert = require("node:assert");
const Module = require("node:module");

// Lightweight stub for firebase-functions / firebase-admin when functions/node_modules is not installed locally
const originalLoad = Module._load;
Module._load = function (request, parent, isMain) {
  if (request === "firebase-functions/v2/firestore") {
    return {
      onDocumentCreated: (opts, fn) => fn,
      onDocumentUpdated: (opts, fn) => fn,
      onDocumentWritten: (opts, fn) => fn,
    };
  }
  if (request === "firebase-functions/v2/https") {
    class HttpsError extends Error {
      constructor(code, message) {
        super(message);
        this.code = code;
      }
    }
    return { onCall: (fn) => fn, HttpsError };
  }
  if (request === "firebase-functions") {
    return { logger: { info: () => {}, warn: () => {}, error: () => {} } };
  }
  if (request === "firebase-admin") {
    return {
      apps: [{}],
      initializeApp: () => {},
      firestore: () => ({}),
      messaging: () => ({}),
    };
  }
  return originalLoad.apply(this, arguments);
};

const { _helpers } = require("./index.js");

test("generateMemberIdCandidate generates valid uppercase BD + 6/7/8-digit IDs", () => {
  for (let i = 0; i < 10; i++) {
    const id6 = _helpers.generateMemberIdCandidate(i);
    assert.match(id6, /^BD[0-9]{6}$/);
  }
  for (let i = 10; i < 18; i++) {
    const id7 = _helpers.generateMemberIdCandidate(i);
    assert.match(id7, /^BD[0-9]{7}$/);
  }
  const id8 = _helpers.generateMemberIdCandidate(20);
  assert.match(id8, /^BD[0-9]{8}$/);
});

test("resolveEffectiveMemberId preserves existing memberId or legacy publicUserId", () => {
  assert.strictEqual(_helpers.resolveEffectiveMemberId({ memberId: "bd123456" }), "BD123456");
  assert.strictEqual(_helpers.resolveEffectiveMemberId({ publicUserId: "BD979241" }), "BD979241");
  assert.strictEqual(
    _helpers.resolveEffectiveMemberId({ memberId: "BD111111", publicUserId: "BD222222" }),
    "BD111111"
  );
  assert.strictEqual(_helpers.resolveEffectiveMemberId({}), "");
});

test("getAsiaKolkataDateKey respects IST (UTC+05:30) midnight boundary", () => {
  // 2026-05-01T18:29:59Z is 2026-05-01 23:59:59 IST
  assert.strictEqual(_helpers.getAsiaKolkataDateKey(new Date("2026-05-01T18:29:59Z")), "2026-05-01");
  // 2026-05-01T18:30:00Z is 2026-05-02 00:00:00 IST
  assert.strictEqual(_helpers.getAsiaKolkataDateKey(new Date("2026-05-01T18:30:00Z")), "2026-05-02");
});

test("normalizeGenderCategory and getTargetGenderValues enforce consistent Male/Female/Other policy and reject blank/unknown", () => {
  assert.strictEqual(_helpers.normalizeGenderCategory("Man"), "male");
  assert.strictEqual(_helpers.normalizeGenderCategory("male"), "male");
  assert.strictEqual(_helpers.normalizeGenderCategory("Woman"), "female");
  assert.strictEqual(_helpers.normalizeGenderCategory("female"), "female");
  assert.strictEqual(_helpers.normalizeGenderCategory("Other"), "other");
  assert.strictEqual(_helpers.normalizeGenderCategory("Non-binary"), "other");
  assert.strictEqual(_helpers.normalizeGenderCategory(""), null);
  assert.strictEqual(_helpers.normalizeGenderCategory("   "), null);
  assert.strictEqual(_helpers.normalizeGenderCategory("unknown_value"), null);

  // Male discovers eligible Female + Other (never Male)
  const maleViewerTargets = _helpers.getTargetGenderValues("male");
  assert.ok(maleViewerTargets.includes("Woman") && maleViewerTargets.includes("Female") && maleViewerTargets.includes("female"));
  assert.ok(maleViewerTargets.includes("Other") && maleViewerTargets.includes("Non-binary"));
  assert.ok(!maleViewerTargets.includes("Man") && !maleViewerTargets.includes("Male"));

  // Female discovers eligible Male + Other (never Female)
  const femaleViewerTargets = _helpers.getTargetGenderValues("female");
  assert.ok(femaleViewerTargets.includes("Man") && femaleViewerTargets.includes("Male") && femaleViewerTargets.includes("male"));
  assert.ok(femaleViewerTargets.includes("Other") && femaleViewerTargets.includes("Non-binary"));
  assert.ok(!femaleViewerTargets.includes("Woman") && !femaleViewerTargets.includes("Female"));

  // Other/Non-binary discovers Male + Female + Other by default, and respects explicit Women/Men preference
  const otherDefaultTargets = _helpers.getTargetGenderValues("Non-binary", "Everyone");
  assert.ok(otherDefaultTargets.includes("Woman") && otherDefaultTargets.includes("Man") && otherDefaultTargets.includes("Other"));
  const otherWomenPref = _helpers.getTargetGenderValues("Other", "Women");
  assert.ok(otherWomenPref.includes("Woman") && otherWomenPref.includes("Other"));
  assert.ok(!otherWomenPref.includes("Man"));
  const otherMenPref = _helpers.getTargetGenderValues("Other", "Men");
  assert.ok(otherMenPref.includes("Man") && otherMenPref.includes("Other"));
  assert.ok(!otherMenPref.includes("Woman"));

  // Blank or unknown gender never returns targets
  assert.deepStrictEqual(_helpers.getTargetGenderValues(""), []);
  assert.deepStrictEqual(_helpers.getTargetGenderValues("invalid"), []);
});

test("sanitizePublicProfile strips all private contact/token fields", () => {
  const pub = _helpers.sanitizePublicProfile("uid1", {
    memberId: "BD123456",
    displayName: "Ananya",
    age: 24,
    gender: "Woman",
    maskedMobileNumber: "9876543210",
    phoneNumber: "+919876543210",
    dob: "01/01/2002",
    fcmTokens: ["tok1"],
    email: "secret@example.com",
    profilePhotoUrls: ["https://i.ibb.co/1.jpg"],
    showOnlineStatus: false,
    isOnline: true,
  });

  assert.strictEqual(pub.userId, "uid1");
  assert.strictEqual(pub.memberId, "BD123456");
  assert.strictEqual(pub.isOnline, false); // showOnlineStatus=false hides presence
  assert.strictEqual("maskedMobileNumber" in pub, false);
  assert.strictEqual("phoneNumber" in pub, false);
  assert.strictEqual("dob" in pub, false);
  assert.strictEqual("fcmTokens" in pub, false);
  assert.strictEqual("email" in pub, false);
});

test("normalizeMemberIdCandidates supports case-insensitive and digits-only search", () => {
  const candidates = _helpers.normalizeMemberIdCandidates("bd979241");
  assert.ok(candidates.includes("BD979241"));
  assert.ok(candidates.includes("bd979241"));

  const digitsOnly = _helpers.normalizeMemberIdCandidates("979241");
  assert.ok(digitsOnly.includes("BD979241"));
});

test("selectDiscoverBatch enforces daily limit, mixes fresh + unseen + older, and avoids permanent repeats", () => {
  const nowMs = Date.UTC(2026, 4, 15, 12, 0, 0);
  const candidates = [];
  for (let i = 0; i < 20; i++) {
    candidates.push({
      userId: `u_${i}`,
      createdAtMillis: i < 4 ? nowMs - 2 * 24 * 60 * 60 * 1000 : nowMs - 30 * 24 * 60 * 60 * 1000,
      lastActiveAtMillis: nowMs - i * 3600 * 1000,
    });
  }
  const historyMap = new Map([
    ["u_10", { shownCount: 2, lastShownAtMs: nowMs - 5 * 24 * 60 * 60 * 1000 }],
    ["u_11", { shownCount: 1, lastShownAtMs: nowMs - 3 * 24 * 60 * 60 * 1000 }],
  ]);

  const batch = _helpers.selectDiscoverBatch({
    candidates,
    historyMap,
    alreadyShownTodaySet: new Set(["u_19"]),
    nowMs,
    limit: 10,
  });

  assert.strictEqual(batch.length, 10);
  const uniqueUids = new Set(batch.map((c) => c.userId));
  assert.strictEqual(uniqueUids.size, 10);
  assert.strictEqual(uniqueUids.has("u_19"), false);
});

test("sortedMatchId produces deterministic pair key regardless of order", () => {
  assert.strictEqual(_helpers.sortedMatchId("uidB", "uidA"), "uidA_uidB");
  assert.strictEqual(_helpers.sortedMatchId("uidA", "uidB"), "uidA_uidB");
});

test("resolveChannelId aligns admin_announcement, calls, messages, and matches with Android channels", () => {
  assert.strictEqual(_helpers.resolveChannelId("admin_announcement"), "bondly_announcements_channel");
  assert.strictEqual(_helpers.resolveChannelId("voice_call"), "bondly_calls_v2_channel");
  assert.strictEqual(_helpers.resolveChannelId("video_call"), "bondly_calls_v2_channel");
  assert.strictEqual(_helpers.resolveChannelId("call_cancel"), "bondly_calls_v2_channel");
  assert.strictEqual(_helpers.resolveChannelId("chat"), "bondly_messages_channel");
  assert.strictEqual(_helpers.resolveChannelId("match_request"), "bondly_matches_channel");
  assert.strictEqual(_helpers.resolveChannelId("welcome"), "bondly_general_channel");
});

test("foreground active-chat push suppression respects fresh foreground state and never suppresses calls", () => {
  const nowMs = Date.UTC(2026, 4, 15, 12, 0, 0);
  const freshForegroundInChat = {
    appState: "foreground",
    isOnline: true,
    activeChatMatchId: "match_123",
    lastActiveAt: nowMs - 10_000,
  };
  const staleForegroundInChat = {
    appState: "foreground",
    isOnline: true,
    activeChatMatchId: "match_123",
    lastActiveAt: nowMs - 90_000,
  };

  assert.strictEqual(_helpers.isUserActivelyInForeground(freshForegroundInChat, nowMs), true);
  assert.strictEqual(_helpers.isUserActivelyInForeground(staleForegroundInChat, nowMs), false);

  // Suppress chat push ONLY when viewing that exact chat while freshly foregrounded
  assert.strictEqual(
    _helpers.shouldSuppressPushForForegroundUser(freshForegroundInChat, { type: "chat", targetId: "match_123" }, nowMs),
    true
  );
  assert.strictEqual(
    _helpers.shouldSuppressPushForForegroundUser(freshForegroundInChat, { type: "chat", targetId: "match_other" }, nowMs),
    false
  );
  // Stale foreground timestamp (killed without onStop) must NOT suppress push
  assert.strictEqual(
    _helpers.shouldSuppressPushForForegroundUser(staleForegroundInChat, { type: "chat", targetId: "match_123" }, nowMs),
    false
  );
  // Never suppress incoming calls or cancel signals
  assert.strictEqual(
    _helpers.shouldSuppressPushForForegroundUser(freshForegroundInChat, { type: "voice_call", targetId: "call_1" }, nowMs),
    false
  );
  assert.strictEqual(
    _helpers.shouldSuppressPushForForegroundUser(freshForegroundInChat, { type: "call_cancel", targetId: "call_1" }, nowMs),
    false
  );
});

test("buildOrdinaryAndroidPushConfig assigns unique per-notification tag and aligned channelId", () => {
  const cfg = _helpers.buildOrdinaryAndroidPushConfig({
    type: "admin_announcement",
    notificationId: "notif_unique_99",
  });
  assert.strictEqual(cfg.priority, "high");
  assert.strictEqual(cfg.notification.channelId, "bondly_announcements_channel");
  assert.strictEqual(cfg.notification.tag, "notif_unique_99");
});

test("buildCallDataOnlyMulticastMessage produces high-priority data-only FCM payload with no notification block", () => {
  const msg = _helpers.buildCallDataOnlyMulticastMessage(["tok_1"], {
    type: "video_call",
    title: "Incoming Video Call",
    body: "Aarav is calling you...",
    callId: "call_abc",
    callerUid: "uid_a",
    callerName: "Aarav",
    recipientUid: "uid_b",
    notificationId: "call_call_abc",
  });
  assert.strictEqual("notification" in msg, false);
  assert.strictEqual(msg.android.priority, "high");
  assert.strictEqual(msg.android.ttl, 45_000);
  assert.strictEqual(msg.data.type, "video_call");
  assert.strictEqual(msg.data.callId, "call_abc");
  assert.strictEqual(msg.data.recipientUid, "uid_b");
});

test("mergeUniqueFcmTokens deduplicates primary and private fallback tokens and ignores blanks", () => {
  const merged = _helpers.mergeUniqueFcmTokens([" tok_a ", "", "tok_b"], ["tok_b", "tok_c", null]);
  assert.deepStrictEqual(merged, ["tok_a", "tok_b", "tok_c"]);
});

test("buildOrdinaryAndroidPushConfig sets public visibility for closed-app lockscreen notifications", () => {
  const cfg = _helpers.buildOrdinaryAndroidPushConfig({
    type: "chat",
    notificationId: "chat_123",
  });
  assert.strictEqual(cfg.notification.visibility, "public");
  assert.strictEqual(cfg.ttl, 86_400_000);
});
