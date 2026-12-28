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

test("isUnregisteredFcmError detects UNREGISTERED and stale token INVALID_ARGUMENT responses", () => {
  assert.strictEqual(
    dispatcher.isUnregisteredFcmError(404, {
      error: { status: "NOT_FOUND", details: [{ errorCode: "UNREGISTERED" }] },
    }),
    true
  );
  assert.strictEqual(
    dispatcher.isUnregisteredFcmError(400, {
      error: {
        status: "INVALID_ARGUMENT",
        message: "The registration token is not a valid FCM registration token",
        details: [{ errorCode: "INVALID_ARGUMENT" }],
      },
    }),
    true
  );
  assert.strictEqual(
    dispatcher.isUnregisteredFcmError(500, { error: { status: "INTERNAL" } }),
    false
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
