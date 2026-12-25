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

test("buildFcmV1Message produces HIGH-priority system-tray message for chat and data-only payload for calls", () => {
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
  assert.strictEqual("notification" in callPayload.message, false);
  assert.strictEqual(callPayload.message.android.priority, "HIGH");
  assert.strictEqual(callPayload.message.android.ttl, "45s");
  assert.strictEqual(callPayload.message.data.callId, "call_99");
  assert.strictEqual(callPayload.message.data.callType, "video");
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
