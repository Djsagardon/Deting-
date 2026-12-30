const { test } = require("node:test");
const assert = require("node:assert");
const dispatcher = require("./fcm-dispatcher.js");

test("resolveChannelId matches Android BondlyNotificationManager channel IDs", () => {
  assert.strictEqual(dispatcher.resolveChannelId("call"), "bondly_calls_v2_channel");
  assert.strictEqual(dispatcher.resolveChannelId("voice_call"), "bondly_calls_v2_channel");
  assert.strictEqual(dispatcher.resolveChannelId("video_call"), "bondly_calls_v2_channel");
  assert.strictEqual(dispatcher.resolveChannelId("call_cancel"), "bondly_calls_v2_channel");
  assert.strictEqual(dispatcher.resolveChannelId("missed_call"), "bondly_missed_calls_channel");
  assert.strictEqual(dispatcher.resolveChannelId("match_request"), "bondly_matches_channel");
  assert.strictEqual(dispatcher.resolveChannelId("match_accepted"), "bondly_matches_channel");
  assert.strictEqual(dispatcher.resolveChannelId("chat"), "bondly_messages_channel");
  assert.strictEqual(dispatcher.resolveChannelId("admin_announcement"), "bondly_announcements_channel");
  assert.strictEqual(dispatcher.resolveChannelId("welcome"), "bondly_general_channel");
});

test("mergeUniqueFcmTokens deduplicates and trims across primary and private fallback", () => {
  const merged = dispatcher.mergeUniqueFcmTokens([" tok1 ", "", "tok2"], ["tok2", "tok3", null]);
  assert.deepStrictEqual(merged, ["tok1", "tok2", "tok3"]);
});

test("isAccountActive handles legacy null/empty and case-insensitive active status", () => {
  assert.strictEqual(dispatcher.isAccountActive(undefined), true);
  assert.strictEqual(dispatcher.isAccountActive(null), true);
  assert.strictEqual(dispatcher.isAccountActive(""), true);
  assert.strictEqual(dispatcher.isAccountActive("active"), true);
  assert.strictEqual(dispatcher.isAccountActive(" Active "), true);
  assert.strictEqual(dispatcher.isAccountActive("banned"), false);
  assert.strictEqual(dispatcher.isAccountActive("suspended"), false);
});

test("shouldDispatchNotificationDoc skips already dispatched, delivered, read, expired, and self notifications", () => {
  const now = 1_750_000_000_000;
  assert.strictEqual(
    dispatcher.shouldDispatchNotificationDoc("u1", { id: "n1", data: { type: "chat", read: false } }, now),
    true
  );
  assert.strictEqual(
    dispatcher.shouldDispatchNotificationDoc("u1", { id: "n2", data: { type: "chat", pushDispatched: true } }, now),
    false
  );
  assert.strictEqual(
    dispatcher.shouldDispatchNotificationDoc("u1", { id: "n3", data: { type: "chat", delivered: true } }, now),
    false
  );
  assert.strictEqual(
    dispatcher.shouldDispatchNotificationDoc("u1", { id: "n4", data: { type: "chat", expiresAt: now - 1 } }, now),
    false
  );
  assert.strictEqual(
    dispatcher.shouldDispatchNotificationDoc(
      "u1",
      { id: "n5", data: { type: "match_accepted", neverExpires: true, expiresAt: now - 1 } },
      now
    ),
    true
  );
  assert.strictEqual(
    dispatcher.shouldDispatchNotificationDoc("u1", { id: "n6", data: { type: "chat", senderId: "u1" } }, now),
    false
  );
});

test("shouldKeepPushClaimedAfterAttempt retries only transient failures when zero devices succeeded", () => {
  assert.strictEqual(dispatcher.shouldKeepPushClaimedAfterAttempt(1, false), true);
  assert.strictEqual(dispatcher.shouldKeepPushClaimedAfterAttempt(1, true), true);
  assert.strictEqual(dispatcher.shouldKeepPushClaimedAfterAttempt(0, false), true);
  assert.strictEqual(dispatcher.shouldKeepPushClaimedAfterAttempt(0, true), false);
});

test("buildFcmV1Message produces HIGH-priority OEM-safe notification+data for chat and calls, and data-only for call_cancel", () => {
  const chatPayload = dispatcher.buildFcmV1Message("tok_abc", "uid_b", {
    type: "chat",
    title: "Priya",
    message: "Hey there!",
    targetId: "match_1",
    notificationId: "notif_42",
    senderId: "uid_a",
    senderName: "Priya",
  });
  assert.strictEqual(chatPayload.message.token, "tok_abc");
  assert.strictEqual(chatPayload.message.notification.title, "Priya");
  assert.strictEqual(chatPayload.message.android.priority, "HIGH");
  assert.strictEqual(chatPayload.message.android.ttl, "86400s");
  assert.strictEqual(chatPayload.message.android.notification.channel_id, "bondly_messages_channel");
  assert.strictEqual(chatPayload.message.android.notification.notification_priority, "PRIORITY_HIGH");
  assert.strictEqual(chatPayload.message.android.notification.default_vibrate_timings, true);
  assert.strictEqual(chatPayload.message.android.notification.tag, "notif_42");
  assert.strictEqual(chatPayload.message.data.recipientUid, "uid_b");

  const callPayload = dispatcher.buildFcmV1Message("tok_abc", "uid_b", {
    type: "video_call",
    title: "Incoming Video Call",
    body: "Aarav is calling you...",
    callId: "call_99",
    callerUid: "uid_a",
    callerName: "Aarav",
    notificationId: "call_call_99",
  });
  assert.strictEqual(callPayload.message.notification.title, "Incoming Video Call");
  assert.strictEqual(callPayload.message.android.priority, "HIGH");
  assert.strictEqual(callPayload.message.android.ttl, "45s");
  assert.strictEqual(callPayload.message.android.notification.channel_id, "bondly_calls_v2_channel");
  assert.strictEqual(callPayload.message.android.notification.notification_priority, "PRIORITY_MAX");
  assert.strictEqual(callPayload.message.android.notification.tag, "call_call_99");
  assert.strictEqual(callPayload.message.data.callId, "call_99");
  assert.strictEqual(callPayload.message.data.callType, "video");

  const cancelPayload = dispatcher.buildFcmV1Message("tok_abc", "uid_b", {
    type: "call_cancel",
    callId: "call_99",
  });
  assert.strictEqual("notification" in cancelPayload.message, false);
  assert.strictEqual(cancelPayload.message.android.priority, "HIGH");
  assert.strictEqual(cancelPayload.message.data.type, "call_cancel");
});

test("isUnregisteredFcmError removes ONLY explicit UNREGISTERED responses and spares valid tokens on other errors", () => {
  assert.strictEqual(
    dispatcher.isUnregisteredFcmError(404, {
      error: {
        status: "NOT_FOUND",
        details: [{ "@type": "type.googleapis.com/google.firebase.fcm.v1.FcmError", errorCode: "UNREGISTERED" }],
      },
    }),
    true
  );
  // Multiple detail entries where one explicitly specifies UNREGISTERED -> prune
  assert.strictEqual(
    dispatcher.isUnregisteredFcmError(404, {
      error: {
        status: "NOT_FOUND",
        details: [{ "@type": "type.googleapis.com/google.rpc.BadRequest" }, { errorCode: "UNREGISTERED" }],
      },
    }),
    true
  );
  // Generic 404 without explicit UNREGISTERED -> do NOT prune
  assert.strictEqual(
    dispatcher.isUnregisteredFcmError(404, { error: { status: "NOT_FOUND", details: [] } }),
    false
  );
  // INVALID_ARGUMENT without UNREGISTERED -> do NOT prune
  assert.strictEqual(
    dispatcher.isUnregisteredFcmError(400, {
      error: {
        status: "INVALID_ARGUMENT",
        message: "The registration token is not a valid FCM registration token",
        details: [{ errorCode: "INVALID_ARGUMENT" }],
      },
    }),
    false
  );
  // Sender mismatch, quota, rate limit, and server errors -> do NOT prune
  assert.strictEqual(
    dispatcher.isUnregisteredFcmError(403, { error: { status: "PERMISSION_DENIED", details: [{ errorCode: "SENDER_ID_MISMATCH" }] } }),
    false
  );
  assert.strictEqual(
    dispatcher.isUnregisteredFcmError(429, { error: { status: "RESOURCE_EXHAUSTED", details: [{ errorCode: "QUOTA_EXCEEDED" }] } }),
    false
  );
  assert.strictEqual(
    dispatcher.isUnregisteredFcmError(500, { error: { status: "INTERNAL" } }),
    false
  );
});

test("filterActiveTokens skips already-rejected UNREGISTERED tokens and preserves other devices", () => {
  const allTokens = ["device_a_dead", "device_b_valid", "device_c_valid"];
  const staleSet = new Set(["device_a_dead"]);
  assert.deepStrictEqual(dispatcher.filterActiveTokens(allTokens, staleSet), ["device_b_valid", "device_c_valid"]);
  assert.deepStrictEqual(dispatcher.filterActiveTokens(allTokens, new Set()), allTokens);
  assert.deepStrictEqual(dispatcher.filterActiveTokens([], staleSet), []);
  assert.deepStrictEqual(
    dispatcher.filterActiveTokens(allTokens, new Set(["device_a_dead", "device_b_valid", "device_c_valid"])),
    []
  );
});

test("extractFcmMessageId and classifyDispatchStatus distinguish acceptance, failure, no tokens, and idle runs", () => {
  assert.strictEqual(
    dispatcher.extractFcmMessageId({ name: "projects/dating-buddy-b3581/messages/0:12345" }),
    "projects/dating-buddy-b3581/messages/0:12345"
  );
  assert.strictEqual(dispatcher.extractFcmMessageId({}), "");
  assert.strictEqual(
    dispatcher.classifyDispatchStatus({ activeUsersScanned: 5, usersWithTokens: 2, pendingAttempts: 2, totalAccepted: 2, totalFailed: 0 }),
    "accepted_by_fcm"
  );
  assert.strictEqual(
    dispatcher.classifyDispatchStatus({ activeUsersScanned: 5, usersWithTokens: 2, pendingAttempts: 2, totalAccepted: 0, totalFailed: 2 }),
    "dispatch_failed"
  );
  assert.strictEqual(
    dispatcher.classifyDispatchStatus({ activeUsersScanned: 5, usersWithTokens: 0, pendingAttempts: 0, totalAccepted: 0, totalFailed: 0 }),
    "no_registered_tokens"
  );
  assert.strictEqual(
    dispatcher.classifyDispatchStatus({ activeUsersScanned: 5, usersWithTokens: 2, pendingAttempts: 0, totalAccepted: 0, totalFailed: 0 }),
    "idle_no_pending_notifications"
  );
});

test("isCallNotificationFresh enforces CALL_MAX_AGE_MS and rejects missing timestamps", () => {
  const now = 1_750_000_000_000;
  assert.strictEqual(dispatcher.isCallNotificationFresh(now - 5_000, now), true);
  assert.strictEqual(dispatcher.isCallNotificationFresh(now - dispatcher.CALL_MAX_AGE_MS, now), true);
  assert.strictEqual(dispatcher.isCallNotificationFresh(now - dispatcher.CALL_MAX_AGE_MS - 1, now), false);
  assert.strictEqual(dispatcher.isCallNotificationFresh(undefined, now), false);
  assert.strictEqual(dispatcher.isCallNotificationFresh(0, now), false);
  assert.strictEqual(dispatcher.isCallNotificationFresh(NaN, now), false);
});

test("shouldDispatchNotificationDoc enforces CALL_MAX_AGE_MS, ringing call status, callPushDispatched, and deduplication for calls", () => {
  const now = 1_750_000_000_000;
  const freshCallNotif = {
    id: "call_c1",
    data: { type: "voice_call", targetId: "c1", createdAt: now - 10_000, read: false },
  };
  const staleCallNotif = {
    id: "call_c2",
    data: { type: "video_call", targetId: "c2", createdAt: now - 70_000, read: false },
  };
  const ringingCallDoc = {
    id: "c1",
    data: { status: "ringing", callPushDispatched: false, createdAt: now - 10_000, callerUid: "uA", receiverUid: "uB" },
  };

  // Fresh call notification with active ringing call doc -> ALLOWED
  assert.strictEqual(
    dispatcher.shouldDispatchNotificationDoc("uB", freshCallNotif, now, {
      callDoc: ringingCallDoc,
      alreadyDispatchedCallIds: new Set(),
    }),
    true
  );

  // Stale call notification (> 65s) -> DENIED
  assert.strictEqual(
    dispatcher.shouldDispatchNotificationDoc("uB", staleCallNotif, now, {
      callDoc: { id: "c2", data: { status: "ringing", createdAt: now - 10_000 } },
      alreadyDispatchedCallIds: new Set(),
    }),
    false
  );

  // Matching call doc is no longer ringing (missed/ended/rejected/active) -> DENIED
  assert.strictEqual(
    dispatcher.shouldDispatchNotificationDoc("uB", freshCallNotif, now, {
      callDoc: { ...ringingCallDoc, data: { ...ringingCallDoc.data, status: "ended" } },
      alreadyDispatchedCallIds: new Set(),
    }),
    false
  );

  // Missing matching call doc -> DENIED
  assert.strictEqual(
    dispatcher.shouldDispatchNotificationDoc("uB", freshCallNotif, now, {
      callDoc: null,
      alreadyDispatchedCallIds: new Set(),
    }),
    false
  );

  // Matching call doc already has callPushDispatched === true -> DENIED
  assert.strictEqual(
    dispatcher.shouldDispatchNotificationDoc("uB", freshCallNotif, now, {
      callDoc: { ...ringingCallDoc, data: { ...ringingCallDoc.data, callPushDispatched: true } },
      alreadyDispatchedCallIds: new Set(),
    }),
    false
  );

  // Call already dispatched in current run via either path -> DENIED
  assert.strictEqual(
    dispatcher.shouldDispatchNotificationDoc("uB", freshCallNotif, now, {
      callDoc: ringingCallDoc,
      alreadyDispatchedCallIds: new Set(["c1"]),
    }),
    false
  );

  // Non-call notification missing createdAt is still allowed
  assert.strictEqual(
    dispatcher.shouldDispatchNotificationDoc("uB", { id: "m1", data: { type: "chat", read: false } }, now),
    true
  );
});

test("shouldDispatchCallDoc prevents stale, non-ringing, self, and duplicate ringing call dispatch", () => {
  const now = 1_750_000_000_000;
  const freshRinging = {
    id: "c10",
    data: { status: "ringing", callerUid: "u1", receiverUid: "u2", createdAt: now - 5_000, callPushDispatched: false },
  };
  assert.strictEqual(dispatcher.shouldDispatchCallDoc(freshRinging, now, new Set()), true);
  assert.strictEqual(dispatcher.shouldDispatchCallDoc(freshRinging, now, new Set(["c10"])), false);
  assert.strictEqual(
    dispatcher.shouldDispatchCallDoc({ ...freshRinging, data: { ...freshRinging.data, callPushDispatched: true } }, now, new Set()),
    false
  );
  assert.strictEqual(
    dispatcher.shouldDispatchCallDoc({ ...freshRinging, data: { ...freshRinging.data, status: "missed" } }, now, new Set()),
    false
  );
  assert.strictEqual(
    dispatcher.shouldDispatchCallDoc({ ...freshRinging, data: { ...freshRinging.data, createdAt: now - 80_000 } }, now, new Set()),
    false
  );
  assert.strictEqual(
    dispatcher.shouldDispatchCallDoc({ ...freshRinging, data: { ...freshRinging.data, createdAt: undefined } }, now, new Set()),
    false
  );
  assert.strictEqual(
    dispatcher.shouldDispatchCallDoc({ ...freshRinging, data: { ...freshRinging.data, receiverUid: "u1" } }, now, new Set()),
    false
  );
});

test("buildTokenSourceMap identifies primary, private, and shared token sources accurately", () => {
  const sourceMap = dispatcher.buildTokenSourceMap(
    ["tok_primary", "tok_shared", ""],
    ["tok_shared", "tok_private"]
  );
  assert.strictEqual(sourceMap.get("tok_primary"), "primary");
  assert.strictEqual(sourceMap.get("tok_private"), "private");
  assert.strictEqual(sourceMap.get("tok_shared"), "both");
  assert.strictEqual(sourceMap.size, 3);
});

test("countRepeatedNotificationKeys counts duplicate (type, targetId) pairs without exposing IDs", () => {
  const stats = dispatcher.countRepeatedNotificationKeys([
    { id: "n1", data: { type: "match_request", targetId: "u1" } },
    { id: "n2", data: { type: "match_request", targetId: "u1" } },
    { id: "n3", data: { type: "chat", targetId: "m1" } },
    { id: "n4", data: { type: "voice_call", callId: "c1" } },
    { id: "n5", data: { type: "voice_call", targetId: "c1" } },
  ]);
  assert.strictEqual(stats.uniqueKeys, 3);
  assert.strictEqual(stats.repeatedPairs, 2);
});

test("resolveFcmErrorCode prioritizes explicit UNREGISTERED even when multiple error details exist", () => {
  assert.strictEqual(
    dispatcher.resolveFcmErrorCode(404, {
      error: {
        status: "NOT_FOUND",
        details: [{ errorCode: "OTHER_DETAIL" }, { errorCode: "UNREGISTERED" }],
      },
    }),
    "UNREGISTERED"
  );
  assert.strictEqual(
    dispatcher.resolveFcmErrorCode(403, {
      error: {
        status: "PERMISSION_DENIED",
        details: [{ errorCode: "SENDER_ID_MISMATCH" }],
      },
    }),
    "SENDER_ID_MISMATCH"
  );
  assert.strictEqual(dispatcher.resolveFcmErrorCode(503, {}), "HTTP_503");
});

test("formatStepSummaryMarkdown always renders pruneDiagnostics, userDiagnostics, and failureDiagnostics sections", () => {
  const populated = dispatcher.formatStepSummaryMarkdown({
    dispatchStatus: "accepted_by_fcm",
    dryRun: false,
    projectId: "dating-buddy-b3581",
    activeUsersScanned: 3,
    usersWithTokens: 2,
    notificationsAcceptedByFcm: 1,
    notificationsFailed: 4,
    notificationsQueuedForRetry: 0,
    callsAcceptedByFcm: 0,
    callsFailed: 0,
    staleCallsSkipped: 0,
    staleTokensPruned: 4,
    acceptedSampleMessageIds: ["projects/dating-buddy-b3581/messages/1"],
    errorBreakdown: { UNREGISTERED: 4 },
    deliveryEvidenceNote: "FCM HTTP v1 acceptance does not confirm device tray display.",
    pruneDiagnostics: {
      batchesAttempted: 2,
      primaryPrunedBatches: 2,
      privatePrunedBatches: 1,
      partialPruneBatches: 1,
      failedPruneBatches: 0,
    },
    userDiagnostics: [
      {
        userRef: "user#1",
        primaryTokenCount: 2,
        privateTokenCount: 2,
        mergedTokenCount: 2,
        unreadScanned: 1,
        unreadEligible: 1,
        repeatedTypeTargetPairs: 0,
        accepted: 1,
        failed: 1,
        staleTokensDetected: 1,
        primaryPruneStatus: "pruned",
        privatePruneStatus: "error",
      },
    ],
    failureDiagnostics: [
      {
        userRef: "user#1",
        tokenRef: "tok#1",
        tokenFingerprint: "68674b3d90cc",
        tokenSource: "both",
        path: "notification",
        notifType: "chat",
        httpStatus: 404,
        errorCode: "UNREGISTERED",
        unregistered: true,
      },
    ],
  });
  assert.ok(populated.includes("`pruneDiagnostics`"));
  assert.ok(populated.includes("`userDiagnostics`"));
  assert.ok(populated.includes("`failureDiagnostics`"));
  assert.ok(populated.includes("partial: 1"));
  assert.ok(populated.includes("| `user#1` | `tok#1` | `68674b3d90cc` | `both` | `notification` | `chat` | 404 | `UNREGISTERED` | true |"));

  const empty = dispatcher.formatStepSummaryMarkdown({
    dispatchStatus: "idle_no_pending_notifications",
    dryRun: true,
    projectId: "dating-buddy-b3581",
    activeUsersScanned: 3,
    usersWithTokens: 0,
    notificationsAcceptedByFcm: 0,
    notificationsFailed: 0,
    notificationsQueuedForRetry: 0,
    callsAcceptedByFcm: 0,
    callsFailed: 0,
    staleCallsSkipped: 0,
    staleTokensPruned: 0,
    acceptedSampleMessageIds: [],
    errorBreakdown: {},
    deliveryEvidenceNote: "note",
  });
  assert.ok(empty.includes("`pruneDiagnostics`"));
  assert.ok(empty.includes("`userDiagnostics`"));
  assert.ok(empty.includes("`failureDiagnostics`"));
  assert.ok(empty.includes("No users with registered tokens were scanned."));
  assert.ok(empty.includes("- None."));
});

test("computeTokenFingerprint returns deterministic 12-char SHA-256 prefix without exposing raw token", () => {
  const fp = dispatcher.computeTokenFingerprint("  mini-match-test-token  ");
  assert.strictEqual(fp, "68674b3d90cc");
  assert.strictEqual(fp.length, 12);
  assert.strictEqual(dispatcher.computeTokenFingerprint(""), "");
  assert.strictEqual(dispatcher.computeTokenFingerprint(null), "");
});

test("formatStepSummaryMarkdown renders acceptedDiagnostics fingerprint table without raw token", () => {
  const md = dispatcher.formatStepSummaryMarkdown({
    dispatchStatus: "accepted_by_fcm",
    dryRun: false,
    projectId: "dating-buddy-b3581",
    activeUsersScanned: 3,
    usersWithTokens: 2,
    notificationsAcceptedByFcm: 1,
    notificationsFailed: 0,
    notificationsQueuedForRetry: 0,
    callsAcceptedByFcm: 0,
    callsFailed: 0,
    staleCallsSkipped: 0,
    staleTokensPruned: 0,
    acceptedSampleMessageIds: [],
    errorBreakdown: {},
    deliveryEvidenceNote: "note",
    acceptedDiagnostics: [
      {
        userRef: "user#1",
        tokenRef: "tok#1",
        tokenFingerprint: "68674b3d90cc",
        tokenSource: "both",
        path: "notification",
        notifType: "chat",
        httpStatus: 200,
      },
    ],
  });
  assert.ok(md.includes("`acceptedDiagnostics`"));
  assert.ok(md.includes("| `user#1` | `tok#1` | `68674b3d90cc` | `both` | `notification` | `chat` | 200 |"));
  assert.ok(!md.includes("mini-match-test-token"));
});

test("buildRegisteredTokenDiagnostics emits 12-char fingerprints and safe field labels without raw tokens or UIDs", () => {
  const rawToken = "  mini-match-test-token  ";
  const privateToken = "private-only-device-token";
  const sourceMap = dispatcher.buildTokenSourceMap([rawToken], [rawToken, privateToken]);
  const rows = dispatcher.buildRegisteredTokenDiagnostics({
    userRef: "user#1",
    tokens: [rawToken.trim(), privateToken],
    sourceMap,
  });
  assert.strictEqual(rows.length, 2);
  assert.deepStrictEqual(rows[0], {
    userRef: "user#1",
    tokenRef: "tok#1",
    tokenFingerprint: "68674b3d90cc",
    tokenPresent: true,
    tokenSource: "both",
    tokenField: "users/{uid}.fcmTokens + private/account.fcmTokens",
  });
  assert.strictEqual(rows[1].userRef, "user#1");
  assert.strictEqual(rows[1].tokenRef, "tok#2");
  assert.strictEqual(rows[1].tokenFingerprint.length, 12);
  assert.strictEqual(rows[1].tokenPresent, true);
  assert.strictEqual(rows[1].tokenSource, "private");
  assert.strictEqual(rows[1].tokenField, "users/{uid}/private/account.fcmTokens");
  const serialized = JSON.stringify(rows);
  assert.ok(!serialized.includes("mini-match-test-token"));
  assert.ok(!serialized.includes(privateToken));
});

test("buildRegisteredTokenDiagnostics handles missing, empty, and invalid tokens safely", () => {
  assert.deepStrictEqual(dispatcher.buildRegisteredTokenDiagnostics({ userRef: "user#1", tokens: [] }), []);
  assert.deepStrictEqual(dispatcher.buildRegisteredTokenDiagnostics({ userRef: "user#1", tokens: null }), []);
  assert.deepStrictEqual(
    dispatcher.buildRegisteredTokenDiagnostics({ userRef: "user#1", tokens: ["", "   ", null, undefined] }),
    []
  );
  assert.strictEqual(dispatcher.resolveTokenFieldLabel("primary"), "users/{uid}.fcmTokens");
  assert.strictEqual(dispatcher.resolveTokenFieldLabel("unexpected"), "unknown");
});

test("formatStepSummaryMarkdown renders registeredTokenDiagnostics and eligibilityExclusionBreakdown even on idle runs", () => {
  const secretToken = "mini-match-test-token";
  const registeredRows = dispatcher.buildRegisteredTokenDiagnostics({
    userRef: "user#1",
    tokens: [secretToken],
    sourceMap: dispatcher.buildTokenSourceMap([secretToken], [secretToken]),
  });
  const md = dispatcher.formatStepSummaryMarkdown({
    dispatchStatus: "idle_no_pending_notifications",
    dryRun: false,
    projectId: "dating-buddy-b3581",
    activeUsersScanned: 3,
    usersWithTokens: 1,
    notificationsAcceptedByFcm: 0,
    notificationsFailed: 0,
    notificationsQueuedForRetry: 0,
    callsAcceptedByFcm: 0,
    callsFailed: 0,
    staleCallsSkipped: 0,
    staleTokensPruned: 0,
    acceptedSampleMessageIds: [],
    errorBreakdown: {},
    deliveryEvidenceNote: "note",
    registeredTokenDiagnostics: registeredRows,
    eligibilityExclusionBreakdown: {
      already_push_dispatched: 4,
      expired: 2,
    },
    acceptedDiagnostics: [],
    failureDiagnostics: [],
  });
  assert.ok(md.includes("`idle_no_pending_notifications`"));
  assert.ok(md.includes("`registeredTokenDiagnostics`"));
  assert.ok(
    md.includes("| `user#1` | `tok#1` | `68674b3d90cc` | true | `both` | `users/{uid}.fcmTokens + private/account.fcmTokens` |")
  );
  assert.ok(md.includes("`eligibilityExclusionBreakdown`"));
  assert.ok(md.includes("| `already_push_dispatched` | 4 |"));
  assert.ok(md.includes("| `expired` | 2 |"));
  assert.ok(!md.includes(secretToken));

  const noTokensMd = dispatcher.formatStepSummaryMarkdown({
    dispatchStatus: "no_registered_tokens",
    dryRun: true,
    projectId: "dating-buddy-b3581",
    activeUsersScanned: 2,
    usersWithTokens: 0,
    notificationsAcceptedByFcm: 0,
    notificationsFailed: 0,
    notificationsQueuedForRetry: 0,
    callsAcceptedByFcm: 0,
    callsFailed: 0,
    staleCallsSkipped: 0,
    staleTokensPruned: 0,
    acceptedSampleMessageIds: [],
    errorBreakdown: {},
    deliveryEvidenceNote: "note",
    registeredTokenDiagnostics: [],
    eligibilityExclusionBreakdown: {},
  });
  assert.ok(noTokensMd.includes("No active users with registered FCM tokens."));
  assert.ok(noTokensMd.includes("`eligibilityExclusionBreakdown`"));
});

test("evaluateNotificationEligibility reports every exact exclusion reason accurately", () => {
  const now = 1_750_000_000_000;
  assert.deepStrictEqual(dispatcher.evaluateNotificationEligibility("u1", null, now), {
    eligible: false,
    reason: "missing_doc_or_data",
  });
  assert.deepStrictEqual(
    dispatcher.evaluateNotificationEligibility("u1", { id: "n1", data: { type: "chat", pushDispatched: true } }, now),
    { eligible: false, reason: "already_push_dispatched" }
  );
  assert.deepStrictEqual(
    dispatcher.evaluateNotificationEligibility("u1", { id: "n2", data: { type: "chat", delivered: true } }, now),
    { eligible: false, reason: "already_delivered" }
  );
  assert.deepStrictEqual(
    dispatcher.evaluateNotificationEligibility("u1", { id: "n3", data: { type: "chat", read: true } }, now),
    { eligible: false, reason: "already_read" }
  );
  assert.deepStrictEqual(
    dispatcher.evaluateNotificationEligibility("u1", { id: "n4", data: { type: "chat", expiresAt: now - 1 } }, now),
    { eligible: false, reason: "expired" }
  );
  assert.deepStrictEqual(
    dispatcher.evaluateNotificationEligibility("u1", { id: "n5", data: { type: "chat", senderId: "u1" } }, now),
    { eligible: false, reason: "self_sender" }
  );
  assert.deepStrictEqual(
    dispatcher.evaluateNotificationEligibility("u1", { id: "n6", data: { type: "match_request", targetId: "u1" } }, now),
    { eligible: false, reason: "self_match_request" }
  );
  assert.deepStrictEqual(
    dispatcher.evaluateNotificationEligibility("u1", { id: "n7", data: { type: "voice_call" } }, now),
    { eligible: false, reason: "call_missing_id" }
  );
  assert.deepStrictEqual(
    dispatcher.evaluateNotificationEligibility("u1", { id: "n8", data: { type: "voice_call", callId: "c1", createdAt: now - 90_000 } }, now),
    { eligible: false, reason: "call_notif_expired_or_missing_ts" }
  );
  assert.deepStrictEqual(
    dispatcher.evaluateNotificationEligibility("u1", { id: "n9", data: { type: "video_call", callId: "c1" } }, now, null),
    { eligible: false, reason: "call_notif_expired_or_missing_ts" }
  );
  const freshCallNotif = { id: "n10", data: { type: "voice_call", callId: "c1", createdAt: now - 5_000 } };
  const ringingCallDoc = { id: "c1", data: { status: "ringing", callPushDispatched: false, createdAt: now - 5_000 } };
  assert.deepStrictEqual(
    dispatcher.evaluateNotificationEligibility("u1", freshCallNotif, now, { callDoc: ringingCallDoc, alreadyDispatchedCallIds: new Set(["c1"]) }),
    { eligible: false, reason: "call_already_dispatched_in_run" }
  );
  assert.deepStrictEqual(
    dispatcher.evaluateNotificationEligibility("u1", freshCallNotif, now, { callDoc: null, alreadyDispatchedCallIds: new Set() }),
    { eligible: false, reason: "call_doc_missing" }
  );
  assert.deepStrictEqual(
    dispatcher.evaluateNotificationEligibility("u1", freshCallNotif, now, { callDoc: { id: "c1", data: { status: "ended", createdAt: now - 5_000 } }, alreadyDispatchedCallIds: new Set() }),
    { eligible: false, reason: "call_not_ringing" }
  );
  assert.deepStrictEqual(
    dispatcher.evaluateNotificationEligibility("u1", freshCallNotif, now, { callDoc: { id: "c1", data: { status: "ringing", callPushDispatched: true, createdAt: now - 5_000 } }, alreadyDispatchedCallIds: new Set() }),
    { eligible: false, reason: "call_already_push_dispatched" }
  );
  assert.deepStrictEqual(
    dispatcher.evaluateNotificationEligibility("u1", freshCallNotif, now, { callDoc: { id: "c1", data: { status: "ringing", callPushDispatched: false, createdAt: now - 90_000 } }, alreadyDispatchedCallIds: new Set() }),
    { eligible: false, reason: "call_doc_expired_or_missing_ts" }
  );
  assert.deepStrictEqual(
    dispatcher.evaluateNotificationEligibility("u1", freshCallNotif, now, { callDoc: ringingCallDoc, alreadyDispatchedCallIds: new Set() }),
    { eligible: true, reason: "eligible" }
  );
  assert.deepStrictEqual(
    dispatcher.evaluateNotificationEligibility("u1", { id: "n11", data: { type: "chat", read: false } }, now),
    { eligible: true, reason: "eligible" }
  );
});
